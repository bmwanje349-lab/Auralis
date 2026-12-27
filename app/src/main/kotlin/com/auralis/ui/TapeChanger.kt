package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.widget.ImageView
import kotlin.math.*

/** One tape in the rack: the song's cover, read into [art], and its name for a tape that has no picture. */
internal class Tape(val art: ImageView, val title: String)

/**
 * Cassette: the covers on the shuffle card, as tapes standing in a bay cut into the deck. While music plays the
 * front tape's reels turn, and every so often it is flipped down and filed at the back while the next one steps up
 * and catches the light. When nothing plays the rack stands still and nothing is redrawn.
 */
internal class TapeChanger(context: Context, private val tapes: List<Tape>, private val playing: () -> Boolean) :
    View(context) {

    private val shell = Art.get(context, R.drawable.cassette_shell)
    private val gloss = Art.get(context, R.drawable.cassette_gloss)
    private val label = cassetteLabel()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val box = RectF()
    private val bay = RectF()
    private val camera = Camera()
    private val tilt = Matrix()
    private val seen = Rect()

    /** How many tapes have been filed; the front one is this far along the list. */
    private var turns = 0
    /** Seconds since the front tape arrived, or since the flip began. */
    private var time = 0f
    private var flipping = false
    private var angle = 0f
    private var last = 0L
    private var scrolledAt = 0L

    /**
     * A tape painted into pictures of its own, in ordinary memory: [face] is the shell and label with the reel
     * window left open, [whole] has the reels in it too. Only an upright front tape is drawn part by part, so that
     * its reels can turn; a tape that is askew or tipping is one flat picture, which every phone can bend safely.
     */
    private class Painted(val picture: Drawable?, val face: Bitmap) {
        var whole: Bitmap? = null
        /** Whether [whole] shows the reels where they are now. */
        var fresh = false
    }

    private val pictured = HashMap<Tape, Painted>()

    private var tapeW = 0f
    private var tapeH = 0f
    private var centre = 0f
    private var floor = 0f
    private val d = resources.displayMetrics.density

    fun scrolled() { scrolledAt = SystemClock.uptimeMillis() }

    /** Starts the rack moving if music is playing; harmless to call often. */
    fun wake() { if (last == 0L && moves()) invalidate() }

    /** Stops at once, every tape squarely in its place. */
    fun rest() {
        flipping = false
        time = SHEEN
        last = 0L
        invalidate()
    }

    private fun moves() = playing() && ValueAnimator.areAnimatorsEnabled() && isShown && getGlobalVisibleRect(seen)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bay.set(d, d, w - d, h - d * 2f)
        tapeW = min(bay.width() - 24f * d, (bay.height() - 18f * d - 2 * STEP * d) / 0.64f).coerceAtLeast(1f)
        tapeH = tapeW * 0.64f
        centre = bay.centerX()
        floor = bay.centerY() + (tapeH + 2 * STEP * d) / 2f
        time = SHEEN
        pictured.clear()
    }

    private fun painted(tape: Tape): Painted {
        var picture: Drawable? = tape.art.drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        pictured[tape]?.let { if (it.picture === picture) return it }
        val face = Bitmap.createBitmap(tapeW.roundToInt().coerceAtLeast(1), tapeH.roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888)
        val c = Canvas(face)
        c.scale(face.width / 1000f, face.width / 1000f)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f)
        c.drawBitmap(shell, null, box, paint)
        printLabel(c, tape, picture)
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f)
        c.drawBitmap(gloss, null, box, paint)
        return Painted(picture, face).also { pictured[tape] = it }
    }

    /** The reels as they stand at [turn], with the tape's face over them. */
    private fun whole(tape: Painted, turn: Float): Bitmap {
        val kept = tape.whole
        if (kept != null && tape.fresh) return kept
        // Painted over the old picture, so that turning the rack asks for no new memory.
        val picture = kept ?: Bitmap.createBitmap(tape.face.width, tape.face.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(picture)
        picture.eraseColor(Color.TRANSPARENT)
        c.scale(picture.width / 1000f, picture.width / 1000f)
        c.save()
        cassetteWindow(c, paint, clip, 68f, 0.42f, turn)
        c.restore()
        paint.shader = null
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f)
        c.drawBitmap(tape.face, null, box, paint)
        tape.whole = picture
        tape.fresh = true
        return picture
    }

    override fun onDraw(canvas: Canvas) {
        val live = moves()
        val now = SystemClock.uptimeMillis()
        val settled = now - scrolledAt >= SETTLE_MS
        // A flip that has begun is always finished, so a pause never leaves a tape half way.
        val going = (live || flipping) && settled && isShown
        val passed = if (going && last != 0L) min((now - last) / 1000f, 0.05f) else 0f
        last = if (going) now else 0L
        if (live) angle = (angle + passed * 150f) % 360f
        time += passed
        if (flipping && time >= FLIP) {
            flipping = false
            time = 0f
            if (tapes.isNotEmpty()) turns = (turns + 1) % tapes.size
        } else if (!flipping && live && tapes.size > 1 && time >= HOLD) {
            flipping = true
            time = 0f
            // The tapes are pictured again, with their reels where they have just stopped.
            for (made in pictured.values) made.fresh = false
        }

        well(canvas)
        canvas.save()
        canvas.clipRect(bay)
        rack(canvas)
        canvas.restore()
        rim(canvas)

        when {
            !isShown -> Unit
            !settled -> postInvalidateDelayed(SETTLE_MS)
            live || flipping -> postInvalidateOnAnimation()
            // Paused: look again now and then, as a cover may only just have been read.
            else -> postInvalidateDelayed(600L)
        }
    }

    private fun rack(c: Canvas) {
        val count = tapes.size
        if (count == 0) return
        fun tape(place: Int) = tapes[(turns + place) % count]
        if (!flipping) {
            for (place in count - 1 downTo 0) {
                val shine = if (place == 0 && time < SHEEN) time / SHEEN else -1f
                draw(c, tape(place), place.toFloat(), 0f, 0f, if (place == 0) angle else 30f, shine)
            }
            return
        }
        val p = (time / FLIP).coerceIn(0f, 1f)
        // The front tape tips over until it is edge on, and only then moves to the back, so nothing pops through.
        val falling = p < TIP
        if (!falling) {
            val v = smooth((p - TIP) / (1f - TIP))
            draw(c, tape(0), (count - 1).toFloat(), 86f * (1f - v), -12f * d * (1f - v), 30f, -1f)
        }
        // The others step forward together, going a little past their places and settling back.
        val u = ((p - 0.24f) / 0.62f).coerceIn(0f, 1f) - 1f
        val step = 1f + u * u * (2.2f * u + 1.2f)
        for (place in count - 1 downTo 1) draw(c, tape(place), place - step, 0f, 0f, if (place == 1) angle else 30f, -1f)
        if (falling) {
            val v = p / TIP
            draw(c, tape(0), 0f, 86f * v * v, -6f * d * sin(v * PI.toFloat() / 2f), angle, -1f)
        }
    }

    /**
     * One tape, [place] steps from the front, tipped [lean] degrees about its lower edge and raised by [lift].
     * [shine] from 0 to 1 carries a band of light across it.
     */
    private fun draw(c: Canvas, tape: Tape, place: Float, lean: Float, lift: Float, turn: Float, shine: Float) {
        val size = 1f - place * 0.075f
        val w = tapeW * size
        val h = tapeH * size
        val bottom = floor - place * STEP * d + lift
        c.save()
        if (lean != 0f) {
            camera.save()
            camera.setLocation(0f, 0f, -9f * d)
            camera.rotateX(lean)
            camera.getMatrix(tilt)
            camera.restore()
            tilt.preTranslate(-centre, -bottom)
            tilt.postTranslate(centre, bottom)
            c.concat(tilt)
        }
        // The tapes behind stand a little askew, so that each cover shows.
        c.rotate(askew(place), centre, bottom - h / 2f)
        c.translate(centre - w / 2f, bottom - h)
        c.scale(w / 1000f, w / 1000f)

        paint.shader = null
        paint.style = Paint.Style.FILL
        for (i in 1..5) {
            paint.color = 0x1A000000
            box.set(-i * 5f, -i * 4f + 18f, 1000f + i * 5f, 640f + i * 6f)
            c.drawRoundRect(box, 44f + i * 5f, 44f + i * 5f, paint)
        }

        val made = painted(tape)
        paint.shader = null
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f)
        if (place == 0f && lean == 0f) {
            // Smaller than on the player, so the hubs are drawn a little bigger for their turning to be seen.
            cassetteWindow(c, paint, clip, 68f, 0.42f, turn)
            paint.shader = null
            paint.color = Color.WHITE
            box.set(0f, 0f, 1000f, 640f)
            c.drawBitmap(made.face, null, box, paint)
        } else {
            c.drawBitmap(whole(made, turn), null, box, paint)
        }

        // Tapes further back stand in the shade of the bay.
        val shade = (place.coerceAtLeast(0f) * 40f).toInt().coerceIn(0, 120)
        if (shade > 0) {
            paint.color = Color.argb(shade, 8, 7, 8)
            box.set(2f, 2f, 998f, 638f)
            c.drawRoundRect(box, 34f, 34f, paint)
        }
        if (shine >= 0f) {
            val x = -420f + 1840f * smooth(shine)
            paint.color = Color.WHITE
            paint.shader = LinearGradient(x - 200f, 0f, x + 200f, 120f,
                intArrayOf(0, 0x30FFF4DE, 0x8CFFFFFF.toInt(), 0x30FFF4DE, 0), floatArrayOf(0f, 0.35f, 0.5f, 0.65f, 1f),
                Shader.TileMode.CLAMP)
            box.set(2f, 2f, 998f, 638f)
            c.drawRoundRect(box, 34f, 34f, paint)
            paint.shader = null
        }
        c.restore()
    }

    /** Degrees a tape leans sideways at [place]: none at the front, then one way and the other. */
    private fun askew(place: Float): Float {
        val at = place.coerceIn(0f, (LEAN.size - 1).toFloat())
        val i = at.toInt().coerceAtMost(LEAN.size - 2)
        return LEAN[i] + (LEAN[i + 1] - LEAN[i]) * (at - i)
    }

    private fun printLabel(c: Canvas, tape: Tape, picture: Drawable?) {
        val bitmap = (picture as? BitmapDrawable)?.bitmap
        c.save()
        c.clipPath(label)
        box.set(52f, 46f, 948f, 500f)
        paint.shader = null
        if (bitmap != null) {
            // The middle of the cover, cropped to the label's shape.
            val wide = min(bitmap.width.toFloat(), bitmap.height * box.width() / box.height())
            val tall = wide * box.height() / box.width()
            val l = ((bitmap.width - wide) / 2f).toInt()
            val t = ((bitmap.height - tall) / 2f).toInt()
            paint.color = Color.WHITE
            c.drawBitmap(bitmap, Rect(l, t, l + wide.toInt(), t + tall.toInt()), box, paint)
        } else {
            paint.color = (picture as? PlaceholderCover)?.plate ?: Theme.c.accent
            c.drawRect(box, paint)
            ink.typeface = Theme.font(780)
            ink.textSize = 76f
            ink.textAlign = Paint.Align.CENTER
            ink.color = 0xFFF8EFDC.toInt()
            ink.setShadowLayer(6f, 0f, 3f, 0xB0000000.toInt())
            c.drawText(TextUtils.ellipsize(tape.title, ink, 800f, TextUtils.TruncateAt.END).toString(), 500f, 165f, ink)
        }
        c.restore()
    }

    /** The bay the tapes stand in: dark inside, shaded under its upper edge. */
    private fun well(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, bay.top, 0f, bay.bottom,
            intArrayOf(0xFF070708.toInt(), 0xFF1B1A1C.toInt(), 0xFF2A282A.toInt()), floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP)
        c.drawRoundRect(bay, 14f * d, 14f * d, paint)
        paint.shader = null
    }

    private fun rim(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, bay.top, 0f, bay.top + 16f * d, 0xB0000000.toInt(), 0, Shader.TileMode.CLAMP)
        c.save()
        clip.rewind()
        clip.addRoundRect(bay, 14f * d, 14f * d, Path.Direction.CW)
        c.clipPath(clip)
        c.drawRect(bay.left, bay.top, bay.right, bay.top + 16f * d, paint)
        c.restore()
        // Dark where the cut starts, bright where its lower lip meets the light.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.shader = LinearGradient(0f, bay.top, 0f, bay.bottom,
            intArrayOf(0xE0000000.toInt(), 0x60000000, 0xC0FFFFFF.toInt()), floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP)
        c.drawRoundRect(bay, 14f * d, 14f * d, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    private companion object {
        /** How far each tape stands above the one in front, in dp. */
        const val STEP = 22f
        const val HOLD = 2.6f
        const val FLIP = 1.15f
        const val SHEEN = 0.9f
        /** The part of a flip spent tipping the front tape over. */
        const val TIP = 0.42f
        const val SETTLE_MS = 180L
        val LEAN = floatArrayOf(0f, -5f, 4.5f)
    }
}

