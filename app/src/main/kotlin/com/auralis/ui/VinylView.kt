package com.auralis

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import kotlin.math.min

/** Aurum's album frame: the cover is the label of a spinning record in a brass ring, with a tonearm. */
internal class VinylView(context: Context) : ImageView(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private var angle = 0f
    private var last = 0L
    var spinning = false
        set(v) { field = v; last = 0L; invalidate() }

    init {
        scaleType = ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val p = (min(w, h) * 0.2f).toInt()
        setPadding(p, p, p, p)
    }

    private fun ring(c: Canvas, x: Float, y: Float, r: Float, color: Int, stroke: Float = 0f) {
        paint.shader = null; paint.color = color
        paint.style = if (stroke > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = stroke
        c.drawCircle(x, y, r, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val m = s / 2f
        val now = SystemClock.uptimeMillis()
        if (spinning && last != 0L) angle = (angle + (now - last) * 0.036f) % 360f
        last = now
        ring(canvas, m, m, m, 0xFF090807.toInt())
        for (i in 0 until 18) ring(canvas, m, m, s * (0.31f + i * 0.0095f), if (i % 6 == 0) 0x30FFFFFF else 0x14FFFFFF, s * 0.0018f)
        paint.style = Paint.Style.FILL; paint.color = Color.WHITE
        paint.shader = SweepGradient(m, m, intArrayOf(0, 0x26FFFFFF, 0, 0, 0x26FFFFFF, 0, 0), floatArrayOf(0f, 0.1f, 0.2f, 0.5f, 0.6f, 0.7f, 1f))
        canvas.drawCircle(m, m, m, paint)
        canvas.save()
        canvas.rotate(angle, m, m)
        clip.rewind(); clip.addCircle(m, m, s * 0.3f, Path.Direction.CW)
        canvas.clipPath(clip)
        super.onDraw(canvas)
        canvas.restore()
        ring(canvas, m, m, s * 0.303f, 0xFFE2B65C.toInt(), s * 0.008f)
        ring(canvas, m, m, s * 0.493f, 0xFFA8742A.toInt(), s * 0.014f)
        ring(canvas, m, m, s * 0.022f, 0xFFE2B65C.toInt())
        ring(canvas, m, m, s * 0.008f, 0xFF090807.toInt())
        // Tonearm: rests off the record when paused.
        canvas.save()
        canvas.rotate(if (spinning) 14f else -6f, s * 0.9f, s * 0.1f)
        paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xFFD9D2C3.toInt(); paint.strokeWidth = s * 0.016f
        canvas.drawLine(s * 0.9f, s * 0.1f, s * 0.9f, s * 0.42f, paint)
        canvas.drawLine(s * 0.9f, s * 0.42f, s * 0.83f, s * 0.53f, paint)
        paint.color = 0xFFE2B65C.toInt(); paint.strokeWidth = s * 0.042f
        canvas.drawLine(s * 0.83f, s * 0.53f, s * 0.805f, s * 0.57f, paint)
        canvas.restore()
        ring(canvas, s * 0.9f, s * 0.1f, s * 0.05f, 0xFF6B5630.toInt())
        ring(canvas, s * 0.9f, s * 0.1f, s * 0.028f, 0xFFE2B65C.toInt())
        if (spinning && isShown) postInvalidateDelayed(33L)
    }
}
