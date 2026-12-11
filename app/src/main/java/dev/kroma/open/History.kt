package dev.kroma.open

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import org.json.JSONObject

/**
 * 历史图片：filesDir/history/<ts>.png + <ts>.json。
 * 和“保存到相册”互不冲突（相册是另一次导出，这里只管 app 内历史）。
 * 每条带 fav 和 source（ui / api），历史页可以按“端口调用”筛。
 */
object History {
    const val ALL = 0
    const val FAV = 1
    const val API = 2

    fun dir(ctx: Context): File = File(ctx.filesDir, "history").apply { mkdirs() }
    private fun jsonOf(png: File) = File(png.parentFile, png.nameWithoutExtension + ".json")

    fun save(ctx: Context, bmp: Bitmap, meta: String?): File? = runCatching {
        val ts = System.currentTimeMillis()
        val png = File(dir(ctx), "$ts.png")
        java.io.FileOutputStream(png).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val m = (meta?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject())
            .put("time", ts)
            .put("source", if (ApiServer.isApi()) "api" else "ui")
        jsonOf(png).writeText(m.toString())
        png
    }.getOrNull()

    fun meta(f: File): JSONObject = runCatching { JSONObject(jsonOf(f).readText()) }.getOrDefault(JSONObject())
    fun fav(f: File) = meta(f).optBoolean("fav", false)
    fun setFav(f: File, v: Boolean) { runCatching { jsonOf(f).writeText(meta(f).put("fav", v).toString()) } }
    fun delete(f: File) { f.delete(); jsonOf(f).delete() }


    private val thumbs = object : android.util.LruCache<String, android.graphics.Bitmap>(120) { }

    /** 历史列表的缩略图：按目标宽度降采样（图片多时不再整张解码） */
    fun thumb(f: File, target: Int = 240): android.graphics.Bitmap? {
        thumbs.get(f.path)?.let { return it }
        return runCatching {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (o.outWidth / (s * 2) >= target) s *= 2
            val o2 = android.graphics.BitmapFactory.Options().apply { inSampleSize = s }
            android.graphics.BitmapFactory.decodeFile(f.path, o2)?.also { thumbs.put(f.path, it) }
        }.getOrNull()
    }

    fun list(ctx: Context, filter: Int = ALL, model: String = "", lora: String = "", apiOnly: Boolean = false): List<File> {
        val fs = dir(ctx).listFiles { _, n -> n.endsWith(".png") } ?: return emptyList()
        return fs.sortedByDescending { it.name }.filter { f ->
            if (filter == FAV && !fav(f)) return@filter false
            val m = meta(f)
            if (apiOnly && m.optString("source") != "api") return@filter false
            if (model.isNotEmpty() && m.optString("model") != model) return@filter false
            if (lora.isNotEmpty()) {
                val arr = m.optJSONArray("loras") ?: return@filter false
                var hit = false
                for (i in 0 until arr.length()) if (arr.optJSONObject(i)?.optString("name") == lora) { hit = true; break }
                if (!hit) return@filter false
            }
            true
        }
    }

    /** 历史里出现过的模型 / LoRA（给筛选下拉用） */
    fun models(ctx: Context): List<String> = list(ctx).mapNotNull { meta(it).optString("model").takeIf { s -> s.isNotEmpty() } }.distinct().sorted()

    fun loras(ctx: Context): List<String> {
        val out = LinkedHashSet<String>()
        for (f in list(ctx)) {
            val arr = meta(f).optJSONArray("loras") ?: continue
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out.sorted()
    }
}
