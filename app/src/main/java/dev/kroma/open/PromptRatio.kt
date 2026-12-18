package dev.kroma.open

import org.json.JSONObject
import java.io.File

/*
 * 提示词里的画面比例（9:16、9：16、9比16……）→ 本次生图的宽高。
 *
 * 规则（本地优先，追加式）：
 *  - 只认白名单里的比例：1:1、1:2、2:1、2:3、3:2、3:4、4:3、4:5、5:4、9:16、16:9、21:9、9:21。
 *    白名单之外不认，时间的 12:30、日期的 2024:09 之类不会误触发。
 *  - 多个比例时取最后一个。
 *  - 只读用户原始输入框里的提示词：关键词自动展开后的内容、系统模板、接口拼的其它文本都不参与。
 *  - 宽高都是 64 的倍数；比例优先，分辨率和（长宽相加）只作目标参考：先按比例找候选，再取宽高和最接近
 *    resolution_sum 的那个。比例不会被"凑和"破坏。
 *  - 算出的宽高最后仍要过模型自己的上限（fitArea/sizeCap、SDXL 的 sdxlFit、MOSS 的行数），超了就等比缩小。
 *
 * 本次算出的宽高只用于这一张图，不写回用户保存的比例设置。
 */

internal object PromptRatio {

    /** 认的比例（白名单，已约分：21:9 = 7:3，9:21 = 1:3）：顺序无关 */
    private val WHITELIST = setOf(
        1 to 1, 1 to 2, 2 to 1, 2 to 3, 3 to 2, 3 to 4, 4 to 3, 4 to 5, 5 to 4,
        9 to 16, 16 to 9, 7 to 3, 3 to 7,
    )

    /** 比例的写法：英文冒号、中文冒号、中文「比」，两侧可有空格 */
    private val RE = Regex("""(\d{1,3})\s*(?::|：|比)\s*(\d{1,3})""")

    private fun gcd(a: Int, b: Int): Int { var x = a; var y = b; while (y != 0) { val t = x % y; x = y; y = t }; return x }

    /**
     * 提示词里的比例（白名单里、最后一个），没有就是 null。
     * 只在开关打开时调用（调用方负责）。
     */
    fun detect(text: String): Pair<Int, Int>? {
        if (text.isEmpty()) return null
        var found: Pair<Int, Int>? = null
        for (m in RE.findAll(text)) {
            val a = m.groupValues[1].toIntOrNull() ?: continue
            val b = m.groupValues[2].toIntOrNull() ?: continue
            if (a <= 0 || b <= 0) continue
            val g = gcd(a, b)
            val p = a / g to b / g
            // 白名单按约分后的数对比较（16:8 = 2:1）
            if (p in WHITELIST) found = p
        }
        return found
    }

    /** 分辨率和滑块的取值范围（界面与接口共用） */
    const val SUM_MIN = 1024
    const val SUM_MAX = 4096
    const val SUM_DEFAULT = 2048

    /** 接口传来的分辨率和：合法才算（1024..4096、64 的倍数、整数） */
    fun validSum(v: Any?): Int? {
        val n = when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: return null
            else -> return null
        }
        return if (n in SUM_MIN..SUM_MAX && n % 64 == 0) n else null
    }

    /**
     * 比例 → 宽高：宽高都是 64 的倍数，比例尽量贴近 [ratio]，在比例够好的候选里取宽高和最接近 [sum] 的。
     * 找不到（比例太极端）时返回 null，由调用方沿用原来的尺寸。
     */
    fun sizeFor(ratio: Pair<Int, Int>, sum: Int): Pair<Int, Int>? {
        val (a, b) = ratio
        if (a <= 0 || b <= 0) return null
        val target = sum.coerceIn(SUM_MIN, SUM_MAX)
        // 理论宽高（长宽和为目标），各自向上取整到 64 的倍数：不为了凑和而压扁比例，宽高和最多比目标多 128
        val idealW = target.toDouble() * a / (a + b)
        val idealH = target.toDouble() * b / (a + b)
        fun up64(v: Double) = (Math.ceil(v / 64.0).toInt() * 64)
        val w = up64(idealW); val h = up64(idealH)
        if (w < 256 || h < 256) return null
        if (w > 4096 || h > 4096) return null
        // 向上取整后的比例误差（对数差，9:16 与 16:9 同样看待）
        val targetLog = Math.log(a.toDouble() / b)
        fun err(c: Pair<Int, Int>) = Math.abs(Math.log(c.first.toDouble() / c.second) - targetLog)
        if (err(w to h) <= 0.04) return w to h            // 常见比例：直接用它
        // 极端比例（21:9 之类）向上取整后偏差大：在附近找比例更准、和仍在目标附近的组合
        val cands = LinkedHashSet<Pair<Int, Int>>()
        for (i in -2..2) for (j in -2..2) {
            val cw = w + i * 64; val ch = h + j * 64
            if (cw < 256 || ch < 256 || cw > 4096 || ch > 4096) continue
            cands.add(cw to ch)
        }
        return cands.filter { it.first + it.second <= target + 128 }
            .minWithOrNull(compareBy<Pair<Int, Int>> { err(it) }.thenBy { Math.abs(it.first + it.second - target) })
            ?: (w to h)
    }
}

/** App 端的开关与滑块（prefs）：提示词比例识别开着时，提示词里的比例覆盖接口的 aspect_ratio */
internal fun MainActivity.promptRatioOn(): Boolean = prefs.getBoolean("prompt_ratio_on", false)
internal fun MainActivity.promptRatioSum(): Int = prefs.getInt("prompt_ratio_sum", PromptRatio.SUM_DEFAULT)

/**
 * 本次生图该用的宽高：提示词比例识别开着、提示词（原文）里有白名单比例时，用它算；否则 null（沿用原逻辑）。
 * [rawPrompt] 是用户原文（不含关键词展开），[reqSum] 是接口带来的 resolution_sum（可空）。
 */
internal fun MainActivity.promptRatioSize(model: String, rawPrompt: String, reqSum: Int?): Pair<Int, Int>? {
    if (!promptRatioOn()) return null
    val ratio = PromptRatio.detect(rawPrompt) ?: return null
    val sum = reqSum ?: promptRatioSum()
    val size = PromptRatio.sizeFor(ratio, sum) ?: return null
    // 单边不超过 2048（App 尺寸滑块的上限，引擎的每边限制）：超了按比例等比缩下来，仍是 64 的倍数
    var w = size.first; var h = size.second
    val longest = maxOf(w, h)
    if (longest > 2048) {
        val k = 2048.0 / longest
        w = ((w * k).toInt() / 64 * 64).coerceAtLeast(256)
        h = ((h * k).toInt() / 64 * 64).coerceAtLeast(256)
    }
    // 过模型自己的上限：等比缩小到合法尺寸（SDXL 另走 sdxlFit）
    val fitted = fitArea(w, h, sizeCap(model)).let { if (model == "sdxl") sdxlFit(it) else it }
    // Anima 要 16 的倍数且面积在自己的预算内；MOSS 的行数由 MossGen 自己算，这里只保底
    if (model == "anima" && !AnimaGen.accepts(File(models.root, "anima_bundle"), fitted.first, fitted.second)) return null
    return fitted
}

/** 接口：请求里的 resolution_sum（合法才算），以及提示词比例识别开着时的宽高 */
internal fun MainActivity.apiPromptRatio(model: String, rawPrompt: String, req: JSONObject): Pair<Int, Int>? {
    val sum = PromptRatio.validSum(req.opt("resolution_sum"))
    return promptRatioSize(model, rawPrompt, sum)
}
