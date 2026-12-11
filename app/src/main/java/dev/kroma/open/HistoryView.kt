package dev.kroma.open

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
internal fun MainActivity.historyDialog() {
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    var favOnly = false
    var modelFilter = ""
    var loraFilter = ""
    var apiOnly = false
    var selecting = false
    var shown = 60
    val sel = LinkedHashSet<File>()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); fitsSystemWindows = true
        setPadding(px(10), px(12), px(10), px(8))
    }
    var fill: () -> Unit = {}

    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val title = text(tr(R.string.history_title), 20f, true)
    head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(smallBtn(tr(R.string.history_select)) { selecting = !selecting; if (!selecting) sel.clear(); fill() })
    head.addView(smallBtn(tr(R.string.close)) { dlg.dismiss() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) })
    root.addView(head)

    val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8), 0, px(6)) }
    val allChip = chip(tr(R.string.history_all))
    val favChip = chip(tr(R.string.history_fav))
    row1.addView(allChip, LinearLayout.LayoutParams(0, px(30), 1f))
    row1.addView(favChip, LinearLayout.LayoutParams(0, px(30), 1f).apply { marginStart = px(6) })
    root.addView(row1)

    val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, px(6)) }
    val modelChip = chip("")
    val loraChip = chip("")
    val apiChip = chip(tr(R.string.history_api))
    row2.addView(modelChip, LinearLayout.LayoutParams(0, px(32), 1f))
    row2.addView(loraChip, LinearLayout.LayoutParams(0, px(32), 1.1f).apply { marginStart = px(5) })
    row2.addView(apiChip, LinearLayout.LayoutParams(0, px(32), 1f).apply { marginStart = px(5) })
    root.addView(row2)

    val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    root.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(0, px(6), 0, 0) }
    root.addView(bar)

    fun paint() {
        allChip.background = round(if (!favOnly) ACCENT else FIELD, 12); allChip.setTextColor(if (!favOnly) Color.WHITE else MUTED)
        favChip.background = round(if (favOnly) ACCENT else FIELD, 12); favChip.setTextColor(if (favOnly) Color.WHITE else MUTED)
        apiChip.background = round(if (apiOnly) ACCENT else FIELD, 12); apiChip.setTextColor(if (apiOnly) Color.WHITE else MUTED)
        modelChip.text = tr(R.string.history_model) + "：" + (modelFilter.ifEmpty { tr(R.string.history_all) }) + " ▾"
        loraChip.text = "LoRA：" + (loraFilter.ifEmpty { tr(R.string.history_all) }) + " ▾"
    }
    allChip.setOnClickListener { favOnly = false; shown = 60; paint(); fill() }
    favChip.setOnClickListener { favOnly = true; shown = 60; paint(); fill() }
    apiChip.setOnClickListener { apiOnly = !apiOnly; shown = 60; paint(); fill() }
    modelChip.setOnClickListener {
        val names = listOf(tr(R.string.history_all)) + History.models(this)
        AlertDialog.Builder(this).setTitle(tr(R.string.history_model)).setItems(names.toTypedArray()) { d, k ->
            modelFilter = if (k == 0) "" else names[k]; d.dismiss(); shown = 60; paint(); fill()
        }.setNegativeButton(tr(R.string.cancel), null).show().also { it.setCanceledOnTouchOutside(false) }
    }
    loraChip.setOnClickListener {
        val names = listOf(tr(R.string.history_all)) + History.loras(this)
        AlertDialog.Builder(this).setTitle("LoRA").setItems(names.toTypedArray()) { d, k ->
            loraFilter = if (k == 0) "" else names[k]; d.dismiss(); shown = 60; paint(); fill()
        }.setNegativeButton(tr(R.string.cancel), null).show().also { it.setCanceledOnTouchOutside(false) }
    }
    paint()

    fill = {
        grid.removeAllViews()
        title.text = if (selecting) "${tr(R.string.history_selected)} ${sel.size}" else tr(R.string.history_title)
        bar.visibility = if (selecting) View.VISIBLE else View.GONE
        val files = History.list(this, if (favOnly) History.FAV else History.ALL, modelFilter, loraFilter, apiOnly)
        if (files.isEmpty()) {
            grid.addView(note(tr(R.string.history_empty), 13f).apply { setPadding(px(6), px(30), px(6), 0) })
        } else {
            val cells = ArrayList<Pair<ImageView, File>>()
            files.take(shown).chunked(3).forEach { rowFiles ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowFiles.forEach { f ->
                    val on = sel.contains(f)
                    val iv = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setPadding(px(2), px(2), px(2), px(2))
                        background = round(if (selecting && on) ACCENT else CARD, 10)
                        tag = f
                        setOnClickListener {
                            if (selecting) {
                                if (!sel.remove(f)) sel.add(f)
                                background = round(if (sel.contains(f)) ACCENT else CARD, 10)
                                title.text = "${tr(R.string.history_selected)} ${sel.size}"
                            } else openHistoryFile(f) { fill() }
                        }
                        setOnLongClickListener {
                            if (!selecting) { selecting = true; sel.add(f) }
                            fill(); true
                        }
                    }
                    row.addView(iv, LinearLayout.LayoutParams(0, px(118), 1f).apply {
                        marginStart = px(3); marginEnd = px(3); topMargin = px(3); bottomMargin = px(3)
                    })
                    cells.add(iv to f)
                }
                grid.addView(row)
            }
            if (files.size > shown) {
                grid.addView(button(tr(R.string.history_load_more) + " (${files.size - shown})") { shown += 60; fill() })
            }
            // 缩略图后台解码（降采样），主线程只负责贴图：图片多时进页面不再卡
            Thread {
                for ((iv, f) in cells) {
                    val b = History.thumb(f) ?: continue
                    runOnUiThread { if (iv.tag === f) iv.setImageBitmap(b) }
                }
            }.start()
        }
    }

    fun act3(label: String, on: () -> Unit) = smallBtn(label, on)
    val allBtn = act3(tr(R.string.history_select_all)) {
        val files = History.list(this, if (favOnly) History.FAV else History.ALL, modelFilter, loraFilter, apiOnly)
        if (sel.size == files.size) sel.clear() else { sel.clear(); sel.addAll(files) }
        fill()
    }
    val favBtn = act3(tr(R.string.history_fav)) { for (f in sel) History.setFav(f, true); selecting = false; sel.clear(); fill() }
    val delBtn = act3(tr(R.string.tr_delete_ok)) { for (f in sel) History.delete(f); selecting = false; sel.clear(); fill() }
    // 多选分享：打成 ZIP 再分享（ColorOS 的 chooser 对 SEND_MULTIPLE 经常不弹）
    val shareBtn = act3(tr(R.string.share)) { shareZip(sel) { selecting = false; sel.clear(); fill() } }
    val zipBtn = act3("ZIP") { shareZip(sel) { selecting = false; sel.clear(); fill() } }
    for ((i, v) in listOf(allBtn, favBtn, delBtn, shareBtn, zipBtn).withIndex()) {
        bar.addView(v, LinearLayout.LayoutParams(0, px(38), 1f).apply { if (i > 0) marginStart = px(5) })
    }

    dlg.setContentView(root)
    dlg.show()
    fill()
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
    setTextSize(10f); minHeight = 0; minimumHeight = 0; setAllCaps(false); setPadding(px(6), px(4), px(6), px(4))
}

