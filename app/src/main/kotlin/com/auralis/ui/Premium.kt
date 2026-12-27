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

/** Cassette: the cover is the tape's inlay card, and the tape winds from one reel to the other. */
internal class CassetteView(context: Context) : ThemedCover(context) {
    private val shell = Art.get(context, R.drawable.cassette_shell)
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val face = runCatching { Typeface.createFromAsset(context.assets, "fonts/barlow.ttf") }.getOrDefault(Typeface.DEFAULT_BOLD)
    private var angle = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        setPadding((w * 0.2f).toInt(), (h * 0.01f).toInt(), (w * 0.2f).toInt(), (h * 0.39f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        angle = (angle + step() * 0.12f) % 360f
        rect.set(paddingLeft.toFloat(), paddingTop.toFloat(), width - paddingRight.toFloat(), height - paddingBottom.toFloat())
        shadow(canvas, rect, s * 0.02f, s * 0.035f)
        drawArt(canvas, s * 0.018f)
        // Everything below is in the shell picture's own 1000 x 640 units.
        val k = width * 0.95f / 1000f
        canvas.save()
        canvas.translate(width * 0.025f, height - 640f * k - s * 0.012f)
        canvas.scale(k, k)
        rect.set(6f, 6f, 994f, 634f)
        shadow(canvas, rect, 36f, 30f)
        fill(0xFF0D0C0C.toInt()); rect.set(228f, 254f, 772f, 418f); canvas.drawRoundRect(rect, 80f, 80f, paint)
        canvas.save()
        clip.rewind(); clip.addRoundRect(rect, 80f, 80f, Path.Direction.CW); canvas.clipPath(clip)
        val done = progress.coerceIn(0f, 1f)
        reel(canvas, 340f, sqrt(46f * 46f + (150f * 150f - 46f * 46f) * (1f - done)), angle)
        reel(canvas, 660f, sqrt(46f * 46f + (150f * 150f - 46f * 46f) * done), angle)
        canvas.restore()
        paint.shader = null; paint.color = Color.WHITE
        rect.set(0f, 0f, 1000f, 640f); canvas.drawBitmap(shell, null, rect, paint)
        ink.typeface = face; ink.color = 0xFF2A2420.toInt()
        ink.textSize = 50f
        canvas.drawText(TextUtils.ellipsize(songTitle, ink, 750f, TextUtils.TruncateAt.END).toString(), 150f, 84f, ink)
        ink.textSize = 32f; ink.color = 0xFF6F5F4C.toInt()
        canvas.drawText(TextUtils.ellipsize(songArtist, ink, 750f, TextUtils.TruncateAt.END).toString(), 150f, 120f, ink)
        ink.textSize = 80f; ink.color = 0xFFB4532A.toInt()
        canvas.drawText("A", 84f, 118f, ink)
        canvas.restore()
        nextFrame()
    }

    private fun reel(c: Canvas, x: Float, tape: Float, turn: Float) {
        val y = 336f
        fill(0xFF35231A.toInt()); c.drawCircle(x, y, tape, paint)
        line(0x18FFFFFF, 2f)
        var ring = 58f
        while (ring < tape) { c.drawCircle(x, y, ring, paint); ring += 11f }
        fill(0xFFF2EEE4.toInt()); c.drawCircle(x, y, 46f, paint)
        fill(0xFF141212.toInt()); c.drawCircle(x, y, 27f, paint)
        c.save(); c.rotate(turn, x, y)
        fill(0xFFF2EEE4.toInt())
        for (i in 0 until 6) { c.drawRect(x - 4f, y - 29f, x + 4f, y - 17f, paint); c.rotate(60f, x, y) }
        c.restore()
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
