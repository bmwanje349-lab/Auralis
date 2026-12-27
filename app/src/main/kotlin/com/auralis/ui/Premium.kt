package com.auralis

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlin.math.*

/** The rendered pictures of the painted app themes, decoded once. */
internal object Art {
    private val cache = object : LruCache<Int, Bitmap>(24 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
    }

    fun get(context: Context, res: Int): Bitmap = cache.get(res)
        ?: BitmapFactory.decodeResource(context.resources, res).also { cache.put(res, it) }

    /** The theme's backdrop, or null for the plain Auralis look. [scrim] darkens it behind long lists. */
    fun backdrop(context: Context, scrim: Int = 0): Drawable? {
        val res = when {
            Theme.aurum -> R.drawable.bg_aurum
            Theme.tape -> R.drawable.bg_deck
            Theme.aurora -> R.drawable.bg_aurora
            else -> return null
        }
        return Backdrop(get(context, res), scrim)
    }

    /** The face of the play button: brass, steel or white. */
    fun playFace(context: Context): Drawable = when {
        Theme.aurum -> BitmapDrawable(context.resources, get(context, R.drawable.wood_knob))
        Theme.tape -> BitmapDrawable(context.resources, get(context, R.drawable.knob_steel))
        else -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.WHITE, 0xFFCDEFE4.toInt()))
            .apply { shape = GradientDrawable.OVAL }
    }
}