private fun MainActivity.chip(label: String): TextView = TextView(this).apply {
    text = label; textSize = 10f; gravity = Gravity.CENTER; setPadding(px(4), 0, px(4), 0)
    background = round(FIELD, 12); setTextColor(MUTED)
}

/** 单张预览：整体滚动（图片 + 信息 + 按钮一起滚） */
internal fun MainActivity.openHistoryFile(f: File, onChanged: () -> Unit) {
    val bmp = BitmapFactory.decodeFile(f.path) ?: return
    val m = History.meta(f)
    val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); fitsSystemWindows = true }
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val img = ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
    col.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val info = TextView(this).apply {
        setTextColor(Color.argb(235, 255, 255, 255)); textSize = 12f; setLineSpacing(0f, 1.15f)
        setPadding(px(14), px(8), px(14), px(8)); text = historyInfo(m)
    }
    col.addView(info)

    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(10), px(6), px(10), px(6)) }
    fun act(label: String, on: () -> Unit) = smallBtn(label, on).apply { textSize = 11f }
    val copy = act(tr(R.string.history_copy_prompt)) {
        getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("prompt", m.optString("prompt", "")))
        android.widget.Toast.makeText(this, tr(R.string.history_copied), android.widget.Toast.LENGTH_SHORT).show()
    }
    val fav = act(if (History.fav(f)) tr(R.string.history_faved) else tr(R.string.history_fav)) {
        History.setFav(f, !History.fav(f)); dlg.dismiss(); onChanged()
    }
    val save = act(tr(R.string.save)) {
        runCatching { export(f) }
            .onSuccess { android.widget.Toast.makeText(this, tr(R.string.saved), android.widget.Toast.LENGTH_SHORT).show() }
            .onFailure { android.widget.Toast.makeText(this, it.message ?: "error", android.widget.Toast.LENGTH_LONG).show() }
    }
    val del = act(tr(R.string.tr_delete_ok)) { History.delete(f); dlg.dismiss(); onChanged() }
    for ((i, v) in listOf(copy, fav, save, del).withIndex()) {
        bar.addView(v, LinearLayout.LayoutParams(0, px(42), 1f).apply { if (i > 0) marginStart = px(5) })
    }
    col.addView(bar)
    col.addView(button(tr(R.string.close)) { dlg.dismiss() }.apply { setTextSize(11f); minHeight = 0; minimumHeight = 0 },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(px(10), 0, px(10), px(10)) })
    root.addView(ScrollView(this).apply { addView(col) })
    dlg.setContentView(root)
    dlg.show()
}

internal fun historyInfo(m: JSONObject): String {
    val out = ArrayList<String>()
    m.optString("model").takeIf { it.isNotEmpty() }?.let { out.add(it) }
    val uw = m.optInt("upscaled_from_w", 0); val uh = m.optInt("upscaled_from_h", 0)
    if (uw > 0) {
        out.add("原始分辨率：${uw}×${uh}")
        out.add("已放大，放大后的分辨率为：${m.optInt("width")}×${m.optInt("height")}")
    }
    val size = if (uw <= 0 && m.has("width")) "${m.optInt("width")}×${m.optInt("height")}" else null
    val steps = if (m.has("steps")) "${m.optInt("steps")} 步" else null
    listOfNotNull(size, steps, m.optString("sampler").takeIf { it.isNotEmpty() }).takeIf { it.isNotEmpty() }?.let { out.add(it.joinToString(" · ")) }
    if (m.has("seed")) out.add("seed ${m.optLong("seed")}")
    m.optJSONArray("loras")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { l ->
        out.add("LoRA ${l.optString("name")} ${l.optInt("pct") / 100.0}")
    } }
    out.add(if (m.optString("source") == "api") "来源：端口调用" else "来源：界面生成")
    if (m.has("time")) out.add(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(m.optLong("time"))))
    val prompt = m.optString("prompt", "").trim()
    if (prompt.isNotEmpty()) out.add("\n提示词：\n" + prompt)
    return out.joinToString("\n")
}
