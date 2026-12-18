package dev.kroma.open

import android.app.AlertDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.UUID

/*
 * LoRA templates: saved LoRA combinations. A template is only a saved setting -- its name, the LoRAs it lists and each one's
 * own weight. Editing one never touches the LoRA files or the LoRAs actually mounted (loras_<model>); only deploying or
 * unmounting a template writes the mounted list. Templates belong to a model kind (ModelKind): every model of one kind shares
 * them. A step accelerator LoRA (its name has "step") is never added by a template, weighted by it, or taken out by it.
 */

internal class LoraTpl(val id: String, var name: String, val items: MutableList<Pair<String, Int>>)

private const val TPL_KEY = "lora_tpl_"
private const val TPL_ON_KEY = "lora_tpl_on_"
private val STEP_RE = Regex("(?i)[348][-_]?step")

/** the model kind a set of templates belongs to: every Anima model shares its templates, every MOSS-Image model its own, ... */
internal fun loraSeries(model: String): String =
    ModelKind.of(model)?.id
        ?: ModelKind.entries.filter { model.startsWith(it.id + "_") || model.startsWith(it.id + "-") }
            .maxByOrNull { it.id.length }?.id
        ?: model

/** the templates saved for one model kind: `[{id, name, items: [{name, pct}]}]` (a pct is a hundredth: 100 = 1.0) */
internal fun MainActivity.tplRead(series: String): MutableList<LoraTpl> {
    val a = runCatching { org.json.JSONArray(prefs.getString(TPL_KEY + series, "[]") ?: "[]") }.getOrNull() ?: return mutableListOf()
    return (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val items = o.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { j ->
                val io = arr.optJSONObject(j) ?: return@mapNotNull null
                val n = io.optString("name")
                if (n.isEmpty()) null else n to io.optInt("pct", 100)
            }
        } ?: emptyList()
        LoraTpl(o.optString("id").ifEmpty { UUID.randomUUID().toString() }, o.optString("name"), items.toMutableList())
    }.toMutableList()
}

internal fun MainActivity.tplWrite(series: String, list: List<LoraTpl>) {
    val a = org.json.JSONArray()
    for (t in list) {
        val items = org.json.JSONArray()
        for ((n, p) in t.items) items.put(org.json.JSONObject().put("name", n).put("pct", p))
        a.put(org.json.JSONObject().put("id", t.id).put("name", t.name).put("items", items))
    }
    prefs.edit().putString(TPL_KEY + series, a.toString()).apply()
}

/** the templates of this kind marked as deployed (more than one when appended; a replace deploy clears the rest) */
internal fun MainActivity.tplDeployed(series: String): MutableSet<String> {
    val a = runCatching { org.json.JSONArray(prefs.getString(TPL_ON_KEY + series, "[]") ?: "[]") }.getOrNull()
    return (0 until (a?.length() ?: 0)).mapNotNull { a?.optString(it)?.takeIf { s -> s.isNotEmpty() } }.toMutableSet()
}

internal fun MainActivity.tplSetDeployed(series: String, ids: Collection<String>) {
    val a = org.json.JSONArray(); ids.forEach { a.put(it) }
    prefs.edit().putString(TPL_ON_KEY + series, a.toString()).apply()
}

/** a step accelerator LoRA (3step / 4step / 8step): shared with the MOSS auto sampler switch — see isStepLora.
 *  Light/style LoRAs whose names carry a training step count ("step2500") are NOT accelerators. */
internal fun MainActivity.loraIsStep(model: String, name: String): Boolean = isStepLora(model, name)

/** present on the phone and converted: what a template can mount (a still-converting download is not) */
internal fun MainActivity.loraDeployable(model: String, name: String): Boolean {
    val d = File(loraRoot(model), name)
    return d.isDirectory && !loraPending(d)
}

private fun MainActivity.tplItemName(model: String, name: String): String {
    val d = File(loraRoot(model), name)
    return if (d.isDirectory) loraTitle(d) else name
}

/** [ink], [why]: grey and the reason when the LoRA a template lists is missing (or still converting), ink otherwise */
private fun MainActivity.tplItemNote(model: String, name: String): Pair<Int, String> {
    val d = File(loraRoot(model), name)
    return when {
        !d.isDirectory -> MUTED to tr(R.string.lora_tpl_missing)
        loraPending(d) -> MUTED to tr(R.string.pending_convert)
        else -> INK to ""
    }
}

