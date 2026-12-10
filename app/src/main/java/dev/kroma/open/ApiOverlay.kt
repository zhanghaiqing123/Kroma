package dev.kroma.open

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/** 1×1 透明悬浮窗：让进程保持「有可见窗口」，ColorOS 等就不会在后台把它冻住（接口/生成都能继续） */
object ApiOverlay {
    private var view: View? = null

    fun show(ctx: Context) {
        if (view != null) return
        if (!android.provider.Settings.canDrawOverlays(ctx)) return
        runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val v = View(ctx)
            val lp = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0 }
            wm.addView(v, lp)
            view = v
            Logs.add("api: 1x1 overlay shown")
        }
    }

    fun hide(ctx: Context) {
        view?.let { runCatching { (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) } }
        view = null
    }
}
