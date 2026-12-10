package dev.kroma.open

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 翻译卡片（复刻 HexAnima 的 MainTr 布局）：提示词框下面、负面提示词框上面，可折叠。
 * 只做手动翻译：输入中文 → 点「翻译」→ 译文**整段替换**提示词框；「恢复原文」还原。
 * 引擎统一在 ⚙ 设置里切换。
 */
internal fun MainActivity.translationCard(): View {
    val ctx = this
    val p = prefs
    var open = p.getBoolean("tr_fold", true)
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val arrow = TextView(this).apply { text = if (open) "▾" else "▸"; textSize = 14f; setTextColor(MUTED) }
    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(TextView(ctx).apply {
            text = tr(R.string.tr_card_title); textSize = 13f; setTextColor(INK)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(arrow)
    }
    head.setOnClickListener {
        open = !open; body.visibility = if (open) View.VISIBLE else View.GONE
        arrow.text = if (open) "▾" else "▸"; p.edit().putBoolean("tr_fold", open).apply()
    }
    body.visibility = if (open) View.VISIBLE else View.GONE

    val inEt = EditText(this).apply {
        hint = tr(R.string.tr_input_hint); minLines = 2; gravity = Gravity.TOP; setTextSize(15f)
        setText(p.getString("tr_in", ""))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    body.addView(field(inEt))

    val statusLine = note("", 12f)
    body.addView(statusLine)

    var seq = 0
    fun doTranslate() {
        val src = inEt.text.toString().trim()
        if (src.isEmpty()) { statusLine.text = tr(R.string.write_a_prompt_first); return }
        val my = ++seq
        val eng = TrEngine.engine(this)
        if (eng == TrEngine.PLaMO && !Translator.present(models.root)) { statusLine.text = tr(R.string.tr_plamo_missing); return }
        if (eng == TrEngine.HYMT3 && !TrModels.present(models.root)) { statusLine.text = tr(R.string.tr_hymt3_missing); return }
        statusLine.text = tr(R.string.tr_translating) + " (" + engineName() + ")"
        Thread {
            val en = runCatching { TrEngine.translate(this, models.root, src, Logs::add) }.getOrNull()
            TrEngine.stopAll(Logs::add)
            runOnUiThread {
                if (my != seq) return@runOnUiThread
                if (en == null) { statusLine.text = tr(R.string.tr_failed); return@runOnUiThread }
                trOrigText = src; trSetText(en)
                statusLine.text = tr(R.string.tr_applied)
                p.edit().putString("tr_in", src).apply()
            }
        }.start()
    }

    inEt.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { p.edit().putString("tr_in", e?.toString() ?: "").apply() }
        override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, c2: Int) {}
        override fun onTextChanged(c: CharSequence?, a: Int, b: Int, c2: Int) {}
    })

    val trBtn = button(tr(R.string.translate)) { doTranslate() }
    val clrBtn = button(tr(R.string.tr_clear)) { inEt.setText(""); seq++; statusLine.text = "" }
    val gear = button("⚙") { trSettingsDialog() }
    val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for ((i, b) in listOf(gear, clrBtn, trBtn).withIndex()) {
        b.setTextSize(12f); b.setAllCaps(false); b.minHeight = 0; b.minimumHeight = 0
        btnRow.addView(b, LinearLayout.LayoutParams(0, px(36), 1f).apply { if (i > 0) marginStart = px(6) })
    }
    body.addView(btnRow)

    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(head); box.addView(body)
    return box
}

internal fun MainActivity.engineName(): String = when (TrEngine.engine(this)) {
    TrEngine.HYMT3 -> tr(R.string.tr_engine_hymt3)
    TrEngine.CLOUD -> tr(R.string.tr_engine_cloud)
    else -> "PLaMo 3"
}