/**
 * Deploys a template into the LoRAs actually mounted for the model on screen. [replace] clears what is mounted (except step
 * accelerator LoRAs) and mounts the template's own; otherwise the template is added to what is mounted, a LoRA in both taking
 * the template's weight. Missing, still-converting and step LoRAs are left alone. The prompt's trigger words follow exactly as
 * a manual mount or unmount: a LoRA newly mounted puts its triggers in, a LoRA unmounted takes them out, and a LoRA already
 * mounted (only its weight changing) leaves them alone.
 */
internal fun MainActivity.tplDeploy(series: String, t: LoraTpl, replace: Boolean, promptEt: EditText?) {
    val model = loraModel
    val cur = loraList(model)
    val usable = t.items.filter { (n, _) -> !loraIsStep(model, n) && loraDeployable(model, n) }
    val want = usable.map { it.first }.toSet()
    if (replace) {
        for ((n, pct) in cur) {
            if (loraIsStep(model, n) || n in want) continue
            rememberLoraPct(model, n, pct)
            val d = File(loraRoot(model), n)
            if (d.isDirectory) promptTrigger(d, false, promptEt)
        }
        for ((n, _) in usable) {
            if (cur.none { it.first == n }) {
                val d = File(loraRoot(model), n)
                if (d.isDirectory) promptTrigger(d, true, promptEt)
            }
        }
        val out = usable.toMutableList()
        // step accelerators stay mounted (and weighted) as they were; they are not in the template's own list
        for ((n, pct) in cur) if (loraIsStep(model, n) && out.none { it.first == n }) out.add(n to pct)
        setLoraList(model, out)
        tplSetDeployed(series, listOf(t.id))       // the replace cleared every other template's LoRAs off the list
    } else {
        val out = cur.toMutableList()
        for ((n, pct) in usable) {
            val at = out.indexOfFirst { it.first == n }
            if (at >= 0) out[at] = n to pct
            else {
                out.add(n to pct)
                val d = File(loraRoot(model), n)
                if (d.isDirectory) promptTrigger(d, true, promptEt)
            }
        }
        setLoraList(model, out)
        val on = tplDeployed(series); on.add(t.id); tplSetDeployed(series, on)
    }
    Logs.add("lora template deployed: ${t.name} (${if (replace) "replace" else "append"})")
    loraLabel(); loraRefill?.invoke()
}

/**
 * Unmounts a deployed template: only the LoRAs it lists (that exist, and never a step accelerator) are taken off the mounted
 * list; everything else stays. The template itself and its saved LoRAs and weights are kept. The prompt's trigger words of
 * the unmounted LoRAs are taken out, as a manual unmount does.
 */
internal fun MainActivity.tplUndeploy(series: String, t: LoraTpl, promptEt: EditText?) {
    val model = loraModel
    val cur = loraList(model)
    val drop = t.items.map { it.first }.filter { !loraIsStep(model, it) }.toSet()
    for ((n, pct) in cur) {
        if (n !in drop) continue
        rememberLoraPct(model, n, pct)
        val d = File(loraRoot(model), n)
        if (d.isDirectory) promptTrigger(d, false, promptEt)
    }
    setLoraList(model, cur.filterNot { it.first in drop })
    val on = tplDeployed(series); on.remove(t.id); tplSetDeployed(series, on)
    Logs.add("lora template unmounted: ${t.name}")
    loraLabel(); loraRefill?.invoke()
}

/** the label of the entry button in the LoRA dialog: how many templates the model on screen has */
internal fun MainActivity.tplEntryLabel(model: String): String {
    val n = tplRead(loraSeries(model)).size
    return tr(R.string.lora_templates) + if (n > 0) "  ·  $n" else ""
}

/** the app's own colours on a dialog: the platform's white strip and teal OK do not follow the dark look */
private fun MainActivity.tplStyle(d: AlertDialog, fill: Int = CARD) {
    d.window?.setBackgroundDrawable(round(fill, 20))
    d.getButton(AlertDialog.BUTTON_POSITIVE)?.apply { setTextColor(ACCENT); setTypeface(typeface, android.graphics.Typeface.BOLD) }
    d.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(MUTED)
    d.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(android.graphics.Color.rgb(0xE5, 0x5B, 0x5B))
}

private fun MainActivity.tplSmallButton(label: String, onTap: () -> Unit) = button(label, onTap).apply {
    setTextSize(13f); isAllCaps = false
    minHeight = px(42); minimumHeight = px(42); setPadding(px(6), 0, px(6), 0)
}

