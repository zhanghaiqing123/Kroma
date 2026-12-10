package dev.kroma.open

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 翻译设置：多级菜单。根 → 引擎 / PLaMo / Hy-MT3 / 云端 / 提示词模板。
 * 每一级的「保存/取消/返回」都回到**上一级**，不会整个关闭；点弹窗外无效。
 */
internal fun MainActivity.trSettingsDialog() = trSettingsRoot()

private fun AlertDialog.noOutside(): AlertDialog = apply { setCanceledOnTouchOutside(false) }

private fun MainActivity.trSettingsRoot() {
    val items = arrayOf(
        tr(R.string.tr_engine) + "：" + engineName(),
        "PLaMo 3 0.8B",
        "Hy-MT3 1.8B",
        tr(R.string.tr_cloud),
        tr(R.string.tr_templates)
    )
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_settings))
        .setItems(items) { _, i ->
            when (i) {
                0 -> trEnginePicker()
                1 -> trPlamoPage()
                2 -> trHymt3Page()
                3 -> trCloudPage()
                4 -> trTemplatePage()
            }
        }
        .setNegativeButton(tr(R.string.tr_close), null).show().noOutside()
}

private fun MainActivity.trEnginePicker() {
    val keys = listOf(TrEngine.PLaMO, TrEngine.HYMT3, TrEngine.CLOUD)
    val names = arrayOf("PLaMo 3 0.8B", "Hy-MT3 1.8B", tr(R.string.tr_engine_cloud))
    val cur = keys.indexOf(TrEngine.engine(this)).coerceAtLeast(0)
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_engine))
        .setSingleChoiceItems(names, cur) { d, i ->
            prefs.edit().putString("tr_engine", keys[i]).apply(); d.dismiss(); trSettingsRoot()
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trSettingsRoot() }.show().noOutside()
}

private fun MainActivity.trPlamoPage() {
    AlertDialog.Builder(this).setTitle("PLaMo 3 0.8B")
        .setMessage(if (Translator.present(models.root)) tr(R.string.tr_plamo_ok) else tr(R.string.tr_plamo_missing))
        .setPositiveButton(tr(R.string.tr_back)) { _, _ -> trSettingsRoot() }.show().noOutside()
}

private fun MainActivity.trHymt3Page() {
    val items = arrayOf(
        tr(R.string.tr_model) + "：" + if (TrModels.present(models.root)) tr(R.string.tr_hymt3_ready) + " " + TrModels.file(models.root).length() / 1048576 + " MB" else tr(R.string.tr_hymt3_missing),
        tr(R.string.tr_hymt3_download),
        tr(R.string.tr_hymt3_delete),
        tr(R.string.hm_template) + "：" + TrEngine.hmTemplate(this).name,
        tr(R.string.tr_system_prompt),
        tr(R.string.tr_temperature),
        tr(R.string.tr_max_tokens)
    )
    AlertDialog.Builder(this).setTitle("Hy-MT3 1.8B")
        .setItems(items) { _, i ->
            when (i) {
                1 -> {
                    if (TrModels.present(models.root)) { Toast.makeText(this, tr(R.string.tr_hymt3_ready), Toast.LENGTH_SHORT).show(); return@setItems }
                    Toast.makeText(this, tr(R.string.tr_hymt3_downloading), Toast.LENGTH_SHORT).show()
                    Thread {
                        val ok = TrModels.download(this, models.root, { }, Logs::add)
                        runOnUiThread { Toast.makeText(this, if (ok) tr(R.string.tr_hymt3_ready) else tr(R.string.tr_hymt3_failed) + "：" + TrModels.lastError, Toast.LENGTH_LONG).show(); trHymt3Page() }
                    }.start()
                }
                2 -> trConfirm(tr(R.string.tr_hymt3_delete), tr(R.string.tr_hymt3_delete_confirm)) {
                    TrModels.delete(models.root); trHymt3Page()
                }
                3 -> hmTemplatePage()
                4 -> {
                    val t = TrEngine.hmTemplate(this)
                    trForm(tr(R.string.tr_system_prompt), t.system, true, { trHymt3Page() }) { v ->
                        val list = ArrayList(TrEngine.hmTemplates(this))
                        val i = TrEngine.hmTemplateIndex(this).coerceIn(0, list.size - 1)
                        list[i] = list[i].copy(system = v.ifBlank { TrEngine.HYMT3_DEFAULT_SYSTEM })
                        TrEngine.saveHmTemplates(this, list, i)
                    }
                }
                5 -> trNumForm(tr(R.string.tr_temperature), TrEngine.hymt3Temp(this).toString(), { trHymt3Page() }) { v ->
                    prefs.edit().putFloat("tr_hymt3_temp", v.toFloatOrNull() ?: 0f).apply()
                }
                6 -> trNumForm(tr(R.string.tr_max_tokens), TrEngine.hymt3Max(this).toString(), { trHymt3Page() }) { v ->
                    prefs.edit().putInt("tr_hymt3_max", v.toIntOrNull() ?: 512).apply()
                }
            }
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trSettingsRoot() }.show().noOutside()
}

