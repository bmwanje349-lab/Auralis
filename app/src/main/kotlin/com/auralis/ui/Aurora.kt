package com.auralis

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import kotlin.math.*

/** Northern lights: three soft curtains of colour drifting over a night sky. */
internal class AuroraDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = intArrayOf(0x7022E6B0, 0x70805CFF, 0x50FF5CA8)
    private val tick = Runnable { invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        if (w <= 0f) return
        canvas.drawColor(0xFF060A1C.toInt())
        val t = SystemClock.uptimeMillis() / 4000.0
        for (i in 0..2) {
            val x = w * (0.5f + 0.45f * sin(t + i * 2.1).toFloat())
            val y = h * (0.12f + 0.3f * i + 0.07f * cos(t * 1.3 + i).toFloat())
            paint.shader = RadialGradient(x, y, w * 0.85f, colors[i], colors[i] and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, w * 0.85f, paint)
        }
        unscheduleSelf(tick); scheduleSelf(tick, SystemClock.uptimeMillis() + 66)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** Aurora's album frame: a round cover inside a turning halo, with three small moons. */
internal class OrbitView(context: Context) : ImageView(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val turn = Matrix()
    private var angle = 0f
    private var last = 0L
    var spinning = false
        set(v) { field = v; last = 0L; invalidate() }

    init {
        scaleType = ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setEmpty()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val p = (min(w, h) * 0.13f).toInt()
        setPadding(p, p, p, p)
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat(); val m = s / 2f
        val now = SystemClock.uptimeMillis()
        if (spinning && last != 0L) angle = (angle + (now - last) * 0.03f) % 360f
        last = now
        val ring = SweepGradient(m, m, intArrayOf(0xFF5CF2C4.toInt(), 0xFF9B7CFF.toInt(), 0xFFFF5CA8.toInt(), 0xFF5CF2C4.toInt()), null)
        turn.setRotate(angle, m, m); ring.setLocalMatrix(turn)
        paint.shader = ring; paint.style = Paint.Style.STROKE
        val breathe = if (spinning) sin(now / 420.0).toFloat() * s * 0.008f else 0f
        for ((width, alpha) in listOf(0.07f to 45, 0.035f to 90, 0.012f to 255)) {
            paint.strokeWidth = s * width; paint.alpha = alpha
            canvas.drawCircle(m, m, s * 0.4f + breathe, paint)
        }
        paint.alpha = 255; paint.style = Paint.Style.FILL
        for (i in 0..2) {
            val a = Math.toRadians((angle * (i + 1) + i * 120f).toDouble())
            canvas.drawCircle(m + cos(a).toFloat() * s * 0.465f, m + sin(a).toFloat() * s * 0.465f, s * (0.022f - i * 0.005f), paint)
        }
        canvas.save()
        clip.rewind(); clip.addCircle(m, m, s * 0.37f, Path.Direction.CW); canvas.clipPath(clip)
        super.onDraw(canvas)
        canvas.restore()
        if (spinning && isShown) postInvalidateDelayed(33L)
    }
}
