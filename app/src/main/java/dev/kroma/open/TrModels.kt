package dev.kroma.open

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Hy-MT3 1.8B 的 GGUF（约 1.1 GB），按需下载到 files/…/hymt3/；不下载时 PLaMo 照常可用 */
object TrModels {
    const val NAME = "Hy-MT3-1.8B-Q4_K_M.gguf"
    private const val REPO = "tencent/Hy-MT3-1.8B-GGUF"

    fun dir(root: File) = File(root, "hymt3").apply { mkdirs() }
    fun file(root: File) = File(dir(root), NAME)
    fun present(root: File) = file(root).isFile && file(root).length() > 100_000_000

    @Volatile var lastError = ""

    /** 下载（先 HuggingFace，失败换 hf-mirror）；支持断点续传，网络抖动时接着下，不从头来 */
    fun download(ctx: Context, root: File, onProgress: (Int) -> Unit, log: (String) -> Unit): Boolean {
        val dst = file(root)
        if (present(root)) return true
        val tmp = File(dst.parentFile, "$NAME.part")
        val urls = listOf(
            "https://huggingface.co/$REPO/resolve/main/$NAME",
            "https://hf-mirror.com/$REPO/resolve/main/$NAME"
        )
        var last = ""
        for (u in urls) {
            var attempt = 0
            while (attempt < 6) {
                attempt++
                val have = if (tmp.isFile) tmp.length() else 0L
                try {
                    val c = (URL(u).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 30000; readTimeout = 120000; instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Kroma")
                        if (have > 0) setRequestProperty("Range", "bytes=$have-")
                    }
                    val code = c.responseCode
                    if (code == 416) {   // 已经下完
                        if (tmp.length() > 100_000_000) { tmp.renameTo(dst); log("Hy-MT3: downloaded ${dst.length() / 1048576} MB"); return true }
                        tmp.delete(); continue
                    }
                    if (code !in 200..299) {
                        last = "HTTP $code"
                        log("Hy-MT3: $u -> HTTP $code (attempt $attempt)")
                        c.errorStream?.bufferedReader()?.use { it.readText().take(160) }?.let { log("Hy-MT3: $it") }
                        if (code in 400..499 && code != 408 && code != 429) break   // 不是临时错误，换源
                        Thread.sleep(1500L * attempt); continue
                    }
                    val append = code == 206 && have > 0
                    if (!append) tmp.delete()   // 服务器忽略 Range：从头来
                    val startAt = if (append) have else 0L
                    val len = c.contentLengthLong
                    val total = if (len > 0) startAt + len else -1
                    c.inputStream.use { ins ->
                        java.io.FileOutputStream(tmp, append).use { out ->
                            val buf = ByteArray(1 shl 20); var got = startAt; var p0 = -1
                            while (true) {
                                val n = ins.read(buf); if (n < 0) break
                                out.write(buf, 0, n); got += n
                                if (total > 0) {
                                    val pct = (got * 100 / total).toInt()
                                    if (pct != p0) { p0 = pct; onProgress(pct) }
                                }
                            }
                        }
                    }
                    if (total > 0 && tmp.length() >= total && tmp.length() > 100_000_000) {
                        tmp.renameTo(dst); onProgress(100); log("Hy-MT3: downloaded ${dst.length() / 1048576} MB"); return true
                    }
                    last = "connection closed at ${tmp.length() / 1048576} MB"
                    log("Hy-MT3: $last (attempt $attempt), resuming")
                    Thread.sleep(1000L * attempt)
                } catch (e: Exception) {
                    last = e.message ?: e.javaClass.simpleName
                    log("Hy-MT3: $u -> $last (attempt $attempt), resuming from ${if (tmp.isFile) tmp.length() / 1048576 else 0} MB")
                    Thread.sleep(1000L * attempt)
                }
            }
        }
        lastError = last
        log("Hy-MT3: download failed: $last")
        return false
    }

    fun delete(root: File) { file(root).delete(); File(dir(root), "$NAME.part").delete() }
}