/** Hy-MT3 的提示词模板：选择 / 编辑 / 新建 / 删除（$1 = 输入框内容） */
private fun MainActivity.hmTemplatePage() {
    val t = TrEngine.hmTemplate(this)
    val items = arrayOf(
        tr(R.string.hm_current) + "：" + t.name,
        tr(R.string.tr_choose_template),
        tr(R.string.tr_edit_template),
        tr(R.string.tr_new_template),
        tr(R.string.tr_delete_template)
    )
    AlertDialog.Builder(this).setTitle(tr(R.string.hm_template))
        .setItems(items) { _, i ->
            when (i) {
                1 -> {
                    val list = TrEngine.hmTemplates(this); val cur = TrEngine.hmTemplateIndex(this)
                    AlertDialog.Builder(this).setTitle(tr(R.string.tr_choose_template))
                        .setSingleChoiceItems(list.map { it.name }.toTypedArray(), cur.coerceIn(0, list.size - 1)) { d, k ->
                            prefs.edit().putInt("tr_hymt3_template", k).apply(); d.dismiss(); hmTemplatePage()
                        }
                        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> hmTemplatePage() }.show().also { it.setCanceledOnTouchOutside(false) }
                }
                2 -> hmEditTemplate(TrEngine.hmTemplateIndex(this))
                3 -> {
                    val list = ArrayList(TrEngine.hmTemplates(this))
                    list.add(TrEngine.HmTemplate(tr(R.string.tr_new_template), TrEngine.HYMT3_DEFAULT_SYSTEM, "$1"))
                    TrEngine.saveHmTemplates(this, list, list.size - 1)
                    hmEditTemplate(list.size - 1)
                }
                4 -> {
                    val list = ArrayList(TrEngine.hmTemplates(this)); val i = TrEngine.hmTemplateIndex(this).coerceIn(0, list.size - 1)
                    if (list.size <= 1) { Toast.makeText(this, "—", Toast.LENGTH_SHORT).show(); return@setItems }
                    AlertDialog.Builder(this).setTitle(tr(R.string.tr_delete_template))
                        .setMessage(tr(R.string.tr_delete_confirm, list[i].name))
                        .setPositiveButton(tr(R.string.tr_delete_ok)) { _, _ -> list.removeAt(i); TrEngine.saveHmTemplates(this, list, 0); hmTemplatePage() }
                        .setNegativeButton(tr(R.string.cancel)) { _, _ -> hmTemplatePage() }
                        .show().also { it.setCanceledOnTouchOutside(false) }
                }
            }
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trHymt3Page() }.show().also { it.setCanceledOnTouchOutside(false) }
}

