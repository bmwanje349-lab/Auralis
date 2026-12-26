package com.auralis

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ten faders joined by the curve they make. Drag a dot up or down, or tap a band to move its dot there. */
internal class EqView(
    context: Context,
    private val onChange: (band: Int, gainDb: Float) -> Unit,
    private val onDone: () -> Unit
) : View(context) {
    private val RAISED_RED = 0xFFE53935.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    private val fill = Path()
    private var gains = FloatArray(SoundPresets.BAND_COUNT)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var moved = false
    private var grabbed = -1
    private var tapBand = -1
    private var grabOffset = 0f
    private var touched = -1
    private var lastTapAt = 0L
    private var lastTapBand = -1
    var active = true
        set(v) { field = v; invalidate() }

    fun setGains(values: FloatArray) {
        gains = values.copyOf()
        contentDescription = "Equalizer. " + SoundPresets.BAND_LABELS.indices.joinToString {
            "${SoundPresets.BAND_LABELS[it]} hertz ${gains[it].roundToInt()} decibels"
        }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(290))

    private val topPad get() = dpf(36f)
    private val bottomPad get() = dpf(30f)
    private fun x(i: Int) = width / SoundPresets.BAND_COUNT.toFloat() * (i + 0.5f)
    private fun y(db: Float) = topPad + (height - topPad - bottomPad) * (0.5f - db / (SoundPresets.MAX_GAIN_DB * 2f))

    /** A smooth curve through every dot. It never swings past a dot, so line and dots cannot come apart. */
    private fun traceCurve() {
        val last = gains.size - 1
        val rise = FloatArray(last) { y(gains[it + 1]) - y(gains[it]) }
        val slope = FloatArray(gains.size) { i ->
            when {
                i == 0 -> rise[0]
                i == last -> rise[last - 1]
                rise[i - 1] * rise[i] <= 0f -> 0f
                else -> 2f * rise[i - 1] * rise[i] / (rise[i - 1] + rise[i])
            }
        }
        line.reset()
        line.moveTo(x(0), y(gains[0]))
        val third = (x(1) - x(0)) / 3f
        for (i in 0 until last) {
            line.cubicTo(x(i) + third, y(gains[i]) + slope[i] / 3f,
                x(i + 1) - third, y(gains[i + 1]) - slope[i + 1] / 3f,
                x(i + 1), y(gains[i + 1]))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val accent = if (active) Theme.c.accent else Theme.c.muted
        val accent2 = if (active) Theme.c.accent2 else Theme.c.muted
        val top = y(SoundPresets.MAX_GAIN_DB)
        val bottom = y(-SoundPresets.MAX_GAIN_DB)
        val zero = y(0f)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND

        // Quiet tracks and a single zero line behind everything.
        paint.color = Theme.c.line
        paint.strokeWidth = dpf(3f)
        for (i in gains.indices) canvas.drawLine(x(i), top, x(i), bottom, paint)
        paint.strokeWidth = dpf(1f)
        canvas.drawLine(x(0), zero, x(gains.size - 1), zero, paint)

        traceCurve()
        // The glow sits between the curve and zero, so boosts and cuts read the same way.
        fill.set(line)
        fill.lineTo(x(gains.size - 1), zero)
        fill.lineTo(x(0), zero)
        fill.close()
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(0f, top, 0f, bottom,
            intArrayOf(alpha(accent, 70), alpha(accent, 6), alpha(accent, 70)), null, Shader.TileMode.CLAMP)
        canvas.drawPath(fill, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(2.5f)
        paint.shader = LinearGradient(x(0), 0f, x(gains.size - 1), 0f, accent, accent2, Shader.TileMode.CLAMP)
        canvas.drawPath(line, paint)
        paint.shader = null

        paint.textAlign = Paint.Align.CENTER
        paint.textSize = dpf(11f)
        for (i in gains.indices) {
            val held = i == touched
            val cy = y(gains[i])
            // A band moved off zero, up or down, turns red; back at zero the dot is hollow as before.
            val raised = active && gains[i] != 0f
            val dot = if (raised) RAISED_RED else accent
            paint.style = Paint.Style.FILL
            if (held) {
                paint.color = alpha(dot, 45)
                canvas.drawCircle(x(i), cy, dpf(17f), paint)
            }
            paint.color = if (held || raised) dot else Theme.c.surface
            canvas.drawCircle(x(i), cy, dpf(if (held) 9f else 7.5f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.5f)
            paint.color = dot
            canvas.drawCircle(x(i), cy, dpf(if (held) 9f else 7.5f), paint)

            paint.style = Paint.Style.FILL
            val value = gains[i].roundToInt()
            paint.typeface = Theme.font(if (value != 0 || held) 700 else 500)
            paint.color = if (value != 0 || held) Theme.c.text else Theme.c.muted
            canvas.drawText(if (value > 0) "+$value" else "$value", x(i), dpf(13f), paint)
            paint.typeface = Theme.font(600)
            paint.color = if (held) accent else Theme.c.muted
            canvas.drawText(SoundPresets.BAND_LABELS[i], x(i), height - dpf(8f), paint)
        }
    }

    private fun bandAt(px: Float) = (px / width * SoundPresets.BAND_COUNT).toInt().coerceIn(0, SoundPresets.BAND_COUNT - 1)

    /** The band whose dot is under the finger, or -1 when it is not on a dot. */
    private fun dotAt(px: Float, py: Float): Int {
        val band = bandAt(px)
        return if (abs(py - y(gains[band])) <= dpf(26f)) band else -1
    }

    private fun set(band: Int, db: Float) {
        if (gains[band] != db) {
            gains[band] = db
            onChange(band, db)
        }
        invalidate()
    }

    private fun apply(band: Int, py: Float) {
        val fraction = ((py - topPad) / (height - topPad - bottomPad)).coerceIn(0f, 1f)
        var db = ((0.5f - fraction) * SoundPresets.MAX_GAIN_DB * 2f * 2f).roundToInt() / 2f
        if (abs(db) < 0.8f) db = 0f
        touched = band
        set(band, db)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
                moved = false
                grabbed = dotAt(e.x, e.y)
                touched = grabbed
                // Off a dot but on a band's track, a tap moves that band's dot to the finger.
                tapBand = if (grabbed < 0 && e.y >= topPad - dpf(12f) && e.y <= height - bottomPad + dpf(12f)) bandAt(e.x) else -1
                // Off the dots the page keeps the gesture, so scrolling past does not change the sound.
                if (grabbed >= 0) parent.requestDisallowInterceptTouchEvent(true)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(e.x - downX)
                val dy = abs(e.y - downY)
                if (dx > slop || dy > slop) moved = true
                if (grabbed < 0) return true
                if (!dragging && dy > slop * 1.5f) {
                    dragging = true
                    // The dot moves from where it is rather than jumping to the finger.
                    grabOffset = y(gains[grabbed]) - e.y
                }
                // Only up and down changes a band; moving sideways does nothing.
                if (dragging) apply(grabbed, e.y + grabOffset)
            }
            MotionEvent.ACTION_UP -> {
                if (grabbed < 0 && tapBand >= 0 && !moved) apply(tapBand, e.y)
                tapBand = -1
                // Tapping a dot itself changes nothing. A double tap on a dot puts that band back to zero.
                if (grabbed >= 0 && !moved) {
                    if (grabbed == lastTapBand && e.eventTime - lastTapAt < 320) {
                        set(grabbed, 0f)
                        lastTapBand = -1
                    } else {
                        lastTapBand = grabbed
                        lastTapAt = e.eventTime
                    }
                }
                touched = -1
                invalidate()
                onDone()
            }
            MotionEvent.ACTION_CANCEL -> { touched = -1; invalidate(); onDone() }
        }
        return true
    }
}
