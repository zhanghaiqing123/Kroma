package dev.kroma.open

import android.content.Context
import android.content.Intent
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 本地 HTTP 接口：酒馆/脚本通过 http://127.0.0.1:<port> 出图（默认 8081，可在设置里改）。
 *
 * 生成复用 MainActivity.generate()：请求到达时 App 进程必须活着（ApiService 常驻 + 前台服务保活），
 * 且 MainActivity 实例存在（App 至少打开过一次）。参数继承规则：请求没给的字段用 App 当前设置；
 * 只给 prompt 就是「极简」。
 */
object ApiServer {
    const val DEFAULT_PORT = 8081
    private var server: ServerSocket? = null
    private var runner: Thread? = null

    @Volatile var port = DEFAULT_PORT
    @Volatile var running = false
    @Volatile private var doneAt = 0L      // 图片写盘完成的时刻：generation_time_ms 计到这里（不含收尾/传输）
    @Volatile private var genInfo: String? = null   // 本张的阶段耗时（GenStats：text/refiner/dit/vae），complete 事件带给脚本

    /** 当前接口任务（null = 空闲）。只允许一个，和界面生成共用同一把锁（activity.running） */
    @Volatile private var active: MainActivity.Job? = null
    @Volatile private var lastFile: File? = null
    @Volatile private var lastError: String? = null
    private var latch: CountDownLatch? = null

    /** 局域网开放：监听 0.0.0.0（同一 Wi-Fi 下别的设备也能连）；默认只监听 127.0.0.1 */
    @Volatile var lan = false
        private set

