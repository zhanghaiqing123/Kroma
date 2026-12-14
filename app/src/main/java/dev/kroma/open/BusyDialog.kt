package dev.kroma.open

import android.app.AlertDialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * 导入（模型 / LoRA）用的进度弹窗：标题 + 右上角关闭 ✕ + 进度条（可确定/不确定）+ 可选块网格 + 文案 + 可选「停止」。
 * 主线程创建与显示；更新方法可从任意线程调用。
 *
 * 关闭按钮是弹窗内容里的一个真正的按钮（不是系统对话框的中性按钮——那种在本机的对话框主题下不显示），
 * 点了只收起弹窗：活儿继续，进度转到通知栏；下面的「停止」才是真的中止。
 */
internal class BusyDialog(private val act: MainActivity, title: String, stop: (() -> Unit)? = null, withGrid: Boolean = false, close: (() -> Unit)? = null) {
    private val tv = TextView(act).apply { textSize = 13f; setTextColor(act.INK) }
    private val pb = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
        progressTintList = android.content.res.ColorStateList.valueOf(act.ACCENT)
    }
    private val grid = if (withGrid) BlockGrid(act, act.ACCENT, act.FIELD).apply {
        visibility = View.GONE; setPadding(0, act.px(6), act.px(6), act.px(6))
    } else null

    /** 标题行：左边标题，右边关闭 ✕（有 close 时才有） */
    private val titleTv = TextView(act).apply {
        text = title; textSize = 16f; setTextColor(act.INK); setTypeface(typeface, Typeface.BOLD)
        maxLines = 2
    }
    private val closeBtn = TextView(act).apply {
        text = "✕"; textSize = 15f; setTextColor(act.MUTED); gravity = Gravity.CENTER
        background = act.round(act.FIELD, 18); contentDescription = tr(R.string.close)
    }

    private val body = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(act.px(20), act.px(16), act.px(20), act.px(8))
        addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (close != null) addView(closeBtn, LinearLayout.LayoutParams(act.px(34), act.px(34)))
        })
        addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = act.px(10) })
        addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.px(6)).apply { topMargin = act.px(12) })
        if (grid != null) addView(grid)
    }

    private val dlg: AlertDialog = AlertDialog.Builder(act).setView(body).setCancelable(false)
        .apply { if (stop != null) setPositiveButton(tr(R.string.stop), null) }
        .create()

    init {
        // 关闭：只收起弹窗（活儿继续，进度进通知栏）
        closeBtn.setOnClickListener { runCatching { dlg.dismiss() }; close?.invoke() }
        dlg.setOnShowListener {
            // 停止：真的中止（点了不自动关，调用方自己关）
            val p = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            if (p != null) p.setOnClickListener { stop?.invoke() }
        }
    }

    fun show() { runCatching { dlg.show() }; dlg.window?.setBackgroundDrawable(act.round(act.CARD, 20)) }
    fun text(s: String) = act.runOnUiThread { tv.text = s }
    fun indeterminate() = act.runOnUiThread { pb.visibility = View.VISIBLE; pb.isIndeterminate = true }
    fun determinate(max: Int, value: Int) = act.runOnUiThread {
        pb.visibility = View.VISIBLE; pb.isIndeterminate = false; pb.max = maxOf(1, max); pb.progress = value
    }
    fun blocks(d: Int, n: Int) = act.runOnUiThread { pb.visibility = View.GONE; grid?.visibility = View.VISIBLE; grid?.set(d, n) }
    fun dismiss() = act.runOnUiThread { runCatching { dlg.dismiss() } }
}
