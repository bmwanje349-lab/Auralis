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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val CURVE_RATE = 48_000
    // Working the filters out is done only when a slider has moved, not on every frame.
    private var fittedFor = FloatArray(0)
    private var fitted = DoubleArray(0)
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

    private val topPad get() = dpf(28f)
    private val bottomPad get() = dpf(30f)
    private fun x(i: Int) = width / SoundPresets.BAND_COUNT.toFloat() * (i + 0.5f)
    private fun y(db: Float) = topPad + (height - topPad - bottomPad) * (0.5f - db / (SoundPresets.MAX_GAIN_DB * 2f))

    override fun onDraw(canvas: Canvas) {
        val accent = if (active) Theme.c.accent else Theme.c.muted
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dpf(1f)
        paint.color = Theme.c.line
        canvas.drawLine(0f, y(0f), width.toFloat(), y(0f), paint)
        paint.strokeWidth = dpf(5f)
        for (i in gains.indices) canvas.drawLine(x(i), y(SoundPresets.MAX_GAIN_DB), x(i), y(-SoundPresets.MAX_GAIN_DB), paint)

        line.reset()
        // What the filters really do, not a line drawn from dot to dot.
        if (!gains.contentEquals(fittedFor)) {
            fitted = GraphicEq.fit(gains, CURVE_RATE)
            fittedFor = gains.copyOf()
        }
        val pieces = (SoundPresets.BAND_COUNT - 1) * 8
        for (n in 0..pieces) {
            val position = n / 8.0
            val db = GraphicEq.responseDb(fitted, GraphicEq.frequencyAt(position), CURVE_RATE).toFloat()
                .coerceIn(-SoundPresets.MAX_GAIN_DB, SoundPresets.MAX_GAIN_DB)
            val across = x(0) + (x(1) - x(0)) * position.toFloat()
            if (n == 0) line.moveTo(0f, y(db))
            line.lineTo(across, y(db))
            if (n == pieces) line.lineTo(width.toFloat(), y(db))
        }
        fill.set(line)
        fill.lineTo(width.toFloat(), height - bottomPad)
        fill.lineTo(0f, height - bottomPad)
        fill.close()
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(0f, topPad, 0f, height - bottomPad, alpha(accent, 80), alpha(accent, 0), Shader.TileMode.CLAMP)
        canvas.drawPath(fill, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(2.5f)
        paint.color = accent
        canvas.drawPath(line, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        for (i in gains.indices) {
            val big = i == touched
            paint.color = Theme.c.bg
            canvas.drawCircle(x(i), y(gains[i]), dpf(if (big) 13f else 10f), paint)
            paint.color = accent
            canvas.drawCircle(x(i), y(gains[i]), dpf(if (big) 9.5f else 7f), paint)
            paint.typeface = Theme.font(600)
            paint.textSize = dpf(12f)
            paint.color = Theme.c.muted
            canvas.drawText(SoundPresets.BAND_LABELS[i], x(i), height - dpf(9f), paint)
            val v = gains[i].roundToInt()
            paint.color = if (big) Theme.c.text else Theme.c.muted
            canvas.drawText(if (v > 0) "+$v" else "$v", x(i), dpf(13f), paint)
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
