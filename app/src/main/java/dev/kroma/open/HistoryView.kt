package dev.kroma.open

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** 历史图片页：全部/收藏 + 模型/LoRA/端口 筛选 + 长按多选；缩略图后台降采样，选中不重建列表 */
internal fun MainActivity.historyDialog(privateMode: Boolean = false) {
    History.repairMisplaced(this, models.root)   // 把早先放错地方（模型目录）的分类图片搬回历史
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    var favOnly = false
    var modelFilter = ""
    var modelSpecific = ""
    var loraFilter = ""
    var apiOnly = false
    var catFilter = ""
    var uncategorized = false
    var selecting = false
    var shown = 60
    var currentFiles: List<File> = emptyList()
    val sel = LinkedHashSet<File>()
    dlg.themeSystemBars()   // 相册页状态栏：暗色纯黑
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); fitsSystemWindows = true
        setPadding(px(10), px(12), px(10), px(8))
    }
    var fill: () -> Unit = {}
    lateinit var paintChips: () -> Unit
    fun pickCat(cat: String) { catFilter = cat; uncategorized = false; shown = 60; paintChips(); fill() }

    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val title = text(if (privateMode) tr(R.string.priv_title) else tr(R.string.history_title), 18f, true).apply { setPadding(0, 0, px(8), 0) }
    head.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    // 四个按钮一样大：等分剩余宽度、固定 30dp 高、单行省略号（文字超出不换行不撑开）
    fun headBtn(label: String, on: () -> Unit) = smallBtn(label, on).apply {
        textSize = 10f; minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(px(4), 0, px(4), 0); includeFontPadding = false
        gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    val headLp: (Int) -> LinearLayout.LayoutParams = { end -> LinearLayout.LayoutParams(0, px(30), 1f).apply { if (end > 0) marginStart = px(4) } }
    if (!privateMode) head.addView(headBtn(tr(R.string.priv_title)) { PrivateAlbum.askAuth(this) { historyDialog(true) } }, headLp(1))
    if (!privateMode) head.addView(headBtn(tr(R.string.cls_scan)) { classifyAlbum() }, headLp(1))
    head.addView(headBtn(tr(R.string.history_select)) { selecting = !selecting; if (!selecting) sel.clear(); fill() }, headLp(if (!privateMode) 1 else 0))
    head.addView(headBtn(tr(R.string.close)) { dlg.dismiss() }, headLp(0))
    root.addView(head)

    val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8), 0, px(6)) }
    val allChip = chip(tr(R.string.history_all))
    val favChip = chip(tr(R.string.history_fav))
    row1.addView(allChip, LinearLayout.LayoutParams(0, px(30), 1f))
    row1.addView(favChip, LinearLayout.LayoutParams(0, px(30), 1f).apply { marginStart = px(6) })
    if (!privateMode) root.addView(row1)

    val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, px(6)) }
    val modelChip = chip("")
    val loraChip = chip("")
    val apiChip = chip(tr(R.string.history_api))
    row2.addView(modelChip, LinearLayout.LayoutParams(0, px(32), 1f))
    row2.addView(loraChip, LinearLayout.LayoutParams(0, px(32), 1.1f).apply { marginStart = px(5) })
    row2.addView(apiChip, LinearLayout.LayoutParams(0, px(32), 1f).apply { marginStart = px(5) })
    if (!privateMode) root.addView(row2)

    // 分类：全部 / 写实 / 动漫 / 3D / NSFW / 未分类
    val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, px(6)) }
    val catChips = ArrayList<TextView>()
    val catValues = listOf("", AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D, AlbumClassify.NSFW)
    val catLabels = listOf(tr(R.string.history_all), "写实", "动漫", "3D", "NSFW")
    catLabels.forEachIndexed { i, l ->
        val c = chip(l)
        c.setOnClickListener {
            val cat = catValues[i]
            // NSFW 分类：开了锁就先验证指纹/密码
            if (cat == AlbumClassify.NSFW && PrivateAlbum.nsfwLock(this)) PrivateAlbum.askAuth(this) { pickCat(cat) }
            else pickCat(cat)
        }
        catChips.add(c)
        row3.addView(c, LinearLayout.LayoutParams(0, px(30), 1f).apply { if (i > 0) marginStart = px(4) })
    }
    val uncChip = chip(tr(R.string.cls_uncat))
    uncChip.setOnClickListener { uncategorized = !uncategorized; catFilter = ""; shown = 60; paintChips(); fill() }
    catChips.add(uncChip)
    row3.addView(uncChip, LinearLayout.LayoutParams(0, px(30), 1f).apply { marginStart = px(4) })
    if (!privateMode) root.addView(row3)

    val rv = androidx.recyclerview.widget.RecyclerView(this).apply {
        layoutManager = androidx.recyclerview.widget.GridLayoutManager(this@historyDialog, 3)
        setHasFixedSize(true)
    }
    root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    lateinit var adapter: HistAdapter
    adapter = HistAdapter(this, object : HistAdapter.Listener {
        override fun onClick(f: File) {
            if (selecting) { if (!sel.remove(f)) sel.add(f); adapter.selecting = true; adapter.sel = sel.toSet(); adapter.notifyDataSetChanged(); title.text = "${tr(R.string.history_selected)} ${sel.size}" }
            else openHistoryFile(f, { adapter.badgeDirty = true; fill() }, currentFiles)
        }
        override fun onLong(f: File) {
            if (!selecting) { selecting = true; sel.add(f) }
            fill()
        }
        override fun onLoadMore() { shown += 60; fill() }
    })
    rv.adapter = adapter
    (rv.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanSizeLookup =
        object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (position >= adapter.items.size) 3 else 1   // footer 跨满一行
        }
    rv.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
        override fun onScrolled(r: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
            if (dy <= 0 || !adapter.hasMore) return
            val lm = r.layoutManager as androidx.recyclerview.widget.GridLayoutManager
            if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 4) { shown += 60; fill() }
        }
    })
    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(0, px(6), 0, 0) }
    root.addView(bar)

    fun paint() {
        allChip.background = round(if (!favOnly) ACCENT else FIELD, 12); allChip.setTextColor(if (!favOnly) Color.WHITE else MUTED)
        favChip.background = round(if (favOnly) ACCENT else FIELD, 12); favChip.setTextColor(if (favOnly) Color.WHITE else MUTED)
        apiChip.background = round(if (apiOnly) ACCENT else FIELD, 12); apiChip.setTextColor(if (apiOnly) Color.WHITE else MUTED)
        // catChips 末尾还有一枚「未分类」，catValues 没有它：用 getOrNull 免越界
        catChips.forEachIndexed { i, c ->
            val on = catFilter == catValues.getOrNull(i) && !uncategorized && i < catValues.size
            c.background = round(if (on) ACCENT else FIELD, 12); c.setTextColor(if (on) Color.WHITE else MUTED)
        }
        val uncOn = uncategorized
        uncChip.background = round(if (uncOn) ACCENT else FIELD, 12); uncChip.setTextColor(if (uncOn) Color.WHITE else MUTED)
        modelChip.text = tr(R.string.history_model) + "：" + (if (modelFilter.isEmpty()) tr(R.string.history_all) else if (modelSpecific.isEmpty()) modelFilter else modelFilter + " · " + modelSpecific) + " ▾"
        loraChip.text = "LoRA：" + (loraFilter.ifEmpty { tr(R.string.history_all) }) + " ▾"
    }
    allChip.setOnClickListener { favOnly = false; shown = 60; paint(); fill() }
    favChip.setOnClickListener { favOnly = true; shown = 60; paint(); fill() }
    apiChip.setOnClickListener { apiOnly = !apiOnly; shown = 60; paint(); fill() }
    modelChip.setOnClickListener {
        val curFam = History.familyOfId(loraModel)
        val curSpec = currentModelSpecific()
        val groups = History.modelChoices(this).map { (fam, specs) ->
            fam to specs.sortedWith(compareBy<String> { if (fam == curFam && it == curSpec) 0 else 1 }.thenBy { it.lowercase() })
        }.sortedWith(compareBy<Pair<String, List<String>>> { if (it.first == curFam) 0 else 1 }.thenBy { it.first.lowercase() })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(4), px(6), px(4), px(6)) }
        var d: AlertDialog? = null
        fun row(label: String, indent: Boolean, selected: Boolean, on: () -> Unit) = box.addView(TextView(this).apply {
            text = label; textSize = if (indent) 14f else 15f
            setTextColor(if (selected) ACCENT else INK)
            setPadding(px(if (indent) 26 else 12), px(11), px(12), px(11))
            background = ripple(round(FIELD, 10), 10)
            setOnClickListener { on(); d?.dismiss() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        row(tr(R.string.history_all), false, modelFilter.isEmpty() && modelSpecific.isEmpty()) { modelFilter = ""; modelSpecific = ""; shown = 60; paint(); fill() }
        for ((fam, specs) in groups) {
            row(fam, false, modelFilter == fam && modelSpecific.isEmpty()) { modelFilter = fam; modelSpecific = ""; shown = 60; paint(); fill() }
            for (sp in specs) row(sp, true, modelFilter == fam && modelSpecific == sp) { modelFilter = fam; modelSpecific = sp; shown = 60; paint(); fill() }
        }
        d = AlertDialog.Builder(this).setTitle(tr(R.string.history_model))
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton(tr(R.string.cancel), null).show()
        d?.window?.setBackgroundDrawable(round(CARD, 20))
    }
    loraChip.setOnClickListener {
        val names = listOf(tr(R.string.history_all)) + History.loras(this)
        AlertDialog.Builder(this).setTitle("LoRA").setItems(names.toTypedArray()) { d, k ->
            loraFilter = if (k == 0) "" else names[k]; d.dismiss(); shown = 60; paint(); fill()
        }.setNegativeButton(tr(R.string.cancel), null).show().also { it.setCanceledOnTouchOutside(false) }
    }
    paintChips = { paint() }
    paint()

    fill = {
        title.text = if (selecting) "${tr(R.string.history_selected)} ${sel.size}" else (if (privateMode) tr(R.string.priv_title) else tr(R.string.history_title))
        bar.visibility = if (selecting) View.VISIBLE else View.GONE
        val files = if (privateMode) History.list(this, History.ALL, includePrivate = true, onlyPrivate = true)
                    else History.list(this, if (favOnly) History.FAV else History.ALL, modelFilter, loraFilter, apiOnly, category = catFilter, uncategorized = uncategorized, specific = modelSpecific)
        currentFiles = files
        adapter.selecting = selecting
        adapter.sel = sel.toSet()
        adapter.submit(files.take(shown), files.size > shown, files.size - shown, selecting || adapter.badgeDirty)
        adapter.badgeDirty = false
        if (files.isEmpty()) title.text = if (selecting) "${tr(R.string.history_selected)} ${sel.size}" else tr(R.string.history_title)
    }

    fun act3(label: String, on: () -> Unit) = smallBtn(label, on)
    val allBtn = act3(tr(R.string.history_select_all)) {
        val files = if (privateMode) History.list(this, History.ALL, includePrivate = true, onlyPrivate = true)
                    else History.list(this, if (favOnly) History.FAV else History.ALL, modelFilter, loraFilter, apiOnly, category = catFilter, uncategorized = uncategorized, specific = modelSpecific)
        // 全选不选中收藏图片（收藏分类下例外：那里全是收藏，可全选做任何操作）
        val selectable = if (favOnly || privateMode) files else files.filter { !History.fav(it) }
        if (selectable.isNotEmpty() && sel.containsAll(selectable)) sel.clear() else { sel.clear(); sel.addAll(selectable) }
        fill()
    }
    val favBtn = act3(tr(R.string.history_fav)) { for (f in sel) History.setFav(f, true); adapter.badgeDirty = true; selecting = false; sel.clear(); fill() }
    // 批量「移入」：隐私 / 写实 / 动漫 / 3D / NSFW / 未分类，补全或修正自动分类
    val moveBtn = act3(tr(R.string.priv_move)) {
        val names = listOf(tr(R.string.priv_title), "写实", "动漫", "3D", "NSFW", tr(R.string.cls_uncat))
        AlertDialog.Builder(this).setTitle(tr(R.string.priv_move) + "（${sel.size}）").setItems(names.toTypedArray()) { _, k ->
            val files = ArrayList(sel)
            when (k) {
                0 -> for (f in files) PrivateAlbum.markPrivate(f, true)
                in 1..4 -> {
                    val cat = listOf("", AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D, AlbumClassify.NSFW)[k]
                    val histDir = History.dir(this)
                    for (f in files) if (AlbumClassify.moveTo(f, cat, histDir)) {
                        // 隐私标记要写在新路径上（写旧路径会在原位置残留一份孤儿 json）
                        AlbumClassify.folders(histDir)[cat]?.let { d ->
                            val np = File(d, f.name)
                            if (np.isFile) PrivateAlbum.markPrivate(np, false)
                        }
                    }
                }
                else -> {
                    val root = History.dir(this)
                    for (f in files) {
                        val dst = File(root, f.name)
                        if (f.parentFile != root) {
                            runCatching {
                                if (f.renameTo(dst)) File(f.parentFile, f.nameWithoutExtension + ".json").renameTo(File(root, f.nameWithoutExtension + ".json"))
                            }
                            AlbumClassify.setCategory(dst, AlbumClassify.NONE)
                        } else AlbumClassify.setCategory(f, AlbumClassify.NONE)
                        PrivateAlbum.markPrivate(if (dst.isFile) dst else f, false)   // 移出隐私相册
                    }
                    History.invalidate()
                }
            }
            selecting = false; sel.clear(); fill()
        }.setNegativeButton(tr(R.string.cancel), null).show().also { it.setCanceledOnTouchOutside(false) }
    }
    // 多选删除跳过收藏的（单张预览的删除不受影响，任何地方仍可删收藏图）
    val delBtn = act3(tr(R.string.tr_delete_ok)) {
        for (f in sel) History.delete(f)
        History.invalidate()
        selecting = false; sel.clear(); fill()
    }
    // 多选分享：打成 ZIP 再分享（ColorOS 的 chooser 对 SEND_MULTIPLE 经常不弹）
    val shareBtn = act3(tr(R.string.share)) { shareZip(sel) { selecting = false; sel.clear(); fill() } }
    // 多选保存：选中的图存进手机相册（Pictures/Kroma，与单张预览的「保存」同一条路）
    val zipBtn = act3(tr(R.string.save)) { saveSelection(sel) { selecting = false; sel.clear(); fill() } }
    for ((i, v) in listOf(allBtn, favBtn, moveBtn, delBtn, shareBtn, zipBtn).withIndex()) {
        bar.addView(v, LinearLayout.LayoutParams(0, px(38), 1f).apply { if (i > 0) marginStart = px(5) })
    }

    dlg.setContentView(root)
    dlg.show()
    fill()
}

/** 多选保存到相册：逐张走 export()（MediaStore → Pictures/Kroma），完成后提示成功张数 */
private fun MainActivity.saveSelection(files: Collection<File>, after: () -> Unit) {
    if (files.isEmpty()) return
    val list = ArrayList(files)
    Thread {
        var ok = 0
        for (f in list) if (runCatching { export(f) }.getOrNull() != null) ok++
        runOnUiThread {
            android.widget.Toast.makeText(this, tr(R.string.saved_to_gallery, ok), android.widget.Toast.LENGTH_SHORT).show()
            after()
        }
    }.start()
}

/** 当前正在用的具体模型名（与历史元数据里的具体模型同口径：微调名优先，否则内置模型名） */
private fun MainActivity.currentModelSpecific(): String {
    val kind = loraModel
    val ft = if (Custom.isFineTune(models.root, kind)) Advanced.custom(kind) else ""
    if (ft.isNotEmpty()) return ft
    return (ModelKind.of(kind)?.full ?: ModelKind.family(kind)) + (if (kind == "anima") " ${MainActivity.animaVer}" else "")
}

/** 把选中的图片打成 ZIP，用系统分享发出去 */
private fun MainActivity.shareZip(files: Collection<File>, after: () -> Unit) {
    if (files.isEmpty()) return
    Thread {
        val zip = File(cacheDir, "history_${System.currentTimeMillis()}.zip")
        runCatching {
            ZipOutputStream(zip.outputStream()).use { z ->
                for (f in files) { z.putNextEntry(ZipEntry(f.name)); z.write(f.readBytes()); z.closeEntry() }
            }
        }
        runOnUiThread {
            if (zip.isFile) runCatching {
                val u = FileProvider.getUriForFile(this, "$packageName.share", zip)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            }
            after()
        }
    }.start()
}

private fun MainActivity.smallBtn(label: String, on: () -> Unit): TextView = button(label) { on() }.apply {
    setTextSize(10f); minHeight = 0; minimumHeight = 0
    minWidth = 0; minimumWidth = 0            // Material Button 默认 88dp 最小宽，会挤掉标题
    setAllCaps(false); setPadding(px(6), px(4), px(6), px(4))
}

private fun MainActivity.chip(label: String): TextView = TextView(this).apply {
    text = label; textSize = 10f; gravity = Gravity.CENTER; setPadding(px(4), 0, px(4), 0)
    background = round(FIELD, 12); setTextColor(MUTED)
}

/** 单张预览：整体滚动（图片 + 信息 + 按钮一起滚）；左右滑动看上一张/下一张 */
internal fun MainActivity.openHistoryFile(f: File, onChanged: () -> Unit, siblings: List<File> = emptyList()) {
    val list = if (siblings.any { it.path == f.path }) siblings else listOf(f)
    var at = list.indexOfFirst { it.path == f.path }.coerceAtLeast(0)
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar)   // 非全屏主题：与对话页同款，状态栏由代码染色
    dlg.previewSystemBars()
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); fitsSystemWindows = true }
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val img = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
    col.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val info = TextView(this).apply {
        setTextColor(Color.argb(235, 255, 255, 255)); textSize = 12f; setLineSpacing(0f, 1.15f)
        setPadding(px(14), px(8), px(14), px(8))
    }
    col.addView(info)
    var cur = f
    var curMeta = History.meta(cur)
    val items = list.toMutableList()      // 滑动序列：删除后在这里同步增删

    // 成图工具条（0.13.0 Tools.kt 的动作，分段按钮组样式）：按当前手机能跑的模型显隐，动作预设主界面后由生成按钮执行
    fun toolGo(what: String, act: (File, Pair<Int, Int>) -> Unit) {
        val f = cur; if (!f.isFile) return; if (running) return
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0) return
        Logs.add("preview tool: $what")
        act(f, toolSize(o.outWidth, o.outHeight, curMeta.optInt("width") ?: 0, curMeta.optInt("height") ?: 0))
    }
    fun toolInpaint(f: File, size: Pair<Int, Int>) { val m = startModel(true) ?: return; dlg.dismiss(); if (toolSet(f, m, false, size)) maskDialog() }
    val toolActs = ArrayList<Pair<String, () -> Unit>>()
    if (startModel(true) != null) {
        toolActs.add(tr(R.string.mode_out) to { toolGo("outpaint") { f, size ->
            val m = startModel(true) ?: return@toolGo; val r = size.first.toDouble() / size.second
            val to = RATIOS.indices.filter { Math.abs(Math.log(RATIOS[it].second.toDouble() / RATIOS[it].third / r)) > 0.08 }
            AlertDialog.Builder(this).setTitle(tr(R.string.tool_out_title)).setItems(to.map { RATIOS[it].first }.toTypedArray()) { _, i ->
                dlg.dismiss(); if (toolSet(f, m, false, sizeOf(m, to[i]), fit = true)) status(tr(R.string.tool_ready)) }
                .setNegativeButton(tr(R.string.cancel), null).show().window?.setBackgroundDrawable(round(CARD, 20)) } })
        toolActs.add(tr(R.string.mode_in) to { toolGo("inpaint", ::toolInpaint) })
    }
    if (startModel(false) != null) toolActs.add("img2img" to { toolGo("img2img") { f, size ->
        val m = startModel(false) ?: return@toolGo; dlg.dismiss(); if (toolSet(f, m, false, size)) status(tr(R.string.this_picture_is_the_start_image)) } })
    if (editModel() != null || editOffered()) {
        fun toolSay(title: Int, wrap: (String) -> String, brush: Boolean = false) {
            if (editModel() == null) { if (!running) { dlg.dismiss(); offerEdit { route() } }; return }
            toolGo(if (brush) "remove" else "edit") { f, size ->
                val et = EditText(this).apply { minLines = 2; gravity = Gravity.TOP; setSingleLine(false) }
                val b = AlertDialog.Builder(this).setTitle(tr(title)).setView(column(et))
                    .setPositiveButton("OK") { _, _ -> val t = et.text.toString().trim(); val m = editModel()
                        if (t.isNotEmpty() && m != null) { dlg.dismiss(); if (toolSet(f, m, true, size, prompt = wrap(t))) status(tr(R.string.tool_ready)) } }
                    .setNegativeButton(tr(R.string.cancel), null)
                if (brush && startModel(true) != null) b.setNeutralButton(tr(R.string.tool_brush)) { _, _ -> toolInpaint(f, size) }
                val d = b.create(); d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE); d.show()
                d.window?.setBackgroundDrawable(round(CARD, 20)); et.requestFocus()
            }
        }
        toolActs.add(tr(R.string.start_mode_edit) to { toolSay(R.string.tool_what_edit, { it }) })
        toolActs.add(tr(R.string.tool_add) to { toolSay(R.string.tool_what_add, { "Add this to the picture: $it. Keep everything else unchanged." }) })
        toolActs.add(tr(R.string.tool_remove) to { toolSay(R.string.tool_what_remove, { "Remove this from the picture: $it. Keep everything else unchanged." }, brush = true) })
        toolActs.add(tr(R.string.tool_ref) to { toolGo("reference") { f, size ->
            val m = editModel() ?: return@toolGo; dlg.dismiss(); if (toolSet(f, m, true, size, addRef = true)) status(tr(R.string.this_picture_is_the_reference_now)) } })
    }
    if (toolActs.isNotEmpty()) {
        val (toolSeg, toolBtns) = chatSeg(toolActs.map { it.first }, List(toolActs.size) { 1f }, 40)
        toolActs.forEachIndexed { i, (_, act) -> toolBtns[i].setOnClickListener { act() } }
        col.addView(toolSeg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40)).apply { topMargin = px(6) })
    }

    // 操作栏：分段按钮组（与工具条同款）
    val (bar, barBtns) = chatSeg(listOf("复制", "收藏", "保存", "分享", "用设置", "移入", "删除"), List(7) { 1f }, 40)
    val copy = barBtns[0]; val fav = barBtns[1]; val save = barBtns[2]; val share = barBtns[3]
    val useSet = barBtns[4]; val cls = barBtns[5]; val del = barBtns[6]
    var syncUi: () -> Unit = {}           // 操作后刷新信息/按钮态（预览不关）
    fun toastIt(msg: String) = android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    /** 显示一张图；文件不在了（被移动/删除）给出明确提示，不再留白 */
    fun show(file: File) {
        cur = file
        curMeta = History.meta(cur)
        val bmp = if (file.isFile) BitmapFactory.decodeFile(file.path) else null
        if (bmp != null) img.setImageBitmap(bmp) else img.setImageDrawable(null)
        info.text = if (bmp == null && !file.isFile) "图片不存在（可能已被移动或删除）" else historyInfo(curMeta)
        syncUi()
    }

    // ✨ 点图片进入放大查看（与主页结果预览同款：双指缩放、单指拖动、双击 1x/3x、点一下显示信息）
    img.setOnClickListener { if (cur.isFile) openHistoryZoom(cur) }
    copy.setOnClickListener {
        getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("prompt", curMeta.optString("prompt", "")))
        toastIt(tr(R.string.history_copied))
    }
    fav.setOnClickListener {
        val v = !History.fav(cur)
        History.setFav(cur, v)
        History.invalidate()
        toastIt(if (v) "已收藏" else "已取消收藏")
        syncUi()
        onChanged()
    }
    save.setOnClickListener {
        runCatching { export(cur) }
            .onSuccess { toastIt(tr(R.string.saved)) }
            .onFailure { android.widget.Toast.makeText(this, it.message ?: "error", android.widget.Toast.LENGTH_LONG).show() }
    }
    // 「移入」：隐私 / 写实 / 动漫 / 3D / NSFW / 未分类 —— 移完不关预览，重指到新路径并提示
    cls.setOnClickListener {
        val names = listOf(tr(R.string.priv_title), "写实", "动漫", "3D", "NSFW", tr(R.string.cls_uncat))
        AlertDialog.Builder(this).setTitle(tr(R.string.priv_move)).setItems(names.toTypedArray()) { _, k ->
            val file = cur
            val histDir = History.dir(this)
            when (k) {
                0 -> { PrivateAlbum.markPrivate(file, true); History.invalidate(); toastIt("已移入隐私相册") }
                in 1..4 -> {
                    val cat = listOf("", AlbumClassify.PHOTO, AlbumClassify.ANIME, AlbumClassify.THREE_D, AlbumClassify.NSFW)[k]
                    if (AlbumClassify.moveTo(file, cat, histDir)) {
                        // 重指到新路径（旧路径已不存在），隐私标记也写在新路径上
                        AlbumClassify.folders(histDir)[cat]?.let { d ->
                            val np = File(d, file.name)
                            if (np.isFile) { cur = np; curMeta = History.meta(cur); PrivateAlbum.markPrivate(np, false) }
                        }
                        toastIt("已移入「${AlbumClassify.label(cat)}」")
                    } else toastIt("移入失败")
                }
                else -> {                                                 // 未分类：放回 history 根目录，同时移出隐私相册
                    val dst = File(histDir, file.name)
                    if (file.parentFile != histDir) {
                        runCatching { file.renameTo(dst).also { ok -> if (ok) File(file.parentFile, file.nameWithoutExtension + ".json").renameTo(File(histDir, file.nameWithoutExtension + ".json")) } }
                        AlbumClassify.setCategory(dst, AlbumClassify.NONE)
                    } else AlbumClassify.setCategory(file, AlbumClassify.NONE)
                    PrivateAlbum.markPrivate(if (dst.isFile) dst else file, false)
                    if (dst.isFile) { cur = dst; curMeta = History.meta(cur) }
                    History.invalidate()
                    toastIt("已移至未分类")
                }
            }
            show(cur)      // 刷新信息/按钮态，预览保持打开
            onChanged()
        }.setNegativeButton(tr(R.string.cancel), null).show().also { it.setCanceledOnTouchOutside(false) }
    }
    share.setOnClickListener {
        runCatching { val u = FileProvider.getUriForFile(this@openHistoryFile, "$packageName.share", cur)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }
            .onFailure { android.widget.Toast.makeText(this, it.message ?: "error", android.widget.Toast.LENGTH_LONG).show() }
    }
    // 主页预览并入：把这张图的模型/提示词/尺寸/步数/LoRA 读回主界面
    useSet.setOnClickListener { val m = curMeta.toString(); dlg.dismiss(); applyPictureMeta(m) }
    // 删除：切到相邻一张继续预览（没有图了才关），不再直接退出
    del.setOnClickListener {
        val gone = cur
        History.delete(gone)
        val idx = items.indexOfFirst { it.path == gone.path }
        if (idx >= 0) items.removeAt(idx)
        History.invalidate()
        if (items.isEmpty()) {
            toastIt("已删除")
            dlg.dismiss()
        } else {
            if (at >= items.size) at = items.size - 1
            if (at < 0) at = 0
            show(items[at])
            toastIt("已删除，已切换到相邻图片")
        }
        onChanged()
    }
    col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(3) })
    col.addView(button(tr(R.string.close)) { dlg.dismiss() }.apply { setTextSize(12f); minHeight = px(46); minimumHeight = px(46) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, px(6), 0, px(10)) })
    val scroll = ScrollView(this).apply { addView(col) }
    root.addView(scroll)

    syncUi = {
        fav.text = if (History.fav(cur)) tr(R.string.history_faved) else tr(R.string.history_fav)
        useSet.visibility = if (curMeta.has("width") && curMeta.has("steps")) View.VISIBLE else View.GONE
    }
    show(f)

    // 左右滑动换图（单指横向滑动；纵向仍交给 ScrollView 滚内容）
    val gd = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: android.view.MotionEvent): Boolean = true
        override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x; val dy = e2.y - e1.y
            if (Math.abs(dx) < Math.abs(dy) * 1.2 || Math.abs(dx) < px(70)) return false
            if (dx < 0) { if (at + 1 < items.size) { at++; show(items[at]) } }
            else { if (at > 0) { at--; show(items[at]) } }
            return true
        }
    })
    scroll.setOnTouchListener { _, e -> gd.onTouchEvent(e); false }

    dlg.setContentView(root)
    dlg.show()
}