private fun MainActivity.hmEditTemplate(i: Int) {
    val list = ArrayList(TrEngine.hmTemplates(this)); val t = list.getOrNull(i) ?: return
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(8), px(18), px(8)) }
    val nameEt = EditText(this).apply { setSingleLine(); setText(t.name); setTextSize(13f) }
    val sysEt = EditText(this).apply { minLines = 3; gravity = Gravity.TOP; setTextSize(13f); setText(t.system) }
    val userEt = EditText(this).apply { minLines = 3; gravity = Gravity.TOP; setTextSize(13f); setText(t.user) }
    box.addView(note(tr(R.string.tr_template), 11f)); box.addView(field(nameEt), LinearLayout.LayoutParams(-1, -2))
    box.addView(note(tr(R.string.tr_system_prompt), 11f)); box.addView(field(sysEt), LinearLayout.LayoutParams(-1, -2))
    box.addView(note("User（$1 = " + tr(R.string.tr_input) + "）", 11f)); box.addView(field(userEt), LinearLayout.LayoutParams(-1, -2))
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_edit_template)).setView(box)
        .setPositiveButton(tr(R.string.save)) { _, _ ->
            list[i] = t.copy(name = nameEt.text.toString().trim().ifEmpty { t.name }, system = sysEt.text.toString(), user = userEt.text.toString())
            TrEngine.saveHmTemplates(this, list, i)
        }
        .setNegativeButton(tr(R.string.cancel)) { _, _ -> hmTemplatePage() }.show().also { it.setCanceledOnTouchOutside(false) }
}

private fun MainActivity.trCloudPage() {
    val back = { trCloudPage() }
    val items = arrayOf(
        tr(R.string.tr_preset) + "：" + tr(R.string.tr_custom),
        tr(R.string.tr_url) + "：" + TrEngine.cloudUrl(this),
        tr(R.string.tr_key) + "：" + (if (TrEngine.cloudKey(this).isEmpty()) "—" else "••••"),
        tr(R.string.tr_model) + "：" + TrEngine.cloudModel(this),
        tr(R.string.tr_fetch_models),
        tr(R.string.tr_temperature) + "：" + TrEngine.cloudTemp(this),
        tr(R.string.tr_max_tokens) + "：" + TrEngine.cloudMax(this),
        tr(R.string.tr_extra_json)
    )
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_cloud))
        .setItems(items) { _, i ->
            when (i) {
                0 -> trPresetPicker()
                1 -> trForm(tr(R.string.tr_url), TrEngine.cloudUrl(this), false, back) { v -> prefs.edit().putString("tr_cloud_url", v.trim().trimEnd('/')).apply() }
                2 -> trForm(tr(R.string.tr_key), TrEngine.cloudKey(this), false, back) { v -> prefs.edit().putString("tr_cloud_key", v.trim()).apply() }
                3 -> trForm(tr(R.string.tr_model), TrEngine.cloudModel(this), false, back) { v -> prefs.edit().putString("tr_cloud_model", v.trim()).apply() }
                4 -> trFetchModels()
                5 -> trNumForm(tr(R.string.tr_temperature), TrEngine.cloudTemp(this).toString(), back) { v -> prefs.edit().putFloat("tr_cloud_temp", v.toFloatOrNull() ?: 0.2f).apply() }
                6 -> trNumForm(tr(R.string.tr_max_tokens), TrEngine.cloudMax(this).toString(), back) { v -> prefs.edit().putInt("tr_cloud_max", v.toIntOrNull() ?: 512).apply() }
                7 -> trForm(tr(R.string.tr_extra_json), TrEngine.cloudExtra(this), true, back) { v -> prefs.edit().putString("tr_cloud_extra", v.trim()).apply() }
            }
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trSettingsRoot() }.show().noOutside()
}

private fun MainActivity.trPresetPicker() {
    val presets = arrayOf("OpenAI", "DeepSeek", tr(R.string.tr_custom))
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_preset)).setItems(presets) { _, i ->
        when (i) {
            0 -> prefs.edit().putString("tr_cloud_url", "https://api.openai.com/v1").putString("tr_cloud_model", "gpt-4o-mini").apply()
            1 -> prefs.edit().putString("tr_cloud_url", "https://api.deepseek.com/v1").putString("tr_cloud_model", "deepseek-chat").apply()
            else -> { }
        }
        trCloudPage()
    }.setNegativeButton(tr(R.string.tr_back)) { _, _ -> trCloudPage() }.show().noOutside()
}

