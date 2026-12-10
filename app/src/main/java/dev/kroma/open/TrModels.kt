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

    /** 下载（先 HuggingFace，失败换 hf-mirror）；[onProgress] 收到 0..100 */
    fun download(ctx: Context, root: File, onProgress: (Int) -> Unit, log: (String) -> Unit): Boolean {
        val dst = file(root)
        if (present(root)) return true
        val urls = listOf(
            "https://huggingface.co/$REPO/resolve/main/$NAME",
            "https://hf-mirror.com/$REPO/resolve/main/$NAME"
        )
        var last = ""
        for (u in urls) {
            val tmp = File(dst.parentFile, "$NAME.part")
            try {
                val c = (URL(u).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Kroma")
                }
                val code = c.responseCode
                if (code !in 200..299) {
                    last = "HTTP $code"
                    log("Hy-MT3: $u -> HTTP $code")
                    c.errorStream?.bufferedReader()?.use { it.readText().take(200) }?.let { log("Hy-MT3: $it") }
                    continue
                }
                val total = c.contentLengthLong
                c.inputStream.use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(1 shl 20); var got = 0L; var p0 = 0
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); got += n
                            val pct = if (total > 0) (got * 100 / total).toInt() else 0
                            if (pct != p0) { p0 = pct; onProgress(pct) }
                        }
                    }
                }
                if (tmp.length() > 100_000_000) { tmp.renameTo(dst); log("Hy-MT3: downloaded ${dst.length() / 1048576} MB"); return true }
                last = "too small (${tmp.length()} B)"
                log("Hy-MT3: $u -> $last")
                tmp.delete()
            } catch (e: Exception) {
                last = e.message ?: e.javaClass.simpleName
                log("Hy-MT3: $u -> $last")
            }
        }
        lastError = last
        log("Hy-MT3: download failed: $last")
        return false
    }

    fun delete(root: File) { file(root).delete(); File(dir(root), "$NAME.part").delete() }
}
