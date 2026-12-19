package dev.kroma.open

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * The model files and how they get onto the phone.
 *
 * A model server is any static file host with a manifest.json at its root (the maintainers' tools write it; the published one is in the Kroma-Shared repository):
 *   "packs": what the user can tick -- models (at least one is needed) and options -- each with the "groups"
 *            it is made of, so a size can be broken down on screen
 *   "base" : the groups of the files every pack needs (VAE, content classifier, tokenizer)
 *   "sets" : "base" | "<pack>" | "<pack>@<chip>" -> files { "p" path on the phone, "u" path on the server,
 *            "n" bytes, "h" sha256, "g" group }. "@<chip>" sets are HTP context binaries, compiled per chip:
 *            the same .bin name exists once per chip on the server but at one place on the phone.
 *
 * Files download to "<name>.part", resume with an HTTP Range, and are renamed only after their SHA-256
 * matches, so an interrupted or corrupted download can never be loaded.
 */
class Models(private val ctx: Context) {
    val root: File = ctx.getExternalFilesDir(null)!!
    val bundle get() = File(root, "krea_bundle")
    private val prefs = ctx.getSharedPreferences("kroma", Context.MODE_PRIVATE).also { LoraBrowse.hfMirror = it.getBoolean("hf_mirror", false) }

    /** Where the models come from: the repository of this phone's NPU generation ([SERVERS]). There is nothing to type in. */
    val server: String get() = Chip.detect()?.let { SERVERS[it.tag] }.orEmpty()

    class Item(val path: String, val url: String, val size: Long, val sha: String, val group: String)
    /** A named part of a pack ("DiT", "text encoder"...), for showing what a download size consists of. */
    class Group(val id: String, val name: String)
    /** Something the user can tick: a model (at least one is needed to generate) or an option. */
    class Pack(val id: String, val name: String, val isModel: Boolean, val groups: List<Group>)

    /** The packs the user chose to keep on this phone (ids). */
    var chosen: Set<String>
        get() = prefs.getStringSet("packs", emptySet())!!
        set(v) { prefs.edit().putStringSet("packs", v).apply() }
    /** Model packs kept without their built-in image model (group "dit", e.g. Krea 2 Turbo's blocks): for someone who only draws
     *  with fine-tunes brought in, which replace exactly that part; the text encoder, VAE and the rest of the pack stay. */
    var noBase: Set<String>
        get() = prefs.getStringSet("packs_nobase", emptySet())!!
        set(v) { prefs.edit().putStringSet("packs_nobase", v).apply() }
    fun hasBase(id: String) = id !in noBase

    /** the saved manifest, parsed once and kept while the file stays the same (540 KB of JSON: parsed anew on every call it was read
     *  dozens of times for one screen, and the extended mode's gear took seconds to open) */
    @Volatile private var mCache: Triple<Long, Long, JSONObject>? = null
    private fun manifest(): JSONObject? {
        val f = File(root, "manifest.json"); if (!f.exists()) return null
        val stamp = f.lastModified(); val len = f.length()
        mCache?.let { (t, n, j) -> if (t == stamp && n == len) return j }
        val t = System.currentTimeMillis()
        return runCatching { JSONObject(f.readText()) }.getOrNull()?.takeIf { it.has("packs") }?.also { mCache = Triple(stamp, len, it)
            Logs.add("manifest read · ${len / 1024} KB · ${System.currentTimeMillis() - t} ms"); writeFastIdx(it) }
    }

    /**
     * 快速索引（manifest.idx）：把安装判定/版本/格式用得到的 packs、base、sets 写成行文本，按 manifest.json 的
     * lastModified+length 校验、随其更新自动作废。冷启动时 org.json 解析 692KB 实测 30–600ms，行文本几十 ms。
     */
    private class FastIdx(val stamp: Long, val len: Long, val packs: List<Pack>, val base: List<Group>, val setNames: Set<String>, val sets: Map<String, List<Item>>)
    @Volatile private var fCache: FastIdx? = null
    private fun idxFile() = File(root, "manifest.idx")

    private fun writeFastIdx(m: JSONObject) {
        runCatching {
            val mf = File(root, "manifest.json")
            val sb = StringBuilder(1 shl 20)
            sb.append("v1\t").append(mf.lastModified()).append('\t').append(mf.length()).append('\n')
            m.optJSONArray("packs")?.let { a -> for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue
                val gs = o.optJSONArray("groups")
                val g = if (gs == null) "" else (0 until gs.length()).joinToString("\u0001") { j -> val go = gs.optJSONObject(j) ?: return@joinToString ""; go.optString("g") + "\u0002" + go.optString("name") + "\u0002" + go.optString("name_ko") }
                sb.append("P\t").append(o.optString("id")).append('\t').append(o.optString("kind")).append('\t').append(o.optString("name")).append('\t').append(o.optString("name_ko")).append('\t').append(g).append('\n') } }
            m.optJSONArray("base")?.let { a -> for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue
                sb.append("B\t").append(o.optString("g")).append('\t').append(o.optString("name")).append('\t').append(o.optString("name_ko")).append('\n') } }
            m.optJSONObject("sets")?.let { so -> for (k in so.keys()) { val arr = so.optJSONArray(k) ?: continue
                for (i in 0 until arr.length()) { val o = arr.optJSONObject(i) ?: continue
                    sb.append("S\t").append(k).append('\t').append(o.optString("p")).append('\t').append(o.optString("u", o.optString("p"))).append('\t').append(o.optLong("n")).append('\t').append(o.optString("h")).append('\t').append(o.optString("g")).append('\n') } } }
            val tmp = File(root, "manifest.idx.tmp"); tmp.writeText(sb.toString()); tmp.renameTo(idxFile())
        }
    }

    private fun fastIdx(): FastIdx? {
        val mf = File(root, "manifest.json"); if (!mf.exists()) return null
        val stamp = mf.lastModified(); val len = mf.length()
        fCache?.let { if (it.stamp == stamp && it.len == len) return it }
        val f = idxFile(); if (!f.exists()) return null
        return runCatching {
            val lines = f.readLines()
            val head = lines[0].split('\t')
            if (head.size < 3 || head[0] != "v1" || head[1].toLong() != stamp || head[2].toLong() != len) return null
            val packs = ArrayList<Pack>(); val base = ArrayList<Group>(); val sets = HashMap<String, MutableList<Item>>()
            for (li in 1 until lines.size) {
                val q = lines[li].split('\t'); if (q.isEmpty()) continue
                when (q[0]) {
                    "P" -> { if (q.size < 6) continue
                        val gs = if (q[5].isEmpty()) emptyList() else q[5].split('\u0001').map { g -> val x = g.split('\u0002'); Group(x[0], tr(x.getOrElse(1) { x[0] }, x.getOrElse(2) { x.getOrElse(1) { x[0] } })) }
                        packs.add(Pack(q[1], tr(q[3], q[4].ifEmpty { q[3] }), q[2] == "model", gs)) }
                    "B" -> { if (q.size < 4) continue
                        base.add(Group(q[1], tr(q[2], q[3].ifEmpty { q[2] }))) }
                    "S" -> { if (q.size < 7) continue
                        sets.getOrPut(q[1]) { ArrayList() }.add(Item(q[2], q[3], q[4].toLong(), q[5], q[6])) }
                }
            }
            FastIdx(stamp, len, packs.sortedBy { if (it.id == "yue") 1 else 0 }, base, sets.keys.toSet(), sets).also { fCache = it }
        }.getOrNull()
    }

    /** sets 的名单（版本 / 格式 / 编辑集判定用；快索引优先） */
    private fun setNames(): Set<String> = fastIdx()?.setNames ?: manifest()?.optJSONObject("sets")?.keys()?.asSequence()?.toSet() ?: emptySet()
    /** 某个 set 的条目（快索引优先） */
    private fun setItems(name: String): List<Item> = fastIdx()?.sets?.get(name) ?: manifest()?.let { set(it, name) } ?: emptyList()
    private fun groups(a: org.json.JSONArray) = (0 until a.length()).map { a.getJSONObject(it).let { o -> Group(o.getString("g"), tr(o.getString("name"), o.optString("name_ko", o.getString("name")))) } }

    /** Every pack the server offers, from the manifest saved by the last fetch. */
    private fun packList(): List<Pack> = fastIdx()?.packs ?: (manifest()?.getJSONArray("packs")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o ->
        Pack(o.getString("id"), tr(o.getString("name"), o.optString("name_ko", o.getString("name"))), o.optString("kind") == "model", groups(o.getJSONArray("groups"))) } }.sortedBy { if (it.id == "yue") 1 else 0 } } ?: emptyList())  // the song model after the image models
    fun offered(): List<Pack> = packList()
        // a cut-down v73 (Chip.SMALL73): Anima and the options that run on the CPU, no other model and no upscaler (laid out for 8 MB)
        .filter { p -> Chip.detect()?.animaOnly != true || p.id == "anima" || (!p.isModel && p.id != "upscale") }
        // Z-Image: checked on 8 Gen 2 and 8 Elite Gen 5 only
        .filter { p -> p.id != "zimage" || ZImageGen.chipOk(Chip.detect()) }
        // 8s Gen 4 and 8s Gen 3 run on the int8-only path: SDXL stopped the DSP there (forced test on 8 Gen 2), the upscaler and
        // the song model were not run on it, so they stay off until they are
        .filter { p -> Chip.detect()?.noFp16 != true || (!p.id.startsWith("sdxl") && p.id != "upscale" && p.id != "yue") }
    fun baseGroups(): List<Group> = fastIdx()?.base ?: manifest()?.optJSONArray("base")?.let { groups(it) } ?: emptyList()

    private fun set(m: JSONObject, name: String): List<Item> {
        val a = m.getJSONObject("sets").optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).let { o -> Item(o.getString("p"), o.optString("u", o.getString("p")), o.getLong("n"), o.getString("h"), o.optString("g")) } }
    }

    /** The files one pack needs on this chip, without the shared base (and without its image model when kept without one). */
    fun filesOf(id: String, chip: Chip): List<Item> = allFilesOf(id, chip).filter { hasBase(id) || !isBase(it) }
    /** a file of the built-in image model, left out with it. krea.txt sits in that group on the server but is the bundle's shape
     *  (token budget, text rows), not a weight: a fine-tune brought in needs it too, so it is never left out (a phone that kept
     *  Krea without its built-in model stopped every run at "krea.txt: open failed: ENOENT") */
    fun isBase(it: Item) = it.group == "dit" && !it.path.endsWith("/krea.txt")
    /** all of a pack's files, its image model included, in the weight format chosen for it ([fmt]) */
    fun allFilesOf(id: String, chip: Chip): List<Item> = run {
        val all = setItems(id) + setItems("$id@${chip.tag}")
        val v = fmt(id).takeIf { it != "f16" }?.let { setItems("$id~$it") }.orEmpty() + teFmt(id).takeIf { it != "f16" }?.let { setItems("$id~te8") }.orEmpty()
        val withFmt = if (v.isEmpty()) all else v.map { it.path }.toSet().let { r -> all.filter { it.path !in r } + v }
        // another version of the built-in model (the set "<pack>~v<n>", with "~<fmt>" for its INT8 / Q4 copy): its block files replace these
        val vt = ver(id).takeIf { it != versions(id).first() }?.let { "v" + it.replace(".", "") }
        // the version's own fp16 engine files, with its INT8 / Q4 block files over them when that format is chosen
        // (a format the version has no set for, e.g. Q4: the version is left out, so no fp16 blocks sit under Q4's format.txt)
        val vv = vt?.let { t -> val base = setItems("$id~$t"); val f = fmt(id); val q = if (f == "f16") emptyList() else setItems("$id~$t~$f")
            if (f != "f16" && q.isEmpty()) emptyList() else if (q.isEmpty()) base else q.map { it.path }.toSet().let { r -> base.filter { it.path !in r } + q } }.orEmpty()
        (if (vv.isEmpty()) withFmt else vv.map { it.path }.toSet().let { r -> withFmt.filter { it.path !in r } + vv }) + (if (editOn(id)) setItems("$id~edit") else emptyList())
    }

    /** The versions of a pack's built-in model: its own first (Anima: Turbo 1.1), then each "<pack>~v<n>" set of the manifest (v10 = 1.0, v12 = 1.2) */
    fun versions(id: String): List<String> = listOf(if (id == "anima") "1.1" else "") + setNames().asSequence()
        .mapNotNull { Regex("^" + Regex.escape(id) + "~v(\\d)(\\d+)$").find(it)?.let { r -> r.groupValues[1] + "." + r.groupValues[2] } }.toList().sorted()
    fun ver(id: String): String = prefs.getString("ver_$id", null)?.takeIf { it in versions(id) } ?: versions(id).first()
    fun setVer(id: String, v: String) { prefs.edit().putString("ver_$id", v).apply() }

    /** A model's optional edit files (the manifest set "<pack>~edit": Krea 2's vision tower), ticked in its breakdown; off by default */
    fun hasEdit(id: String) = "$id~edit" in setNames()
    fun editOn(id: String) = prefs.getBoolean("edit_$id", false) && hasEdit(id)
    fun setEdit(id: String, on: Boolean) { prefs.edit().putBoolean("edit_$id", on).apply() }
    fun editFiles(id: String): List<Item> = setItems("$id~edit")

    /** The weight formats a model pack comes in: "f16" (as made, the default) and the sets "<pack>~i8" / "<pack>~q4" of the manifest,
     *  each replacing the image model's block files (and adding format.txt, which the engine reads: none = fp16). INT8 took Q8's place
     *  (0.11.0): a "<pack>~q8" set still in the manifest is offered only to a phone that has it, so it stays whole until it changes */
    fun formats(id: String): List<String> {
        val names = setNames()
        if (Chip.detect()?.noFp16 == true && "$id~i8" in names) return listOf("i8")
        return listOf("f16") + listOf("i8", "q4").filter { "$id~$it" in names } + listOf("q8").filter { "$id~$it" in names && prefs.getString("fmt_have_$id", "f16") == "q8" }
    }
    fun fmt(id: String): String {
        val fmts = formats(id)
        val def = if (Chip.detect()?.noFp16 == true && "i8" in fmts) "i8" else "f16"
        return prefs.getString("fmt_$id", def)!!.takeIf { it in fmts } ?: def
    }
    fun setFmt(id: String, f: String) { prefs.edit().putString("fmt_$id", f).apply() }
    /** The text encoder's own weight format, chosen apart from the image model's: "f16" or "q8" (the set "<pack>~te8", present for the
     *  packs with a big encoder; it replaces the encoder's files and adds kte/format.txt, which the encoder reads: none = fp16). */
    fun teFormats(id: String): List<String> = if ("$id~te8" in setNames()) listOf("f16", "q8") else listOf("f16")
    fun teFmt(id: String): String = prefs.getString("tfmt_$id", "f16")!!.takeIf { it in teFormats(id) } ?: "f16"
    fun setTeFmt(id: String, f: String) { prefs.edit().putString("tfmt_$id", f).apply() }
    /** Download through the Hugging Face mirror (hf-mirror.com) for those who cannot reach huggingface.co: the same files, each still hash-checked. */
    var hfMirror: Boolean get() = prefs.getBoolean("hf_mirror", false); set(v) { prefs.edit().putBoolean("hf_mirror", v).apply(); LoraBrowse.hfMirror = v }
    /** One small GET of the model repository's config.json when a pack's download starts: Hugging Face counts requests to that file
     *  as downloads of the repository (the model repositories have no other file it counts), so this is the pack's install count. */
    fun countInstall(id: String, chip: Chip) { runCatching {
        val u = filesOf(id, chip).firstOrNull { it.url.startsWith("https://") && "/resolve/main/" in it.url }?.url ?: return
        val base = u.substring(0, u.indexOf("/resolve/main/") + 14)
        (URL(viaMirror(base + "config.json")).openConnection() as HttpURLConnection).run { connectTimeout = 8000; readTimeout = 8000; responseCode; disconnect() } } }
    /** 自定义下载源：留空 = 官方（hfMirror 开关决定是否走 hf-mirror），否则把 huggingface.co 换成这里填的地址 */
    private val dlBase get() = prefs.getString("dl_base", "")!!.trim().trimEnd('/')
    private fun viaMirror(u: String): String {
        val b = dlBase
        if (b.isNotEmpty()) return u.replaceFirst("https://huggingface.co", b)
        return if (hfMirror) u.replaceFirst("https://huggingface.co/", "https://hf-mirror.com/") else u
    }
    /** Before a download: a pack whose chosen format is not the one on the phone loses the files the formats differ in (its block
     *  files and format.txt), so the new ones come down and no fp16 run reads a format.txt left from INT8 / Q8 / Q4. */
    fun applyFormats(ids: Set<String>) {
        val m = manifest() ?: return
        // a version changed: the built-in model's block files go (they share their paths between versions), the chosen one comes down
        for (id in ids) {
            val have = prefs.getString("ver_have_$id", versions(id).first())!!; val want = ver(id)
            if (have == want) continue
            allFilesOf(id, Chip.detect() ?: continue).filter { isBase(it) }.forEach { File(root, it.path).delete(); File(root, it.path + ".part").delete() }
            prefs.edit().putString("ver_have_$id", want).apply(); Logs.add("model version $id: $have -> $want")
        }
        for (id in ids) {
            val have = prefs.getString("fmt_have_$id", "f16")!!; val want = fmt(id)
            if (have == want) continue
            listOf("q8", "q4", "i8").flatMap { set(m, "$id~$it") }.map { it.path }.toSet().forEach { File(root, it).delete(); File(root, "$it.part").delete() }
            prefs.edit().putString("fmt_have_$id", want).apply(); Logs.add("weight format $id: $have -> $want")
        }
        for (id in ids) {
            val have = prefs.getString("tfmt_have_$id", "f16")!!; val want = teFmt(id)
            if (have == want) continue
            set(m, "$id~te8").map { it.path }.forEach { File(root, it).delete(); File(root, "$it.part").delete() }
            prefs.edit().putString("tfmt_have_$id", want).apply(); Logs.add("encoder format $id: $have -> $want")
        }
    }
    fun baseFiles(chip: Chip): List<Item> = setItems("base") + setItems("base@${chip.tag}")

    /** Everything the chosen packs need. */
    fun needed(chip: Chip, ids: Set<String> = chosen): List<Item> = baseFiles(chip) + ids.flatMap { filesOf(it, chip) }

    /** Present with the right size (the hash was checked when it was renamed into place). Used to plan downloads. */
    fun missing(items: List<Item>) = items.filter { File(root, it.path).length() != it.size }

    /** 安装判定（本地优先）：文件在且非空即算——下载落盘时已做过哈希校验，上游更新 manifest
     *  （改大小、换版本、往 base 里加新可选组如 MobileSAM）不应该把一份能正常出图的本地安装判成"未安装"。 */
    fun missingLoose(items: List<Item>) = items.filter { val f = File(root, it.path); !f.isFile || f.length() == 0L }

    /** The chosen packs that are completely on the phone. 本地优先：base 里只有 VAE 与分词器是硬性要求
     *  （SAM、内容过滤器这类可选组缺失不拦截——PointSelect 本来就有无模型的回退路径）。 */
    fun installed(chip: Chip): List<Pack> {
        if (fastIdx() == null && manifest() == null) return emptyList()
        val hard = baseFiles(chip).filter { it.group == "vae" || it.group == "tok" }
        if (missing(hard).isNotEmpty()) return emptyList()
        return offered().filter { it.id in chosen && filesOf(it.id, chip).let { f -> f.isNotEmpty() && missingLoose(f).isEmpty() } }
    }
    fun has(id: String, chip: Chip) = installed(chip).any { it.id == id }

    /** Everything chosen is on the phone, and that includes at least one model. */
    fun ready(chip: Chip) = installed(chip).let { i -> i.any { it.isModel } && i.size == chosen.size }

    fun freeBytes() = StatFs(root.absolutePath).availableBytes

    fun onWifi(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /** Reads the server's manifest and saves it; [offered] and [needed] answer from the saved copy. */
    fun fetchManifest() {
        // 先按当前源，失败再试 hf-mirror（或反过来），慢的源不至于让整个下载卡死
        val candidates = listOf(
            viaMirror("$server/manifest.json"),
            "$server/manifest.json".replace("https://huggingface.co", "https://hf-mirror.com")
        ).distinct()
        var text = ""
        var last: Exception? = null
        for (u in candidates) {
            try {
                text = (URL(u).openConnection() as HttpURLConnection).run {
                    connectTimeout = 15000; readTimeout = 30000
                    if (responseCode != 200) error("manifest.json: HTTP $responseCode")
                    inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                }
                break
            } catch (e: Exception) { last = e; Logs.add("manifest: ${u.substringBefore("/manifest")} failed: ${e.message}") }
        }
        if (text.isEmpty()) throw last ?: java.io.IOException("manifest.json: no source answered")
        if (!JSONObject(text).has("packs")) error("the model server's manifest is from an older layout")
        File(root, "manifest.json").writeText(text)
    }

    /**
     * Downloads what is missing. [progress] gets (bytes done, bytes total, current file). Throws on a
     * network error after retries, on a hash mismatch (the partial file is removed), or when [stop] turns true.
     */
    fun download(items: List<Item>, stop: () -> Boolean, progress: (Long, Long, String) -> Unit) {
        val todo = missing(items)
        val total = todo.sumOf { it.size }
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val seen = java.util.concurrent.ConcurrentHashMap<String, Long>()   // bytes per file, its .part counted from the start
        for (it in todo) seen[it.path] = File(root, it.path + ".part").length().coerceAtMost(it.size)
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val halt = { stop() || failed.get() != null }
        // several files at a time: one connection left the line half used, and each large file's checksum held up the next
        val workers = List(minOf(DOWNLOADS, maxOf(todo.size, 1))) { thread {
            try {
                while (!halt()) {
                    val it = todo.getOrNull(next.getAndIncrement()) ?: break
                    val dst = File(root, it.path); val part = File(root, it.path + ".part")
                    dst.parentFile?.mkdirs()
                    var tries = 0
                    while (true) {
                        if (halt()) throw InterruptedException()
                        try {
                            fetch(it, part, halt) { n -> seen[it.path] = n; progress(seen.values.sum(), total, it.path) }
                            break
                        } catch (e: InterruptedException) { throw e }
                        catch (e: Exception) {
                            if (++tries >= 8) throw e
                            Logs.add("download retry $tries ${it.path}: ${e.message?.take(120)}")
                            Thread.sleep(2000L * tries)
                        }
                    }
                    val got = sha256(part)
                    if (!got.equals(it.sha, ignoreCase = true)) { part.delete(); error("${it.path}: checksum mismatch, the file was discarded") }
                    dst.delete(); if (!part.renameTo(dst)) error("${it.path}: could not move into place")
                }
            } catch (e: InterruptedException) { }
            catch (e: Throwable) { failed.compareAndSet(null, e) }
        } }
        workers.forEach { it.join() }
        failed.get()?.let { throw it }
        if (stop()) throw InterruptedException()
    }

    private fun fetch(it: Item, part: File, stop: () -> Boolean, onBytes: (Long) -> Unit) {
        var have = part.length()
        if (have > it.size) { part.delete(); have = 0 }
        if (have == it.size) { onBytes(have); return }
        // "u": a path on the server, or a whole address (a file in another repository: each model has its own, the manifest lives in the shared one)
        fun enc(p: String) = p.split('/').joinToString("/") { s -> java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
        val abs = it.url.startsWith("https://"); val cut = it.url.indexOf("/resolve/main/")
        val c = URL(viaMirror(if (!abs) "$server/${enc(it.url)}" else if (cut < 0) it.url else it.url.substring(0, cut + 14) + enc(it.url.substring(cut + 14)))).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
        try {
            val code = c.responseCode
            if (code == 200 && have > 0) { part.delete(); have = 0 }        // the server ignored the Range
            else if (code != 200 && code != 206) error("HTTP $code")
            RandomAccessFile(part, "rw").use { out ->
                out.seek(have)
                c.inputStream.use { ins ->
                    val buf = ByteArray(1 shl 20); var last = 0L
                    while (true) {
                        if (stop()) throw InterruptedException()
                        val n = ins.read(buf); if (n < 0) break
                        out.write(buf, 0, n); have += n
                        if (have - last > (1 shl 20)) { onBytes(have); last = have }
                    }
                }
            }
            if (have != it.size) error("got $have of ${it.size} bytes")
            onBytes(have)
        } finally { c.disconnect() }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val buf = ByteArray(1 shl 20); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val DOWNLOADS = 4
        /** where manifest.json is, per NPU generation (Chip.tag): the engine's files are the same for every chip, so one shared repository
         *  (Kroma-Shared, VAE, filter, tokenizers, translation) whose manifest points at each model's own repository. 8 Gen 1 is not supported. */
        private const val HUB = "https://huggingface.co/Pixfanthav/Kroma-Shared/resolve/main"
        val SERVERS = mapOf("8gen1" to "", "8gen2" to HUB, "8gen3" to HUB, "8elite" to HUB, "8elite_gen5" to HUB)
    }
}
