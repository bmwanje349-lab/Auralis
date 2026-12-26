package com.auralis

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.widget.ImageView
import kotlin.math.*

/** Cassette's album frame: the cover is the tape's label, above two reels that turn while music plays. */
internal class CassetteView(context: Context) : ImageView(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val body = RectF()
    private var angle = 0f
    private var last = 0L
    var spinning = false
        set(v) { field = v; last = 0L; invalidate() }

    init { scaleType = ScaleType.CENTER_CROP }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        setPadding((w * 0.09f).toInt(), (h * 0.09f).toInt(), (w * 0.09f).toInt(), (h * 0.41f).toInt())
    }

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, round: Float, color: Int) {
        paint.style = Paint.Style.FILL; paint.color = color
        body.set(l * width, t * height, r * width, b * height)
        c.drawRoundRect(body, round * width, round * width, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (spinning && last != 0L) angle = (angle + (now - last) * 0.12f) % 360f
        last = now
        val w = width.toFloat(); val h = height.toFloat()
        box(canvas, 0f, 0.02f, 1f, 0.98f, 0.06f, 0xFF2B2622.toInt())
        box(canvas, 0.05f, 0.06f, 0.95f, 0.84f, 0.03f, 0xFFFBF5E8.toInt())
        super.onDraw(canvas)
        box(canvas, 0.09f, 0.595f, 0.91f, 0.625f, 0f, 0xFFD9481F.toInt())
        box(canvas, 0.09f, 0.625f, 0.91f, 0.645f, 0f, 0xFF1F7A74.toInt())
        box(canvas, 0.17f, 0.66f, 0.83f, 0.83f, 0.085f, 0xFF4A3F36.toInt())
        for (x in floatArrayOf(0.3f, 0.7f)) {
            val cx = x * w; val cy = 0.745f * h
            paint.color = 0xFFF1E7D3.toInt(); canvas.drawCircle(cx, cy, w * 0.068f, paint)
            paint.color = 0xFF2B2622.toInt(); paint.strokeWidth = w * 0.016f
            for (i in 0 until 6) {
                val a = Math.toRadians((angle + i * 60f).toDouble())
                canvas.drawLine(cx + cos(a).toFloat() * w * 0.03f, cy + sin(a).toFloat() * w * 0.03f, cx + cos(a).toFloat() * w * 0.068f, cy + sin(a).toFloat() * w * 0.068f, paint)
            }
            canvas.drawCircle(cx, cy, w * 0.02f, paint)
        }
        box(canvas, 0.28f, 0.87f, 0.72f, 0.98f, 0.02f, 0xFF3D352E.toInt())
        for (x in floatArrayOf(0.09f, 0.91f, 0.37f, 0.63f)) {
            paint.color = 0xFFB8AC97.toInt(); canvas.drawCircle(x * w, 0.92f * h, w * 0.018f, paint)
        }
        if (spinning && isShown) postInvalidateDelayed(33L)
    }
}
