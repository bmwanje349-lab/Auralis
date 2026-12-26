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
import android.graphics.Path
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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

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
    private val tube = Path()
    /** The arm's outline for each shadow layer, each joined into one shape so no part darkens another. */
    private val shadows = List(SHADOW_GROW.size) { Path() }
    private val lean = Matrix()
    private val tilt = FloatArray(9)
    private val piece = Path()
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
        arm = if (arm < target) minOf(target, arm + passed / 520f) else maxOf(target, arm - passed / 520f)
        if (moving) angle = (angle + passed * 0.2f) % 360f

        // Laid out like a real deck: the arm's pivot is 1.41 record radii from the spindle and the stylus 1.51 from the
        // pivot, so the headshell lies along the groove it is playing.
        val cx = s * 0.43f
        val cy = s * 0.53f
        val r = s * 0.41f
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
        paint.color = SPINDLE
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

    /**
     * A tonearm seen from above: counterweight, gimbal, bent metal tube, headshell, cartridge and finger lift.
     * [arm] runs from 0 (parked off the record) to 1 (stylus in the groove). Going down it swings in first and then
     * lowers; on pause it lifts first and then swings out. The shadow drifts away as it rises.
     */
    private fun drawArm(canvas: Canvas, s: Float) {
        // In the groove the arm rides the record's slight warp, once a turn.
        val ride = if (moving && arm == 1f) 0.25f * sin(Math.toRadians(angle.toDouble())).toFloat() else 0f
        val swing = ride - SWING * (1f - ease(arm / 0.75f))
        val height = 1f - ease((arm - 0.65f) / 0.35f)

        // The base plate is fixed to the deck and does not turn with the arm.
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.105f * s, DARK)
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.094f * s, 0xFF78746E.toInt())
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.081f * s, 0xFF3A3734.toInt())

        // The rest the arm sits in when it is off the record.
        disc(canvas, REST_X * s, REST_Y * s, 0.030f * s, DARK)
        disc(canvas, REST_X * s, REST_Y * s, 0.019f * s, SHADE)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        // The shadow leans with the arm's tilt: fixed under the pivot, drifting furthest under the headshell as it
        // lifts, and closing up a little under the counterweight, which dips as the other end rises.
        val turn = Math.toRadians(swing.toDouble())
        val dx = (TIP_X - PIVOT_X) * s
        val dy = (TIP_Y - PIVOT_Y) * s
        val ux = dx * cos(turn).toFloat() - dy * sin(turn).toFloat()
        val uy = dx * sin(turn).toFloat() + dy * cos(turn).toFloat()
        val ex = -0.04f * height * s / (ux * ux + uy * uy)
        val ey = 0.045f * height * s / (ux * ux + uy * uy)
        tilt[0] = 1f + ex * ux
        tilt[1] = ex * uy
        tilt[3] = ey * ux
        tilt[4] = 1f + ey * uy
        tilt[8] = 1f
        lean.setValues(tilt)
        lean.preTranslate(-PIVOT_X * s, -PIVOT_Y * s)
        lean.postTranslate(PIVOT_X * s, PIVOT_Y * s)
        canvas.save()
        canvas.translate(-0.018f * s, 0.026f * s)
        canvas.concat(lean)
        canvas.rotate(swing, PIVOT_X * s, PIVOT_Y * s)
        paint.style = Paint.Style.FILL
        for (i in shadows.indices) {
            paint.color = Color.argb(SHADOW_ALPHA[i], 0, 0, 0)
            canvas.drawPath(shadows[i], paint)
        }
        canvas.restore()

        canvas.save()
        canvas.rotate(swing, PIVOT_X * s, PIVOT_Y * s)

        // Counterweight on its stub: a turned cylinder, lit along one side, with a dark ring.
        paint.color = DARK
        line(canvas, s, PIVOT_X, PIVOT_Y, WEIGHT_X0, WEIGHT_Y0, 0.040f)
        paint.color = METAL
        line(canvas, s, PIVOT_X, PIVOT_Y, WEIGHT_X0, WEIGHT_Y0, 0.022f)
        paint.strokeCap = Paint.Cap.BUTT
        paint.color = DARK
        line(canvas, s, WEIGHT_X0 + 0.001f, WEIGHT_Y0 + 0.007f, WEIGHT_X1 - 0.001f, WEIGHT_Y1 - 0.007f, 0.130f)
        // Drawn upright, in line with the straight part of the tube behind the pivot.
        paint.style = Paint.Style.FILL
        for ((from, to, color) in WEIGHT_BANDS) {
            paint.color = color
            canvas.drawRect((WEIGHT_X0 + 0.118f * from) * s, WEIGHT_Y1 * s,
                (WEIGHT_X0 + 0.118f * to) * s, WEIGHT_Y0 * s, paint)
        }
        paint.color = RING
        canvas.drawRect((WEIGHT_X0 - 0.055f) * s, (WEIGHT_Y0 - 0.040f) * s,
            (WEIGHT_X0 + 0.055f) * s, (WEIGHT_Y0 - 0.028f) * s, paint)

        // The tube: dark edge, shaded side, body and a thin glint, which together read as round metal.
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = DARK
        stroke(canvas, tube, 0.056f * s)
        paint.color = SHADE
        stroke(canvas, tube, 0.046f * s)
        canvas.save()
        canvas.translate(0.004f * s, -0.001f * s)
        paint.color = METAL
        stroke(canvas, tube, 0.030f * s)
        canvas.translate(0.005f * s, -0.002f * s)
        paint.color = GLINT
        stroke(canvas, tube, 0.011f * s)
        canvas.restore()

        // Locking collar, then the headshell, turned in from the tube to follow the groove.
        paint.color = DARK
        line(canvas, s, 0.771f, 0.677f, 0.753f, 0.697f, 0.062f)
        paint.color = METAL
        line(canvas, s, 0.770f, 0.678f, 0.754f, 0.696f, 0.047f)
        shape(canvas, s, 0.754f, 0.695f, 0.682f, 0.778f, 0.032f, 0.048f, DARK)
        shape(canvas, s, 0.750f, 0.701f, 0.686f, 0.773f, 0.026f, 0.042f, METAL)
        shape(canvas, s, 0.750f, 0.710f, 0.698f, 0.769f, 0.007f, 0.011f, GLINT)

        // Cartridge, with the stylus in the groove under it, and the finger lift on the outer side.
        shape(canvas, s, 0.715f, 0.740f, 0.674f, 0.787f, 0.032f, 0.030f, DARK)
        shape(canvas, s, 0.710f, 0.746f, 0.679f, 0.782f, 0.020f, 0.017f, 0xFFB83A2A.toInt())
        paint.style = Paint.Style.STROKE
        paint.color = DARK
        line(canvas, s, 0.728f, 0.752f, 0.747f, 0.798f, 0.018f)
        paint.color = GLINT
        line(canvas, s, 0.728f, 0.752f, 0.747f, 0.798f, 0.007f)

        // Gimbal cap over the pivot.
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.066f * s, DARK)
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.055f * s, SHADE)
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.043f * s, METAL)
        disc(canvas, (PIVOT_X + 0.012f) * s, (PIVOT_Y - 0.012f) * s, 0.020f * s, GLINT)
        disc(canvas, PIVOT_X * s, PIVOT_Y * s, 0.012f * s, RING)
        canvas.restore()
    }

    private fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun disc(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(x, y, radius, paint)
    }

    private fun stroke(canvas: Canvas, path: Path, width: Float) {
        paint.strokeWidth = width
        canvas.drawPath(path, paint)
    }

    /** A line given in fractions of the view's side [s]. */
    private fun line(canvas: Canvas, s: Float, x0: Float, y0: Float, x1: Float, y1: Float, width: Float) {
        paint.strokeWidth = width * s
        canvas.drawLine(x0 * s, y0 * s, x1 * s, y1 * s, paint)
    }

    /** A tapered four-sided piece from one end to the other, with a half width at each. */
    private fun shape(canvas: Canvas, s: Float, x0: Float, y0: Float, x1: Float, y1: Float,
                      half0: Float, half1: Float, color: Int) {
        val length = hypot(x1 - x0, y1 - y0)
        val nx = -(y1 - y0) / length
        val ny = (x1 - x0) / length
        piece.rewind()
        piece.moveTo((x0 + nx * half0) * s, (y0 + ny * half0) * s)
        piece.lineTo((x1 + nx * half1) * s, (y1 + ny * half1) * s)
        piece.lineTo((x1 - nx * half1) * s, (y1 - ny * half1) * s)
        piece.lineTo((x0 - nx * half0) * s, (y0 - ny * half0) * s)
        piece.close()
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawPath(piece, paint)
    }

    private fun buildShadows(s: Float) {
        val pen = Paint().apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        val part = Path()
        val solid = Path()
        for (i in shadows.indices) {
            val grow = SHADOW_GROW[i]
            val whole = shadows[i]
            fun add(from: Path, width: Float, cap: Paint.Cap) {
                pen.strokeWidth = width * s
                pen.strokeCap = cap
                solid.rewind()
                pen.getFillPath(from, solid)
                whole.op(solid, Path.Op.UNION)
            }
            fun bar(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, cap: Paint.Cap = Paint.Cap.ROUND) {
                part.rewind()
                part.moveTo(x0 * s, y0 * s)
                part.lineTo(x1 * s, y1 * s)
                add(part, width, cap)
            }
            whole.rewind()
            add(tube, 0.045f + grow, Paint.Cap.ROUND)
            bar(PIVOT_X, PIVOT_Y, WEIGHT_X0, WEIGHT_Y0, 0.040f + grow)
            bar(WEIGHT_X0, WEIGHT_Y0, WEIGHT_X1, WEIGHT_Y1, 0.120f + grow, Paint.Cap.BUTT)
            bar(0.750f, 0.701f, 0.686f, 0.773f, 0.080f + grow)
            part.rewind()
            part.addCircle(PIVOT_X * s, PIVOT_Y * s, (0.066f + grow / 2f) * s, Path.Direction.CW)
            whole.op(part, Path.Op.UNION)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val s = minOf(w, h).toFloat()
        tube.rewind()
        tube.moveTo(PIVOT_X * s, PIVOT_Y * s)
        tube.lineTo(0.883f * s, 0.400f * s)
        tube.quadTo(0.881f * s, 0.551f * s, 0.769f * s, 0.679f * s)
        buildShadows(s)
    }

    private companion object {
        /** The cap on the spindle. */
        val SPINDLE = 0xFFD6D1C8.toInt()
        val DARK = 0xFF100F0E.toInt()
        val RING = 0xFF3E3B37.toInt()
        val SHADE = 0xFF706B65.toInt()
        val METAL = 0xFFBEBAB2.toInt()
        val GLINT = 0xFFFAF8F3.toInt()
        const val TIP_X = 0.695f
        const val TIP_Y = 0.765f
        const val PIVOT_X = 0.887f
        const val PIVOT_Y = 0.173f
        /** The two ends of the counterweight. */
        const val WEIGHT_X0 = 0.887f
        const val WEIGHT_Y0 = 0.130f
        const val WEIGHT_X1 = 0.887f
        const val WEIGHT_Y1 = 0.040f
        /** Where the parked arm rests. */
        const val REST_X = 0.952f
        const val REST_Y = 0.505f
        /** Degrees the parked arm sits out from the playing position. */
        const val SWING = 11f
        val SHADOW_GROW = floatArrayOf(0.050f, 0.028f, 0.008f)
        val SHADOW_ALPHA = intArrayOf(22, 30, 44)
        /** Light across the counterweight: from, to (in its width) and colour. */
        val WEIGHT_BANDS = arrayOf(
            Triple(-0.50f, -0.28f, 0xFF706B65.toInt()),
            Triple(-0.28f, 0.02f, 0xFFBEBAB2.toInt()),
            Triple(0.02f, 0.24f, 0xFFFAF8F3.toInt()),
            Triple(0.24f, 0.50f, 0xFF96918A.toInt()),
        )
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

    private val plate = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val round = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setOval(0, 0, view.width, view.height)
    }

    /** Aurum: each song sits on a brass-edged plate with a round cover. */
    override fun dispatchDraw(canvas: Canvas) {
        if (Theme.aurum) {
            if (art.outlineProvider !== round) { art.outlineProvider = round; art.clipToOutline = true }
            val x = dpf(10f); val y = dpf(3f); val r = dpf(6f)
            plate.style = android.graphics.Paint.Style.FILL; plate.color = Theme.c.surface
            canvas.drawRoundRect(x, y, width - x, height - y, r, r, plate)
            plate.style = android.graphics.Paint.Style.STROKE; plate.strokeWidth = dpf(1f); plate.color = Theme.c.line
            canvas.drawRoundRect(x, y, width - x, height - y, r, r, plate)
        }
        if (Theme.tape) {
            // A tape spine: outlined label with a coloured end.
            val x = dpf(10f); val y = dpf(3f)
            plate.style = android.graphics.Paint.Style.FILL; plate.color = Theme.c.surface
            canvas.drawRect(x, y, width - x, height - y, plate)
            plate.color = if ((title.text.hashCode() and 1) == 0) Theme.c.accent else Theme.c.accent2
            canvas.drawRect(x, y, x + dpf(7f), height - y, plate)
            plate.style = android.graphics.Paint.Style.STROKE; plate.strokeWidth = dpf(1.5f); plate.color = Theme.c.line
            canvas.drawRect(x, y, width - x, height - y, plate)
        }
        if (Theme.aurora) {
            if (art.outlineProvider !== round) { art.outlineProvider = round; art.clipToOutline = true }
            val x = dpf(10f); val y = dpf(3f); val r = height / 2f
            plate.style = android.graphics.Paint.Style.FILL; plate.color = Theme.c.surface
            canvas.drawRoundRect(x, y, width - x, height - y, r, r, plate)
        }
        super.dispatchDraw(canvas)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Theme.aurora) { scaleX = 0.86f; scaleY = 0.86f; alpha = 0f; animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).start() }
        if (Theme.tape) { rotationX = -50f; alpha = 0.2f; animate().rotationX(0f).alpha(1f).setDuration(220).start() }
    }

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
    else Artwork.bind(art, track?.uri, track?.uri?.toString() ?: title, dp(widthDp))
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
