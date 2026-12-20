package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Bundle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** On/off switch. */
internal class ToggleView(context: Context, initial: Boolean, private val onChange: (Boolean) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var position = if (initial) 1f else 0f
    private var animator: ValueAnimator? = null
    var checked = initial
        private set

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { set(!checked); onChange(checked) }
    }

    fun set(value: Boolean) {
        if (value == checked) return
        checked = value
        animator?.cancel()
        animator = ValueAnimator.ofFloat(position, if (value) 1f else 0f).apply {
            duration = 160
            addUpdateListener { position = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(52), dp(36))

    override fun onDraw(canvas: Canvas) {
        val top = height / 2f - dpf(15f)
        paint.color = blend(Theme.c.line, Theme.c.accent, position)
        canvas.drawRoundRect(0f, top, width.toFloat(), top + dpf(30f), dpf(15f), dpf(15f), paint)
        paint.color = blend(Theme.c.muted, Theme.c.onAccent, position)
        val x = dpf(15f) + (width - dpf(30f)) * position
        canvas.drawCircle(x, height / 2f, dpf(9f) + dpf(2f) * position, paint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = checked
        info.className = "android.widget.Switch"
    }
}

/** Horizontal slider over whole numbers. With a range around zero it fills from the middle. */
internal class SliderView(
    context: Context, private val min: Int, private val max: Int, initial: Int,
    private val onChange: (Int) -> Unit, private val onDone: () -> Unit = {}
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var dragging = false

    /** True while a finger is on the slider, so that something else moving the value does not fight it. */
    var touching = false
        private set
    var value = initial.coerceIn(min, max)
        set(v) { field = v.coerceIn(min, max); invalidate() }

    /** Values that get a tick on the track and start a new stretch of it. Only used together with [zoneColor]. */
    var zoneEdges: IntArray = IntArray(0)
        set(v) { field = v; invalidate() }

    /**
     * The colour of the stretch that ends at a value. When set, the filled part of the track is drawn stretch by
     * stretch, each in its own colour, and the knob takes the colour of where it is. Only for ranges from zero up.
     */
    var zoneColor: ((Int) -> Int)? = null
        set(v) { field = v; invalidate() }

    init { isFocusable = true }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(40))

    private fun xOf(v: Int): Float {
        val pad = dpf(11f)
        return pad + (width - pad * 2) * (v - min) / (max - min).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val track = dpf(5f)
        paint.color = Theme.c.line
        canvas.drawRoundRect(xOf(min) - track / 2, y - track / 2, xOf(max) + track / 2, y + track / 2, track, track, paint)
        paint.color = if (isEnabled) Theme.c.accent else Theme.c.muted
        val origin = if (min < 0 && max > 0) xOf(0) else xOf(min)
        val x = xOf(value)
        val zones = zoneColor
        if (zones != null) {
            fun colorOf(v: Int) = if (isEnabled) zones(v) else Theme.c.muted
            if (value > min) {
                // Each stretch is coloured by where it ends, so 100 to 150 is orange and 150 and up is red.
                val stops = zoneEdges.filter { it > min && it < value }.sorted() + value
                var from = min
                paint.color = colorOf(stops[0])
                canvas.drawCircle(xOf(min), y, track / 2, paint)
                for (to in stops) {
                    paint.color = colorOf(to)
                    canvas.drawRect(xOf(from), y - track / 2, xOf(to), y + track / 2, paint)
                    from = to
                }
            }
            paint.color = Theme.c.muted
            for (edge in zoneEdges) if (edge > min && edge < max) {
                canvas.drawRect(xOf(edge) - dpf(1f), y - dpf(8f), xOf(edge) + dpf(1f), y + dpf(8f), paint)
            }
            paint.color = colorOf(value)
        } else {
            canvas.drawRoundRect(minOf(origin, x) - track / 2, y - track / 2, maxOf(origin, x) + track / 2, y + track / 2, track, track, paint)
        }
        if (min < 0 && max > 0) {
            paint.color = Theme.c.muted
            canvas.drawCircle(origin, y, dpf(2.5f), paint)
            paint.color = if (isEnabled) Theme.c.accent else Theme.c.muted
        }
        canvas.drawCircle(x, y, if (dragging) dpf(11f) else dpf(9f), paint)
    }

    private fun move(x: Float) {
        val pad = dpf(11f)
        var v = (min + (x - pad) / (width - pad * 2) * (max - min)).roundToInt().coerceIn(min, max)
        if (min < 0 && max > 0 && abs(v) <= (max - min) / 40) v = 0
        if (v != value) {
            value = v
            onChange(v)
        }
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; touching = true }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop / 2) {
                    dragging = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) move(e.x)
            }
            MotionEvent.ACTION_UP -> { move(e.x); dragging = false; touching = false; invalidate(); onDone() }
            MotionEvent.ACTION_CANCEL -> { val was = dragging; dragging = false; touching = false; invalidate(); if (was) onDone() }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val step = ((max - min) / 20).coerceAtLeast(1)
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            value += if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) step else -step
            onChange(value)
            onDone()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }
}

