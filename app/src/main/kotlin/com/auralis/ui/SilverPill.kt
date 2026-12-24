package com.auralis

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.TextView

private const val SILVER_INK = 0xFF1C212A.toInt()

/** A brushed silver pill with a crown and a shine that passes now and then; the same in every theme and accent. */
@Suppress("ClickableViewAccessibility")
internal fun Context.silverPill(label: String, radius: Int = 18, onClick: () -> Unit): TextView =
    text(label, 13f, SILVER_INK, 780, 1).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0.03f
        setPadding(dp(14), 0, dp(16), 0)
        val crown = Crown().apply { setBounds(0, 0, dp(18), dp(14)) }
        setCompoundDrawables(crown, null, null, null)
        compoundDrawablePadding = dp(7)
        // Light falls from above: bright at the top, a soft band under the middle, lighter again at the foot.
        val silver = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFFFBFCFD.toInt(), 0xFFD9DDE3.toInt(), 0xFFB9BFC9.toInt(), 0xFFD3D7DE.toInt())).apply {
            cornerRadius = dpf(radius.toFloat())
            // The rim keeps its edge on the light theme too.
            setStroke(dp(1), 0xFF9AA1AD.toInt())
        }
        // A fine bright line just inside the rim, as light catches the edge of polished metal.
        val edge = GradientDrawable().apply {
            cornerRadius = dpf(radius - 1f)
            setStroke(dp(1), 0xB3FFFFFF.toInt())
        }
        val face = LayerDrawable(arrayOf(silver, edge)).apply { setLayerInset(1, dp(1), dp(1), dp(1), dp(1)) }
        pressable(face, radius, onClick)
        // It gives a little under the finger and springs back.
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false  // the tap itself is still the pill's click
        }
        foreground = Shine(dpf(34f), dpf(radius.toFloat()))
    }

/** Three points with a bead on each, standing on a band. */
private class Crown : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SILVER_INK }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        path.rewind()
        path.moveTo(w * 0.17f, h * 0.72f)
        path.lineTo(w * 0.08f, h * 0.27f)
        path.lineTo(w * 0.33f, h * 0.47f)
        path.lineTo(w * 0.50f, h * 0.14f)
        path.lineTo(w * 0.67f, h * 0.47f)
        path.lineTo(w * 0.92f, h * 0.27f)
        path.lineTo(w * 0.83f, h * 0.72f)
        path.close()
        canvas.drawPath(path, paint)
        val bead = w * 0.075f
        canvas.drawCircle(w * 0.08f, h * 0.24f, bead, paint)
        canvas.drawCircle(w * 0.50f, h * 0.11f, bead, paint)
        canvas.drawCircle(w * 0.92f, h * 0.24f, bead, paint)
        canvas.drawRoundRect(w * 0.17f, h * 0.82f, w * 0.83f, h, h * 0.09f, h * 0.09f, paint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A slanted band of light that crosses the pill, waits, and crosses again. It stays inside the rounded ends. */
private class Shine(private val band: Float, private val radius: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val move = Matrix()
    private val shader = LinearGradient(0f, 0f, band, band * 0.45f,
        intArrayOf(0x00FFFFFF, 0xE6FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
    private val start = SystemClock.uptimeMillis()
    private val next = Runnable { invalidateSelf() }

    init { paint.shader = shader }

    override fun onBoundsChange(bounds: Rect) = invalidateSelf()

    override fun draw(canvas: Canvas) {
        unscheduleSelf(next)
        val now = SystemClock.uptimeMillis()
        val t = (now - start) % EVERY
        if (t < SWEEP) {
            move.setTranslate(-band * 2 + (bounds.width() + band * 3) * t / SWEEP.toFloat(), 0f)
            shader.setLocalMatrix(move)
            canvas.drawRoundRect(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), radius, radius, paint)
            scheduleSelf(next, now + 16)
        } else scheduleSelf(next, now + (EVERY - t))
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val SWEEP = 900L
        const val EVERY = 3200L
    }
}
