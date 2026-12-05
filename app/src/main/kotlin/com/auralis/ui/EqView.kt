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

/** Ten faders joined by the curve they make. Drag one, or sweep across to draw a shape. */
internal class EqView(
    context: Context,
    private val onChange: (band: Int, gainDb: Float) -> Unit,
    private val onDone: () -> Unit
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    private val fill = Path()
    private var gains = FloatArray(SoundPresets.BAND_COUNT)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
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

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(250))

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
        paint.strokeWidth = dpf(4f)
        for (i in gains.indices) canvas.drawLine(x(i), y(SoundPresets.MAX_GAIN_DB), x(i), y(-SoundPresets.MAX_GAIN_DB), paint)

        line.reset()
        line.moveTo(0f, y(gains[0]))
        line.lineTo(x(0), y(gains[0]))
        for (i in 1 until gains.size) {
            val mid = (x(i - 1) + x(i)) / 2f
            line.cubicTo(mid, y(gains[i - 1]), mid, y(gains[i]), x(i), y(gains[i]))
        }
        line.lineTo(width.toFloat(), y(gains[gains.size - 1]))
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
            canvas.drawCircle(x(i), y(gains[i]), dpf(if (big) 11f else 8.5f), paint)
            paint.color = accent
            canvas.drawCircle(x(i), y(gains[i]), dpf(if (big) 8f else 5.5f), paint)
            paint.typeface = Theme.font(600)
            paint.textSize = dpf(11f)
            paint.color = Theme.c.muted
            canvas.drawText(SoundPresets.BAND_LABELS[i], x(i), height - dpf(9f), paint)
            val v = gains[i].roundToInt()
            paint.color = if (big) Theme.c.text else Theme.c.muted
            canvas.drawText(if (v > 0) "+$v" else "$v", x(i), dpf(13f), paint)
        }
    }

    private fun bandAt(px: Float) = (px / width * SoundPresets.BAND_COUNT).toInt().coerceIn(0, SoundPresets.BAND_COUNT - 1)

    private fun apply(px: Float, py: Float) {
        val band = bandAt(px)
        val fraction = ((py - topPad) / (height - topPad - bottomPad)).coerceIn(0f, 1f)
        var db = ((0.5f - fraction) * SoundPresets.MAX_GAIN_DB * 2f * 2f).roundToInt() / 2f
        if (abs(db) < 0.8f) db = 0f
        touched = band
        if (gains[band] != db) {
            gains[band] = db
            onChange(band, db)
        }
        invalidate()
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
                touched = bandAt(e.x)
                parent.requestDisallowInterceptTouchEvent(true)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) dragging = true
                if (dragging) apply(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    val band = bandAt(e.x)
                    // Double tap puts a band back to zero.
                    if (band == lastTapBand && e.eventTime - lastTapAt < 320) {
                        gains[band] = 0f
                        onChange(band, 0f)
                        lastTapBand = -1
                    } else {
                        apply(e.x, e.y)
                        lastTapBand = band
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
