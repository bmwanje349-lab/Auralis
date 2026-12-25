package com.auralis

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import kotlin.math.abs

/**
 * A sideways swipe across the Library goes to the pill beside the one on show: to the left for the next one, to
 * the right for the one before. A swipe that starts on something that itself moves sideways (a strip of covers or chips, a slider,
 * a knob, the equalizer) stays with it.
 */
internal class PageSwipe(context: Context) : FrameLayout(context) {
    var canSwipe: () -> Boolean = { false }
    /** 1 for the next pill, -1 for the one before. */
    var onSwipe: (Int) -> Unit = {}
    /** How far the finger has pulled the page, in pixels, while the swipe is going on. */
    var onDrag: (Float) -> Unit = {}
    /** The swipe was let go without going anywhere. */
    var onSettle: () -> Unit = {}

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 2
    private var armed = false
    private var dragging = false
    private var startX = 0f
    private var startY = 0f

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                dragging = false
                armed = canSwipe() && !taken(this, event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> armed = false
            MotionEvent.ACTION_MOVE -> claim(event)
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            // Only reached when nothing underneath took the touch, as on an empty part of a page.
            MotionEvent.ACTION_DOWN -> return armed
            MotionEvent.ACTION_POINTER_DOWN -> { if (dragging) onSettle(); armed = false; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                claim(event)
                if (dragging) onDrag(event.x - startX)
            }
            MotionEvent.ACTION_UP -> {
                val moved = event.x - startX
                // The same rules as the mini player: a long drag, or a short quick flick.
                val sideways = abs(moved) > abs(event.y - startY)
                val flick = event.eventTime - event.downTime < 250L && abs(moved) > 36 * density
                if (dragging) {
                    if (sideways && (flick || abs(moved) > width * 0.22f)) onSwipe(if (moved < 0) 1 else -1) else onSettle()
                }
                armed = false
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> { if (dragging) onSettle(); armed = false; dragging = false }
        }
        return armed || dragging
    }

    private fun claim(event: MotionEvent) {
        if (!armed || dragging) return
        val across = abs(event.x - startX)
        val down = abs(event.y - startY)
        // Once it is clearly a scroll, it stays one.
        if (down > slop && down > across) armed = false
        else if (across > slop && across > down * 2f) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    /** Whether the view under the finger needs sideways movement for itself. */
    private fun taken(group: ViewGroup, x: Float, y: Float): Boolean {
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val cx = x + group.scrollX - child.left - child.translationX
            val cy = y + group.scrollY - child.top - child.translationY
            if (cx < 0 || cy < 0 || cx >= child.width || cy >= child.height) continue
            if (child is SliderView || child is KnobView || child is EqView) return true
            if (child is HorizontalScrollView && (child.canScrollHorizontally(1) || child.canScrollHorizontally(-1))) return true
            if (child is ViewGroup && taken(child, cx, cy)) return true
        }
        return false
    }
}
