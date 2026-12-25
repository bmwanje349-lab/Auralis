package com.auralis

import android.os.SystemClock
import android.graphics.drawable.TransitionDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Matrix
import android.graphics.BitmapShader
import android.graphics.Bitmap
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SectionIndexer
import android.widget.TextView

/** One page of the app. */
internal abstract class Screen(protected val app: MainActivity) {
    val view: View by lazy { create() }
    protected abstract fun create(): View

    /** The library, playlists or favourites changed, or the page is shown again. */
    open fun refresh() {}

    /** The current song or the play state changed. */
    open fun playbackChanged() {}

    /** An online preview started or stopped. */
    open fun previewChanged() {}

    /** The app went to the background. */
    open fun paused() {}

    /** The listener has come to this page, or back to it. */
    open fun arrived() {}

    /** Lyrics were found or removed, so marks and counts may have changed. */
    open fun lyricsFound() = playbackChanged()

    /** The multi-selection changed. */
    open fun selectionChanged() {}

    /** Returns true when the page used the back press itself. */
    open fun back(): Boolean = false
}

/**
 * The playing song's cover, turned into the label of a small record. It spins at 33 rpm with the tonearm resting on
 * it; on pause the record stops where it is and the arm lifts away.
 */
internal class PlayingRecord(context: Context, private val art: ImageView) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val crop = Matrix()
    private var shaderOf: Bitmap? = null
    private var angle = 0f
    /** 0 with the arm lifted, 1 with it on the record. */
    private var arm = 0f
    private var last = 0L
    var moving = false
        set(v) { field = v; last = 0L; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        val now = SystemClock.uptimeMillis()
        val passed = if (last == 0L) 0L else (now - last).coerceAtMost(50L)
        last = now
        val target = if (moving) 1f else 0f
        arm = if (arm < target) minOf(target, arm + passed / 260f) else maxOf(target, arm - passed / 260f)
        if (moving) angle = (angle + passed * 0.2f) % 360f

        val cx = s * 0.47f
        val cy = s * 0.52f
        val r = s * 0.46f
        paint.style = Paint.Style.FILL
        paint.color = 0xFF100F0E.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.012f
        paint.color = 0xFF4A4642.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.strokeWidth = s * 0.008f
        paint.color = 0xFF322E2B.toInt()
        canvas.drawCircle(cx, cy, r * 0.87f, paint)
        canvas.drawCircle(cx, cy, r * 0.76f, paint)

        drawLabel(canvas, cx, cy, r * 0.64f, s)

        // The light stays put while the record turns under it.
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(26, 255, 245, 225)
        val shine = r * 0.97f
        box.set(cx - shine, cy - shine, cx + shine, cy + shine)
        canvas.drawArc(box, -68f, 26f, true, paint)
        canvas.drawArc(box, 112f, 26f, true, paint)
        paint.color = ARM
        canvas.drawCircle(cx, cy, s * 0.035f, paint)
        paint.color = 0xFF100F0E.toInt()
        canvas.drawCircle(cx, cy, s * 0.016f, paint)

        drawArm(canvas, s)

        if (!isShown) return
        // While still, look again now and then: the cover may only just have been read.
        if (moving || arm != target) postInvalidateOnAnimation() else postInvalidateDelayed(400L)
    }

    private fun drawLabel(canvas: Canvas, cx: Float, cy: Float, radius: Float, s: Float) {
        var picture = art.drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        val bitmap = (picture as? BitmapDrawable)?.bitmap
        canvas.save()
        canvas.rotate(angle, cx, cy)
        paint.style = Paint.Style.FILL
        if (bitmap != null) {
            if (shaderOf !== bitmap) {
                shaderOf = bitmap
                labelPaint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val scale = radius * 2f / minOf(bitmap.width, bitmap.height)
            crop.setTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
            crop.postScale(scale, scale)
            crop.postTranslate(cx, cy)
            labelPaint.shader.setLocalMatrix(crop)
            canvas.drawCircle(cx, cy, radius, labelPaint)
        } else {
            // No cover: the label of its sleeve, with a printed line so the turning can be seen.
            paint.color = (picture as? PlaceholderCover)?.label ?: Theme.c.accent
            canvas.drawCircle(cx, cy, radius, paint)
            paint.color = 0xFFF0E6D0.toInt()
            box.set(cx - radius * 0.42f, cy + radius * 0.45f, cx + radius * 0.42f, cy + radius * 0.45f + s * 0.035f)
            canvas.drawRoundRect(box, s * 0.018f, s * 0.018f, paint)
        }
        canvas.restore()
    }

    private fun drawArm(canvas: Canvas, s: Float) {
        val px = s * 0.89f
        val py = s * 0.13f
        canvas.save()
        canvas.rotate(-13f * (1f - arm), px, py)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = Paint.Style.STROKE
        // Each part is laid on a dark edge first, so it reads over the record and over a light page.
        for ((color, extra) in arrayOf(0xFF100F0E.toInt() to 0.032f, ARM to 0f)) {
            paint.color = color
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = s * (0.038f + extra)
            canvas.drawLine(px, py, s * 0.905f, s * 0.45f, paint)
            canvas.drawLine(s * 0.905f, s * 0.45f, s * 0.82f, s * 0.65f, paint)
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeWidth = s * (0.095f + extra)
            canvas.drawLine(s * 0.825f, s * 0.638f, s * 0.792f, s * 0.718f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = 0xFF100F0E.toInt()
        canvas.drawCircle(px, py, s * 0.085f, paint)
        paint.color = ARM
        canvas.drawCircle(px, py, s * 0.068f, paint)
        paint.color = 0xFF5A5650.toInt()
        canvas.drawCircle(px, py, s * 0.028f, paint)
        canvas.restore()
    }

    private companion object {
        val ARM = 0xFFD6D1C8.toInt()
    }
}

internal class TrackRow(context: Context) : LinearLayout(context) {
    private val number: TextView
    private val art: ImageView
    private val artBox: FrameLayout
    private val record: PlayingRecord
    private val title: TextView
    private val subtitle: TextView
    private val words: TextView
    private val time: TextView
    private val check: ImageView
    val more: ImageView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(8), dp(6), dp(8))
        minimumHeight = dp(68)
        layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        check = context.icon(R.drawable.ic_check, Theme.c.onAccent)
        add(check, dp(24), dp(24), right = 12)
        number = context.text("", 14f, Theme.c.muted, 600, 1).apply { gravity = Gravity.CENTER }
        add(number, dp(30), WRAP, right = 8)
        art = ImageView(context).apply { roundCorners(10) }
        record = PlayingRecord(context, art)
        artBox = FrameLayout(context).apply {
            addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(record, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        add(artBox, dp(50), dp(50), right = 14)
        title = context.text("", 15f, Theme.c.text, 600, 1)
        subtitle = context.text("", 12.5f, Theme.c.muted, 400, 1)
        words = context.text("LYRICS", 9f, Theme.c.accent, 760, 1).apply {
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = context.box(Color.TRANSPARENT, 5, Theme.c.accent)
            contentDescription = "Has lyrics"
        }
        add(context.column {
            add(title)
            add(context.row {
                add(words, WRAP, WRAP, right = 6)
                add(subtitle, 0, WRAP, 1f)
            }, top = 5)
        }, 0, WRAP, 1f)
        time = context.text("", 12f, Theme.c.muted, 500, 1)
        add(time, WRAP, WRAP, left = 10)
        more = context.iconButton(R.drawable.ic_more, "More options", Theme.c.muted, 44, 20) {}
        add(more, dp(44), dp(44))
        // The ripple is made once; binding a row only sets what a tap does.
        pressable(null, 0) {}
    }

    fun bind(track: MusicTrack, current: Boolean, playing: Boolean, numbered: Boolean = false, selected: Boolean? = null) {
        check.visibility = if (selected == null) GONE else VISIBLE
        if (selected != null) {
            check.background = context.box(if (selected) Theme.c.accent else Color.TRANSPARENT, 12,
                if (selected) null else Theme.c.muted)
            check.setPadding(dp(4), dp(4), dp(4), dp(4))
            check.imageAlpha = if (selected) 255 else 0
        }
        number.visibility = if (numbered) VISIBLE else GONE
        artBox.visibility = if (numbered) GONE else VISIBLE
        if (numbered) {
            val n = track.trackNumber % 1000
            number.text = if (current) "▶" else if (n > 0) "$n" else "·"
            number.setTextColor(if (current) Theme.c.accent else Theme.c.muted)
        } else {
            Artwork.bind(art, track.uri, track.uri.toString(), dp(50))
        }
        art.visibility = if (current) INVISIBLE else VISIBLE
        record.visibility = if (current) VISIBLE else GONE
        record.moving = current && playing
        words.visibility = if (LyricsStore.has(context, track)) VISIBLE else GONE
        title.text = track.title
        title.setTextColor(if (current) Theme.c.accent else Theme.c.text)
        subtitle.text = if (numbered) track.artist else artistAndAlbum(track.artist, track.album)
        time.text = if (track.durationMs > 0) formatTime(track.durationMs) else ""
        more.visibility = if (selected == null) VISIBLE else INVISIBLE
    }
}

/** A list of songs. Long press starts multi-selection when [onLong] says so. */
internal class TrackAdapter(
    private val app: MainActivity,
    private val numbered: Boolean = false,
    private val onClick: (index: Int) -> Unit,
    private val onMore: (MusicTrack) -> Unit,
    private val onLong: (MusicTrack) -> Unit
) : BaseAdapter(), SectionIndexer {
    var tracks: List<MusicTrack> = emptyList()
        private set
    /** Non-null while choosing several songs. */
    var selection: LinkedHashSet<Long>? = null
    private var letters = emptyArray<String>()
    private var positions = IntArray(0)

    fun submit(items: List<MusicTrack>, indexed: ((MusicTrack) -> String)? = null) {
        tracks = items
        val found = LinkedHashMap<String, Int>()
        if (indexed != null && items.size > 30) {
            items.forEachIndexed { i, t ->
                val ch = indexed(t).trim().firstOrNull()?.uppercaseChar()
                val key = if (ch != null && ch.isLetter()) ch.toString() else "#"
                found.getOrPut(key) { i }
            }
        }
        letters = found.keys.toTypedArray()
        positions = found.values.toIntArray()
        notifyDataSetChanged()
    }

    override fun getCount() = tracks.size
    override fun getItem(position: Int) = tracks[position]
    override fun getItemId(position: Int) = tracks[position].id
    override fun getSections(): Array<Any> = Array(letters.size) { letters[it] }
    override fun getPositionForSection(section: Int) = if (positions.isEmpty()) 0 else positions[section.coerceIn(0, positions.lastIndex)]
    override fun getSectionForPosition(position: Int): Int {
        var section = 0
        for (i in positions.indices) if (positions[i] <= position) section = i
        return section
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView as? TrackRow ?: TrackRow(app)
        val track = tracks[position]
        val current = app.currentUri() == track.uri
        row.bind(track, current, current && app.isPlaying(), numbered, selection?.let { track.id in it })
        row.setOnClickListener {
            val chosen = selection
            if (chosen != null) {
                if (!chosen.remove(track.id)) chosen.add(track.id)
                notifyDataSetChanged()
                app.selectionChanged()
            } else onClick(tracks.indexOf(track))
        }
        row.setOnLongClickListener { onLong(track); true }
        row.more.setOnClickListener { onMore(track) }
        row.more.isFocusable = false
        return row
    }
}

/** A row for an album, artist, folder, genre or playlist. */
internal fun Context.groupRow(cover: View, title: String, subtitle: String, onMore: (() -> Unit)? = null,
                              onClick: () -> Unit): LinearLayout = row {
    setPadding(dp(20), dp(8), dp(6), dp(8))
    minimumHeight = dp(72)
    add(cover, dp(56), dp(56), right = 14)
    add(column {
        add(text(title, 15f, Theme.c.text, 600, 1))
        add(text(subtitle, 12.5f, Theme.c.muted, 400, 1), top = 5)
    }, 0, WRAP, 1f)
    if (onMore != null) add(iconButton(R.drawable.ic_more, "More options", Theme.c.muted, 44, 20, null, onMore), dp(44), dp(44))
    else add(icon(R.drawable.ic_chevron, Theme.c.muted), dp(18), dp(18), left = 8, right = 14)
    pressable(null, 0, onClick)
    if (onMore != null) setOnLongClickListener { onMore(); true }
}

internal fun Context.iconTile(res: Int, from: Int, to: Int, radiusDp: Int = 12, glyphPadding: Int = 15): ImageView =
    icon(res, Color.WHITE).apply {
        background = gradient(from, to, radiusDp)
        setPadding(dp(glyphPadding), dp(glyphPadding), dp(glyphPadding), dp(glyphPadding))
    }

/** A cover card with two lines under it, used in grids and sideways strips. */
internal fun Context.coverCard(track: MusicTrack?, title: String, subtitle: String, widthDp: Int, round: Boolean = false,
                               songs: List<MusicTrack>? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit): LinearLayout = column {
    val art = SquareImage(context).apply { roundCorners(if (round) widthDp / 2 else 16) }
    if (songs != null) Artwork.bindGroup(art, songs, title, dp(widthDp))
    else Artwork.bind(art, track?.uri, if (round) title else track?.album ?: title, dp(widthDp))
    add(art, MATCH, WRAP)
    add(text(title, 13.5f, Theme.c.text, 600, 1).apply { if (round) gravity = Gravity.CENTER_HORIZONTAL }, top = 9)
    if (subtitle.isNotEmpty()) add(text(subtitle, 12f, Theme.c.muted, 400, 1)
        .apply { if (round) gravity = Gravity.CENTER_HORIZONTAL }, top = 4)
    setPadding(0, 0, 0, dp(4))
    pressable(null, 16, onClick)
    if (onLong != null) setOnLongClickListener { onLong(); true }
    layoutParams = LinearLayout.LayoutParams(dp(widthDp), WRAP)
}

internal fun Context.plainList(): ListView = ListView(this).apply {
    divider = null
    dividerHeight = 0
    selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
    cacheColorHint = Color.TRANSPARENT
    isVerticalScrollBarEnabled = false
    clipToPadding = false
    setPadding(0, 0, 0, dp(12))
}
