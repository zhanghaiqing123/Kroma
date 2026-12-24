package dev.kroma.open

import kotlin.math.roundToInt
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread
import dev.kroma.open.MainActivity.Job
import dev.kroma.open.MainActivity.Companion.PICK_GRAPH_IMAGE
import dev.kroma.open.MainActivity.Companion.PICK_IMG_START
import dev.kroma.open.MainActivity.Companion.PICK_LORA
import dev.kroma.open.MainActivity.Companion.PICK_MODEL
import dev.kroma.open.MainActivity.Companion.REPO_URL
import dev.kroma.open.MainActivity.Companion.modelName

/* MainActivity: the model button: families, versions, the picker and its gear */

/** a model pack's family ("Krea 2", "Anima") and version ("Turbo"): the pack's name is the two together */
// a pack id is its kind's id or starts with it (older lists had variants such as "krea_…")
internal fun MainActivity.familyOf(p: Models.Pack) = (ModelKind.of(p.id) ?: ModelKind.entries.firstOrNull { p.id.startsWith(it.id) })?.family ?: p.name

/** the version shown after the family; empty: the family alone (YuE2 has one). The packs whose names are only the family name it here
 *  (they showed "FLUX.2 Klein 4B · FLUX.2 Klein 4B") */
internal fun MainActivity.versionOf(p: Models.Pack) = when {
    p.id.startsWith("klein") -> "Turbo"; p.id.startsWith("sdxl") -> "Base"; p.id.startsWith("yue") -> ""; p.id.startsWith("moss") -> "Turbo"; p.id.startsWith("zimage") -> "Turbo"
    else -> p.name.removePrefix(familyOf(p)).trim().ifEmpty { p.name } }

/** a pack on the phone that can draw: its built-in model is here, or a fine-tune brought in for it is */
internal fun MainActivity.usable(p: Models.Pack) = draws(p) || onlyEdits(p.id)
/** the pack has an image model of its own to draw with */
internal fun MainActivity.draws(p: Models.Pack) = models.hasBase(p.id) || Custom.list(models.root, p.id).isNotEmpty()
/** Mage-Flow edits pictures, and draws none from a prompt alone. Its files sit with Krea 2's, whose text encoder it reads with; on the screen it is a model of its own */
internal fun MainActivity.onlyEdits(id: String) = id == "mage"

/** the model, then its version when the family has more than one: the built-in ones, and in extended mode the fine-tunes
 *  brought in for it ([done] gets the pack and the fine-tune's name, "" for a built-in one) */
