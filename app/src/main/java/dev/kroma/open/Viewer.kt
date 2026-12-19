package dev.kroma.open

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/* The result picture on the whole screen: two fingers to enlarge, one to move, a double tap to switch between the fit and 3x. */

/** [onSwipe] (-1 / +1) is called for a sideways flick while the picture is at its fitted size. */
internal class ZoomView(ctx: Context, private val onSwipe: (Int) -> Unit) : View(ctx) {
    private var bmp: Bitmap? = null
    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var fit = 1f                 // the scale at which the whole picture fits
    private var scale = 1f
    private var dx = 0f; private var dy = 0f
    /** a single tap (the information panel shows and hides with it) */
    var onTap: (() -> Unit)? = null
    /** true while enlarged past the fitted size (the panel steps aside then) */
    var onZoomed: ((Boolean) -> Unit)? = null
    private var zoomed = false

    fun show(b: Bitmap) { bmp = b; reset(); invalidate() }

    private fun reset() {
        val b = bmp ?: return
        if (width == 0 || height == 0) return
        fit = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
        scale = fit; dx = 0f; dy = 0f; clamp()
        if (zoomed) { zoomed = false; onZoomed?.invoke(false) }
    }

    /** the picture centred where it is smaller than the view, and never pulled off an edge where it is larger */
    private fun clamp() {
        val b = bmp ?: return
        val w = b.width * scale; val h = b.height * scale
        dx = if (w <= width) (width - w) / 2 else dx.coerceIn(width - w, 0f)
        dy = if (h <= height) (height - h) / 2 else dy.coerceIn(height - h, 0f)
    }

    private fun zoomTo(to: Float, fx: Float, fy: Float) {
        val s = to.coerceIn(fit, fit * MAX_ZOOM)
        // the point under the fingers stays under them
        dx = fx - (fx - dx) * s / scale; dy = fy - (fy - dy) * s / scale; scale = s
        clamp(); invalidate()
        (scale > fit * 1.05f).let { z -> if (z != zoomed) { zoomed = z; onZoomed?.invoke(z) } }
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(scale * d.scaleFactor, d.focusX, d.focusY); return true }
    })
    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoomTo(if (scale > fit * 1.05f) fit else fit * 3, e.x, e.y); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, sx: Float, sy: Float): Boolean {
            if (!pinch.isInProgress) { dx -= sx; dy -= sy; clamp(); invalidate() }
            return true
        }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
            if (a != null && scale <= fit * 1.05f && Math.abs(b.x - a.x) > width / 6 && Math.abs(b.x - a.x) > Math.abs(b.y - a.y)) onSwipe(if (b.x < a.x) 1 else -1)
            return true
        }
    })

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { pinch.onTouchEvent(e); taps.onTouchEvent(e); return true }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { reset() }
    override fun onDraw(c: Canvas) {
        val b = bmp ?: return
        m.setScale(scale, scale); m.postTranslate(dx, dy)
        c.drawBitmap(b, m, paint)
    }

    private companion object { const val MAX_ZOOM = 12f }
}
