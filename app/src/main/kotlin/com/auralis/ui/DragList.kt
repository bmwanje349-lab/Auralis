package com.auralis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView

/** A list whose rows can be dragged to a new place by their handle. */
internal class DragList(context: Context, private val onMoved: (from: Int, to: Int) -> Unit) : ListView(context) {
    private var from = -1
    private var to = -1
    private var ghost: Bitmap? = null
    private var ghostTop = 0f
    private var grab = 0f
    private var lastY = 0f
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
            if (step != 0) { scrollListBy(step); retarget() }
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
        ghost = bitmap
        ghostTop = row.top.toFloat()
        lastY = rawY - location[1]
        grab = lastY - ghostTop
        parent.requestDisallowInterceptTouchEvent(true)
        removeCallbacks(scroller)
        post(scroller)
        invalidate()
    }

    private fun retarget() {
        val position = pointToPosition(width / 2, lastY.toInt().coerceIn(1, height - 1))
        if (position != INVALID_POSITION) to = position
        invalidate()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        if (from >= 0) true else super.onInterceptTouchEvent(ev)

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (from < 0) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastY = ev.y
                ghostTop = ev.y - grab
                retarget()
            }
            MotionEvent.ACTION_UP -> {
                val a = from
                val b = to
                end()
                if (a != b) onMoved(a, b)
            }
            MotionEvent.ACTION_CANCEL -> end()
        }
        return true
    }

    private fun end() {
        from = -1
        to = -1
        ghost = null
        removeCallbacks(scroller)
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val bitmap = ghost ?: return
        val target = getChildAt(to - firstVisiblePosition)
        if (target != null) {
            paint.color = Theme.c.accent
            val y = if (to > from) target.bottom.toFloat() else target.top.toFloat()
            canvas.drawRect(dpf(20f), y - dpf(1.5f), width - dpf(20f), y + dpf(1.5f), paint)
        }
        paint.color = Color.BLACK
        paint.alpha = 235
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