/**
 * The shuffle mark as an enamel dial: a steel rim, a black face and two tracks that cross, one passing over the
 * other, each ending in a solid arrowhead.
 */
internal class ShuffleDial : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rising = Path().apply {
        moveTo(8.5f, 25f); lineTo(12f, 25f); cubicTo(18.5f, 25f, 19.5f, 15f, 26f, 15f); lineTo(27.5f, 15f)
    }
    private val falling = Path().apply {
        moveTo(8.5f, 15f); lineTo(12f, 15f); cubicTo(18.5f, 15f, 19.5f, 25f, 26f, 25f); lineTo(27.5f, 25f)
    }
    private val heads = Path().apply {
        for (y in floatArrayOf(15f, 25f)) { moveTo(26.5f, y - 4.2f); lineTo(33f, y); lineTo(26.5f, y + 4.2f); close() }
    }

    override fun draw(canvas: Canvas) {
        val s = min(bounds.width(), bounds.height()) / 40f
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(s, s)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, 0f, 0f, 40f,
            intArrayOf(Color.WHITE, 0xFF9A9DA4.toInt(), 0xFF4A4C52.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(20f, 20f, 20f, paint)
        paint.shader = RadialGradient(20f, 14f, 24f, 0xFF37363A.toInt(), 0xFF0C0C0D.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(20f, 20f, 17.6f, paint)

        val cream = LinearGradient(0f, 11f, 0f, 29f, 0xFFFFF6E2.toInt(), 0xFFF2B765.toInt(), Shader.TileMode.CLAMP)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = cream
        paint.strokeWidth = 2.9f
        canvas.drawPath(rising, paint)
        // A dark edge round the upper track parts it from the one below.
        paint.shader = null
        paint.color = 0xFF1C1B1E.toInt()
        paint.strokeWidth = 6.2f
        canvas.save()
        canvas.clipRect(14f, 12f, 24f, 28f)
        canvas.drawPath(falling, paint)
        canvas.restore()
        paint.color = Color.BLACK
        paint.shader = cream
        paint.strokeWidth = 2.9f
        canvas.drawPath(falling, paint)
        paint.style = Paint.Style.FILL
        canvas.drawPath(heads, paint)
        paint.shader = null
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