/** 预览里点图片后的全屏放大：只有图（双指缩放、单指拖动、双击 1x/3x）+ 关闭，不带信息栏 */
internal fun MainActivity.openHistoryZoom(f: File) {
    val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }) ?: return
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar)   // 非全屏主题：与对话页同款
    dlg.previewSystemBars()
    val zoom = ZoomView(this) { }
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        setPadding(px(10), px(8), px(10), px(12))
        addView(button(tr(R.string.close)) { dlg.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); fitsSystemWindows = true
        addView(android.widget.FrameLayout(this@openHistoryZoom).apply { addView(zoom) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar)
    }
    dlg.setContentView(root)
    zoom.show(bmp)
    dlg.show()
}

internal fun historyInfo(m: JSONObject): String {
    val out = ArrayList<String>()
    // 与主页预览一致：完整模型名 + 模型类型 + 微调名
    m.optString("model").takeIf { it.isNotEmpty() }?.let { out.add(it) }
    m.optString("model_family").takeIf { it.isNotEmpty() && it != m.optString("model") }?.let { out.add("模型类型：$it") }
    m.optString("finetune").takeIf { it.isNotEmpty() }?.let { out.add(tr(R.string.info_finetune_s).format(it)) }
    val uw = m.optInt("upscaled_from_w", 0); val uh = m.optInt("upscaled_from_h", 0)
    if (uw > 0) {
        out.add("原始分辨率：${uw}×${uh}")
        out.add("已放大，放大后的分辨率为：${m.optInt("width")}×${m.optInt("height")}")
    }
    val size = if (uw <= 0 && m.has("width")) "${m.optInt("width")}×${m.optInt("height")}" else null
    val steps = if (m.has("steps")) "${m.optInt("steps")} 步" else null
    val sched = m.optString("scheduler").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
    val cfg = if (m.has("cfg")) " · CFG %.1f".format(m.optDouble("cfg")) else ""
    listOfNotNull(size, steps, m.optString("sampler").takeIf { it.isNotEmpty() }?.let { it + sched + cfg }).takeIf { it.isNotEmpty() }?.let { out.add(it.joinToString(" · ")) }
    if (m.has("seed")) out.add("seed ${m.optLong("seed")}")
    m.optJSONArray("loras")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { l ->
        out.add("LoRA ${l.optString("name")} ${l.optInt("pct") / 100.0}")
    } }
    val cat = m.optString("category", "")
    if (cat.isNotEmpty()) out.add("分类：" + AlbumClassify.label(cat))
    m.optString("turbo").takeIf { it.isNotEmpty() }?.let { out.add("蒸馏对：$it") }
    out.add(if (m.optString("source") == "api") "来源：端口调用" else "来源：界面生成")
    m.optJSONObject("gen")?.let { g ->
        val sec = g.optDouble("seconds", -1.0)
        val upS = m.optDouble("upscale_s", 0.0)   // 从 meta 读取（不在 gen 里）
        val totalS = m.optDouble("total_s", -1.0)
        if (totalS >= 0) { out.add("耗时 %.1fs".format(totalS)) } else if (sec >= 0) { out.add("耗时 %.1fs".format(sec + upS)) }
        val stage = ArrayList<String>()
        g.optDouble("text_encoder_s", -1.0).takeIf { it >= 0 }?.let { stage.add("编码 %.1fs".format(it)) }
        g.optInt("prompt_tokens", 0).takeIf { it > 0 }?.let { stage.add("${it} tokens") }
        g.optDouble("refiner_s", -1.0).takeIf { it >= 0 }?.let { stage.add("refiner %.1fs".format(it)) }
        g.optDouble("dit_s", -1.0).takeIf { it >= 0 }?.let { stage.add("DiT %.1fs".format(it)) }
        g.optDouble("vae_s", -1.0).takeIf { it >= 0 }?.let { stage.add("VAE %.1fs".format(it)) }
        upS.takeIf { it > 0 }?.let { stage.add("放大 %.1fs".format(it)) }
        if (stage.isNotEmpty()) out.add("阶段：" + stage.joinToString(" · "))
        if (g.has("battery_start_c")) {
            val a = g.optDouble("battery_start_c"); val b = g.optDouble("battery_end_c")
            out.add("电池温度 %.0f→%.0f°C（Δ%.0f，均值 %.0f）".format(a, b, b - a, g.optDouble("battery_avg_c")))
        }
    }
    if (m.has("time")) out.add(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(m.optLong("time"))))
    val prompt = m.optString("prompt", "").trim()
    if (prompt.isNotEmpty()) out.add("\n提示词：\n" + prompt)
    return out.joinToString("\n")
}

