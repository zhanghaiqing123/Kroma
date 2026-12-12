package dev.kroma.open

import android.content.Context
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

    /** 当前接口任务（null = 空闲）。只允许一个，和界面生成共用同一把锁（activity.running） */
    @Volatile private var active: MainActivity.Job? = null
    @Volatile private var lastFile: File? = null
    @Volatile private var lastError: String? = null
    private var latch: CountDownLatch? = null

    fun start(ctx: Context) {
        if (running) return
        val p = ctx.getSharedPreferences("kroma", Context.MODE_PRIVATE).getInt("api_port", DEFAULT_PORT)
        port = if (p in 1024..65535) p else DEFAULT_PORT
        try {
            server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            Logs.add("api: port $port is busy (${e.message})")
            return
        }
        running = true
        runner = Thread {
            while (running) {
                val s = try { server!!.accept() } catch (_: Exception) { break }
                Thread { runCatching { handle(ctx, s) }.onFailure { Logs.add("api: ${it.message}") } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
        Logs.add("api: listening on 127.0.0.1:$port")
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    /** keep() 存下文件后调用：接口任务拿它作为结果 */
    fun noteFile(f: File) { if (active != null) lastFile = f }

    /** 当前是否由 8081 触发的生成（历史里标成 api） */
    fun isApi(): Boolean = active != null

    /** 由 generate() 的 finally 调用 */
    fun finish(ok: Boolean, err: String?) {
        if (active == null) return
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
                method == "POST" && path == "/generate" -> generate(ctx, out, body)
                else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: 22\r\n\r\n{\"error\":\"not found\"}".toByteArray())
                    out.flush()
                }
            }
        }
    }

    private fun statusJson(): String {
        val act = MainActivity.instance
        return "{\"status\":\"ok\",\"app\":\"Kroma\",\"version\":\"${BuildConfig.VERSION_NAME}\",\"port\":$port" +
            ",\"activity\":${act != null},\"busy\":${act?.running == true},\"generating\":${active != null}}" 
    }

    private fun propsJson(): String {
        val act = MainActivity.instance ?: return "{\"error\":\"Kroma is not running\"}"
        val model = act.prefs.getString("model", "") ?: ""
        val t = Advanced.tuning(Advanced.kindOf(model))
        return "{\"model\":\"$model\",\"steps\":${act.prefs.getInt("steps", 8)},\"width\":${act.sizeW},\"height\":${act.sizeH},\"sampler\":\"${t.sampler}\",\"scheduler\":\"${t.scheduler}\",\"shift\":${t.shift},\"cfg\":${t.cfg}}" 
    }

    private fun generate(ctx: Context, out: BufferedOutputStream, body: ByteArray) {
        val act = MainActivity.instance
        if (act == null) { sseError(out, "Kroma is not running - open the app once"); return }
        if (act.running || active != null) { sseError(out, "busy: another generation is running"); return }
        val job = try { buildJob(act, JSONObject(String(body, Charsets.UTF_8))) }
        catch (e: Exception) { sseError(out, "bad request: ${e.message}"); return }
        if (job.prompt.isBlank()) { sseError(out, "empty prompt"); return }

        active = job; lastFile = null; lastError = null
        latch = CountDownLatch(1)
        val t0 = System.currentTimeMillis()
        writeHead(out, "text/event-stream; charset=utf-8")
        sse(out, """{"type":"progress","step":0,"total_steps":${job.steps},"percent":0}""")
        out.flush()
        act.runOnUiThread { act.generate(listOf(job)) }

        val deadline = System.currentTimeMillis() + 30 * 60 * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (latch?.await(500, TimeUnit.MILLISECONDS) == true) break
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
            // LocalDream/HexAnima 的协议：image 是裸 RGB（每像素 3 字节），不是 PNG
            val bmp = android.graphics.BitmapFactory.decodeFile(f.path)
            if (bmp != null) {
                val bw = bmp.width; val bh = bmp.height
                val px = IntArray(bw * bh)
                bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                val rgb = ByteArray(bw * bh * 3)
                var o = 0
                for (c in px) { rgb[o++] = (c shr 16).toByte(); rgb[o++] = (c shr 8).toByte(); rgb[o++] = c.toByte() }
                bmp.recycle()
                val b64 = Base64.encodeToString(rgb, Base64.NO_WRAP)
                sse(out, """{"type":"complete","image":"$b64","width":$bw,"height":$bh,"seed":${job.seed ?: 0},"generation_time_ms":${System.currentTimeMillis() - t0}}""")
            } else sse(out, """{"type":"error","message":"could not decode the picture"}""")
        } else {
            sse(out, """{"type":"error","message":"${(lastError ?: "no picture").replace("\"", "'")}"}""")
        }
        runCatching { out.flush() }
    }

    /** 请求里的字段优先；没给 / 0 就用 App 当前设置（只给 prompt 就是极简） */
    private fun buildJob(act: MainActivity, req: JSONObject): MainActivity.Job {
        val model = req.optString("model", "").ifEmpty { act.prefs.getString("model", "") ?: "krea" }
        val steps = req.optInt("steps", 0).takeIf { it > 0 } ?: act.prefs.getInt("steps", 8)
        val w0 = req.optInt("width", 0)
        val h0 = req.optInt("height", 0)
        val size = req.optInt("size", 0)
        val (dw, dh) = if (size > 0) size to size else {
            if (act.sizeW > 0 && act.sizeH > 0) act.sizeW to act.sizeH
            else act.sizeOf(model, act.prefs.getInt("ratio", 0))
        }
        val w = if (w0 > 0) w0 else dw
        val h = if (h0 > 0) h0 else dh
        val seed = if (req.has("seed") && !req.isNull("seed")) req.optLong("seed") else null
        // Sampling override: only fields the caller actually sent, validated against the model's own lists;
        // anything absent or invalid keeps the model's own settings, so prompt-only clients behave as before.
        // Without this, a caller asking for e.g. MOSS turbo4/simple/shift5 silently got the built-in turbo8
        // recipe at the request's steps -- the sampler/shift it asked for never reached the generator.
        val kind = Advanced.kindOf(model)
        val samplers = if (kind == "moss") Advanced.SAMPLERS_MOSS else Advanced.SAMPLERS
        val sampler = req.optString("sampler", "").takeIf { it in samplers }
        val schedulers = Sched.NAMES + if (kind == "krea") listOf("krea") else emptyList()
        val scheduler = req.optString("scheduler", "").takeIf { it in schedulers }
        val shift = req.optDouble("shift", Double.NaN).takeIf { it.isFinite() && it > 0 }?.coerceIn(0.5, 12.0)
        val cfg = req.optDouble("cfg", Double.NaN).takeIf { it.isFinite() && it > 0 }?.coerceIn(1.0, 20.0)
        val negative = req.optString("negative_prompt", "").ifEmpty { req.optString("negative", "") }.takeIf { it.isNotEmpty() }
        val tuning = if (sampler == null && scheduler == null && shift == null && cfg == null && negative == null) null
            else Advanced.tuning(kind).let { b -> Advanced.Tuning(sampler ?: b.sampler, scheduler ?: b.scheduler, shift ?: b.shift, cfg ?: b.cfg, negative ?: b.negative) }
        if (tuning != null) Logs.add("api: sampling override for $model: $tuning")
        return MainActivity.Job(req.optString("prompt", ""), steps, seed, w, h, model, tuning = tuning)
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
