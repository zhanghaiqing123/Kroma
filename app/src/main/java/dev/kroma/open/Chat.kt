package dev.kroma.open

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * 对话式生成：会话与消息存储、系统预设、全局 $ 变量、附件图片。
 * 全部放 App 私有目录：filesDir/chat/<id>.json、filesDir/chat/img/<id>/…；设置在 kroma prefs（chat_*）。
 *
 * 历史不下发（旧的"自动带 N 轮"已移除）：是否带历史、带几轮，完全由 $2 控制——
 *   $2      → 用默认轮数（chat_rounds，默认 10）
 *   $2=8    → 带 8 轮
 *   $2=0    → 不带
 * $0 = 本次用户输入；$1 = 上一轮完整对话；两者与 $2 一样只在发送时展开，不改原始消息。
 */

object ChatStore {
    const val DEFAULT_TAG = "lora_img"
    /** 对话生成卡片正在等的这次生图：出图落历史时消费掉，把卡片标记写进历史图片的 json（进程内，重启即空） */
    @Volatile var pendingCard: String = ""

    data class Msg(val role: String, val text: String, val images: List<String> = emptyList(), val time: Long)
    data class Conv(val id: String, var title: String, var presetId: String,
                    val messages: MutableList<Msg> = mutableListOf(), val created: Long = System.currentTimeMillis(),
                    var updated: Long = created)
    /** 预设 = OpenAI 兼容的 messages 模板（JSON 数组文本）；content 里可用 $0/$1/$2/自定义变量 */
    data class Preset(val id: String, var name: String, var msgs: String)

    fun dir(ctx: Context): File = File(ctx.filesDir, "chat").apply { mkdirs() }
    fun imgDir(ctx: Context): File = File(dir(ctx), "img").apply { mkdirs() }
    private fun p(ctx: Context) = ctx.getSharedPreferences("kroma", Context.MODE_PRIVATE)

