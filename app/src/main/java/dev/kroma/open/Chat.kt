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
    fun defaultPresetMsgs(): String {
        val a = JSONArray()
        a.put(JSONObject().put("role", "system").put("content",
            "根据用户的描述和对话上下文，协助构思、完善和生成图像提示词。\n\n" +
            "创作与修改规则：\n" +
            "- 将用户的自然语言描述转化为具体、清晰、具有视觉表现力的图像内容。\n" +
            "- 关注主体、外观、动作、姿态、服装、场景、构图、视角、光线、色彩和画面氛围等要素，但不必机械地填满所有类别。\n" +
            "- 保留用户已经确定的创作设定。用户提出局部修改时，只调整相关内容，不要擅自重构整个画面。\n" +
            "- 对指代不明的内容，结合此前对话判断，不要反复询问已经明确的信息。\n" +
            "- 不要为了追求提示词长度而堆砌同义词、空洞形容词或无关细节。\n" +
            "- 可以正常讨论创意、分析构图、提出建议，不必每次回复都生成生图提示词。\n" +
            "- 当用户明确要求生成或整理最终提示词时，输出可直接用于生图的完整内容，并使用 <lora_img>...</lora_img> 包裹。\n" +
            "- 每个独立画面使用一个标签。多个画面分别输出，不要合并成一个标签。\n" +
            "- 标签外的内容用于正常交流，不作为生图提示词执行。"))
        a.put(JSONObject().put("role", "system").put("content", "以下是历史对话记录：$2=10"))
        a.put(JSONObject().put("role", "system").put("content", "以下是最新一轮对话记录：$1"))
        a.put(JSONObject().put("role", "user").put("content", "$0"))
        return a.toString()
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

    // ── 各设置项 ──
    fun rounds(ctx: Context): Int = p(ctx).getInt("chat_rounds", 10)          // $2 不带 =N 时的默认轮数
    fun temp(ctx: Context): Float = p(ctx).getFloat("chat_temp", 0.8f)
    fun maxTokens(ctx: Context): Int = p(ctx).getInt("chat_max", 1024)
    fun tag(ctx: Context): String = p(ctx).getString("chat_tag", DEFAULT_TAG)?.takeIf { it.isNotBlank() } ?: DEFAULT_TAG
    fun vision(ctx: Context): Boolean = p(ctx).getBoolean("chat_vision", false)
    fun stream(ctx: Context): Boolean = p(ctx).getBoolean("chat_stream", false)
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

    /**
     * 展开 messages 模板里的每段 content（$0/$1/$2[=N]/$名字/${名字}/$$）。
     * $2 的轮数取全部模板里最后一次 $2=N 的 N（都没有 → [defaultRounds]）；历史文本不含最近一轮（那是 $1）。
     * 单次扫描、不递归；$$ → 字面 $；未定义的变量原样保留。
     */
    fun expandAll(contents: List<String>, userInput: String, history: List<Round>, defaultRounds: Int, vars: Map<String, String>): List<String> {
        var rounds = -1
        fun scan(t: String) {
            var i = 0
            while (i < t.length - 1) {
                if (t[i] == '$' && t[i + 1] == '2') {
                    var j = i + 2; var n = ""
                    if (j < t.length && t[j] == '=') { j++; while (j < t.length && t[j].isDigit()) { n += t[j]; j++ } }
                    rounds = if (n.isNotEmpty()) n.toInt().coerceIn(0, 99) else defaultRounds
                    i = j
                } else i++
            }
        }
        contents.forEach(::scan)
        if (rounds < 0) rounds = defaultRounds
        val last = history.lastOrNull()
        val earlier = if (history.size > 1) history.dropLast(1) else emptyList()
        val histText = earlier.takeLast(rounds).joinToString("\n\n") { roundText(it) }
        fun lookup(name: String): String? = if (name.isEmpty() || name.length > 32) null else vars[name]
        fun expandOne(src: String): String {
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
        return contents.map { expandOne(it) }
    }

    /** 把展开后的模板组装成要发给模型的消息数组；最后一条 user 消息附图片（视觉开且有图时）。模板无效返回 null。 */
    fun buildMessages(tpl: String, userInput: String, history: List<Round>, defaultRounds: Int,
                      vars: Map<String, String>, imagePaths: List<String>, vision: Boolean): JSONArray? {
        val arr = runCatching { JSONArray(tpl) }.getOrNull() ?: return null
        val contents = ArrayList<String>()
        for (i in 0 until arr.length()) contents.add(arr.optJSONObject(i)?.optString("content", "") ?: "")
        if (contents.isEmpty()) return null
        val expanded = expandAll(contents, userInput, history, defaultRounds, vars)
        val out = JSONArray()
        var lastUser = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val role = o.optString("role", "user")
            out.put(JSONObject().put("role", role).put("content", expanded[i]))
            if (role == "user") lastUser = out.length() - 1
        }
        if (out.length() == 0) out.put(JSONObject().put("role", "user").put("content", userInput))
        if (lastUser < 0) lastUser = out.length() - 1
        if (vision && imagePaths.isNotEmpty()) {
            val o = out.getJSONObject(lastUser)
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", o.optString("content")))
            for (p in imagePaths) ChatStore.bitmapOf(p, 1024)?.let { b ->
                val bo = java.io.ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, 85, bo)
                val url = "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)
                content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
            }
            o.put("content", content)
        }
        return out
    }

    /** 模板的 token 估算（展开后逐段相加；图片每张按约 300 计） */
    fun estimateTemplate(ctx: Context, root: File, tpl: String, userInput: String, history: List<Round>,
                         defaultRounds: Int, vars: Map<String, String>, images: Int): Int? {
        val arr = runCatching { JSONArray(tpl) }.getOrNull() ?: return null
        val contents = ArrayList<String>()
        for (i in 0 until arr.length()) contents.add(arr.optJSONObject(i)?.optString("content", "") ?: "")
        val expanded = expandAll(contents, userInput, history, defaultRounds, vars)
        return estimate(ctx, root, expanded.joinToString("\n"), images)
    }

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
                    val delta = runCatching { JSONObject(d).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content") }.getOrNull()
                    if (!delta.isNullOrEmpty()) { acc.append(delta); onDelta(acc.toString()) }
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