/** Fills its bounds with the picture, cropping rather than stretching. */
private class Backdrop(private val picture: Bitmap, private val scrim: Int) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = Matrix()

    override fun onBoundsChange(bounds: Rect) {
        val scale = max(bounds.width().toFloat() / picture.width, bounds.height().toFloat() / picture.height)
        place.setScale(scale, scale)
        place.postTranslate(bounds.left + (bounds.width() - picture.width * scale) / 2f, bounds.top.toFloat())
    }

    override fun draw(canvas: Canvas) {
        canvas.drawBitmap(picture, place, paint)
        if (scrim != 0) canvas.drawColor(scrim)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** A themed frame around the cover on the player page. */
internal abstract class ThemedCover(context: Context) : ImageView(context) {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    protected val clip = Path()
    protected val rect = RectF()
    private var last = 0L
    var spinning = false
        set(v) { if (field != v) { field = v; last = 0L; invalidate() } }
    var progress = 0f
        set(v) { if (abs(field - v) > 0.001f) { field = v; invalidate() } }
    var glow = Theme.c.accent
        set(v) { field = v; invalidate() }
    var songTitle = ""
    var songArtist = ""

    init { scaleType = ScaleType.CENTER_CROP; outlineProvider = null }

    fun label(title: String, artist: String) { songTitle = title; songArtist = artist; invalidate() }

    /** Milliseconds since the last frame while playing, else zero. */
    protected fun step(): Long {
        val now = SystemClock.uptimeMillis()
        val passed = if (spinning && last != 0L) min(now - last, 100L) else 0L
        last = now
        return passed
    }

    protected fun nextFrame() { if (spinning && isShown) postInvalidateDelayed(32L) }

    protected fun fill(color: Int) { paint.shader = null; paint.style = Paint.Style.FILL; paint.color = color }

    protected fun line(color: Int, width: Float) {
        paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
        paint.color = color; paint.strokeWidth = width
    }

    /** A soft shadow under a rounded rectangle. */
    protected fun shadow(c: Canvas, box: RectF, round: Float, spread: Float, color: Int = Color.BLACK) {
        for (i in 8 downTo 1) {
            val d = spread * i / 8f
            fill(alpha(color, 11))
            c.drawRoundRect(box.left - d, box.top - d + spread * 0.5f, box.right + d, box.bottom + d + spread * 0.5f, round + d, round + d, paint)
        }
    }

    @android.annotation.SuppressLint("WrongCall")
    protected fun drawArt(c: Canvas, round: Float) {
        clip.rewind()
        rect.set(paddingLeft.toFloat(), paddingTop.toFloat(), (width - paddingRight).toFloat(), (height - paddingBottom).toFloat())
        clip.addRoundRect(rect, round, round, Path.Direction.CW)
        c.save(); c.clipPath(clip); super.onDraw(c); c.restore()
    }
}

/** Aurum: a turntable. The cover is the record's label and the arm tracks inward as the song plays. */
internal class VinylView(context: Context) : ThemedCover(context) {
    private val disc = Art.get(context, R.drawable.vinyl)
    private val sheen = Art.get(context, R.drawable.vinyl_sheen)
    private val wooden = WoodArm(context)
    private var angle = 0f
    /** 0 with the arm lifted and parked, 1 with it on the record. */
    private var down = 0f
    private var armTime = 0L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val s = min(w, h).toFloat()
        val r = s * 0.46f * 0.59f
        setPadding((s * CX - r).toInt(), (s * CY - r).toInt(), (w - s * CX - r).toInt(), (h - s * CY - r).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        angle = (angle + step() * 0.2f) % 360f
        val cx = s * CX; val cy = s * CY; val r = s * 0.46f
        paint.style = Paint.Style.FILL; paint.color = Color.BLACK
        paint.shader = RadialGradient(cx, cy + s * 0.025f, r * 1.12f, intArrayOf(0xD0000000.toInt(), 0x90000000.toInt(), 0), floatArrayOf(0.84f, 0.92f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy + s * 0.025f, r * 1.12f, paint)
        paint.shader = null
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.save(); canvas.rotate(angle, cx, cy)
        canvas.drawBitmap(disc, null, rect, paint)
        var picture = drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        if (picture is PlaceholderCover) drawSleeveLabel(canvas, paint, rect, cx, cy, r * 0.59f, picture.label)
        else drawArt(canvas, r)
        canvas.restore()
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawBitmap(sheen, null, rect, paint)
        line(0xFFD6AC5A.toInt(), s * 0.006f); canvas.drawCircle(cx, cy, r * 0.595f, paint)
        fill(0xFFE9D5A4.toInt()); canvas.drawCircle(cx, cy, s * 0.018f, paint)
        fill(0xFF3A2A12.toInt()); canvas.drawCircle(cx, cy, s * 0.006f, paint)
        val now = SystemClock.uptimeMillis()
        val passed = if (armTime == 0L) 0L else min(now - armTime, 50L)
        armTime = now
        arm(canvas, s, passed)
        nextFrame()
    }

    private fun arm(c: Canvas, s: Float, passed: Long) {
        // Going down it swings in first and then lowers; on pause it lifts first and then swings out.
        val target = if (spinning) 1f else 0f
        down = if (down < target) min(target, down + passed / 700f) else max(target, down - passed / 700f)
        val inward = ease(down / 0.75f)
        val height = 1f - ease((down - 0.65f) / 0.35f)
        // In the groove it rides the record's slight warp, once a turn.
        val ride = if (spinning && down == 1f) 0.2f * sin(Math.toRadians(angle.toDouble())).toFloat() else 0f
        val playing = -15f + 12.5f * progress.coerceIn(0f, 1f) + ride
        wooden.drawRest(c, s * 0.955f, s * 0.37f, s)
        wooden.draw(c, s, s * 0.86f, s * 0.16f, PARKED + (playing - PARKED) * inward, height)
        if (down != target && isShown) postInvalidateOnAnimation()
    }

    private fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private companion object { const val CX = 0.47f; const val CY = 0.52f; const val PARKED = -22f }
}

/** Something that stands in for the cover of the playing song and moves while it plays. */
internal interface PlayingCover {
    var moving: Boolean
}

/** The paper of the shell, less the reel window: where the artwork is printed. In the shell's 1000 x 640 units. */
private fun cassetteLabel() = Path().apply {
    fillType = Path.FillType.EVEN_ODD
    addRoundRect(RectF(52f, 46f, 948f, 500f), 22f, 22f, Path.Direction.CW)
    addRoundRect(RectF(197f, 233f, 803f, 440f), 103f, 103f, Path.Direction.CW)
}

private fun cassetteReel(c: Canvas, paint: Paint, x: Float, tape: Float, hub: Float, turn: Float) {
    val y = 336f
    paint.style = Paint.Style.FILL
    paint.color = Color.BLACK
    // The wound tape: brown oxide, darker towards the hub, with the fine rings of its layers.
    paint.shader = RadialGradient(x, y, tape.coerceAtLeast(1f), intArrayOf(0xFF1E120C.toInt(), 0xFF4A2F20.toInt(), 0xFF2A1A12.toInt()),
        floatArrayOf(0.3f, 0.82f, 1f), Shader.TileMode.CLAMP)
    c.drawCircle(x, y, tape, paint)
    paint.shader = null
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.4f
    paint.color = 0x22FFD9B0
    var ring = hub + 6f
    while (ring < tape) { c.drawCircle(x, y, ring, paint); ring += 6f }
    paint.style = Paint.Style.FILL
    paint.color = Color.BLACK
    // Two glints lying across the layers; they stay put while the reel turns.
    paint.shader = SweepGradient(x, y, intArrayOf(0, 0x40FFDFC0, 0, 0, 0x28FFDFC0, 0, 0), floatArrayOf(0f, 0.1f, 0.2f, 0.5f, 0.6f, 0.7f, 1f))
    c.drawCircle(x, y, tape, paint)
    // The moulded hub.
    paint.shader = RadialGradient(x - hub * 0.35f, y - hub * 0.45f, hub * 1.7f,
        intArrayOf(Color.WHITE, 0xFFD9D4C8.toInt(), 0xFF7F7A70.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    c.drawCircle(x, y, hub, paint)
    paint.shader = null
    paint.color = 0xFF0C0B0B.toInt()
    c.drawCircle(x, y, hub * 0.6f, paint)
    c.save(); c.rotate(turn, x, y)
    paint.color = 0xFFE4DFD3.toInt()
    for (i in 0 until 6) { c.drawRoundRect(x - hub * 0.09f, y - hub * 0.63f, x + hub * 0.09f, y - hub * 0.36f, 3f, 3f, paint); c.rotate(60f, x, y) }
    paint.color = 0xFF6D685F.toInt()
    c.drawCircle(x, y - hub * 0.8f, hub * 0.07f, paint)
    c.restore()
}

/** The window behind the shell, with both reels; [done] is how much of the tape has wound across. */
private fun cassetteWindow(c: Canvas, paint: Paint, clip: Path, hub: Float, done: Float, turn: Float) {
    val box = RectF(228f, 254f, 772f, 418f)
    paint.shader = null
    paint.style = Paint.Style.FILL
    paint.color = 0xFF0D0C0C.toInt()
    c.drawRoundRect(box, 80f, 80f, paint)
    c.save()
    clip.rewind(); clip.addRoundRect(box, 80f, 80f, Path.Direction.CW); c.clipPath(clip)
    val core = hub * hub
    cassetteReel(c, paint, 340f, sqrt(core + (150f * 150f - core) * (1f - done)), hub, turn)
    cassetteReel(c, paint, 660f, sqrt(core + (150f * 150f - core) * done), hub, turn)
    c.restore()
}

/** Cassette: the artwork is printed on the tape's own label, and the tape winds from one reel to the other. */
internal class CassetteView(context: Context) : ThemedCover(context) {
    private val shell = Art.get(context, R.drawable.cassette_shell)
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val face = runCatching { Typeface.createFromAsset(context.assets, "fonts/barlow.ttf") }.getOrDefault(Typeface.DEFAULT_BOLD)
    private val label = cassetteLabel()
    private val gloss = Art.get(context, R.drawable.cassette_gloss)
    private var angle = 0f
    private var k = 1f
    private var left = 0f
    private var top = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        k = min(w * 0.99f / 1000f, h * 0.96f / 640f)
        left = (w - 1000f * k) / 2f
        top = (h - 640f * k) / 2f
        // The picture is laid out to fill the label exactly.
        setPadding((left + 52f * k).toInt(), (top + 46f * k).toInt(),
            (w - left - 948f * k).toInt(), (h - top - 500f * k).toInt())
    }

    /** A song with no picture: one big reel in place of the cassette, its tape running off as the song plays. */
    private fun reel(canvas: Canvas, sleeve: PlaceholderCover) {
        val side = min(width, height) * 0.94f
        rect.set((width - side) / 2f, (height - side) / 2f, (width + side) / 2f, (height + side) / 2f)
        val round = side * 0.07f
        shadow(canvas, rect, round, side * 0.04f)
        clip.rewind()
        clip.addRoundRect(rect, round, round, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        TapeReel.draw(canvas, paint, rect, angle, 1f - 0.25f * progress.coerceIn(0f, 1f), sleeve.plate)
        canvas.restore()
        line(0x66FFFFFF, side * 0.004f)
        canvas.drawRoundRect(rect, round, round, paint)
    }

    @android.annotation.SuppressLint("WrongCall")
    override fun onDraw(canvas: Canvas) {
        angle = (angle + step() * 0.12f) % 360f
        var picture = drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        if (picture is PlaceholderCover && TapeReel.active) {
            reel(canvas, picture)
            nextFrame()
            return
        }
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(k, k)
        rect.set(6f, 6f, 994f, 634f)
        shadow(canvas, rect, 36f, 34f)
        cassetteWindow(canvas, paint, clip, 46f, progress.coerceIn(0f, 1f), angle)
        paint.shader = null; paint.color = Color.WHITE
        rect.set(0f, 0f, 1000f, 640f); canvas.drawBitmap(shell, null, rect, paint)
        canvas.restore()

        // The artwork over the paper, leaving the reel window open.
        clip.rewind()
        clip.addPath(label, Matrix().apply { setScale(k, k); postTranslate(left, top) })
        clip.fillType = Path.FillType.EVEN_ODD
        canvas.save(); canvas.clipPath(clip); super.onDraw(canvas); canvas.restore()
        clip.fillType = Path.FillType.WINDING

        canvas.save()
        canvas.translate(left, top)
        canvas.scale(k, k)
        // Shade at the head of the label so the writing reads on any artwork.
        canvas.save(); canvas.clipPath(label)
        paint.style = Paint.Style.FILL; paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, 46f, 0f, 232f, 0xD9000000.toInt(), 0, Shader.TileMode.CLAMP)
        canvas.drawRect(52f, 46f, 948f, 232f, paint)
        // The three stripes of the old sleeve, along the foot.
        fill(0xFFB4532A.toInt()); canvas.drawRect(52f, 458f, 948f, 478f, paint)
        fill(0xFFDA8A3A.toInt()); canvas.drawRect(52f, 482f, 948f, 492f, paint)
        fill(0xFFE8B562.toInt()); canvas.drawRect(52f, 495f, 948f, 500f, paint)
        canvas.restore()
        line(0xFF141212.toInt(), 10f); rect.set(197f, 233f, 803f, 440f); canvas.drawRoundRect(rect, 103f, 103f, paint)
        // Paper grain, worn edges and the shine of the plastic, over the print.
        paint.shader = null; paint.style = Paint.Style.FILL; paint.color = Color.WHITE
        rect.set(0f, 0f, 1000f, 640f); canvas.drawBitmap(gloss, null, rect, paint)

        fill(0xFFF0E6D0.toInt()); canvas.drawCircle(112f, 112f, 40f, paint)
        ink.typeface = face; ink.clearShadowLayer()
        ink.textSize = 58f; ink.color = 0xFFB4532A.toInt(); ink.textAlign = Paint.Align.CENTER
        canvas.drawText("A", 112f, 133f, ink)
        ink.textAlign = Paint.Align.LEFT
        ink.setShadowLayer(8f, 0f, 3f, 0xE0000000.toInt())
        ink.textSize = 54f; ink.color = 0xFFF7EFDD.toInt()
        canvas.drawText(TextUtils.ellipsize(songTitle, ink, 750f, TextUtils.TruncateAt.END).toString(), 172f, 110f, ink)
        ink.textSize = 34f; ink.color = 0xFFDCCFB4.toInt()
        canvas.drawText(TextUtils.ellipsize(songArtist, ink, 750f, TextUtils.TruncateAt.END).toString(), 172f, 150f, ink)
        canvas.restore()
        nextFrame()
    }
}

/** The playing song's row: a little cassette with its artwork on the label, reels turning while it plays. */
internal class PlayingCassette(context: Context, private val art: ImageView) : View(context), PlayingCover {
    private val shell = Art.get(context, R.drawable.cassette_shell)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val label = cassetteLabel()
    private val gloss = Art.get(context, R.drawable.cassette_gloss)
    private val clip = Path()
    private val box = RectF()
    private var angle = 0f
    private var last = 0L
    override var moving = false
        set(v) { field = v; last = 0L; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val now = SystemClock.uptimeMillis()
        if (moving && last != 0L) angle = (angle + min(now - last, 100L) * 0.15f) % 360f
        last = now
        var picture = art.drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        if (picture is PlaceholderCover && TapeReel.active) {
            val side = min(width, height).toFloat()
            box.set((width - side) / 2f, (height - side) / 2f, (width + side) / 2f, (height + side) / 2f)
            clip.rewind()
            clip.addRoundRect(box, side * 0.14f, side * 0.14f, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            TapeReel.draw(canvas, paint, box, angle, 1f, picture.plate)
            canvas.restore()
            if (isShown) postInvalidateDelayed(if (moving) 40L else 400L)
            return
        }
        val k = min(width / 1000f, height / 640f)
        canvas.save()
        canvas.translate((width - 1000f * k) / 2f, (height - 640f * k) / 2f)
        canvas.scale(k, k)
        // Bigger hubs than on the player, so the turning can be seen at this size.
        cassetteWindow(canvas, paint, clip, 68f, 0.5f, angle)
        paint.shader = null; paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f); canvas.drawBitmap(shell, null, box, paint)

        val bitmap = (picture as? BitmapDrawable)?.bitmap
        canvas.save()
        canvas.clipPath(label)
        box.set(52f, 46f, 948f, 500f)
        if (bitmap != null) {
            // The middle band of the cover, cropped to the label's shape.
            val cut = (bitmap.width * box.height() / box.width()).toInt().coerceIn(1, bitmap.height)
            val from = (bitmap.height - cut) / 2
            paint.color = Color.WHITE
            canvas.drawBitmap(bitmap, Rect(0, from, bitmap.width, from + cut), box, paint)
        } else {
            paint.color = (picture as? PlaceholderCover)?.label ?: Theme.c.accent
            canvas.drawRect(box, paint)
        }
        canvas.restore()
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f); canvas.drawBitmap(gloss, null, box, paint)
        canvas.restore()

        if (!isShown) return
        // While still, look again now and then: the cover may only just have been read.
        postInvalidateDelayed(if (moving) 40L else 400L)
    }
}

/** Aurora: the cover floats, lit from behind in its own colour, and breathes while music plays. */
internal class GlowCoverView(context: Context) : ThemedCover(context) {
    private var time = 0L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val p = (min(w, h) * 0.075f).toInt()
        setPadding(p, p, p, p)
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        time += step()
        val breathe = 1f + 0.16f * sin(time / 900.0).toFloat()
        val round = s * 0.07f
        rect.set(paddingLeft.toFloat(), paddingTop.toFloat(), width - paddingRight.toFloat(), height - paddingBottom.toFloat())
        shadow(canvas, rect, round, s * 0.075f * breathe, blend(glow, Theme.c.accent, 0.35f))
        drawArt(canvas, round)
        line(0x55FFFFFF, s * 0.004f); canvas.drawRoundRect(rect, round, round, paint)
        nextFrame()
    }
}
