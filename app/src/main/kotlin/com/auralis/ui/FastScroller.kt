package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.AbsListView
import android.widget.GridView
import android.widget.ListView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The capital letter a name is filed under; digits, symbols and the like go under "#". */
internal fun indexLetter(name: String): String {
    val first = name.trim().firstOrNull() ?: return "#"
    if (first in 'a'..'z') return first.uppercaseChar().toString()
    if (first in 'A'..'Z') return first.toString()
    // Accents are dropped for the bubble, so "Edith" and "Édith" both read as E.
    val plain = java.text.Normalizer.normalize(first.toString(), java.text.Normalizer.Form.NFD).firstOrNull() ?: first
    return if (plain.isLetter()) plain.uppercaseChar().toString() else "#"
}

/**
 * What a name is put in order by, so that the order and [indexLetter] always agree: accents and case are ignored,
 * and names that start with a digit or a symbol come before every letter (after every letter when the order is
 * reversed). Every name that [indexLetter] files under one letter therefore sits in one unbroken run.
 */
internal fun nameKey(name: String): String {
    val trimmed = name.trim()
    val plain = java.text.Normalizer.normalize(trimmed, java.text.Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase()
    return if (indexLetter(trimmed) == "#") "\u0000$plain" else plain
}

/**
 * A handle along the right edge of a long list. It slides in while the list scrolls and goes away a moment later.
 * Take hold of it and drag to run through the whole list at once; while it is held a bubble beside it says where
 * in the list it is (a letter, a month, a length), whatever [attach] was told to say.
 *
 * For a list in letter order ([setIndexed]) the track is shared out between the letters that are in the list, one
 * equal stretch each, in the order they come: the stretch for A holds the A songs and nothing else, so while the
 * bubble says A the list is among the A songs, and the first letter on the track is Z when the list runs Z to A.
 *
 * It lies over the list and only takes touches that start on the handle, so the list underneath works as usual.
 */
internal class FastScroller(context: Context) : View(context) {
    private var list: AbsListView? = null
    private var label: ((Int) -> String)? = null

    /** Called when the handle is taken hold of, so the page can stop moving the list by itself. */
    var onGrab: (() -> Unit)? = null

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bounds = RectF()
    private val keepClear = Rect()
    private val keptClear = Rect()

    private val thumbHeight = dpf(56f)
    private val inset = dpf(8f)

    /** How far down the list the handle is, 0 to 1; negative until the list has been seen. */
    private var fraction = -1f
    private var thumbTop = 0f
    /** How much of the handle shows, 0 to 1, and how much it is held, 0 to 1. */
    private var shown = 0f
    private var shownTarget = 0f
    private var held = 0f
    private var heldTarget = 0f
    private var usable = false
    private var dragging = false
    private var grabOffset = 0f
    private var lastFirst = -1
    private var text = ""
    /** A letter in a list in letter order, and the first row it has. */
    private class Section(val label: String, val start: Int)
    private var indexed = false
    private var sections: List<Section> = emptyList()
    /** How many rows [sections] was worked out for, so it is only redone when the list changes. */
    private var sectionsFor = -1
    private var shownAnim: ValueAnimator? = null
    private var heldAnim: ValueAnimator? = null
    private val hide = Runnable { if (!dragging) animateShown(0f, 320L) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Points the handle at [target] (or at nothing). [labeler] names the song, album or group at a place in the list. */
    fun attach(target: AbsListView?, labeler: ((Int) -> String)?) {
        removeCallbacks(hide)
        shownAnim?.cancel()
        heldAnim?.cancel()
        list = target
        label = labeler
        indexed = false
        sections = emptyList()
        sectionsFor = -1
        dragging = false
        usable = false
        fraction = -1f
        lastFirst = -1
        text = ""
        shown = 0f
        shownTarget = 0f
        held = 0f
        heldTarget = 0f
        invalidate()
    }

    /**
     * Says whether the list on show is in letter order (by title, artist, album or name, either way round), so the
     * handle stands on letters. Call it again whenever the list is filled or put in a different order.
     */
    fun setIndexed(on: Boolean) {
        indexed = on && list != null && label != null
        sectionsFor = -1
    }

    private fun headerCount() = (list as? ListView)?.headerViewsCount ?: 0

    /** How many rows are songs, albums or the like, leaving out the header and footer views of a ListView. */
    private fun itemTotal(): Int {
        val l = list ?: return 0
        val footers = (l as? ListView)?.footerViewsCount ?: 0
        return (l.count - headerCount() - footers).coerceAtLeast(0)
    }

    /** The letters in the list, each with its first row, in the order they come; null when the handle is not to stand on letters. */
    private fun letters(): List<Section>? {
        if (!indexed) return null
        val items = itemTotal()
        if (items != sectionsFor) {
            val named = label
            val found = ArrayList<Section>()
            if (named != null) {
                var previous: String? = null
                for (i in 0 until items) {
                    val s = named(i)
                    if (s != previous) {
                        found.add(Section(s, i))
                        previous = s
                    }
                }
            }
            sections = found
            sectionsFor = items
        }
        return sections.takeIf { it.size >= 2 }
    }

    /** Which letter the handle stands on at [fraction] of the way down: every letter gets the same share of the track. */
    private fun sectionAt(letters: List<Section>, fraction: Float): Int =
        (fraction.coerceIn(0f, 1f) * letters.size).toInt().coerceIn(0, letters.lastIndex)

    /** The row the list is put at for [fraction]: the first row of the letter at the start of its stretch, its last row at the end. */
    private fun rowAt(letters: List<Section>, fraction: Float, items: Int): Int {
        val k = sectionAt(letters, fraction)
        val from = letters[k].start
        val length = ((if (k < letters.lastIndex) letters[k + 1].start else items) - from).coerceAtLeast(1)
        val into = (fraction.coerceIn(0f, 1f) * letters.size - k).coerceIn(0f, 1f)
        return from + (into * length).toInt().coerceAtMost(length - 1)
    }

    /** The other way round: how far down the track the handle is when the list shows [row], so it agrees with [rowAt]. */
    private fun fractionOfRow(letters: List<Section>, row: Float, items: Int): Float {
        val at = row.coerceIn(0f, (items - 1).coerceAtLeast(0).toFloat())
        val k = letters.indexOfLast { it.start <= at }.coerceAtLeast(0)
        val from = letters[k].start
        val length = ((if (k < letters.lastIndex) letters[k + 1].start else items) - from).coerceAtLeast(1)
        val into = ((at - from) / length).coerceIn(0f, 0.999f)
        return (k + into) / letters.size
    }

    /** The list scrolled; the page passes on what its scroll listener was told. */
    fun scrolled(view: AbsListView?, first: Int, visible: Int, total: Int) {
        if (view == null || view !== list || dragging) return
        // A short list needs no handle.
        usable = visible > 0 && total > visible * 2
        if (!usable) {
            if (shownTarget > 0f) animateShown(0f, 150L)
            return
        }
        val columns = (view as? GridView)?.numColumns?.coerceAtLeast(1) ?: 1
        val top = view.getChildAt(0)
        val into = if (top != null && top.height > 0) -top.top.toFloat() / top.height else 0f
        val stops = letters()
        val next = if (stops != null) {
            // Letters: where the top row sits among its own letter; the bottom of the list is the bottom of the track.
            val last = view.getChildAt(view.childCount - 1)
            val atEnd = first + visible >= total && last != null && last.bottom <= view.height - view.paddingBottom
            if (atEnd) 1f else fractionOfRow(stops, (first - headerCount()) + into * columns, itemTotal())
        } else ((first + into * columns) / (total - visible)).coerceIn(0f, 1f)
        // The first report only says where the list starts; it is not a scroll, so the handle stays hidden.
        val firstReport = fraction < 0f
        if (!firstReport && abs(next - fraction) < 0.0005f) return
        fraction = next
        moveThumb()
        if (firstReport) return
        animateShown(1f, 120L)
        removeCallbacks(hide)
        postDelayed(hide, 1400L)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (fraction >= 0f) moveThumb()
    }

    private fun moveThumb() {
        val span = (height - 2f * inset - thumbHeight).coerceAtLeast(0f)
        thumbTop = inset + fraction.coerceIn(0f, 1f) * span
        invalidate()
    }

    private fun onThumb(x: Float, y: Float): Boolean =
        x >= width - dpf(40f) && y >= thumbTop - dpf(14f) && y <= thumbTop + thumbHeight + dpf(14f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val target = list ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Only a handle that can be seen can be taken hold of; anything else goes on to the list.
                if (!usable || shown < 0.25f || !onThumb(event.x, event.y)) return false
                dragging = true
                grabOffset = event.y - thumbTop
                parent?.requestDisallowInterceptTouchEvent(true)
                // A list still gliding from a fling would fight the handle.
                target.smoothScrollBy(0, 0)
                onGrab?.invoke()
                removeCallbacks(hide)
                animateShown(1f, 80L)
                animateHeld(1f)
                drag(event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                drag(event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                animateHeld(0f)
                removeCallbacks(hide)
                postDelayed(hide, 1000L)
                return true
            }
        }
        return false
    }

    /** The finger is at [y]: move the handle there and the list to the matching place. */
    private fun drag(y: Float) {
        val target = list ?: return
        val span = (height - 2f * inset - thumbHeight).coerceAtLeast(1f)
        thumbTop = (y - grabOffset).coerceIn(inset, inset + span)
        fraction = (thumbTop - inset) / span
        val stops = letters()
        if (stops != null) {
            // The list goes to the letter's own rows, and the bubble names that letter, so what it says is what the list shows.
            val row = rowAt(stops, fraction, itemTotal()) + headerCount()
            if (row != lastFirst) {
                lastFirst = row
                target.setSelection(row)
            }
            val letter = stops[sectionAt(stops, fraction)].label
            if (letter != text) {
                text = letter
                if (letter.isNotEmpty()) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            invalidate()
            return
        }
        val count = target.count
        val visible = max(1, target.childCount)
        val last = (count - visible).coerceAtLeast(0)
        val first = (fraction * last).roundToInt().coerceIn(0, last)
        if (first != lastFirst) {
            lastFirst = first
            target.setSelection(first)
        }
        // The bubble names the row level with the handle: the top row at the top, the bottom row at the bottom.
        val headers = (target as? ListView)?.headerViewsCount ?: 0
        val items = (count - headers).coerceAtLeast(1)
        val at = (first + (fraction * (visible - 1)).roundToInt() - headers).coerceIn(0, items - 1)
        val next = label?.invoke(at).orEmpty()
        if (next != text) {
            text = next
            if (next.isNotEmpty()) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        invalidate()
    }

    private fun animateShown(to: Float, ms: Long) {
        if (to == shownTarget) return
        shownTarget = to
        shownAnim?.cancel()
        shownAnim = ValueAnimator.ofFloat(shown, to).apply {
            duration = ms
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateHeld(to: Float) {
        if (to == heldTarget) return
        heldTarget = to
        heldAnim?.cancel()
        heldAnim = ValueAnimator.ofFloat(held, to).apply {
            duration = 140L
            addUpdateListener {
                held = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (list == null || shown <= 0.01f) {
            updateKeepClear()
            return
        }
        val barWidth = dpf(4f) + dpf(3f) * held
        // The handle slides in from the edge as it appears.
        val right = width - dpf(3f) + (1f - shown) * dpf(10f)
        thumbPaint.color = Theme.c.accent
        thumbPaint.alpha = (255 * shown).toInt()
        bounds.set(right - barWidth, thumbTop, right, thumbTop + thumbHeight)
        canvas.drawRoundRect(bounds, barWidth / 2f, barWidth / 2f, thumbPaint)
        if (held > 0.01f && text.isNotEmpty()) drawBubble(canvas, right - barWidth)
        updateKeepClear()
    }

    private fun drawBubble(canvas: Canvas, handleLeft: Float) {
        textPaint.typeface = Theme.font(780)
        textPaint.textSize = dpf(if (text.length <= 1) 30f else if (text.length <= 4) 22f else 17f)
        val w = max(dpf(64f), textPaint.measureText(text) + dpf(34f))
        val h = dpf(64f)
        val right = handleLeft - dpf(12f)
        val centre = (thumbTop + thumbHeight / 2f).coerceIn(h / 2f + dpf(4f), max(h / 2f + dpf(4f), height - h / 2f - dpf(4f)))
        val radius = dpf(22f)
        canvas.save()
        val scale = 0.75f + 0.25f * held
        canvas.scale(scale, scale, right, centre)
        bounds.set(right - w, centre - h / 2f, right, centre + h / 2f)
        shadowPaint.color = Color.argb((46 * held).toInt(), 0, 0, 0)
        canvas.drawRoundRect(bounds.left, bounds.top + dpf(3f), bounds.right, bounds.bottom + dpf(3f), radius, radius, shadowPaint)
        bubblePaint.color = Theme.c.accent
        bubblePaint.alpha = (255 * held).toInt()
        canvas.drawRoundRect(bounds, radius, radius, bubblePaint)
        textPaint.color = Theme.c.onAccent
        textPaint.alpha = (255 * held).toInt()
        canvas.drawText(text, bounds.centerX(), centre - (textPaint.ascent() + textPaint.descent()) / 2f, textPaint)
        canvas.restore()
    }

    /** Keeps the phone's back-swipe from the screen edge off the handle while it is showing. */
    private fun updateKeepClear() {
        if (Build.VERSION.SDK_INT < 29) return
        if (shown > 0.25f) {
            keepClear.set(
                (width - dpf(40f)).toInt(),
                max(0f, thumbTop - dpf(14f)).toInt(),
                width,
                (thumbTop + thumbHeight + dpf(14f)).toInt().coerceAtMost(height)
            )
        } else keepClear.setEmpty()
        if (keepClear == keptClear) return
        keptClear.set(keepClear)
        systemGestureExclusionRects = if (keepClear.isEmpty) emptyList() else listOf(Rect(keepClear))
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hide)
        shownAnim?.cancel()
        heldAnim?.cancel()
        super.onDetachedFromWindow()
    }
}