/** RecyclerView 适配器：缩略图后台降采样，选中只重绘对应项 */
internal class HistAdapter(private val act: MainActivity, private val l: Listener) : androidx.recyclerview.widget.RecyclerView.Adapter<HistAdapter.VH>() {
    interface Listener { fun onClick(f: File); fun onLong(f: File); fun onLoadMore() }
    var items: List<File> = emptyList()
    var selecting = false
    var sel: Set<File> = emptySet()
    var hasMore = false                       // 还有没显示完的：末尾出「加载更多」
    var badgeDirty = false                    // 收藏等元数据操作后：列表不变也需重绑（角标/选框）
    var hiddenCount = 0                       // 未显示的张数（按钮文字用）
    class VH(val v: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)

    fun submit(list: List<File>, more: Boolean, hidden: Int, force: Boolean = false) {
        val old = items; val oldMore = hasMore
        // 公共前缀必须逐项比对：移入分组不改列表长度、只改中间项的路径（File 位置变了），
        // 只比首尾会漏掉 → 旧路径还绑在缩略图点击上，点开就是空预览（要切分组页才恢复）
        var prefix = old.isNotEmpty() && list.size >= old.size
        if (prefix) for (i in old.indices) if (old[i] != list[i]) { prefix = false; break }
        items = list; hasMore = more; hiddenCount = hidden
        if (!prefix || force) { notifyDataSetChanged(); return }
        val added = list.size - old.size
        if (added > 0) {
            notifyItemRangeInserted(old.size, added)
            if (oldMore && more) notifyItemChanged(list.size)          // 末尾的「加载更多」计数变了
            else if (oldMore && !more) notifyItemRemoved(list.size)
            else if (!oldMore && more) notifyItemInserted(list.size)
        } else if (oldMore != more) notifyDataSetChanged()
        else if (more) notifyItemChanged(list.size)
    }