private fun MainActivity.tplButtonRow(vararg bs: Button) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    bs.forEachIndexed { i, b -> addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = px(6) }) }
}

/**
 * The LoRA templates of the model kind on screen: a card per template -- its name, deployed or not, the LoRAs with their
 * weights (a missing one grey), and Deploy / Unmount / Edit. A tap on Deploy asks how: replace the mounted list, or add to it.
 */
internal fun MainActivity.loraTemplatesDialog(promptEt: EditText? = null): AlertDialog {
    val series = loraSeries(loraModel)
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun putIn(box: LinearLayout, v: View, gap: Int = 6) =
        box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (box.childCount > 0) topMargin = px(gap) })

    fun fill() {
        list.removeAllViews()
        val model = loraModel
        val ts = tplRead(series)
        val on = tplDeployed(series)
        if (ts.isEmpty()) list.addView(note(tr(R.string.lora_tpl_none)))
        for (t in ts) {
            val deployed = t.id in on
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(14), px(12), px(14), px(12))
                background = round(CARD, 16).apply { if (deployed) setStroke(px(1) + 1, ACCENT) }
            }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(text(t.name.ifBlank { tr(R.string.lora_tpl_untitled) }, 16f, true).apply {
                maxLines = Int.MAX_VALUE; ellipsize = null
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(this).apply {
                text = tr(if (deployed) R.string.lora_tpl_deployed else R.string.lora_tpl_not_deployed)
                textSize = 12f; setTextColor(if (deployed) ACCENT else MUTED)
            })
            putIn(box, head)
            putIn(box, note(tr(R.string.lora_tpl_count, t.items.size)))
            if (t.items.isEmpty()) putIn(box, note(tr(R.string.lora_tpl_empty)))
            for ((n, pct) in t.items) {
                val (ink, why) = tplItemNote(model, n)
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(TextView(this).apply {
                    text = tplItemName(model, n) + if (why.isNotEmpty()) "  ·  $why" else ""
                    textSize = 14f; setTextColor(ink); maxLines = Int.MAX_VALUE; ellipsize = null
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(TextView(this).apply { text = strengthText(pct); textSize = 14f; setTextColor(ink); setPadding(px(8), 0, 0, 0) })
                putIn(box, r, 3)
            }
            putIn(box, note(tr(R.string.lora_tpl_config_only), 12f))
            val btns = ArrayList<Button>()
            btns.add(tplSmallButton(tr(R.string.lora_tpl_deploy)) {
                lateinit var d: AlertDialog
                val pick = column(
                    text(tr(R.string.lora_tpl_deploy_mode), 20f, true),
                    note(t.name.ifBlank { tr(R.string.lora_tpl_untitled) }),
                    button(tr(R.string.lora_tpl_replace)) { d.dismiss(); tplDeploy(series, t, replace = true, promptEt = promptEt); fill() },
                    button(tr(R.string.lora_tpl_append)) { d.dismiss(); tplDeploy(series, t, replace = false, promptEt = promptEt); fill() },
                    button(tr(R.string.cancel)) { d.dismiss() })
                d = AlertDialog.Builder(this).setView(pick).show()
                tplStyle(d)
            })
            if (deployed) btns.add(tplSmallButton(tr(R.string.lora_tpl_undeploy)) { tplUndeploy(series, t, promptEt); fill() })
            btns.add(tplSmallButton(tr(R.string.lora_tpl_config)) { loraTemplateEditor(t.id, promptEt) { fill() } })
            putIn(box, tplButtonRow(*btns.toTypedArray()), 10)
            list.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
        }
    }

    /** 新建模板：空模板直接进配置；「把当前挂载存为模板」把当前挂载的 LoRA 和权重抄进去（step 加速类不抄） */
    fun askNew(fromCurrent: Boolean) {
        val nameEt = field(EditText(this).apply { hint = tr(R.string.lora_tpl_name); setSingleLine() })
        val d = AlertDialog.Builder(this)
            .setView(column(
                text(tr(if (fromCurrent) R.string.lora_tpl_new_from_current else R.string.lora_tpl_new), 20f, true),
                note(tr(if (fromCurrent) R.string.lora_tpl_new_from_current_help else R.string.lora_tpl_new_help)), nameEt))
            .setPositiveButton("OK") { _, _ ->
                val model = loraModel
                val name = nameEt.text.toString().trim().ifEmpty { tr(R.string.lora_tpl_untitled) }
                val t = LoraTpl(UUID.randomUUID().toString(), name, mutableListOf())
                if (fromCurrent) for ((n, pct) in loraList(model)) {
                    if (!loraIsStep(model, n) && loraDeployable(model, n)) t.items.add(n to pct)
                }
                val ts = tplRead(series).apply { add(t) }
                tplWrite(series, ts)
                fill()
                if (!fromCurrent) loraTemplateEditor(t.id, promptEt) { fill() }
            }
            .setNegativeButton(tr(R.string.cancel), null).show()
        tplStyle(d)
    }

    fill()
    val content = column(
        text(tr(R.string.lora_templates), 20f, true),
        note(tr(R.string.lora_tpl_series, ModelKind.of(series)?.family ?: series)),
        list,
        button(tr(R.string.lora_tpl_new)) { askNew(false) },
        button(tr(R.string.lora_tpl_new_from_current)) { askNew(true) },
        note(tr(R.string.lora_tpl_help))
    ).apply { setBackgroundColor(BG) }
    val d = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(content) }).setPositiveButton("OK", null).show()
    tplStyle(d, BG)
    return d
}