internal fun MainActivity.modelPicker(installed: List<Models.Pack>, done: (Int, String) -> Unit) {
    fun styledDlg(b: AlertDialog.Builder) = b.show().also { it.window?.setBackgroundDrawable(round(CARD, 20)) }
    // only the families that can draw (Anima downloaded without its built-in model and with no fine-tune used to be offered);
    // fine-tunes whose model's text encoder and VAE are not on the phone are listed greyed, saying what to download
    val kindOrder = ModelKind.entries.map { it.family }          // the table's order: Krea, Anima, MOSS, Klein, SDXL, the song model last
    val families = installed.filter { usable(it) }.map { familyOf(it) }.distinct().sortedBy { kindOrder.indexOf(it).let { i -> if (i < 0) kindOrder.size else i } }
    val orphans = Custom.list(models.root).map { it.kind }.distinct().filter { k -> installed.none { it.id == k } }
        .map { k -> familyOf(Models.Pack(k, k, true, emptyList())) }.filter { it !in families }.distinct()
    val all = families + orphans.sortedBy { kindOrder.indexOf(it).let { i -> if (i < 0) kindOrder.size else i } }
    if (all.isEmpty()) { status(tr(R.string.no_model_to_draw_with_download)); return }
    val act = this
    // 第 7 项：每个模型/版本一项都加一层淡淡的边框（不再是纯文字）
    fun row(s: String, on: Boolean, note: String? = null): View = android.widget.FrameLayout(act).apply {
        setPadding(act.px(14), act.px(3), act.px(14), act.px(3))
        addView(android.widget.TextView(act).apply {
            text = s; textSize = 15f; setPadding(act.px(14), act.px(12), act.px(14), act.px(12)); setTextColor(act.INK)
            alpha = if (on) 1f else 0.4f
            background = act.round(act.FIELD, 12).apply { setStroke(act.px(1), act.HAIR) }
            if (note != null) setOnClickListener { act.status(note) }
        }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    val adapter = object : ArrayAdapter<String>(this, 0, all) {
        override fun isEnabled(position: Int) = position < families.size
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            row(all[position], position < families.size,
                if (position >= families.size) tr(R.string.s_the_fine_tunes_need_its).format(all[position], all[position]) else null)
    }
    styledDlg(AlertDialog.Builder(this).setCustomTitle(text(tr(R.string.model), 20f, true).apply { setPadding(px(6), px(4), px(6), 0) })
        .setAdapter(adapter) { _, f ->
            // a pack kept without its built-in model offers only the fine-tunes brought in for it (in any mode)
            val vs = installed.withIndex().filter { familyOf(it.value) == families[f] }.flatMap { (i, p) ->
                (if (models.hasBase(p.id)) listOf(Triple(i, "", versionOf(p))) else emptyList()) +
                (if (p.id != "yue") Custom.list(models.root, p.id).filter { Advanced.on || !models.hasBase(p.id) || it.i8copy }
                    .map { Triple(i, it.name, if (it.i8copy) "${versionOf(p)}  ·  INT8" else it.name) } else emptyList()) }
                .distinctBy { installed[it.first].id to it.second }
            if (vs.isEmpty()) { status(tr(R.string.no_model_to_draw_with_bring)); return@setAdapter }
            if (vs.size == 1) { done(vs[0].first, vs[0].second); return@setAdapter }
            val labels = vs.map { it.third }
            val ad = object : ArrayAdapter<String>(this, 0, labels) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = row(labels[position], true)
            }
            styledDlg(AlertDialog.Builder(this).setCustomTitle(text(families[f], 20f, true).apply { setPadding(px(6), px(4), px(6), 0) }).setAdapter(ad) { _, j -> done(vs[j].first, vs[j].second) })
        })
}

/** the gear beside the model (extended mode): bringing a fine-tune in (a file or online, in the format asked), deleting them */
internal fun MainActivity.modelSettings() {
    val t0 = System.currentTimeMillis()
    var dlg: AlertDialog? = null
    val box = importSection() as LinearLayout
    val all = Custom.list(models.root)
    if (all.isNotEmpty()) box.addView(button(tr(R.string.delete_an_imported_model)) {
        val act = this
        // 第 10 项：列表项淡边框 + 小一号字体；点一项弹确认框后，删除选择框保持打开（不再自动关闭），删完刷新列表
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.px(14), act.px(10), act.px(14), act.px(6)) }
        var listDlg: AlertDialog? = null
        fun showList() {
            list.removeAllViews()
            val now = Custom.list(act.models.root)
            if (now.isEmpty()) { listDlg?.dismiss(); return }
            for (m in now) {
                val pending = File(m.dir, "info.json").takeIf { it.isFile }?.let { f ->
                    runCatching { org.json.JSONObject(f.readText()).optBoolean("pending_convert", false) }.getOrDefault(false)
                } ?: false
                val tv = android.widget.TextView(act).apply {
                    text = "${m.name}  ·  ${ModelKind.family(m.kind)}" + if (pending) "  ·  " + tr(R.string.pending_convert) else ""
                    textSize = 13.5f; setPadding(act.px(12), act.px(10), act.px(12), act.px(10))
                    setTextColor(if (pending) act.MUTED else act.INK); alpha = if (pending) 0.7f else 1f
                    background = act.round(act.FIELD, 10).apply { setStroke(act.px(1), act.HAIR) }
                    setOnClickListener {
                        if (pending) { act.askConvertPendingModel(m.dir, m.kind, m.name); return@setOnClickListener }
                        AlertDialog.Builder(act).setTitle(tr(R.string.delete_from_this_phone, m.name))
                            .setPositiveButton(tr(R.string.delete)) { _, _ ->
                                if (Advanced.custom(m.kind) == m.name) Advanced.setCustom(m.kind, "")
                                m.dir.deleteRecursively(); Logs.add("model deleted")
                                showList(); act.route()
                            }
                            .setNegativeButton(tr(R.string.cancel), null).show()
                    }
                }
                list.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = act.px(6) })
            }
        }
        showList()
        listDlg = AlertDialog.Builder(act).setTitle(tr(R.string.delete_an_imported_model))
            .setView(ScrollView(act).apply { addView(list) })
            .setNegativeButton(tr(R.string.cancel), null).show()
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
    box.setPadding(px(22), px(18), px(22), px(4))
    dlg = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(box) }).setPositiveButton("OK", null).show()
    dlg.window?.setBackgroundDrawable(round(CARD, 20))
    Logs.add("model settings opened · ${System.currentTimeMillis() - t0} ms")
}

/** 第 5 项同款：点击"待转换"的模型条目 → 询问转换；确认后 kconv 转换（复用 modelJob 的进度弹窗），完成清标记并选中 */
internal fun MainActivity.askConvertPendingModel(dir: File, kind: String, name: String) {
    val raw = File(dir, "raw.safetensors")
    if (!raw.isFile) { android.widget.Toast.makeText(this, tr(R.string.failed) + " raw.safetensors missing", android.widget.Toast.LENGTH_LONG).show(); return }
    AlertDialog.Builder(this).setTitle(tr(R.string.importing_model))
        .setMessage(tr(R.string.model_convert_ask, name))
        .setPositiveButton(tr(R.string.confirm)) { _, _ ->
            val info = runCatching { org.json.JSONObject(File(dir, "info.json").readText()) }.getOrDefault(org.json.JSONObject())
            val fmt = info.optString("fmt", "")
            val defs = info.optJSONObject("defaults")?.let { o ->
                Advanced.Defaults(o.optString("sampler", "euler"), o.optString("scheduler", "simple"),
                    o.optDouble("shift", 3.0).toFloat(), o.optDouble("cfg", 1.0).toFloat(), o.optInt("steps", 8))
            }
            val finalName = name.removeSuffix(".pending")
            modelJob(finalName, { runCatching { dir.deleteRecursively() } }, defaults = defs) { raw.absolutePath }
            // modelJob 成功后 Advanced.setCustom(kind, finalName)——kind 从 kind.txt 与 info 一致
            runCatching { File(dir, "kind.txt").readText().trim() }
        }
        .setNegativeButton(tr(R.string.cancel), null).show()
}
