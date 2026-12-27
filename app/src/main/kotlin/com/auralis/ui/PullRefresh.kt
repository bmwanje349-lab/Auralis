package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Shader
import android.graphics.LinearGradient
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pull the page down from its top to scan again: a small round card with a turning arc comes down with the
 * finger and keeps turning until [finish] is called.
 */
internal class PullRefresh(context: Context) : FrameLayout(context) {
    /** Whether the page on show is at its top and may be pulled. */
    var canPull: () -> Boolean = { false }
    /** How far the pull has come, 0 to 1, so the page can make room for the circle. */
    var onPull: (Float) -> Unit = {}
    var onRefresh: () -> Unit = {}

    var refreshing = false
        private set

    private val density = resources.displayMetrics.density
    private val size = (44 * density).toInt()
    private val rest = 5 * density
    private val distance = 84 * density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private val circle = Circle(context)
    private var settling: ValueAnimator? = null
    private var progress = 0f
    private var armed = false
    private var dragging = false
    private var passed = false
    private var pointer = 0
    private var startX = 0f
    private var startY = 0f

    init {
        addView(circle, LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        circle.visibility = View.INVISIBLE
    }

    /** The circle stays above pages that are added later. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        circle.bringToFront()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0)
                startX = event.x
                startY = event.y
                dragging = false
                passed = false
                armed = !refreshing && canPull()
            }
            MotionEvent.ACTION_MOVE -> claim(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> armed = false
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            // Only reached when nothing underneath took the touch, as on an empty page.
            MotionEvent.ACTION_DOWN -> return armed
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) claim(event)
                val index = event.findPointerIndex(pointer)
                if (dragging && index >= 0) drag((event.getY(index) - startY) / 2f)
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (event.getPointerId(event.actionIndex) == pointer) release(false)
            MotionEvent.ACTION_UP -> release(true)
            MotionEvent.ACTION_CANCEL -> release(false)
        }
        return armed || dragging
    }

    private fun claim(event: MotionEvent) {
        val index = event.findPointerIndex(pointer)
        if (!armed || index < 0) return
        val down = event.getY(index) - startY
        if (down <= slop || down <= abs(event.getX(index) - startX) * 1.5f || !canPull()) return
        dragging = true
        startY = event.getY(index)
        settling?.cancel()
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun drag(pulled: Float) {
        show((pulled / distance).coerceIn(0f, 1.25f))
        if (progress >= 1f && !passed) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        passed = progress >= 1f
    }

    private fun show(value: Float) {
        progress = value
        val near = value.coerceAtMost(1f)
        circle.visibility = if (value > 0f) View.VISIBLE else View.INVISIBLE
        circle.alpha = (near * 1.6f).coerceAtMost(1f)
        circle.scaleX = 0.6f + 0.4f * near
        circle.scaleY = circle.scaleX
        circle.translationY = -size + (size + rest) * near + (value - near) * 40 * density
        circle.pulled(value)
        onPull(near)
    }

    private fun release(lifted: Boolean) {
        if (!dragging) return
        dragging = false
        armed = false
        if (lifted && progress >= 1f) {
            refreshing = true
            settle(1f)
            circle.turn()
            onRefresh()
        } else settle(0f)
    }

    private fun settle(to: Float) {
        settling?.cancel()
        settling = ValueAnimator.ofFloat(progress, to).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { show(it.animatedValue as Float) }
            start()
        }
    }

    /** Shrinks the circle away, then runs [done]. */
    fun finish(done: () -> Unit) {
        if (!refreshing) return
        settling?.cancel()
        circle.animate().alpha(0f).scaleX(0.2f).scaleY(0.2f).setDuration(200).withEndAction {
            circle.stop()
            circle.visibility = View.INVISIBLE
            progress = 0f
            refreshing = false
            done()
        }.start()
    }

    private inner class Circle(context: Context) : View(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3 * density
            strokeCap = Paint.Cap.ROUND
            color = Theme.c.accent
        }
        private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.c.accent }
        private val arc = RectF()
        private val tip = Path()
        private var start = -90f
        private var sweep = 0f
        private var pointed = true
        private var turning: ValueAnimator? = null

        init {
            // Cassette: the arrow is polished metal like the other marks.
            if (Theme.tape) {
                val chrome = LinearGradient(0f, 10 * density, 0f, 32 * density,
                    intArrayOf(Color.WHITE, 0xFFAAB1BC.toInt(), 0xFF6D747F.toInt(), 0xFFF2F5F9.toInt()),
                    floatArrayOf(0f, 0.45f, 0.58f, 1f), Shader.TileMode.CLAMP)
                line.shader = chrome
                head.shader = chrome
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Theme.c.raised)
            }
            elevation = 6 * density
        }

        fun pulled(value: Float) {
            if (turning != null) return
            pointed = true
            start = -90f + value * 220f
            sweep = value.coerceAtMost(1f) * 290f
            invalidate()
        }

        fun turn() {
            stop()
            pointed = false
            val from = start
            turning = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    start = from + t * 360f
                    // The arc stretches and draws back once a turn.
                    sweep = 40f + 230f * sin(t * Math.PI).toFloat()
                    invalidate()
                }
                start()
            }
        }

        fun stop() {
            turning?.cancel()
            turning = null
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val inset = width * 0.28f
            arc.set(inset, inset, width - inset, height - inset)
            canvas.drawArc(arc, start, sweep, false, line)
            if (!pointed || sweep < 40f) return
            canvas.save()
            canvas.rotate(start + sweep, width / 2f, height / 2f)
            val x = arc.right
            val y = height / 2f
            val w = 4.5f * density
            tip.reset()
            tip.moveTo(x - w, y)
            tip.lineTo(x + w, y)
            tip.lineTo(x, y + w * 1.3f)
            tip.close()
            canvas.drawPath(tip, head)
            canvas.restore()
        }
    }
}