private fun MainActivity.trFetchModels() {
    val base = TrEngine.cloudUrl(this); val key = TrEngine.cloudKey(this)
    if (key.isEmpty()) { Toast.makeText(this, tr(R.string.tr_key), Toast.LENGTH_SHORT).show(); return }
    Toast.makeText(this, tr(R.string.tr_fetching), Toast.LENGTH_SHORT).show()
    Thread {
        val ids = runCatching {
            val c = (URL("$base/models").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000
                setRequestProperty("Authorization", "Bearer $key")
            }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code: ${txt.take(120)}")
            val a = JSONObject(txt).getJSONArray("data"); val out = ArrayList<String>()
            for (i in 0 until a.length()) out.add(a.getJSONObject(i).getString("id"))
            out.sorted()
        }.getOrElse { e -> runOnUiThread { Toast.makeText(this, e.message ?: "error", Toast.LENGTH_LONG).show() }; emptyList() }
        runOnUiThread {
            if (ids.isEmpty()) { trCloudPage(); return@runOnUiThread }
            AlertDialog.Builder(this).setTitle(tr(R.string.tr_model)).setItems(ids.toTypedArray()) { _, i ->
                prefs.edit().putString("tr_cloud_model", ids[i]).apply(); trCloudPage()
            }.setNegativeButton(tr(R.string.tr_back)) { _, _ -> trCloudPage() }.show().noOutside()
        }
    }.start()
}

// ── 提示词模板 ──

private fun MainActivity.trTemplatePage() {
    val t = TrEngine.cloudTemplate(this)
    val items = arrayOf(
        tr(R.string.tr_current_template) + "：" + t.name + (if (t.isAdvanced) "（" + tr(R.string.tr_advanced_mode) + "）" else ""),
        tr(R.string.tr_choose_template),
        tr(R.string.tr_edit_template),
        tr(R.string.tr_new_template),
        tr(R.string.tr_delete_template)
    )
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_templates))
        .setItems(items) { _, i ->
            when (i) {
                1 -> trChooseTemplate()
                2 -> trEditTemplate(TrEngine.templateIndex(this))
                3 -> trNewTemplate()
                4 -> trDeleteTemplate()
            }
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trSettingsRoot() }.show().noOutside()
}

private fun MainActivity.trChooseTemplate() {
    val list = TrEngine.templates(this); val cur = TrEngine.templateIndex(this)
    val names = list.map { (if (it.isAdvanced) "◆ " else "● ") + it.name }.toTypedArray()
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_templates))
        .setSingleChoiceItems(names, cur.coerceIn(0, list.size - 1)) { d, i ->
            prefs.edit().putInt("tr_cloud_template", i).apply(); d.dismiss(); trTemplatePage()
        }
        .setNegativeButton(tr(R.string.tr_back)) { _, _ -> trTemplatePage() }.show().noOutside()
}

private fun MainActivity.trNewTemplate() {
    val modes = arrayOf(tr(R.string.tr_simple_mode), tr(R.string.tr_advanced_mode))
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_new_template)).setItems(modes) { _, i ->
        val list = ArrayList(TrEngine.templates(this))
        list.add(TrEngine.CloudTemplate(tr(R.string.tr_new_template), if (i == 0) "simple" else "advanced",
            TrEngine.HYMT3_DEFAULT_SYSTEM, "$1", "[{\"role\":\"user\",\"content\":\"$1\"}]"))
        saveTemplates(list, list.size - 1)
    }.setNegativeButton(tr(R.string.tr_back)) { _, _ -> trTemplatePage() }.show().noOutside()
}

