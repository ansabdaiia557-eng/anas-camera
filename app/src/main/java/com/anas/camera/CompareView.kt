package com.anas.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * The processed photo with a draggable seam: the original on the left, the enhanced one
 * on the right, so he can see exactly what the pipeline did instead of taking it on faith.
 */
class CompareView(context: Context) : View(context) {

    private var before: Bitmap? = null
    private var after: Bitmap? = null
    private var split = 0.5f

    private val img = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 4f
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 40f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
    }
    private val dst = RectF()

    fun set(before: Bitmap, after: Bitmap) {
        this.before = before
        this.after = after
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val a = after ?: return
        val b = before ?: return
        val cw = width.toFloat()
        val ch = height.toFloat()
        val sc = minOf(cw / a.width, ch / a.height)
        val dw = a.width * sc
        val dh = a.height * sc
        dst.set((cw - dw) / 2f, (ch - dh) / 2f, (cw + dw) / 2f, (ch + dh) / 2f)

        canvas.drawBitmap(a, null, dst, img)
        val seamX = dst.left + dst.width() * split
        canvas.save()
        canvas.clipRect(dst.left, dst.top, seamX, dst.bottom)
        canvas.drawBitmap(b, null, dst, img)
        canvas.restore()

        canvas.drawLine(seamX, dst.top, seamX, dst.bottom, seam)
        canvas.drawCircle(seamX, dst.centerY(), 26f, knob)
        canvas.drawText("قبل", dst.left + 24f, dst.top + 60f, text)
        canvas.drawText("بعد", dst.right - 130f, dst.top + 60f, text)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0) return false
        split = (event.x / width).coerceIn(0.02f, 0.98f)
        invalidate()
        return true
    }
}