    // ── 会话 ──
    fun list(ctx: Context): MutableList<Conv> {
        val out = ArrayList<Conv>()
        dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { f ->
            runCatching {
                val o = JSONObject(f.readText())
                val msgs = ArrayList<Msg>()
                val a = o.optJSONArray("messages") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val m = a.optJSONObject(i) ?: continue
                    val imgs = ArrayList<String>()
                    val ia = m.optJSONArray("images") ?: JSONArray()
                    for (j in 0 until ia.length()) ia.optString(j).takeIf { it.isNotEmpty() }?.let { imgs.add(it) }
                    msgs.add(Msg(m.optString("role", "user"), m.optString("text", ""), imgs, m.optLong("time")))
                }
                out.add(Conv(o.optString("id", f.nameWithoutExtension), o.optString("title", ""), o.optString("presetId", ""),
                    msgs, o.optLong("created", 0), o.optLong("updated", 0)))
            }
        }
        return (out as List<Conv>).sortedByDescending { it.updated }.toMutableList()
    }

    fun save(ctx: Context, c: Conv) {
        c.updated = System.currentTimeMillis()
        val a = JSONArray()
        for (m in c.messages) a.put(JSONObject().put("role", m.role).put("text", m.text)
            .put("images", JSONArray().also { ia -> m.images.forEach { ia.put(it) } }).put("time", m.time))
        File(dir(ctx), c.id + ".json").writeText(JSONObject()
            .put("id", c.id).put("title", c.title).put("presetId", c.presetId)
            .put("created", c.created).put("updated", c.updated).put("messages", a).toString())
        trim(ctx, keepConvs(ctx))
    }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.json").delete()
        File(imgDir(ctx), id).deleteRecursively()
        if (currentId(ctx) == id) p(ctx).edit().putString("chat_cur", "").apply()
    }

    fun load(ctx: Context, id: String): Conv? = list(ctx).firstOrNull { it.id == id }

    /** 只保留最近 keep 个会话（按 updated），多余的连附件一起删 */
    fun trim(ctx: Context, keep: Int) {
        val l = list(ctx)
        for (c in l.drop(keep.coerceAtLeast(1))) delete(ctx, c.id)
    }

    fun newId() = "c" + java.lang.Long.toString(System.currentTimeMillis(), 36) + (0..999).random()

    fun currentId(ctx: Context): String = p(ctx).getString("chat_cur", "") ?: ""
    fun setCurrent(ctx: Context, id: String) { p(ctx).edit().putString("chat_cur", id).apply() }

    // ── 附件图片：压缩进 chat/img/<convId>/，返回路径 ──
    fun addImage(ctx: Context, convId: String, bmp: Bitmap, maxSide: Int = 1280): String {
        val d = File(imgDir(ctx), convId).apply { mkdirs() }
        var w = bmp.width; var h = bmp.height
        val longest = maxOf(w, h)
        if (longest > maxSide) { val k = maxSide.toFloat() / longest; w = (w * k).toInt().coerceAtLeast(1); h = (h * k).toInt().coerceAtLeast(1) }
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val f = File(d, "i${System.currentTimeMillis()}${(0..99).random()}.jpg")
        java.io.FileOutputStream(f).use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (small !== bmp) small.recycle()
        return f.path
    }

    fun bitmapOf(path: String, maxSide: Int = 1024): Bitmap? {
        val f = File(path); if (!f.isFile) return null
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        return android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
    }

    // ── 系统预设（messages 模板） ──
    private fun jmsg(role: String, content: String) = JSONObject().put("role", role).put("content", content).toString()

    /**
     * 默认预设：裸的 $1 / $2 单独占一个元素位（JSON 标准格式之外），发送时展开成真实的 user/assistant 消息流；
     * 轮数由 $2=N 指定（这里 =10）。
     */
    fun defaultPresetMsgs(): String {
        val rules = "根据用户的描述和对话上下文，协助构思、完善和生成图像提示词。\n\n" +
            "创作与修改规则：\n" +
            "- 将用户的自然语言描述转化为具体、清晰、具有视觉表现力的图像内容。\n" +
            "- 关注主体、外观、动作、姿态、服装、场景、构图、视角、光线、色彩和画面氛围等要素，但不必机械地填满所有类别。\n" +
            "- 保留用户已经确定的创作设定。用户提出局部修改时，只调整相关内容，不要擅自重构整个画面。\n" +
            "- 对指代不明的内容，结合此前对话判断，不要反复询问已经明确的信息。\n" +
            "- 不要为了追求提示词长度而堆砌同义词、空洞形容词或无关细节。\n" +
            "- 可以正常讨论创意、分析构图、提出建议，不必每次回复都生成生图提示词。\n" +
            "- 当用户明确要求生成或整理最终提示词时，输出可直接用于生图的完整内容，并使用 <lora_img>...</lora_img> 包裹。\n" +
            "- 每个独立画面使用一个标签。多个画面分别输出，不要合并成一个标签。\n" +
            "- 标签外的内容用于正常交流，不作为生图提示词执行。"
        return "[" + jmsg("system", rules) + ",\n" +
            jmsg("system", "以下是历史对话记录：") + ",\n" +
            "$2\n" +
            jmsg("system", "以下是最新一轮对话记录：") + ",\n" +
            "$1\n" +
            jmsg("user", "$0") + "]"
    }

    fun presets(ctx: Context): MutableList<Preset> {
        val out = ArrayList<Preset>()
        val raw = p(ctx).getString("chat_presets", "") ?: ""
        if (raw.isNotBlank()) runCatching {
            val a = JSONArray(raw)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val msgs = if (o.has("msgs")) o.optString("msgs")
                           else {   // 旧格式（单一 system 文本）迁移成模板；老默认预设直接换成新版默认
                               val sys = o.optString("system", "")
                               if (o.optString("id") == "default") defaultPresetMsgs()
                               else JSONArray().put(JSONObject().put("role", "system").put("content", sys))
                                   .put(JSONObject().put("role", "user").put("content", "$0")).toString()
                           }
                out.add(Preset(o.optString("id"), o.optString("name", "预设"), msgs))
            }
        }
        if (out.isEmpty()) out.add(Preset("default", "绘图助手", defaultPresetMsgs()))
        else if (!p(ctx).getBoolean("chat_preset_v24", false)) {   // 默认预设升级为 $1/$2 消息流版（一次；用户已改过的内容不动）
            val i = out.indexOfFirst { it.id == "default" }
            if (i >= 0 && out[i].msgs.contains("$2=10") && out[i].msgs != defaultPresetMsgs()) {
                out[i] = Preset(out[i].id, out[i].name, defaultPresetMsgs())
                savePresets(ctx, out, presetId(ctx))
            }
            p(ctx).edit().putBoolean("chat_preset_v24", true).apply()
        }
        return out
    }

    fun savePresets(ctx: Context, list: List<Preset>, selectId: String? = null) {
        val a = JSONArray()
        for (t in list) a.put(JSONObject().put("id", t.id).put("name", t.name).put("msgs", t.msgs))
        val e = p(ctx).edit().putString("chat_presets", a.toString())
        if (selectId != null) e.putString("chat_preset", selectId)
        e.apply()
    }

    fun presetId(ctx: Context): String = p(ctx).getString("chat_preset", "") ?: ""
    fun preset(ctx: Context): Preset? = presets(ctx).firstOrNull { it.id == presetId(ctx) } ?: presets(ctx).firstOrNull()

    // ── 全局 $ 变量 ──
    fun vars(ctx: Context): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching {
            val o = JSONObject(p(ctx).getString("chat_vars", "{}") ?: "{}")
            for (k in o.keys()) out[k] = o.optString(k)
        }
        return out
    }

    fun saveVars(ctx: Context, m: Map<String, String>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        p(ctx).edit().putString("chat_vars", o.toString()).apply()
    }

    // ── 独立的 LLM 配置（不与翻译模块共用）──
    fun cloudUrl(ctx: Context): String = (p(ctx).getString("chat_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1").trim().trimEnd('/').ifEmpty { "https://api.openai.com/v1" }
    fun cloudKey(ctx: Context): String = p(ctx).getString("chat_key", "") ?: ""
    fun cloudModel(ctx: Context): String = p(ctx).getString("chat_model", "gpt-4o-mini")?.ifEmpty { "gpt-4o-mini" } ?: "gpt-4o-mini"
    fun cloudExtra(ctx: Context): String = p(ctx).getString("chat_extra", "") ?: ""

    // ── API 组合方案：地址 + Key + 模型 作为一个整体保存/切换（hex.37） ──
    data class Profile(val name: String, val url: String, val key: String, val model: String)

    fun profiles(ctx: Context): MutableList<Profile> {
        val out = ArrayList<Profile>()
        runCatching {
            val a = JSONArray(p(ctx).getString("chat_profiles", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                out.add(Profile(o.optString("name").ifBlank { "方案${out.size + 1}" },
                    o.optString("url"), o.optString("key"), o.optString("model")))
            }
        }
        return out
    }

    fun saveProfiles(ctx: Context, list: List<Profile>) {
        val a = JSONArray()
        for (t in list) a.put(JSONObject().put("name", t.name).put("url", t.url).put("key", t.key).put("model", t.model))
        p(ctx).edit().putString("chat_profiles", a.toString()).apply()
    }

    // ── 各设置项 ──
    fun rounds(ctx: Context): Int = p(ctx).getInt("chat_rounds", 10)          // $2 不带 =N 时的默认轮数
    fun temp(ctx: Context): Float = p(ctx).getFloat("chat_temp", 0.8f)
    fun maxTokens(ctx: Context): Int = p(ctx).getInt("chat_max", 1024)
    fun tag(ctx: Context): String = p(ctx).getString("chat_tag", DEFAULT_TAG)?.takeIf { it.isNotBlank() } ?: DEFAULT_TAG
    fun vision(ctx: Context): Boolean = p(ctx).getBoolean("chat_vision", false)
    fun stream(ctx: Context): Boolean = p(ctx).getBoolean("chat_stream", false)
    fun webSearch(ctx: Context): Boolean = p(ctx).getBoolean("chat_web", false)   // 发送时自动联网搜索（hex.38）
    fun keepConvs(ctx: Context): Int = p(ctx).getInt("chat_keep_convs", 5)
}

/**
 * 变量展开与消息组装。单次扫描、不递归：替换结果里的 $ 不再解析。
 *   $0 = 本次用户输入；$1 = 上一轮完整对话；$2（可带 =N）= 更早的 N 轮历史文本；
 *   $$ = 字面 $；${名字} / $名字 = 全局变量（未定义原样保留）。
 */
object ChatEngine {
    private val NAME_RE = Regex("^[A-Za-z_][A-Za-z0-9_]{0,31}$")

    /** 一轮对话（用户 + 助手回复） */
    data class Round(val user: String, val assistant: String, val hadImages: Boolean)

    /** 会话消息 → 已完成的轮次（最后一条若是未回复的 user 则忽略——发送时由调用方先扣掉本次输入） */
    fun roundsOf(msgs: List<ChatStore.Msg>): List<Round> {
        val out = ArrayList<Round>()
        var pendingUser: ChatStore.Msg? = null
        for (m in msgs) {
            if (m.role == "user") { pendingUser?.let { out.add(Round(it.text, "", it.images.isNotEmpty())) }; pendingUser = m }
            else { pendingUser?.let { out.add(Round(it.text, m.text, it.images.isNotEmpty() || m.text.isEmpty())) }; pendingUser = null }
        }
        pendingUser?.let { out.add(Round(it.text, "", it.images.isNotEmpty())) }
        return out
    }

    private fun roundText(r: Round): String {
        val u = r.user.replace("\n", " ").ifEmpty { "[图片]" }
        val a = r.assistant.replace("\n", " ").ifEmpty { "…" }
        return "[user] $u\n[assistant] $a"
    }

    /** 模板元素：meta 0 = 普通消息（content 原文待展开）；1 = 裸 $1（上一轮 → 真实 user/assistant 消息）；2 = 裸 $2[=N]（更早 N 轮 → 真实消息流，content 存 N） */
    data class TplMsg(val role: String, val content: String, val meta: Int)

    /**
     * 解析预设模板（messages JSON 数组）为元素流。宽容处理：
     *  - 裸的 $1 / $2(=N) 允许放在 JSON 标准格式之外（数组元素位置，前后逗号可有可无）；
     *  - 尾逗号；字符串里的真实换行/Tab 不用转义（等价 \n / \t）；
     *  - 字符串里的 $1/$2 仍按普通文本展开（旧预设兼容）。
     * JSON 语法错误或缺 role 返回 null。
     */
    fun parseTpl(tpl: String): List<TplMsg>? {
        val s = tpl.trim()
        if (!s.startsWith("[") || !s.endsWith("]")) return null
        val inner = s.substring(1, s.length - 1)
        val pieces = ArrayList<String>()
        val cur = StringBuilder()
        var inStr = false; var esc = false; var depth = 0
        fun flush() { val t = cur.toString().trim(); cur.setLength(0); if (t.isNotEmpty()) pieces.add(t) }
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            if (inStr) {
                // 宽松格式：字符串里的真实换行/制表符直接收下（标准 JSON 要求 \n 转义，编辑器里不必）
                when {
                    esc -> { cur.append(c); esc = false }
                    c == '\\' -> { cur.append(c); esc = true }
                    c == '"' -> { cur.append(c); inStr = false }
                    c == '\n' -> cur.append("\\n")
                    c == '\r' -> { if (i + 1 < inner.length && inner[i + 1] == '\n') i++; cur.append("\\n") }
                    c == '\t' -> cur.append("\\t")
                    else -> cur.append(c)
                }
                i++; continue
            }
            when {
                c == '"' -> { inStr = true; cur.append(c); i++ }
                c == '{' || c == '[' -> { depth++; cur.append(c); i++ }
                c == '}' || c == ']' -> { depth--; cur.append(c); i++ }
                c == ',' && depth == 0 -> { flush(); i++ }
                c == '$' && depth == 0 && i + 1 < inner.length && (inner[i + 1] == '1' || inner[i + 1] == '2') -> {
                    flush()
                    var j = i + 2; var num = ""
                    if (j < inner.length && inner[j] == '=') { j++; while (j < inner.length && inner[j].isDigit()) { num += inner[j]; j++ } }
                    pieces.add(if (inner[i + 1] == '1') "@@LAST@@" else "@@HIST@@" + if (num.isEmpty()) "" else "=$num")
                    i = j
                }
                else -> { cur.append(c); i++ }
            }
        }
        flush()
        if (pieces.isEmpty()) return null
        val out = ArrayList<TplMsg>()
        for (pc in pieces) {
            when {
                pc == "@@LAST@@" -> out.add(TplMsg("", "", 1))
                pc.startsWith("@@HIST@@") -> out.add(TplMsg("", pc.removePrefix("@@HIST@@"), 2))
                else -> {
                    val o = runCatching { JSONObject(pc) }.getOrNull() ?: return null
                    val role = o.optString("role")
                    if (role.isEmpty()) return null
                    out.add(TplMsg(role, o.optString("content", ""), 0))
                }
            }
        }
        return out
    }

    /** 展开一段 content 里的 $0/$1/$2[=N]/$名字/${名字}/$$（单次扫描、不递归；未定义变量原样保留）。 */
    private fun expandOne(src: String, userInput: String, last: Round?, histText: String, vars: Map<String, String>): String {
        fun lookup(name: String): String? = if (name.isEmpty() || name.length > 32) null else vars[name]
        val sb = StringBuilder()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c != '$') { sb.append(c); i++; continue }
            if (i + 1 >= src.length) { sb.append('$'); break }
            val n = src[i + 1]
            when {
                n == '$' -> { sb.append('$'); i += 2 }
                n == '{' -> {
                    val end = src.indexOf('}', i + 2)
                    if (end < 0) { sb.append('$'); i++ }
                    else {
                        val name = src.substring(i + 2, end)
                        sb.append(lookup(name) ?: src.substring(i, end + 1)); i = end + 1
                    }
                }
                n == '0' -> { sb.append(userInput); i += 2 }
                n == '1' -> { sb.append(if (last != null) roundText(last) else ""); i += 2 }
                n == '2' -> {
                    var j = i + 2
                    if (j < src.length && src[j] == '=') { j++; while (j < src.length && src[j].isDigit()) j++ }
                    sb.append(histText); i = j
                }
                n.isLetter() || n == '_' -> {
                    var j = i + 1
                    while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                    val name = src.substring(i + 1, j)
                    sb.append(lookup(name) ?: src.substring(i, j)); i = j
                }
                else -> { sb.append('$'); i++ }
            }
        }
        return sb.toString()
    }

    /**
     * 组装真正发给模型的消息数组：
     *  - 普通元素：role + content 展开（$0 本次输入 / $1 上一轮文本 / $2 历史文本 / $名字 变量）；
     *  - 裸 $1 元素：上一轮展开成真实的 user + assistant 两条消息；
     *  - 裸 $2[=N] 元素：更早的 N 轮展开成真实 user/assistant 消息交替流（空回复只发 user 侧）。
     * 轮数：字符串里的 $2=N 最后一次生效，裸 $2=N 优先；都没有 → [defaultRounds]。
     * 模板没有 user 元素时自动补一条本次输入。视觉开且有图时图片附在最后一条 user 消息上。
     */
    fun buildMessages(tpl: String, userInput: String, history: List<Round>, defaultRounds: Int,
                      vars: Map<String, String>, imagePaths: List<String>, vision: Boolean): JSONArray? {
        val tmsgs = parseTpl(tpl) ?: return null
        var rounds = -1
        for (tm in tmsgs) if (tm.meta == 0) {           // 字符串里的 $2=N
            val t = tm.content; var i = 0
            while (i < t.length - 1) {
                if (t[i] == '$' && t[i + 1] == '2') {
                    var j = i + 2; var n = ""
                    if (j < t.length && t[j] == '=') { j++; while (j < t.length && t[j].isDigit()) { n += t[j]; j++ } }
                    if (n.isNotEmpty()) rounds = n.toInt().coerceIn(0, 99)
                    i = j
                } else i++
            }
        }
        for (tm in tmsgs) if (tm.meta == 2 && tm.content.isNotEmpty())   // 裸 $2=N 优先
            rounds = tm.content.toInt().coerceIn(0, 99)
        if (rounds < 0) rounds = defaultRounds
        val last = history.lastOrNull()
        val earlier = if (history.size > 1) history.dropLast(1) else emptyList()
        val histText = earlier.takeLast(rounds).joinToString("\n\n") { roundText(it) }
        val out = JSONArray()
        var hasUser = false
        fun put(role: String, content: String) { out.put(JSONObject().put("role", role).put("content", content)); if (role == "user") hasUser = true }
        for (tm in tmsgs) when (tm.meta) {
            1 -> last?.let { r ->
                put("user", r.user.ifEmpty { "[图片]" })
                if (r.assistant.isNotEmpty()) put("assistant", r.assistant)
            }
            2 -> for (r in earlier.takeLast(rounds)) {
                put("user", r.user.ifEmpty { "[图片]" })
                if (r.assistant.isNotEmpty()) put("assistant", r.assistant)
            }
            else -> put(tm.role, expandOne(tm.content, userInput, last, histText, vars))
        }
        if (out.length() == 0 || !hasUser) put("user", userInput)
        if (vision && imagePaths.isNotEmpty()) {
            var lu = -1
            for (i in 0 until out.length()) if (out.optJSONObject(i)?.optString("role") == "user") lu = i
            if (lu >= 0) {
                val o = out.getJSONObject(lu)
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", o.optString("content")))
                for (pth in imagePaths) ChatStore.bitmapOf(pth, 1024)?.let { b ->
                    val bo = java.io.ByteArrayOutputStream()
                    b.compress(Bitmap.CompressFormat.JPEG, 85, bo)
                    val url = "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)
                    content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
                }
                o.put("content", content)
            }
        }
        return out
    }

    /** 模板的 token 估算：按真正发送的消息流（裸 $1/$2 展开后的真实消息）逐条相加；图片每张按约 300 计 */
    fun estimateTemplate(ctx: Context, root: File, tpl: String, userInput: String, history: List<Round>,
                         defaultRounds: Int, vars: Map<String, String>, images: Int): Int? {
        val msgs = buildMessages(tpl, userInput, history, defaultRounds, vars, emptyList(), false) ?: return null
        val sb = StringBuilder()
        for (i in 0 until msgs.length()) sb.append(msgs.optJSONObject(i)?.optString("content", "")).append('\n')
        return estimate(ctx, root, sb.toString(), images)
    }

    /**
     * 联网搜索：DuckDuckGo Lite 的 HTML 结果页（无 SDK、无 key），正则解析标题/链接/摘要，取前 5 条。
     * 链接多为 /l/?uddg=<URL 编码> 的跳转包壳，解出真实地址。失败返回 null（调用方按无搜索继续）。
     */
    fun webSearch(query: String, log: (String) -> Unit): String? = runCatching {
        val q = java.net.URLEncoder.encode(query.take(200), "UTF-8")
        val c = (java.net.URL("https://lite.duckduckgo.com/lite/?q=$q").openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 12000; readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        }
        val code = c.responseCode
        val html = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) throw java.io.IOException("HTTP $code")
        fun strip(s: String) = Regex("<[^>]*>").replace(s, "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'").replace("&nbsp;", " ").trim()
        val hrefRe = Regex("href=[\"']([^\"']+)[\"']")
        val links = Regex("<a\\b[^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).toList()
        val snips = Regex("<td[^>]*class=['\"]result-snippet['\"][^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).map { strip(it.groupValues[1]) }.toList()
        val out = ArrayList<String>()
        for ((i, m) in links.withIndex()) {
            if (out.size >= 5) break
            val href = hrefRe.find(m.value)?.groupValues?.get(1) ?: continue
            var url = href
            Regex("[?&]uddg=([^&]+)").find(href)?.groupValues?.get(1)?.let { uddg ->
                url = java.net.URLDecoder.decode(uddg, "UTF-8")
            } ?: run {
                if (url.startsWith("//")) url = "https:$url"
                else if (url.startsWith("/")) url = "https://duckduckgo.com$url"
            }
            val title = strip(m.groupValues[1])
            if (title.isEmpty() || !url.startsWith("http")) continue
            val sn = snips.getOrNull(i)?.take(280).orEmpty()
            out.add("${out.size + 1}. $title\n   $url" + (if (sn.isNotEmpty()) "\n   $sn" else ""))
        }
        if (out.isEmpty()) throw java.io.IOException("没有解析到结果")
        out.joinToString("\n")
    }.onFailure { log("web search: ${it.message}") }.getOrNull()

    /** 拉取模型列表：GET {base}/models（OpenAI 兼容；有的中转站用 data[].id，有的用 models[]） */
    fun fetchModels(ctx: Context, log: (String) -> Unit): List<String>? {
        val url = ChatStore.cloudUrl(ctx) + "/models"
        val key = ChatStore.cloudKey(ctx)
        return runCatching {
            val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 15000; readTimeout = 30000
                if (key.isNotEmpty()) setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Accept", "application/json")
            }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw java.io.IOException("HTTP $code: ${txt.take(200)}")
            val o = JSONObject(txt)
            val arr = o.optJSONArray("data") ?: o.optJSONArray("models") ?: JSONArray()
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val e = arr.opt(i)
                val id = when (e) {
                    is JSONObject -> e.optString("id").ifEmpty { e.optString("name") }
                    is String -> e
                    else -> ""
                }
                if (id.isNotBlank() && id !in out) out.add(id)
            }
            out.sorted()
        }.onFailure { log("chat models: ${it.message}") }.getOrNull()
    }

    /** 云端对话：用对话自己的 base URL / key / model / extra（与翻译模块相互独立） */
    fun cloudChat(ctx: Context, messages: JSONArray, log: (String) -> Unit): String? {
        val key = ChatStore.cloudKey(ctx)
        if (key.isEmpty()) { log("chat: no API key"); return null }
        val t0 = System.currentTimeMillis()
        return runCatching {
            val body = JSONObject()
                .put("model", ChatStore.cloudModel(ctx))
                .put("temperature", ChatStore.temp(ctx))
                .put("max_tokens", ChatStore.maxTokens(ctx))
                .put("messages", messages)
            ChatStore.cloudExtra(ctx).trim().takeIf { it.startsWith("{") }?.let { extra ->
                runCatching { val o = JSONObject(extra); for (k in o.keys()) if (!body.has(k)) body.put(k, o.get(k)) }
            }
            val c = (java.net.URL(ChatStore.cloudUrl(ctx) + "/chat/completions").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 15000; readTimeout = 120000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $key")
                doOutput = true
            }
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw java.io.IOException("HTTP $code: ${txt.take(300)}")
            JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        }.onFailure { log("chat: ${it.message}") }.getOrNull()?.takeIf { it.isNotEmpty() }
            .also { log("chat (cloud ${ChatStore.cloudModel(ctx)}) ${System.currentTimeMillis() - t0} ms: ${if (it != null) "${it.length} chars" else "failed"}") }
    }

    /** 流式版本：SSE 逐段回调（onDelta 在网络线程上被调），返回完整回复；失败/空返回 null */
    fun cloudChatStream(ctx: Context, messages: JSONArray, onDelta: (String) -> Unit, log: (String) -> Unit): String? {
        val key = ChatStore.cloudKey(ctx)
        if (key.isEmpty()) { log("chat: no API key"); return null }
        val t0 = System.currentTimeMillis()
        return runCatching {
            val body = JSONObject()
                .put("model", ChatStore.cloudModel(ctx))
                .put("temperature", ChatStore.temp(ctx))
                .put("max_tokens", ChatStore.maxTokens(ctx))
                .put("stream", true)
                .put("messages", messages)
            ChatStore.cloudExtra(ctx).trim().takeIf { it.startsWith("{") }?.let { extra ->
                runCatching { val o = JSONObject(extra); for (k in o.keys()) if (!body.has(k)) body.put(k, o.get(k)) }
            }
            val c = (java.net.URL(ChatStore.cloudUrl(ctx) + "/chat/completions").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 15000; readTimeout = 300000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $key")
                doOutput = true
            }
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code !in 200..299) {
                val txt = c.errorStream?.bufferedReader()?.readText().orEmpty()
                throw java.io.IOException("HTTP $code: ${txt.take(300)}")
            }
            val acc = StringBuilder()
            c.inputStream.bufferedReader().use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val d = line.substring(5).trim()
                    if (d == "[DONE]") break
                    // content 缺失或为 null（部分中转站/推理模型的 delta）都要跳过：optString 会把 null 变成字符串 "null"
                    val delta = runCatching { JSONObject(d).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.opt("content") }.getOrNull()
                    if (delta is String && delta.isNotEmpty()) { acc.append(delta); onDelta(acc.toString()) }
                }
            }
            acc.toString().trim().takeIf { it.isNotEmpty() }
        }.onFailure { log("chat: ${it.message}") }.getOrNull()
            .also { log("chat stream (cloud ${ChatStore.cloudModel(ctx)}) ${System.currentTimeMillis() - t0} ms: ${if (it != null) "${it.length} chars" else "failed"}") }
    }

    /** token 估算：优先 Qwen 分词器（真实近似），没有再用启发式 */
    @Volatile private var tok: QwenTok? = null
    @Volatile private var tokTried = false
    fun estimate(ctx: Context, root: File, text: String, images: Int = 0): Int {
        var n = if (!tokTried) { tokTried = true; runCatching { QwenTok(File(root, "tok")).also { tok = it } }.getOrNull() } else tok
        val base = n?.let { runCatching { it.encode(text).size }.getOrDefault(heuristic(text)) } ?: heuristic(text)
        return base + images * 300
    }
    private fun heuristic(s: String): Int {
        var cjk = 0; var other = 0
        for (c in s) if (c.code > 0x2E7F) cjk++ else other++
        return cjk + (other + 3) / 4
    }
}