private fun MainActivity.trEditTemplate(i: Int) {
    val list = ArrayList(TrEngine.templates(this)); val t = list.getOrNull(i) ?: return
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(8), px(18), px(8)) }
    val nameEt = EditText(this).apply { setSingleLine(); setText(t.name); setTextSize(14f) }
    box.addView(nameEt)
    if (t.isAdvanced) {
        val advEt = EditText(this).apply {
            minLines = 6; gravity = Gravity.TOP; setTextSize(12f); setText(t.adv)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(note("JSON: [{\"role\":\"user\",\"content\":\"$1\"}]", 11f))
        box.addView(field(advEt), LinearLayout.LayoutParams(-1, -2))
        AlertDialog.Builder(this).setTitle(tr(R.string.tr_edit_template)).setView(box)
            .setPositiveButton(tr(R.string.save)) { _, _ ->
                val adv = advEt.text.toString()
                if (!runCatching { JSONArray(adv); true }.getOrDefault(false)) {
                    Toast.makeText(this, tr(R.string.tr_json_invalid), Toast.LENGTH_LONG).show()
                    trEditTemplate(i); return@setPositiveButton
                }
                list[i] = t.copy(name = nameEt.text.toString().trim().ifEmpty { t.name }, adv = adv)
                saveTemplates(list, i)
            }
            .setNegativeButton(tr(R.string.cancel)) { _, _ -> trTemplatePage() }.show().noOutside()
    } else {
        val sysEt = EditText(this).apply { minLines = 3; gravity = Gravity.TOP; setTextSize(13f); setText(t.system) }
        val usrEt = EditText(this).apply { minLines = 3; gravity = Gravity.TOP; setTextSize(13f); setText(t.user) }
        box.addView(note(tr(R.string.tr_system_prompt), 11f)); box.addView(field(sysEt), LinearLayout.LayoutParams(-1, -2))
        box.addView(note("User prompt ($1 = " + tr(R.string.tr_input) + ")", 11f)); box.addView(field(usrEt), LinearLayout.LayoutParams(-1, -2))
        AlertDialog.Builder(this).setTitle(tr(R.string.tr_edit_template)).setView(box)
            .setPositiveButton(tr(R.string.save)) { _, _ ->
                list[i] = t.copy(name = nameEt.text.toString().trim().ifEmpty { t.name }, system = sysEt.text.toString(), user = usrEt.text.toString())
                saveTemplates(list, i)
            }
            .setNegativeButton(tr(R.string.cancel)) { _, _ -> trTemplatePage() }.show().noOutside()
    }
}

private fun MainActivity.trDeleteTemplate() {
    val list = ArrayList(TrEngine.templates(this)); val i = TrEngine.templateIndex(this).coerceIn(0, list.size - 1)
    if (list.size <= 1) { Toast.makeText(this, "—", Toast.LENGTH_SHORT).show(); return }
    val name = list[i].name
    AlertDialog.Builder(this).setTitle(tr(R.string.tr_delete_template))
        .setMessage(tr(R.string.tr_delete_confirm, name))
        .setPositiveButton(tr(R.string.tr_delete_ok)) { _, _ -> list.removeAt(i); saveTemplates(list, 0) }
        .setNegativeButton(tr(R.string.cancel)) { _, _ -> trTemplatePage() }
        .show().noOutside()
}

private fun MainActivity.saveTemplates(list: List<TrEngine.CloudTemplate>, select: Int) {
    val a = JSONArray()
    for (t in list) a.put(JSONObject().put("name", t.name).put("mode", t.mode).put("system", t.system).put("user", t.user).put("adv", t.adv))
    prefs.edit().putString("tr_cloud_templates", a.toString()).putInt("tr_cloud_template", select.coerceIn(0, list.size - 1)).apply()
    trTemplatePage()
}

// ── 小工具 ──

/** 二次确认：取消/确认都回到 [back]（由调用方在回调里继续） */
private fun MainActivity.trConfirm(title: String, msg: String, ok: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(msg)
        .setPositiveButton(tr(R.string.tr_delete_ok)) { _, _ -> ok() }
        .setNegativeButton(tr(R.string.cancel)) { _, _ -> trHymt3Page() }
        .show().noOutside()
}

private fun MainActivity.trForm(title: String, value: String, multiline: Boolean, back: () -> Unit, onSave: (String) -> Unit) {
    val et = EditText(this).apply {
        setText(value); setTextSize(13f)
        if (multiline) { minLines = 4; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        else setSingleLine()
    }
    AlertDialog.Builder(this).setTitle(title).setView(field(et))
        .setPositiveButton(tr(R.string.save)) { _, _ -> onSave(et.text.toString()); Toast.makeText(this, tr(R.string.tr_saved), Toast.LENGTH_SHORT).show(); back() }
        .setNegativeButton(tr(R.string.cancel)) { _, _ -> back() }.show().noOutside()
}

private fun MainActivity.trNumForm(title: String, value: String, back: () -> Unit, onSave: (String) -> Unit) {
    val et = EditText(this).apply { setText(value); setSingleLine(); setTextSize(13f); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
    AlertDialog.Builder(this).setTitle(title).setView(field(et))
        .setPositiveButton(tr(R.string.save)) { _, _ -> onSave(et.text.toString().trim()); back() }
        .setNegativeButton(tr(R.string.cancel)) { _, _ -> back() }.show().noOutside()
}