    fun start(ctx: Context) {
        if (running) return
        val pr = ctx.getSharedPreferences("kroma", Context.MODE_PRIVATE)
        val p = pr.getInt("api_port", DEFAULT_PORT)
        port = if (p in 1024..65535) p else DEFAULT_PORT
        lan = pr.getBoolean("api_lan", false)
        try {
            server = ServerSocket(port, 16, InetAddress.getByName(if (lan) "0.0.0.0" else "127.0.0.1"))
        } catch (e: Exception) {
            Logs.add("api: port $port is busy (${e.message})")
            return
        }
        running = true
        runner = Thread {
            while (running) {
                val s = try { server!!.accept() } catch (e: Exception) {
                    // 循环退出以前是静默的：事后无法分辨“没收到请求”和“服务器死了”（hex.40）
                    if (running) Logs.add("api: accept loop ended (${e.message}) — API 已停止接收，重启 App 恢复")
                    break
                }
                Thread { runCatching { handle(ctx, s) }.onFailure { Logs.add("api: handler error: ${it.message}") } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
        Logs.add("api: listening on ${if (lan) "0.0.0.0" else "127.0.0.1"}:$port")
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    /** keep() 存下文件后调用：接口任务拿它作为结果 */
    fun noteFile(f: File) { if (active != null) { lastFile = f; doneAt = System.currentTimeMillis() } }
    /** deliver 打包元数据时把 GenStats 的阶段耗时带给接口（complete 事件） */
    fun noteGen(gen: String?) { genInfo = gen }

    /** 当前是否由 8081 触发的生成（历史里标成 api） */
    fun isApi(): Boolean = active != null

    /** 由 generate() 的 finally 调用 */
    fun finish(ok: Boolean, err: String?) {
        if (active == null) return
        Logs.add("api: job finished (${if (ok) "ok" else "failed: ${err ?: "no picture"}"})")
        lastError = err
        if (!ok && err == null) lastError = "generation failed"
        active = null
        latch?.countDown()
    }

    // ───────────────────────── HTTP ─────────────────────────

    private fun handle(ctx: Context, sock: Socket) {
        sock.use { s ->
            s.soTimeout = 10 * 60 * 1000
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            var contentLength = 0
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            val body = if (contentLength > 0) readN(input, contentLength) else ByteArray(0)
            when {
                method == "GET" && (path == "/" || path == "/health" || path == "/status") -> sendJson(out, statusJson())
                method == "GET" && path == "/props" -> sendJson(out, propsJson())
                method == "OPTIONS" -> {
                    out.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Allow-Methods: GET,POST,OPTIONS\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                }
                method == "GET" && path == "/last.png" -> {
                    val f = lastFile
                    if (f != null && f.isFile) {
                        val b = f.readBytes()
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        out.write(b); out.flush()
                    } else {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                    }
                }
                method == "POST" && path == "/generate" -> {
                    Logs.add("api: /generate received")
                    generate(ctx, out, body)
                }
                else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: 22\r\n\r\n{\"error\":\"not found\"}".toByteArray())
                    out.flush()
                }
            }
        }
    }

    private fun statusJson(): String {
        val act = MainActivity.instance
        return "{\"status\":\"ok\",\"app\":\"Metheus-Qing\",\"version\":\"${BuildConfig.VERSION_NAME}\",\"port\":$port,\"lan\":$lan" +
            ",\"activity\":${act != null},\"busy\":${act?.running == true},\"generating\":${active != null}}" 
    }

    private fun propsJson(): String {
        val act = MainActivity.instance ?: return "{\"error\":\"Metheus-Qing is not running\"}"
        val model = act.prefs.getString("model", "") ?: ""
        val st = act.stepsUi.takeIf { it > 0 } ?: act.prefs.getInt("steps", 8)
        return "{\"model\":\"$model\",\"steps\":$st,\"width\":${act.sizeW},\"height\":${act.sizeH}}" 
    }

    private fun generate(ctx: Context, out: BufferedOutputStream, body: ByteArray) {
        var act = MainActivity.instance
        if (act == null) {
            // 系统会回收后台的 Activity（进程和前台服务都还在）——以前这里直接拒绝且不留日志，
            // 脚本侧表现就是“画完一张就不画了”。hex.40 起：先把 Activity 拉回来再出图
            // （有悬浮窗权限时后台启动不受 Android 10+ 限制；没权限则明确报错）。
            Logs.add("api: no UI instance — relaunching the activity (system recycled it)")
            runCatching { ctx.startActivity(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
                .onFailure { Logs.add("api: relaunch failed: ${it.message}") }
            val t0 = System.currentTimeMillis()
            while (MainActivity.instance == null && System.currentTimeMillis() - t0 < 6000) Thread.sleep(100)
            act = MainActivity.instance
            if (act == null) {
                Logs.add("api: relaunch did not produce a UI instance in 6 s — refusing")
                sseError(out, "Metheus-Qing is not running and could not start itself. Open the app once (and allow Display-over-other-apps in its settings).")
                return
            }
            Logs.add("api: UI instance back in ${System.currentTimeMillis() - t0} ms")
        }
        if (act.running || active != null) { Logs.add("api: rejected busy (running=${act.running}, api=${active != null})"); sseError(out, "busy: another generation is running"); return }
        val job = try { buildJob(act, JSONObject(String(body, Charsets.UTF_8))) }
        catch (e: Exception) { Logs.add("api: bad request: ${e.message}"); sseError(out, "bad request: ${e.message}"); return }
        if (job.prompt.isBlank()) { Logs.add("api: rejected empty prompt"); sseError(out, "empty prompt"); return }

        active = job; lastFile = null; lastError = null; doneAt = 0; genInfo = null
        latch = CountDownLatch(1)
        val t0 = System.currentTimeMillis()
        writeHead(out, "text/event-stream; charset=utf-8")
        sse(out, """{"type":"progress","step":0,"total_steps":${job.steps},"percent":0}""")
        out.flush()
        act.runOnUiThread { act.generate(listOf(job)) }
        Logs.add("api: job started (model=${job.model}, ${job.w}×${job.h}, ${job.steps} steps)")

        val deadline = System.currentTimeMillis() + 30 * 60 * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (latch?.await(200, TimeUnit.MILLISECONDS) == true) break
            val total = act.stepsNow.coerceAtLeast(job.steps)
            val step = act.stepNow.coerceAtLeast(0)
            val pct = if (total > 0) (step * 100 / total).coerceIn(0, 99) else 0
            runCatching { sse(out, """{"type":"progress","step":$step,"total_steps":$total,"percent":$pct}"""); out.flush() }
        }
        if (latch?.count == 1L) {   // 超时
            Logs.add("api: generation timed out")
            runCatching { sse(out, """{"type":"error","message":"timeout after 30 minutes"}"""); out.flush() }
            active = null
            return
        }
        val f = lastFile
        if (f != null && f.isFile) {
            val jpeg = job.format == "jpeg"
            val bmp = android.graphics.BitmapFactory.decodeFile(f.path)
            if (bmp != null) {
                val bw = bmp.width; val bh = bmp.height
                val imgFmt = if (jpeg) ",\"img\":\"jpeg\"" else ""
                // jpeg：App 直接编码（体积约为 RGB 的 1/10，脚本免逐像素转换）；默认仍是裸 RGB base64（兼容旧脚本）
                val b64 = if (jpeg) {
                    val bo = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bo)
                    bmp.recycle()
                    Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
                } else {
                    val px = IntArray(bw * bh)
                    bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                    val rgb = ByteArray(bw * bh * 3)
                    var o = 0
                    for (c in px) { rgb[o++] = (c shr 16).toByte(); rgb[o++] = (c shr 8).toByte(); rgb[o++] = c.toByte() }
                    bmp.recycle()
                    Base64.encodeToString(rgb, Base64.NO_WRAP)
                }
                // 计时到图片写盘完成（noteFile）为止：不含收尾清理、轮询间隔与本次编码传输
                val tGen = if (doneAt > 0) doneAt - t0 else System.currentTimeMillis() - t0
                // 阶段耗时（与 App 图片信息面板同口径）：纯模型阶段，供脚本展示
                val stages = genInfo?.let { g -> runCatching { JSONObject(g) }.getOrNull() }?.let { g ->
                    buildString {
                        g.optDouble("seconds", -1.0).takeIf { it >= 0 }?.let { append(",\"app_seconds\":$it") }
                        g.optDouble("text_encoder_s", -1.0).takeIf { it >= 0 }?.let { append(",\"text_encoder_s\":$it") }
                        g.optDouble("refiner_s", -1.0).takeIf { it >= 0 }?.let { append(",\"refiner_s\":$it") }
                        g.optDouble("dit_s", -1.0).takeIf { it >= 0 }?.let { append(",\"dit_s\":$it") }
                        g.optDouble("vae_s", -1.0).takeIf { it >= 0 }?.let { append(",\"vae_s\":$it") }
                        g.optInt("prompt_tokens", 0).takeIf { it > 0 }?.let { append(",\"prompt_tokens\":$it") }
                    }
                } ?: ""
                sse(out, """{"type":"complete","image":"$b64","width":$bw,"height":$bh,"seed":${job.seed ?: 0},"generation_time_ms":$tGen$imgFmt$stages}""")
            } else sse(out, """{"type":"error","message":"could not decode the picture"}""")
        } else {
            sse(out, """{"type":"error","message":"${(lastError ?: "no picture").replace("\"", "'")}"}""")
        }
        runCatching { out.flush() }
    }

    /** 请求里的字段优先；没给 / 0 就用 App 当前设置（只给 prompt 就是极简） */
    private fun buildJob(act: MainActivity, req: JSONObject): MainActivity.Job {
        val model = req.optString("model", "").ifEmpty { act.prefs.getString("model", "") ?: "krea" }
        // 极简模式读界面滑块的实时值（滞后会导致端口一直用上一次点生成时的旧配置）
        val steps = req.optInt("steps", 0).takeIf { it > 0 } ?: act.stepsUi.takeIf { it > 0 } ?: act.prefs.getInt("steps", 8)
        val w0 = req.optInt("width", 0)
        val h0 = req.optInt("height", 0)
        val size = req.optInt("size", 0)
        // 提示词比例识别开着、提示词（原文）里有白名单比例时：它 > 接口的 aspect_ratio > 原有比例设置
        val rawPrompt = req.optString("prompt", "")
        val promptSize = act.apiPromptRatio(model, rawPrompt, req)
        val (dw, dh) = when {
            promptSize != null -> promptSize
            size > 0 -> size to size
            w0 > 0 && h0 > 0 -> w0 to h0
            else -> {
                val ar = req.optString("aspect_ratio", "").trim()
                if (ar.isNotEmpty()) aspectSize(act, model, ar)
                else if (act.sizeW > 0 && act.sizeH > 0) act.sizeW to act.sizeH
                else act.sizeOf(model, act.prefs.getInt("ratio", 0))
            }
        }
        val w = if (w0 > 0) w0 else dw
        val h = if (h0 > 0) h0 else dh
        val seed = if (req.has("seed") && !req.isNull("seed")) req.optLong("seed") else null
        // LoRA：请求给 loras 就用请求的（["名"] 或 [{"name":..,"pct":..}]）；没给就继承 App 当前加载的（与界面点生成一致）
        val reqLoras = req.optJSONArray("loras")
        val loras: List<Pair<String, Int>> = if (reqLoras != null) (0 until reqLoras.length()).mapNotNull { i ->
            when (val o = reqLoras.opt(i)) {
                is String -> o to 100
                is org.json.JSONObject -> o.optString("name", "").takeIf { it.isNotEmpty() }?.let { it to o.optInt("pct", 100) }
                else -> null
            }
        } else act.loraList(model)
        // 采样器/调度器（可选）：只对这一张生效（不改 App 里的设置）；turbo8/turbo4 仅 MOSS 有效（其余模型会被校验拒绝）
        val reqSampler = req.optString("sampler", "").trim().takeIf { it.isNotEmpty() }
        val reqSched = req.optString("scheduler", "").trim().takeIf { it.isNotEmpty() }
        // 关键词自动展开与界面共用同一套函数（对当前模型系列的全部模板生效）；不设长度上限
        val raw = rawPrompt
        val expanded = act.expandPromptFor(model, raw)
        return MainActivity.Job(expanded, steps, seed, w, h, model, loras, raw = raw,
            format = req.optString("format", "rgb").trim().lowercase(), sampler = reqSampler, scheduler = reqSched)
    }

    /** aspect_ratio "w:h" → (w, h)：App 常用比例直接用 App 自己的档位（sizeOf 已按模型上限处理）；其它按长边 1344、16 的倍数换算 */
    private fun aspectSize(act: MainActivity, model: String, ar: String): Pair<Int, Int> {
        val norm = ar.replace("：", ":").replace("×", ":").replace("*", ":").replace("x", ":")
        val idx = act.RATIOS.indexOfFirst { it.first == norm }
        if (idx >= 0) return act.sizeOf(model, idx)
        val m = Regex("^(\\d+)\\s*:\\s*(\\d+)$").find(norm) ?: return act.sizeOf(model, act.prefs.getInt("ratio", 0))
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
        if (a <= 0 || b <= 0) return act.sizeOf(model, act.prefs.getInt("ratio", 0))
        fun r16(v: Double) = (Math.round(v / 16.0) * 16).toInt().coerceAtLeast(256)
        return if (a >= b) 1344 to r16(1344.0 * b / a) else r16(1344.0 * a / b) to 1344
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun writeHead(out: BufferedOutputStream, type: String) {
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n").toByteArray())
        out.flush()
    }

    private fun sendJson(out: BufferedOutputStream, json: String) {
        val b = json.toByteArray()
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(b); out.flush()
    }

    private fun sse(out: BufferedOutputStream, json: String) {
        out.write("data: $json\n\n".toByteArray())
    }

    private fun sseError(out: BufferedOutputStream, msg: String) {
        writeHead(out, "text/event-stream; charset=utf-8")
        runCatching { sse(out, """{"type":"error","message":"${msg.replace("\"", "'")}"}"""); out.flush() }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    private fun readN(input: InputStream, n: Int): ByteArray {
        val b = ByteArray(n); var off = 0
        while (off < n) { val r = input.read(b, off, n - off); if (r < 0) break; off += r }
        return b
    }
}