/**
 * Edits one template: its name, the LoRAs it holds, their weights (only this template's own), add from the model's LoRAs,
 * remove from the template (the LoRA itself stays) and delete the template. Every change is saved at once. The mounted
 * LoRAs are untouched throughout; [after] runs when the editor closes.
 */
internal fun MainActivity.loraTemplateEditor(id: String, promptEt: EditText?, after: () -> Unit) {
    val series = loraSeries(loraModel)
    fun current(): LoraTpl? = tplRead(series).firstOrNull { it.id == id }
    fun update(change: (LoraTpl) -> Unit) {
        val ts = tplRead(series); val t = ts.firstOrNull { it.id == id } ?: return
        change(t); tplWrite(series, ts)
    }
    val t0 = current() ?: run { after(); return }
    var dlg: AlertDialog? = null
    fun putIn(box: LinearLayout, v: View, gap: Int = 10) =
        box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (box.childCount > 0) topMargin = px(gap) })

    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(18), px(18), px(18)); setBackgroundColor(BG) }
    val itemsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val countTv = note("")
    val nameEt = field(EditText(this).apply { setSingleLine(); hint = tr(R.string.lora_tpl_name); setText(t0.name) })
    nameEt.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
        override fun onTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
        override fun afterTextChanged(e: Editable?) = update { it.name = e?.toString().orEmpty().trim() }
    })

    /** the LoRAs of this template: name, its own weight, a tap on the name removes it from the template only */
    fun fill() {
        val model = loraModel
        val t = current() ?: return
        countTv.text = tr(R.string.lora_tpl_count, t.items.size)
        itemsBox.removeAllViews()
        if (t.items.isEmpty()) itemsBox.addView(note(tr(R.string.lora_tpl_empty)))
        for ((n, pct) in t.items) {
            val (ink, why) = tplItemNote(model, n)
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply {
                text = tplItemName(model, n) + if (why.isNotEmpty()) "  ·  $why" else ""
                textSize = 14f; setTextColor(ink); maxLines = Int.MAX_VALUE; ellipsize = null
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(field(EditText(this).apply {
                setText(strengthText(pct)); setSingleLine(); gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
                    override fun onTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
                    override fun afterTextChanged(e: Editable?) {
                        // 组内权重：只写模板自己的配置，实际挂载的 LoRA 不受影响
                        val pct2 = e.toString().toDoubleOrNull()?.let { Math.round(it.coerceIn(-10.0, 10.0) * 100).toInt() } ?: return
                        update { tt -> val at = tt.items.indexOfFirst { it.first == n }; if (at >= 0) tt.items[at] = n to pct2 }
                    }
                })
            }), LinearLayout.LayoutParams(px(76), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(6) })
            r.addView(TextView(this).apply {
                text = "✕"; textSize = 18f; setTextColor(MUTED); setPadding(px(10), px(6), px(4), px(6))
                setOnClickListener { update { tt -> tt.items.removeAll { it.first == n } }; fill() }
            })
            itemsBox.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        }
    }

    val addBtn = button(tr(R.string.lora_tpl_add)) {
        val model = loraModel
        val t = current() ?: return@button
        val have = t.items.map { it.first }.toSet()
        // step accelerators are never put in a template; a still-converting download cannot be mounted yet
        val cand = loras(model).filter { it.name !in have && !loraIsStep(model, it.name) && !loraPending(it) }
        if (cand.isEmpty()) { android.widget.Toast.makeText(this, tr(R.string.lora_tpl_add_none), android.widget.Toast.LENGTH_LONG).show(); return@button }
        lateinit var d: AlertDialog
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = field(EditText(this).apply { hint = tr(R.string.search); setSingleLine() })
        val folded = HashSet<String>()
        fun fillList() {
            list.removeAllViews()
            val q = search.text.toString().trim().lowercase()
            fun matches(c: File) = q.isEmpty() || c.name.lowercase().contains(q) || loraTitle(c).lowercase().contains(q) ||
                loraInfo(c).let { o -> o.optString("title").lowercase().contains(q) || o.optString("tag").lowercase().contains(q) || o.optString("note").lowercase().contains(q) }
            fun add(v: View, gap: Boolean = true) = list.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (gap) topMargin = px(6) })
            fun row(c: File) = TextView(this).apply {
                text = tplItemName(model, c.name); textSize = 15f; setTextColor(INK)
                setPadding(px(14), px(13), px(14), px(13)); maxLines = Int.MAX_VALUE; ellipsize = null
                background = round(FIELD, 12)
                setOnClickListener {
                    val pct = loraList(model).firstOrNull { it.first == c.name }?.second ?: loraRememberedPct(model, c.name)
                    update { tt -> tt.items.add(c.name to pct) }
                    d.dismiss(); fill()
                }
            }
            // 与 LoRA 页一致：按 ⓘ 里的分类分组（未分类在最后），组头可折叠；搜索时只列匹配的
            val rest = cand.filter { matches(it) }
            if (rest.isEmpty()) { add(note(tr(R.string.lora_tpl_add_none)), false); return }
            if (q.isNotEmpty()) { rest.sortedBy { loraTitle(it).lowercase() }.forEach { add(row(it)) }; return }
            val groups = rest.groupBy { loraTag(it) }
            val un = groups[tr(R.string.not_sorted)] ?: emptyList()
            for ((g, items) in (groups - tr(R.string.not_sorted)).toSortedMap().mapValues { e -> e.value.sortedBy { loraTitle(it).lowercase() } } + (if (un.isEmpty()) emptyList() else listOf(tr(R.string.not_sorted) to un.sortedBy { loraTitle(it).lowercase() }))) {
                val shut = g in folded
                add(TextView(this).apply {
                    text = (if (shut) "▸  " else "▾  ") + g + "   " + items.size
                    textSize = 14f; setTextColor(MUTED); setPadding(px(10), px(10), px(10), px(10))
                    setOnClickListener { if (shut) folded.remove(g) else folded.add(g); fillList() }
                }, false)
                if (!shut) items.forEach { add(row(it)) }
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(e: Editable?) = fillList()
        })
        fillList()
        d = AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(column(text(tr(R.string.lora_tpl_add), 20f, true), search, list)) })
            .setNegativeButton(tr(R.string.cancel), null).show()
        tplStyle(d)
    }
    val delBtn = button(tr(R.string.lora_tpl_delete)) {
        val t = current() ?: return@button
        val d = AlertDialog.Builder(this)
            .setView(column(
                text(tr(R.string.lora_tpl_delete_confirm_title, t.name.ifBlank { tr(R.string.lora_tpl_untitled) }), 17f, true),
                note(tr(R.string.lora_tpl_delete_confirm))))
            .setPositiveButton(tr(R.string.delete)) { _, _ ->
                tplWrite(series, tplRead(series).filterNot { it.id == id })
                val on = tplDeployed(series)
                if (on.remove(id)) tplSetDeployed(series, on)
                Logs.add("lora template deleted")
                dlg?.dismiss()
            }
            .setNegativeButton(tr(R.string.cancel), null).show()
        tplStyle(d)
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(android.graphics.Color.rgb(0xE5, 0x5B, 0x5B))
    }.apply { setTextColor(android.graphics.Color.rgb(0xE5, 0x5B, 0x5B)) }

    putIn(box, text(tr(R.string.lora_tpl_edit_title), 20f, true), 0)
    putIn(box, note(tr(R.string.lora_tpl_weights_hint)))
    putIn(box, note(tr(R.string.lora_tpl_name), 12f))
    putIn(box, nameEt, 4)
    putIn(box, countTv, 12)
    putIn(box, itemsBox, 4)
    putIn(box, addBtn, 12)
    putIn(box, delBtn, 8)
    putIn(box, note(tr(R.string.lora_tpl_config_only), 12f))

    fill()
    dlg = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("OK", null)
        .setOnDismissListener { after() }
        .show()
    dlg?.let { tplStyle(it, BG) }
}