/** A rotary dial: turn it, or drag up and down. */
internal class KnobView(
    context: Context, private val min: Int, private val max: Int, initial: Int, private val label: String,
    private val format: (Int) -> String, private val onChange: (Int) -> Unit, private val onDone: () -> Unit = {}
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()
    private var lastY = 0f
    private var lastAngle = 0f
    private var carry = 0f
    var value = initial.coerceIn(min, max)
        set(v) { field = v.coerceIn(min, max); contentDescription = "$label ${format(field)}"; invalidate() }
    var active = true
        set(v) { field = v; invalidate() }

    init {
        isFocusable = true
        contentDescription = "$label ${format(value)}"
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w).coerceAtMost(dp(150)).coerceAtLeast(dp(96))
        setMeasuredDimension(width, (width * 0.98f).toInt() + dp(22))
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = width / 2f
        val r = width / 2f - dpf(10f)
        val fraction = (value - min) / (max - min).toFloat()
        val accent = if (active) Theme.c.accent else Theme.c.muted
        arc.set(cx - r, cy - r, cx + r, cy + r)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dpf(6f)
        paint.color = Theme.c.line
        canvas.drawArc(arc, 135f, 270f, false, paint)
        paint.color = accent
        if (min < 0 && max > 0) {
            val zero = 135f + 270f * (-min) / (max - min).toFloat()
            val end = 135f + 270f * fraction
            canvas.drawArc(arc, minOf(zero, end), abs(end - zero).coerceAtLeast(0.5f), false, paint)
        } else if (fraction > 0f) canvas.drawArc(arc, 135f, 270f * fraction, false, paint)
        paint.style = Paint.Style.FILL
        paint.color = Theme.c.raised
        canvas.drawCircle(cx, cy, r - dpf(11f), paint)
        val angle = (135.0 + 270.0 * fraction) * PI / 180.0
        paint.color = accent
        canvas.drawCircle(cx + cos(angle).toFloat() * (r - dpf(20f)), cy + sin(angle).toFloat() * (r - dpf(20f)), dpf(3.5f), paint)
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Theme.font(760)
        paint.textSize = width * 0.15f
        paint.color = if (active) Theme.c.text else Theme.c.muted
        canvas.drawText(format(value), cx, cy + paint.textSize * 0.36f, paint)
        paint.typeface = Theme.font(600)
        paint.textSize = dpf(13f) * resources.configuration.fontScale.coerceAtMost(1.15f)
        canvas.drawText(label, cx, height - dpf(5f), paint)
    }

    private fun angleOf(e: MotionEvent) = (atan2(e.y - width / 2f, e.x - width / 2f) * 180f / PI.toFloat())

    private fun nudge(degreesOrPixels: Float, range: Float) {
        carry += degreesOrPixels / range * (max - min)
        val whole = carry.toInt()
        if (whole != 0) {
            carry -= whole
            val next = (value + whole).coerceIn(min, max)
            if (next != value) {
                value = next
                onChange(next)
            }
        }
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hypot(e.x - width / 2f, e.y - width / 2f) > width / 2f) return false
                parent.requestDisallowInterceptTouchEvent(true)
                lastY = e.y
                lastAngle = angleOf(e)
                carry = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                val angle = angleOf(e)
                var turn = angle - lastAngle
                if (turn > 180f) turn -= 360f
                if (turn < -180f) turn += 360f
                val lift = lastY - e.y
                val onRim = hypot(e.x - width / 2f, e.y - width / 2f) > width * 0.27f
                if (onRim && abs(turn) > 0.2f) nudge(turn, 270f) else nudge(lift, dpf(200f))
                lastAngle = angle
                lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onDone()
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val step = ((max - min) / 20).coerceAtLeast(1)
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            value += if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) step else -step
            onChange(value)
            onDone()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }
}
