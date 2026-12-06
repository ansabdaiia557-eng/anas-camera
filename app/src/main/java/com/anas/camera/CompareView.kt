package com.anas.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/**
 * The processed photo with a draggable seam: the original on the left, the enhanced one
 * on the right, so he can see exactly what the pipeline did instead of taking it on faith.
 *
 * One finger drags the seam. Two fingers zoom and pan, so he can get to 1:1 and look at
 * the grain himself - a comparison you cannot zoom is not a comparison.
 */
class CompareView(context: Context) : View(context) {

    private var before: Bitmap? = null
    private var after: Bitmap? = null
    private var split = 0.5f

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var pinching = false
    private var lastTapAt = 0L

    /** Told the ratio whenever it changes, so the card can show a control that matches it. */
    var onZoom: ((Float) -> Unit)? = null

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

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            pinching = true
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (zoom * detector.scaleFactor).coerceIn(1f, 8f)
            if (next != zoom) {
                // keep whatever was under his fingers under his fingers
                val fx = detector.focusX - width / 2f - panX
                val fy = detector.focusY - height / 2f - panY
                val r = next / zoom
                panX -= fx * (r - 1f)
                panY -= fy * (r - 1f)
                zoom = next
                clampPan()
                onZoom?.invoke(zoom)
                invalidate()
            }
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            pinching = false
            lastX = detector.focusX
            lastY = detector.focusY
        }
    })

    fun set(before: Bitmap, after: Bitmap) {
        this.before = before
        this.after = after
        zoom = 1f
        panX = 0f
        panY = 0f
        onZoom?.invoke(zoom)
        invalidate()
    }

    /** 1x -> 2.5x -> 5x -> 1x: the control he can tap, for when a pinch is not obvious. */
    fun cycleZoom() {
        zoom = when {
            zoom < 1.5f -> 2.5f
            zoom < 3.5f -> 5f
            else -> 1f
        }
        if (zoom <= 1.02f) {
            panX = 0f
            panY = 0f
        }
        clampPan()
        onZoom?.invoke(zoom)
        invalidate()
    }

    private fun fx(e: MotionEvent): Float {
        if (e.pointerCount < 2) return e.x
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getX(i)
        return sum / e.pointerCount
    }

    private fun fy(e: MotionEvent): Float {
        if (e.pointerCount < 2) return e.y
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getY(i)
        return sum / e.pointerCount
    }

    private fun baseScale(a: Bitmap): Float = minOf(width.toFloat() / a.width, height.toFloat() / a.height)

    private fun clampPan() {
        val a = after ?: return
        val s = baseScale(a) * zoom
        val dw = a.width * s
        val dh = a.height * s
        val mx = maxOf(0f, (dw - width) / 2f)
        val my = maxOf(0f, (dh - height) / 2f)
        panX = panX.coerceIn(-mx, mx)
        panY = panY.coerceIn(-my, my)
    }

    override fun onDraw(canvas: Canvas) {
        val a = after ?: return
        val b = before ?: return
        val cw = width.toFloat()
        val ch = height.toFloat()
        val sc = baseScale(a) * zoom
        val dw = a.width * sc
        val dh = a.height * sc
        val left = (cw - dw) / 2f + panX
        val top = (ch - dh) / 2f + panY
        dst.set(left, top, left + dw, top + dh)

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
        if (zoom > 1.02f) {
            canvas.drawText("×" + (Math.round(zoom * 10) / 10f), dst.left + 24f, dst.bottom - 30f, text)
        }
    }

    /**
     * Every touch lands here first, before any sibling or child can take it. This used to hang
     * off onTouchEvent, which only fires once this view is the touch target, so anything laid
     * over the picture could kill the gesture with no sign why.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        handleTouch(ev)
        return true
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        if (width <= 0) return false
        scaler.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                // double tap jumps to 2.5x and back: a second way in, for anyone who does
                // not know to pinch, and the proof that zoom is alive
                val now = System.currentTimeMillis()
                if (now - lastTapAt in 1..280) {
                    zoom = if (zoom > 1.2f) 1f else 2.5f
                    if (zoom <= 1.02f) {
                        panX = 0f
                        panY = 0f
                    }
                    clampPan()
                    onZoom?.invoke(zoom)
                    invalidate()
                    lastTapAt = 0L
                } else {
                    lastTapAt = now
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                lastX = fx(event)
                lastY = fy(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    // two fingers move the picture, one finger moves the seam
                    panX += fx(event) - lastX
                    panY += fy(event) - lastY
                    lastX = fx(event)
                    lastY = fy(event)
                    clampPan()
                    invalidate()
                } else if (!pinching && zoom > 1.02f) {
                    // zoomed in: one finger moves the picture
                    panX += event.x - lastX
                    panY += event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    clampPan()
                    invalidate()
                } else if (!pinching) {
                    split = (event.x / width).coerceIn(0.02f, 0.98f)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (event.pointerCount == 1 && zoom > 1.02f) {
                    panX += event.x - lastX
                    panY += event.y - lastY
                    clampPan()
                    invalidate()
                }
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
