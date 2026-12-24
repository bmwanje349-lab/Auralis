package com.auralis

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.ListView

/** A list whose rows can be dragged to a new place by their handle. The other rows slide out of the way. */
internal class DragList(context: Context, private val onMoved: (from: Int, to: Int) -> Unit) : ListView(context) {
    private var from = -1
    private var to = -1
    private var ghost: Bitmap? = null
    private var ghostTop = 0f
    private var grab = 0f
    private var lastY = 0f
    private var rowHeight = 0
    private var settling: ValueAnimator? = null
    private var dropped = false
    private val shifts = java.util.WeakHashMap<View, Float>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val scroller = object : Runnable {
        override fun run() {
            if (from < 0) return
            val edge = dp(72)
            val step = when {
                lastY < edge -> -dp(10)
                lastY > height - edge -> dp(10)
                else -> 0
            }
            if (step != 0) scrollListBy(step)
            retarget()
            postDelayed(this, 16L)
        }
    }

    init {
        divider = null
        dividerHeight = 0
        selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false
    }

    /** Call from a handle's ACTION_DOWN. */
    fun startDrag(row: View, rawY: Float) {
        if (from >= 0) return
        val position = getPositionForView(row)
        if (position == INVALID_POSITION || row.width == 0) return
        val bitmap = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Theme.c.raised)
        row.draw(canvas)
        val location = IntArray(2)
        getLocationOnScreen(location)
        from = position
        to = position
        rowHeight = row.height
        ghost = bitmap
        ghostTop = row.top.toFloat()
        lastY = rawY - location[1]
        grab = lastY - ghostTop
        parent.requestDisallowInterceptTouchEvent(true)
        applyShifts()
        removeCallbacks(scroller)
        post(scroller)
        invalidate()
    }

    /** The row under the middle of the dragged one. Layout positions are used, so sliding rows do not confuse it. */
    private fun retarget() {
        if (childCount == 0) return
        val middle = ghostTop + rowHeight / 2f
        var index = 0
        while (index < childCount - 1 && middle >= getChildAt(index).bottom) index++
        to = firstVisiblePosition + index
        applyShifts()
        invalidate()
    }

    private fun applyShifts() {
        if (from < 0) return
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val position = firstVisiblePosition + i
            child.visibility = if (position == from) View.INVISIBLE else View.VISIBLE
            val target = when {
                from < to && position > from && position <= to -> -rowHeight.toFloat()
                to < from && position >= to && position < from -> rowHeight.toFloat()
                else -> 0f
            }
            val before = shifts[child]
            if (before == target) continue
            shifts[child] = target
            // A row that has only just come into view is put straight where it belongs.
            if (before == null) child.translationY = target
            else child.animate().translationY(target).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    override fun layoutChildren() {
        super.layoutChildren()
        // After a drop the old rows stay as they look until the list shows the new order, so nothing flickers.
        if (dropped) end() else applyShifts()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        if (from >= 0) true else super.onInterceptTouchEvent(ev)

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (from < 0) return super.onTouchEvent(ev)
        if (settling != null || dropped) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastY = ev.y
                ghostTop = ev.y - grab
                retarget()
            }
            MotionEvent.ACTION_UP -> drop()
            MotionEvent.ACTION_CANCEL -> end()
        }
        return true
    }

    /** Lets the dragged row glide into its gap, then saves the new order. */
    private fun drop() {
        removeCallbacks(scroller)
        val slot = getChildAt(to - firstVisiblePosition)
        settling = ValueAnimator.ofFloat(ghostTop, slot?.top?.toFloat() ?: ghostTop).apply {
            duration = 130
            interpolator = DecelerateInterpolator()
            addUpdateListener { ghostTop = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    settling = null
                    if (from < 0) return
                    if (from == to) { this@DragList.end(); return }
                    dropped = true
                    onMoved(from, to)
                    requestLayout()
                }
            })
            start()
        }
    }

    private fun end() {
        from = -1
        to = -1
        ghost = null
        dropped = false
        removeCallbacks(scroller)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.animate().cancel()
            child.translationY = 0f
            child.visibility = View.VISIBLE
        }
        shifts.clear()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        settling?.removeAllListeners()
        settling?.cancel()
        settling = null
        end()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val bitmap = ghost ?: return
        paint.color = Color.BLACK
        paint.alpha = 60
        canvas.drawRect(0f, ghostTop + dpf(3f), width.toFloat(), ghostTop + bitmap.height + dpf(3f), paint)
        paint.alpha = 255
        canvas.drawBitmap(bitmap, 0f, ghostTop, paint)
    }
}

internal class DragItem(val key: Any, val title: String, val subtitle: String, val track: MusicTrack?)

/** Rows with a cover, a drag handle and a remove button, for the queue and playlist ordering. */
internal class DragAdapter(
    private val context: Context,
    private val items: () -> List<DragItem>,
    private val current: () -> Int,
    private val onClick: (Int) -> Unit,
    private val onRemove: (Int) -> Unit,
    private val list: () -> DragList
) : BaseAdapter() {
    private var shown = items()

    fun reload() {
        shown = items()
        notifyDataSetChanged()
    }

    override fun getCount() = shown.size
    override fun getItem(position: Int) = shown[position]
    override fun getItemId(position: Int) = position.toLong()

    @Suppress("ClickableViewAccessibility")
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val item = shown[position]
        val playing = position == current()
        return context.row {
            setPadding(dp(20), dp(7), dp(6), dp(7))
            minimumHeight = dp(64)
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val art = context.cover(item.track, 44, 9)
            if (item.track == null) Artwork.bind(art, null, item.title, dp(44))
            add(art, dp(44), dp(44), right = 12)
            add(context.column {
                add(context.text(item.title, 14.5f, if (playing) Theme.c.accent else Theme.c.text, 600, 1))
                add(context.text(item.subtitle, 12f, Theme.c.muted, 400, 1), top = 4)
            }, 0, WRAP, 1f)
            add(context.iconButton(R.drawable.ic_close, "Remove", Theme.c.muted, 40, 16) { onRemove(position) }, dp(40), dp(40))
            val handle = context.icon(R.drawable.ic_drag, Theme.c.muted).apply {
                contentDescription = "Drag to move"
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            val row = this
            handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) list().startDrag(row, e.rawY)
                true
            }
            add(handle, dp(46), dp(46))
            pressable(if (playing) context.box(alpha(Theme.c.accent, 26), 0) else null, 0) { onClick(position) }
        }
    }
}