    override fun getItemCount() = items.size + if (hasMore) 1 else 0
    override fun getItemViewType(position: Int) = if (position < items.size) 0 else 1

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
        if (viewType == 1) {
            val tv = android.widget.TextView(parent.context).apply {
                textSize = 12f; gravity = android.view.Gravity.CENTER; setPadding(0, act.px(10), 0, act.px(10))
                setTextColor(act.MUTED)
                layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return VH(tv)
        }
        // 单元格 = 图片 + 右上角的小徽标（分组名 / 收藏星），徽标尽量小、不抢图片
        val cell = android.widget.FrameLayout(parent.context).apply {
            layoutParams = android.view.ViewGroup.MarginLayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, act.px(118)).apply {
                setMargins(act.px(3), act.px(3), act.px(3), act.px(3))
            }
        }
        val iv = android.widget.ImageView(parent.context).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            setPadding(act.px(2), act.px(2), act.px(2), act.px(2))
            layoutParams = android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        }
        cell.addView(iv)
        val badge = android.widget.TextView(parent.context).apply {
            textSize = 8f; setTextColor(Color.argb(160, 255, 255, 255)); maxLines = 1
            background = act.round(Color.argb(48, 0, 0, 0), 6)
            setPadding(act.px(3), 0, act.px(3), 0)
            visibility = android.view.View.GONE
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END).apply { marginEnd = act.px(4); topMargin = act.px(4) }
        }
        cell.addView(badge)
        return VH(cell)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        if (position >= items.size) {   // footer：加载更多
            (h.v as TextView).text = tr(R.string.history_load_more) + "（${items.size} / ${items.size + hiddenCount}）"
            h.v.setOnClickListener { l.onLoadMore() }
            return
        }
        val f = items[position]
        val cell = h.v as android.widget.FrameLayout
        val iv = cell.getChildAt(0) as android.widget.ImageView
        val badge = cell.getChildAt(1) as android.widget.TextView
        val same = iv.tag === f
        if (!same) { iv.tag = f; iv.setImageBitmap(null) }
        iv.background = act.round(if (selecting && sel.contains(f)) act.ACCENT else act.CARD, 10)
        iv.setOnClickListener { l.onClick(f) }
        iv.setOnLongClickListener { l.onLong(f); true }
        // 右上角小徽标：分组名 + 收藏星（如「3D⭐」；两者都没有就不显示）
        val cat = AlbumClassify.category(f)
        val bt = (if (cat.isNotEmpty()) AlbumClassify.label(cat) else "") + if (History.fav(f)) "⭐" else ""
        badge.text = bt
        badge.visibility = if (bt.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        History.thumbAsync(f) { b ->
            if (b != null && iv.tag === f) iv.setImageBitmap(b)
        }
        // 预取下一屏的缩略图：快滑时图已经在内存里
        for (d in intArrayOf(3, 6)) items.getOrNull(position + d)?.let { History.prefetch(it) }
    }

}
