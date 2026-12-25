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
    /** 所有历史（含分类子目录里的），按时间倒序 */
    fun allRecursive(ctx: Context): List<File> {
        val out = ArrayList<File>()
        fun walk(d: File) { d.listFiles { f -> f.isDirectory }?.forEach { walk(it) }; d.listFiles { _, n -> n.endsWith(".png") }?.forEach { out.add(it) } }
        walk(dir(ctx))
        return out.sortedByDescending { it.name }
    }
    private fun jsonOf(png: File) = File(png.parentFile, png.nameWithoutExtension + ".json")

    fun save(ctx: Context, bmp: Bitmap, meta: String?, source: File? = null): File? = runCatching {
        val ts = System.currentTimeMillis()
        val png = File(dir(ctx), "$ts.png")
        if (source != null && source.isFile) {
            // 复用 keep() 已压好的 PNG（含元数据），省一次全图压缩
            source.copyTo(png, overwrite = true)
        } else {
            java.io.FileOutputStream(png).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val m = (meta?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject())
            .put("time", ts)
            .put("source", if (ApiServer.isApi()) "api" else "ui")
        // 对话页生图：把卡片标记写进这张历史图片（图片本身不另存），并清掉待处理标记
        ChatStore.pendingCard.takeIf { it.isNotEmpty() }?.let { k ->
            m.put("chat_card", k); ChatStore.pendingCard = ""
        }
        jsonOf(png).writeText(m.toString())
        metaCache.put(png.path, m)
        png
    }.getOrNull()

    fun meta(f: File): JSONObject = metaCache.get(f.path) ?: runCatching { JSONObject(jsonOf(f).readText()) }.getOrDefault(JSONObject()).also { metaCache.put(f.path, it) }
    /** 给历史图片打标记（如对话生成的卡片归属）；写在它旁边的 json 里，图片本身不动 */
    fun tag(f: File, key: String, value: String) {
        runCatching { jsonOf(f).writeText(meta(f).put(key, value).toString()) }
    }
    /** 按标记找最新的一张历史图片（图片被移动/分类后仍能找到） */
    fun byTag(ctx: Context, key: String, value: String): File? = all(ctx).firstOrNull { meta(it).optString(key) == value }
    fun fav(f: File) = meta(f).optBoolean("fav", false)
    fun setFav(f: File, v: Boolean) { runCatching { jsonOf(f).writeText(meta(f).put("fav", v).toString()) } }
    /** 历史文件被删除后的通知（主页会话图联动：MainActivity 挂上 removeShotForHistory） */
    var onDelete: ((File) -> Unit)? = null
    fun delete(f: File) { val ok = f.delete(); jsonOf(f).delete(); invalidate(); Logs.add("history deleted: ${f.name} ${if (ok) "ok" else "FAILED"}"); onDelete?.invoke(f) }


    /** 按字节计（KB）的内存缩略图缓存：约为堆的 1/8，滑动时命中率更高 */
    private val thumbs = object : android.util.LruCache<String, android.graphics.Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount / 1024
    }

    /** 3 条解码线程：快滑时不再排成一条长队；每条都是低优先级，不跟生图抢 CPU */
    private val decoder = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread(r, "thumb-decoder").apply { priority = Thread.MIN_PRIORITY }
    }

    /** 后台解码缩略图，主线程回调；已在缓存里时立即回调 */
    fun thumbAsync(f: File, done: (android.graphics.Bitmap?) -> Unit) {
        thumbs.get(f.path)?.let { done(it); return }
        decoder.execute {
            val b = thumb(f)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(b) }
        }
    }

    /** 先解下一屏的（快滑时下一屏已经有图，不用等） */
    fun prefetch(f: File) { if (thumbs.get(f.path) == null) decoder.execute { thumb(f) } }

    /** 历史列表的缩略图：按目标宽度降采样（图片多时不再整张解码） */
    fun thumb(f: File, target: Int = 240): android.graphics.Bitmap? {
        thumbs.get(f.path)?.let { return it }
        return runCatching {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (o.outWidth / (s * 2) >= target) s *= 2
            val o2 = android.graphics.BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }
            android.graphics.BitmapFactory.decodeFile(f.path, o2)?.also { thumbs.put(f.path, it) }
        }.getOrNull()
    }

    private var cache: List<File>? = null
    private var cacheStamp = -1L
    private val metaCache = object : android.util.LruCache<String, JSONObject>(400) { }
    fun invalidate() { cache = null; metaCache.evictAll() }

    /** 目录里的全部历史（按时间倒序）；目录有增删才重扫（分类子目录也算） */
    fun all(ctx: Context): List<File> {
        val stamp = stampOf(dir(ctx))
        val c = cache
        if (c != null && stamp == cacheStamp) return c
        val out = allRecursive(ctx)
        cache = out; cacheStamp = stamp
        return out
    }

    /** 目录和它的子目录里最新的时间戳：文件移进/移出分类文件夹也能被发现 */
    private fun stampOf(d: File): Long {
        var t = d.lastModified()
        d.listFiles { f -> f.isDirectory }?.forEach { sd -> val m = sd.lastModified(); if (m > t) t = m }
        return t
    }

    fun list(ctx: Context, filter: Int = ALL, model: String = "", lora: String = "", apiOnly: Boolean = false, includePrivate: Boolean = false, onlyPrivate: Boolean = false, category: String = "", uncategorized: Boolean = false, specific: String = ""): List<File> {
        // NSFW 只在 NSFW 分类可见（隐私相册不受限制）
        val nsfwOnly = PrivateAlbum.nsfwOnly(ctx) && category != AlbumClassify.NSFW && !onlyPrivate
        return all(ctx).filter { f ->
            if (filter == FAV && !fav(f)) return@filter false
            val m = meta(f)
            if (!includePrivate && m.optBoolean("private", false)) return@filter false
            if (onlyPrivate && !m.optBoolean("private", false)) return@filter false
            if (uncategorized && m.optString("category", "").isNotEmpty()) return@filter false
            if (category.isNotEmpty() && m.optString("category", "") != category) return@filter false
            if (nsfwOnly && m.optString("category", "") == AlbumClassify.NSFW) return@filter false
            if (apiOnly && m.optString("source") != "api") return@filter false
            if (model.isNotEmpty()) {
                // 按家族筛（MOSS / Anima / Krea…）：同家族的不同模型都算命中
                if (familyOfMeta(m) != model) return@filter false
            }
            if (specific.isNotEmpty() && specificOfMeta(m) != specific) return@filter false
            if (lora.isNotEmpty()) {
                val arr = m.optJSONArray("loras") ?: return@filter false
                var hit = false
                for (i in 0 until arr.length()) if (arr.optJSONObject(i)?.optString("name") == lora) { hit = true; break }
                if (!hit) return@filter false
            }
            true
        }
    }

    /**
     * 早期版本把分类后的图片移到了模型目录（models.root/写实 等），这里搬回历史目录。
     * 只搬名字像时间戳的 .png（历史里的图都是 <毫秒>.png），不动别的文件。
     */
    fun repairMisplaced(ctx: Context, modelsRoot: File) {
        val hist = dir(ctx)
        var n = 0
        for (name in listOf("写实", "动漫", "3D", "NSFW")) {
            val d = File(modelsRoot, name)
            val files = d.listFiles { _, fn -> fn.endsWith(".png") } ?: continue
            for (f in files) {
                if (!f.nameWithoutExtension.all { it.isDigit() }) continue
                val dst = File(hist, f.name)
                val ok = runCatching {
                    if (f.renameTo(dst)) {
                        File(d, f.nameWithoutExtension + ".json").renameTo(File(hist, f.nameWithoutExtension + ".json"))
                        true
                    } else {
                        f.copyTo(dst, overwrite = true); f.delete()
                        File(d, f.nameWithoutExtension + ".json").copyTo(File(hist, f.nameWithoutExtension + ".json"), overwrite = true)
                        File(d, f.nameWithoutExtension + ".json").delete(); true
                    }
                }.getOrDefault(false)
                if (ok) n++
            }
            runCatching { d.deleteRecursively() }
        }
        if (n > 0) invalidate()
    }

    /** 模型 id 归到家族（Krea 2 / Anima / MOSS-Image…） */
    fun familyOfId(id: String): String = ModelKind.of(id)?.family ?: id

    /** 一条历史的家族：新的用 model_id，旧记录从显示名里认出来 */
    fun familyOfMeta(m: JSONObject): String {
        val id = m.optString("model_id", "")
        if (id.isNotEmpty()) return familyOfId(id)
        val s = m.optString("model", "")
        if (s.isEmpty()) return ""
        ModelKind.entries.firstOrNull { s.startsWith(it.full) || s.startsWith(it.family) }?.let { return it.family }
        return s.substringBefore(" (")
    }

    /** 历史里出现过的模型家族（给筛选下拉用） */
    fun modelFamilies(ctx: Context): List<String> = all(ctx).map { familyOfMeta(meta(it)) }.filter { it.isNotEmpty() }.distinct().sorted()

    /** 一条历史的"具体模型"：微调名优先；没有微调时是内置模型名（去掉芯片/格式后缀） */
    fun specificOfMeta(m: JSONObject): String {
        val ft = m.optString("finetune").trim()
        if (ft.isNotEmpty()) return ft
        return m.optString("model", "").trim().substringBefore(" (for ").ifEmpty { familyOfMeta(m) }
    }

    /** 模型筛选的候选：家族 → 该家族出现过的具体模型（排序由调用方按"当前模型/当前家族"调整） */
    fun modelChoices(ctx: Context): List<Pair<String, List<String>>> {
        val map = LinkedHashMap<String, LinkedHashSet<String>>()
        for (f in all(ctx)) {
            val m = meta(f)
            val fam = familyOfMeta(m); if (fam.isEmpty()) continue
            map.getOrPut(fam) { LinkedHashSet() }.add(specificOfMeta(m))
        }
        return map.map { (k, v) -> k to v.toList() }
    }

    fun loras(ctx: Context): List<String> {
        val out = LinkedHashSet<String>()
        for (f in list(ctx)) {
            val arr = meta(f).optJSONArray("loras") ?: continue
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out.sorted()
    }
}
