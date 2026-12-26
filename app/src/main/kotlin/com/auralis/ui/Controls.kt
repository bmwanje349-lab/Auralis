package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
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

    /** The colour at each value. When set, the slider is drawn as one solid pill. Only for ranges from zero up. */
    var blendColor: ((Int) -> Int)? = null
        set(v) { field = v; shader = null; requestLayout(); invalidate() }
    private var shader: LinearGradient? = null
    private var shaderWidth = 0
    private val outline = Path()

    /** One pill: it fills with colours that blend along it, with a small grip at the end and a notch at 100. */
    private fun drawBlend(canvas: Canvas, color: (Int) -> Int) {
        val half = dpf(22f)
        val y = height / 2f
        val x = xOf(value)
        outline.reset()
        outline.addRoundRect(0f, y - half, width.toFloat(), y + half, dpf(16f), dpf(16f), Path.Direction.CW)
        canvas.save()
        canvas.clipPath(outline)
        // The colours lie along the bar and melt into one another: faint ahead of the level, full up to it.
        if (shader == null || shaderWidth != width) {
            // Yellow sits between green and orange so that the blend stays bright instead of turning muddy.
            shader = LinearGradient(0f, 0f, width.toFloat(), 0f,
                intArrayOf(color(min), color(75), 0xFFFFD60A.toInt(), color(125), color(175), color(max)),
                floatArrayOf(0f, 0.30f, 0.50f, 0.66f, 0.88f, 1f), Shader.TileMode.CLAMP)
            shaderWidth = width
        }
        paint.shader = shader
        paint.color = -1
        paint.alpha = 46
        canvas.drawRect(0f, y - half, width.toFloat(), y + half, paint)
        paint.alpha = if (isEnabled) 255 else 90
        canvas.drawRect(0f, y - half, x, y + half, paint)
        paint.shader = null
        canvas.restore()
        if (max > 100) {
            val mark = xOf(100)
            paint.color = if (mark < x) 0x66FFFFFF else Theme.c.muted
            canvas.drawRoundRect(mark - dpf(1f), y - dpf(6f), mark + dpf(1f), y + dpf(6f), dpf(1f), dpf(1f), paint)
        }
        val grip = (x - dpf(10f)).coerceAtLeast(dpf(10f))
        val tall = dpf(if (dragging) 13f else 10f)
        paint.color = if (x >= dpf(16f)) -1 else Theme.c.muted
        canvas.drawRoundRect(grip - dpf(2f), y - tall, grip + dpf(2f), y + tall, dpf(2f), dpf(2f), paint)
    }

    init { isFocusable = true }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(if (blendColor != null) 48 else 40))

    private fun xOf(v: Int): Float {
        val pad = dpf(if (blendColor != null) 0f else 11f)
        return pad + (width - pad * 2) * (v - min) / (max - min).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        blendColor?.let {
            drawBlend(canvas, it)
            return
        }
        val y = height / 2f
        val track = dpf(5f)
        paint.color = Theme.c.line
        canvas.drawRoundRect(xOf(min) - track / 2, y - track / 2, xOf(max) + track / 2, y + track / 2, track, track, paint)
        paint.color = if (isEnabled) Theme.c.accent else Theme.c.muted
        val origin = if (min < 0 && max > 0) xOf(0) else xOf(min)
        val x = xOf(value)
        canvas.drawRoundRect(minOf(origin, x) - track / 2, y - track / 2, maxOf(origin, x) + track / 2, y + track / 2, track, track, paint)
        if (min < 0 && max > 0) {
            paint.color = Theme.c.muted
            canvas.drawCircle(origin, y, dpf(2.5f), paint)
            paint.color = if (isEnabled) Theme.c.accent else Theme.c.muted
        }
        canvas.drawCircle(x, y, if (dragging) dpf(11f) else dpf(9f), paint)
    }

    private fun move(x: Float) {
        val pad = dpf(if (blendColor != null) 0f else 11f)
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
    /** The strip at the top that holds the label; the dial sits under it. */
    private val labelHeight get() = if (labelOnTop) dpf(22f) else 0f
    var labelOnTop = false
        set(v) { field = v; invalidate() }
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
        val cy = labelHeight + width / 2f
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
        canvas.drawText(label, cx, if (labelOnTop) dpf(14f) else height - dpf(5f), paint)
    }

    private fun angleOf(e: MotionEvent) = (atan2(e.y - labelHeight - width / 2f, e.x - width / 2f) * 180f / PI.toFloat())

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
                if (hypot(e.x - width / 2f, e.y - labelHeight - width / 2f) > width / 2f) return false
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
                val onRim = hypot(e.x - width / 2f, e.y - labelHeight - width / 2f) > width * 0.27f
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
