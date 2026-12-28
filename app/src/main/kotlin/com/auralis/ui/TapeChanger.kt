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

/** One tape on the drum: the song's cover, read into [art], and its name for a tape that has no picture. */
internal class Tape(val art: ImageView, val title: String)

/**
 * Cassette: the covers on the shuffle card, as tapes on a drum behind a chrome-framed window. The front tape faces
 * the listener with its reels turning; the others stand turned in towards it, all mirrored in a polished floor.
 * While music plays the drum moves round one tape at a time. When nothing plays it stands still.
 *
 * [light] is told where the light on the deck's faceplate should be, so that it runs across as the drum turns.
 */
internal class TapeChanger(context: Context, private val tapes: List<Tape>, private val playing: () -> Boolean,
    private val light: (Float) -> Unit) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val box = RectF()
    private val frame = RectF()
    private val well = RectF()
    private val turned = Matrix()
    private val flat = floatArrayOf(0f, 0f, 1000f, 0f, 1000f, 640f, 0f, 640f)
    private val corners = FloatArray(8)
    private val seen = Rect()
    private val d = resources.displayMetrics.density

    /** Places on the drum: the tapes over again until there are enough that none is seen jumping round the back. */
    private val places = if (tapes.isEmpty()) 0 else tapes.size * ((PLACES + tapes.size - 1) / tapes.size)
    private val order = IntArray(places)

    /** The place at the front. */
    private var front = 0
    /** Seconds since the front tape arrived, or since the drum began to move. */
    private var time = SHEEN
    private var moving = false
    private var last = 0L
    private var scrolledAt = 0L
    private var scrollLight = 0f

    /** A tape's face with its window cut out, the whole tape with its reels, and where those reels stand. */
    private class Painted(val picture: Drawable?, val face: Bitmap) {
        var whole: Bitmap? = null
        var left = 0f
        var right = 0f
    }

    private val pictured = HashMap<Tape, Painted>()

    private var tapeW = 0f
    private var tapeH = 0f
    private var floor = 0f

    private var wallShade: Shader? = null
    private var floorShade: Shader? = null
    private var lampShade: Shader? = null
    private var chrome: Shader? = null

    /** The page has moved to [y]; the faceplate's light moves a little with it, as on real metal. */
    fun scrolled(y: Int) {
        scrolledAt = SystemClock.uptimeMillis()
        scrollLight = y / (420f * d)
        light(REST + scrollLight)
    }

    /** Starts the drum moving if music is playing; harmless to call often. */
    fun wake() { if (last == 0L && moves()) invalidate() }

    /** Stops at once, the front tape squarely in its place. */
    fun rest() {
        moving = false
        time = SHEEN
        last = 0L
        light(REST + scrollLight)
        invalidate()
    }

    private fun moves() = playing() && ValueAnimator.areAnimatorsEnabled() && isShown && getGlobalVisibleRect(seen)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        frame.set(0f, 0f, w.toFloat(), h.toFloat())
        well.set(frame)
        well.inset(9f * d, 9f * d)
        tapeH = min(well.height() * 0.68f, well.width() * 0.57f * 0.64f).coerceAtLeast(1f)
        tapeW = tapeH / 0.64f
        floor = well.top + well.height() * 0.80f
        wallShade = LinearGradient(0f, well.top, 0f, floor,
            intArrayOf(0xFF030304.toInt(), 0xFF141318.toInt(), 0xFF2B2830.toInt()), floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP)
        // Laid over the reflections, letting less of them through the further down they go.
        floorShade = LinearGradient(0f, floor, 0f, well.bottom,
            intArrayOf(0x14121116, 0xC4121116.toInt(), 0xFF08080A.toInt()), floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP)
        lampShade = RadialGradient(well.centerX(), floor - tapeH * 0.55f, tapeW * 0.95f,
            intArrayOf(0x66FF9A32, 0x22FF7A1A, 0), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        // The bezel round the window, in the accent colour, anodised.
        val accent = Theme.c.accent
        chrome = LinearGradient(0f, 0f, w * 0.18f, h.toFloat(),
            intArrayOf(shade(accent, 0.72f), shade(accent, 0.08f), shade(accent, -0.45f), shade(accent, 0.30f),
                accent, shade(accent, -0.40f), shade(accent, 0.55f)),
            floatArrayOf(0f, 0.12f, 0.34f, 0.52f, 0.66f, 0.86f, 1f), Shader.TileMode.CLAMP)
        time = SHEEN
        pictured.clear()
    }

    override fun onDraw(canvas: Canvas) {
        val live = moves()
        val now = SystemClock.uptimeMillis()
        val settled = now - scrolledAt >= SETTLE_MS
        // A turn that has begun is always finished, so a pause never leaves the drum between two tapes.
        val going = (moving || (live && settled)) && isShown
        val passed = if (going && last != 0L) min((now - last) / 1000f, 0.05f) else 0f
        last = if (going) now else 0L
        time += passed
        if (moving && time >= TRAVEL) {
            moving = false
            time = 0f
            if (places > 0) front = (front + 1) % places
            light(REST + scrollLight)
        } else if (!moving && live && tapes.size > 1 && time >= HOLD) {
            moving = true
            time = 0f
        }
        var along = 0f
        if (moving) {
            // One unbroken motion: speed and acceleration both start and end at nothing.
            val t = (time / TRAVEL).coerceIn(0f, 1f)
            along = t * t * t * (t * (t * 6f - 15f) + 10f)
        } else if (live && places > 0) {
            // Only the tape at the front is playing. The fuller reel turns more slowly.
            pictured[tapes[front % tapes.size]]?.let {
                val run = passed * (time / SPIN_UP).coerceIn(0f, 1f) * TAPE_SPEED
                it.left = (it.left + run / radius(1f - WOUND)) % 360f
                it.right = (it.right + run / radius(WOUND)) % 360f
                it.whole?.let { old -> compose(it, old) }
            }
        }

        deck(canvas)
        canvas.save()
        canvas.clipRect(well)
        drum(canvas, front + along)
        canvas.restore()
        glass(canvas)

        when {
            !isShown -> Unit
            moving || (live && settled) -> postInvalidateOnAnimation()
            !settled -> postInvalidateDelayed(SETTLE_MS)
            // Paused: look again now and then, as a cover may only just have been read.
            else -> postInvalidateDelayed(600L)
        }
    }

    /** How far round the drum [place] is from the front: 0 at the front, negative to the left. */
    private fun offset(place: Int, at: Float): Float {
        var o = (place - at) % places
        if (o > places / 2f) o -= places
        if (o < -places / 2f) o += places
        return o
    }

    private fun drum(c: Canvas, at: Float) {
        if (places == 0) return
        // Furthest first, so that each tape covers the ones behind it.
        for (i in 0 until places) {
            var j = i
            while (j > 0 && abs(offset(order[j - 1], at)) < abs(offset(i, at))) {
                order[j] = order[j - 1]
                j--
            }
            order[j] = i
        }
        for (place in order) draw(c, tapes[place % tapes.size], offset(place, at), true)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = floorShade
        c.drawRect(well.left, floor, well.right, well.bottom, paint)
        // The edge of the floor catches the light.
        paint.shader = LinearGradient(well.left, 0f, well.right, 0f, intArrayOf(0, 0x80FFD9A8.toInt(), 0), null,
            Shader.TileMode.CLAMP)
        c.drawRect(well.left, floor, well.right, floor + d, paint)
        paint.shader = null
        for (place in order) {
            val o = offset(place, at)
            shadow(c, o)
            draw(c, tapes[place % tapes.size], o, false)
        }
    }

    /**
     * Sets [turned] to show a cassette's 1000 by 640 face, [o] places round the carousel and [depth] behind its
     * front, in true perspective. A mirrored one is the same solid seen under the floor.
     */
    private fun pose(o: Float, depth: Float, mirrored: Boolean) {
        val turn = o * STEP
        val sine = sin(turn)
        val cosine = cos(turn)
        for (i in 0 until 4) {
            val u = (flat[i * 2] / 1000f - 0.5f) * tapeW
            val high = (1f - flat[i * 2 + 1] / 640f) * tapeH
            project(u, if (mirrored) -high else high, depth, sine, cosine, i)
        }
        turned.setPolyToPoly(flat, 0, corners, 0, 4)
    }

    private fun project(u: Float, high: Float, depth: Float, sine: Float, cosine: Float, i: Int) {
        val radius = well.width() * 0.56f
        val x = radius * sine + u * cosine - depth * sine
        val z = radius * (1f - cosine) + u * sine + depth * cosine
        val far = well.width() * 2.2f
        val scale = far / (far + z)
        val eye = floor - tapeH * 1.15f
        corners[i * 2] = well.centerX() + x * scale
        corners[i * 2 + 1] = eye + (floor - high - eye) * scale
    }

    /** The soft dark patch where a tape stands on the floor. */
    private fun shadow(c: Canvas, o: Float) {
        val alpha = ((1.3f - abs(o)) / 0.15f).coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val sine = sin(o * STEP)
        val cosine = cos(o * STEP)
        val thick = tapeW * THICK
        paint.shader = null
        paint.style = Paint.Style.FILL
        for (ring in 3 downTo 1) {
            val spread = ring * 2.5f * d
            project(-tapeW / 2f - spread, 0f, -spread, sine, cosine, 0)
            project(tapeW / 2f + spread, 0f, -spread, sine, cosine, 1)
            project(tapeW / 2f + spread, 0f, thick + spread, sine, cosine, 2)
            project(-tapeW / 2f - spread, 0f, thick + spread, sine, cosine, 3)
            clip.rewind()
            clip.moveTo(corners[0], corners[1])
            for (i in 1 until 4) clip.lineTo(corners[i * 2], corners[i * 2 + 1])
            clip.close()
            paint.color = Color.BLACK
            paint.alpha = (55 * alpha).toInt()
            c.drawPath(clip, paint)
        }
        paint.alpha = 255
    }

    /** One tape [o] places from the front, or its image in the floor. */
    private fun draw(c: Canvas, tape: Tape, o: Float, mirrored: Boolean) {
        val away = abs(o)
        // A tape further round than this has its back to the listener.
        val alpha = ((1.3f - away) / 0.15f).coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val near = min(away, 1f)
        val far = (away - 1f).coerceIn(0f, 1f)
        val atRest = o == 0f && !moving
        val made = painted(tape)
        // Tapes further round stand in shadow.
        val lit = (255 - 60f * near - 70f * far).toInt().coerceIn(0, 255)
        val strength = alpha * if (mirrored) 0.6f else 1f

        // The plastic body, built up from the back face to the front; its last edge catches the light.
        paint.style = Paint.Style.FILL
        paint.shader = null
        box.set(0f, 0f, 1000f, 640f)
        for (slice in SLICES downTo 1) {
            pose(o, tapeW * THICK * slice / SLICES, mirrored)
            val tone = (if (slice == 1) 112 else 30 + (SLICES - slice) * 7) * lit / 255
            paint.color = Color.rgb(tone, tone, tone + 5)
            paint.alpha = (255 * strength).toInt()
            c.save()
            c.concat(turned)
            c.drawRoundRect(box, 36f, 36f, paint)
            c.restore()
        }

        pose(o, 0f, mirrored)
        c.save()
        c.concat(turned)
        paint.color = Color.WHITE
        paint.alpha = (255 * strength).toInt()
        paint.colorFilter = if (lit < 255) LightingColorFilter(Color.rgb(lit, lit, lit), 0) else null
        c.drawBitmap(made.whole ?: compose(made, null), null, box, paint)
        paint.colorFilter = null
        paint.alpha = 255

        if (atRest && !mirrored && time < SHEEN) {
            val at = -420f + 1840f * smooth(time / SHEEN)
            paint.color = Color.WHITE
            paint.shader = LinearGradient(at - 220f, 0f, at + 220f, 140f,
                intArrayOf(0, 0x20FFF4DE, 0x66FFFFFF, 0x20FFF4DE, 0),
                floatArrayOf(0f, 0.35f, 0.5f, 0.65f, 1f), Shader.TileMode.CLAMP)
            box.set(2f, 2f, 998f, 638f)
            c.drawRoundRect(box, 34f, 34f, paint)
            paint.shader = null
        }
        c.restore()
    }

    private fun radius(share: Float) = sqrt(HUB * HUB + (190f * 190f - HUB * HUB) * share)

    /** The window's chrome frame and the dark room behind it, lit from the middle. */
    private fun deck(c: Canvas) {
        paint.style = Paint.Style.FILL
        // The bezel sits in a dark cut in the faceplate, which sets it off from the metal round it.
        paint.shader = null
        paint.color = 0xFF2A2D33.toInt()
        c.drawRoundRect(frame, 20f * d, 20f * d, paint)
        paint.color = Color.BLACK
        paint.shader = chrome
        box.set(frame)
        box.inset(3f * d, 3f * d)
        c.drawRoundRect(box, 17f * d, 17f * d, paint)
        paint.shader = wallShade
        c.drawRoundRect(well, 13f * d, 13f * d, paint)
        paint.shader = lampShade
        c.drawRoundRect(well, 13f * d, 13f * d, paint)
        paint.shader = null
    }

    /** What lies in front of the tapes: the shade under the frame and the pane's own reflection. */
    private fun glass(c: Canvas) {
        c.save()
        clip.rewind()
        clip.addRoundRect(well, 13f * d, 13f * d, Path.Direction.CW)
        c.clipPath(clip)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, well.top, 0f, well.top + 18f * d, 0xB0000000.toInt(), 0,
            Shader.TileMode.CLAMP)
        c.drawRect(well.left, well.top, well.right, well.top + 18f * d, paint)
        for (end in floatArrayOf(well.left, well.right)) {
            val inner = if (end == well.left) end + 16f * d else end - 16f * d
            paint.shader = LinearGradient(end, 0f, inner, 0f, 0x90000000.toInt(), 0, Shader.TileMode.CLAMP)
            c.drawRect(min(end, inner), well.top, max(end, inner), well.bottom, paint)
        }
        paint.shader = LinearGradient(well.left, well.top, well.left + well.width() * 0.42f, well.bottom,
            intArrayOf(0, 0, 0x14FFFFFF, 0x05FFFFFF, 0), floatArrayOf(0f, 0.34f, 0.36f, 0.6f, 0.61f),
            Shader.TileMode.CLAMP)
        c.drawRect(well, paint)
        c.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.shader = null
        paint.color = 0xE6000000.toInt()
        c.drawRoundRect(well, 13f * d, 13f * d, paint)
        paint.style = Paint.Style.FILL
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    private fun painted(tape: Tape): Painted {
        var picture: Drawable? = tape.art.drawable
        if (picture is TransitionDrawable) picture = picture.getDrawable(picture.numberOfLayers - 1)
        val before = pictured[tape]
        if (before != null && before.picture === picture) return before
        val face = Bitmap.createBitmap(tapeW.roundToInt().coerceAtLeast(1), tapeH.roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888)
        val c = Canvas(face)
        c.scale(face.width / 1000f, face.width / 1000f)
        shell(c, tape, picture)
        return Painted(picture, face).also {
            if (before != null) { it.left = before.left; it.right = before.right }
            pictured[tape] = it
        }
    }

    private fun fill(c: Canvas, l: Float, t: Float, r: Float, b: Float, round: Float, colour: Int) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = colour
        box.set(l, t, r, b)
        c.drawRoundRect(box, round, round, paint)
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float, colour: Int) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = colour
        c.drawCircle(x, y, r, paint)
    }

    /** A compact cassette as it is made: moulded shell, paper label, window, head opening and five screws. */
    private fun shell(c: Canvas, tape: Tape, picture: Drawable?) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, 0f, 260f, 640f,
            intArrayOf(0xFF4A4B50.toInt(), 0xFF232428.toInt(), 0xFF303136.toInt(), 0xFF151619.toInt()), null,
            Shader.TileMode.CLAMP)
        box.set(0f, 0f, 1000f, 640f)
        c.drawRoundRect(box, 36f, 36f, paint)
        // The paper label, stuck into a shallow recess.
        fill(c, 46f, 36f, 954f, 486f, 24f, 0xFF0B0B0D.toInt())
        fill(c, 52f, 42f, 948f, 480f, 20f, 0xFFF1EADA.toInt())
        // Where the title is written.
        ink.typeface = Theme.font(700)
        ink.textSize = 52f
        ink.textAlign = Paint.Align.LEFT
        ink.color = 0xFF1D2433.toInt()
        ink.clearShadowLayer()
        c.drawText("A", 82f, 112f, ink)
        c.drawText(TextUtils.ellipsize(tape.title, ink, 740f, TextUtils.TruncateAt.END).toString(), 150f, 112f, ink)
        fill(c, 140f, 126f, 918f, 129f, 0f, 0x66304060)
        // The cover, printed across the body of the label.
        box.set(52f, 142f, 948f, 448f)
        paint.color = (picture as? PlaceholderCover)?.plate ?: Theme.c.accent
        val bitmap = (picture as? BitmapDrawable)?.bitmap
        if (bitmap != null) {
            val wide = min(bitmap.width.toFloat(), bitmap.height * box.width() / box.height())
            val tall = wide * box.height() / box.width()
            val l = ((bitmap.width - wide) / 2f).toInt()
            val t = ((bitmap.height - tall) / 2f).toInt()
            paint.color = Color.WHITE
            c.drawBitmap(bitmap, Rect(l, t, l + wide.toInt(), t + tall.toInt()), box, paint)
        } else {
            c.drawRect(box, paint)
        }
        // The window's surround, then the opening cut right through it.
        fill(c, 162f, 190f, 838f, 402f, 106f, 0xFF18191C.toInt())
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        fill(c, 176f, 204f, 824f, 388f, 92f, Color.BLACK)
        paint.xfermode = null
        // The raised head end, with its capstan and guide holes.
        clip.rewind()
        clip.moveTo(178f, 640f); clip.lineTo(218f, 500f); clip.lineTo(782f, 500f); clip.lineTo(822f, 640f); clip.close()
        paint.color = 0xFF2C2D32.toInt()
        c.drawPath(clip, paint)
        fill(c, 220f, 500f, 780f, 505f, 2f, 0x66FFFFFF)
        for (x in floatArrayOf(262f, 738f)) dot(c, x, 590f, 25f, 0xFF050506.toInt())
        for (x in floatArrayOf(352f, 648f)) fill(c, x - 20f, 556f, x + 20f, 592f, 8f, 0xFF050506.toInt())
        // The tape across the heads, and the felt pad behind it.
        fill(c, 408f, 582f, 592f, 640f, 6f, 0xFF050506.toInt())
        fill(c, 462f, 594f, 538f, 620f, 4f, 0xFFB99A62.toInt())
        fill(c, 408f, 620f, 592f, 634f, 0f, 0xFF3B2416.toInt())
        for ((x, y) in listOf(26f to 26f, 974f to 26f, 26f to 614f, 974f to 614f, 500f to 530f)) {
            dot(c, x, y, 17f, 0xFF0A0A0C.toInt())
            dot(c, x, y, 13f, 0xFFB9BDC4.toInt())
            fill(c, x - 9f, y - 2.5f, x + 9f, y + 2.5f, 2f, 0xFF45474D.toInt())
            fill(c, x - 2.5f, y - 9f, x + 2.5f, y + 9f, 2f, 0xFF45474D.toInt())
        }
    }

    /** Both reels as they stand, seen through the window of the face. */
    private fun compose(tape: Painted, kept: Bitmap?): Bitmap {
        val picture = kept ?: Bitmap.createBitmap(tape.face.width, tape.face.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(picture)
        picture.eraseColor(Color.TRANSPARENT)
        c.scale(picture.width / 1000f, picture.width / 1000f)
        fill(c, 170f, 198f, 830f, 394f, 98f, 0xFF3A3D42.toInt())
        c.save()
        c.clipRect(170f, 198f, 830f, 394f)
        reel(c, 287f, radius(1f - WOUND), tape.left)
        reel(c, 713f, radius(WOUND), tape.right)
        c.restore()
        paint.color = Color.WHITE
        box.set(0f, 0f, 1000f, 640f)
        c.drawBitmap(tape.face, null, box, paint)
        // The clear pane over the window.
        paint.color = Color.BLACK
        paint.shader = LinearGradient(330f, 204f, 520f, 388f, intArrayOf(0, 0x38FFFFFF, 0x0AFFFFFF, 0),
            floatArrayOf(0.2f, 0.45f, 0.55f, 0.8f), Shader.TileMode.CLAMP)
        box.set(176f, 204f, 824f, 388f)
        c.drawRoundRect(box, 92f, 92f, paint)
        paint.shader = null
        tape.whole = picture
        return picture
    }

    /** A wound pack of brown tape on a white toothed hub. */
    private fun reel(c: Canvas, x: Float, pack: Float, turn: Float) {
        val y = 296f
        dot(c, x, y, pack, 0xFF2A170E.toInt())
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = 0x30C08A60
        var ring = HUB + 9f
        while (ring < pack) { c.drawCircle(x, y, ring, paint); ring += 11f }
        dot(c, x, y, HUB, 0xFFE9E6DD.toInt())
        dot(c, x, y, HUB * 0.62f, 0xFF101012.toInt())
        c.save()
        c.rotate(turn, x, y)
        for (tooth in 0 until 6) {
            fill(c, x - 7f, y - HUB * 0.66f, x + 7f, y - HUB * 0.36f, 3f, 0xFFE9E6DD.toInt())
            c.rotate(60f, x, y)
        }
        dot(c, x, y - HUB * 0.81f, 6f, 0xFF77736A.toInt())
        c.restore()
    }

    private companion object {
        /** The fewest places on the drum. */
        const val PLACES = 6
        const val HOLD = 2.4f
        const val TRAVEL = 1.5f
        const val SHEEN = 0.9f
        /** How far the carousel turns from one tape to the next, in radians. */
        const val STEP = 1.0472f
        /** A cassette's thickness as a share of its width. */
        const val THICK = 0.12f
        const val SLICES = 7
        const val HUB = 88f
        /** How much of the front tape has wound across. */
        const val WOUND = 0.35f
        /** Degrees a second times reel radius. */
        const val TAPE_SPEED = 17000f
        const val SPIN_UP = 0.45f
        /** Where the light lies on the faceplate when nothing moves. */
        const val REST = 0.3f
        const val SETTLE_MS = 180L
    }
}

/** [colour] taken [t] of the way to white, or below nought, that far towards black. */
private fun shade(colour: Int, t: Float): Int {
    val to = if (t > 0f) 255 else 0
    val k = abs(t)
    fun mix(from: Int) = (from + (to - from) * k).toInt()
    return Color.rgb(mix(Color.red(colour)), mix(Color.green(colour)), mix(Color.blue(colour)))
}

/**
 * Brushed metal for the deck's face: bands of reflected light, the grain of the brush, a moving
 * highlight, a polished bevel, a thick lower edge it sinks onto when pressed, and four slotted screws.
 */
internal class DeckPlate(private val colour: Int, private val d: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val face = RectF()
    private val grain = Paint().apply { shader = BitmapShader(brushed(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    private var down = false

    /** Where the highlight lies, as a share of the width. */
    var light = 0.3f
        set(value) {
            if (field != value) { field = value; invalidateSelf() }
        }

    private fun tone(t: Float) = shade(colour, t)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = 20f * d
        val sink = if (down) 3f * d else 0f
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())

        // The block's thickness, seen along its lower edge.
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, h - 20f * d, 0f, h, tone(-0.45f), tone(-0.72f), Shader.TileMode.CLAMP)
        face.set(0f, 6f * d, w, h)
        canvas.drawRoundRect(face, r, r, paint)

        face.set(0f, sink, w, h - 6f * d + sink)
        paint.shader = LinearGradient(0f, face.top, w * 0.10f, face.bottom,
            intArrayOf(tone(0.80f), tone(0.12f), tone(-0.26f), tone(0.22f), tone(0.62f), tone(-0.10f), tone(0.40f),
                tone(0.20f), tone(-0.30f)),
            floatArrayOf(0f, 0.09f, 0.27f, 0.43f, 0.50f, 0.66f, 0.79f, 0.90f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(face, r, r, paint)
        canvas.drawRoundRect(face, r, r, grain)

        val x = w * (light * 1.5f - 0.2f)
        paint.shader = LinearGradient(x - w * 0.22f, 0f, x + w * 0.22f, h * 0.22f,
            intArrayOf(0, 0x22FFFFFF, 0xA0FFFFFF.toInt(), 0x22FFFFFF, 0), floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP)
        canvas.drawRoundRect(face, r, r, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.6f * d
        paint.shader = LinearGradient(0f, face.top, 0f, face.bottom,
            intArrayOf(0xFFFFFFFF.toInt(), 0x66FFFFFF, 0x22000000, 0xB0FFFFFF.toInt()),
            floatArrayOf(0f, 0.2f, 0.75f, 1f), Shader.TileMode.CLAMP)
        face.inset(1.3f * d, 1.3f * d)
        canvas.drawRoundRect(face, r - 1.3f * d, r - 1.3f * d, paint)
        paint.strokeWidth = d
        paint.shader = null
        paint.color = 0x55000000
        face.inset(2f * d, 2f * d)
        canvas.drawRoundRect(face, r - 3.3f * d, r - 3.3f * d, paint)
        paint.style = Paint.Style.FILL

        val inset = 13f * d
        screw(canvas, inset, sink + inset, 35f)
        screw(canvas, w - inset, sink + inset, -20f)
        screw(canvas, inset, h - 6f * d + sink - inset, -55f)
        screw(canvas, w - inset, h - 6f * d + sink - inset, 15f)
        canvas.restore()
    }

    private fun screw(c: Canvas, x: Float, y: Float, turn: Float) {
        val r = 5f * d
        paint.color = 0x66000000
        paint.shader = null
        c.drawCircle(x, y + 0.6f * d, r + 1.2f * d, paint)
        paint.color = Color.BLACK
        paint.shader = SweepGradient(x, y, intArrayOf(0xFFF5F6F8.toInt(), 0xFF6E727A.toInt(), 0xFFD9DCE1.toInt(),
            0xFF555961.toInt(), 0xFFF5F6F8.toInt()), null)
        c.drawCircle(x, y, r, paint)
        paint.shader = null
        c.save()
        c.rotate(turn, x, y)
        paint.color = 0xFF26272B.toInt()
        c.drawRoundRect(x - r * 0.72f, y - 0.9f * d, x + r * 0.72f, y + 0.9f * d, d, d, paint)
        c.restore()
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val now = state.contains(android.R.attr.state_pressed)
        if (now == down) return false
        down = now
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        private var kept: Bitmap? = null

        /** Fine lines of light and shade running across, as a wire brush leaves them; made once. */
        fun brushed(): Bitmap = kept ?: run {
            val w = 512
            val h = 256
            val random = java.util.Random(11)
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val line = random.nextFloat() - 0.5f
                var drift = 0f
                for (x in 0 until w) {
                    drift = drift * 0.93f + (random.nextFloat() - 0.5f) * 0.22f
                    val v = (line * 0.75f + drift).coerceIn(-0.6f, 0.6f)
                    val a = (abs(v) * 120f).toInt()
                    pixels[y * w + x] = if (v > 0f) Color.argb(a, 255, 255, 255) else Color.argb(a, 12, 16, 24)
                }
            }
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).also { kept = it }
        }
    }
}

/** The Play key: an anodised bar in [colour] on a dark edge, going down with the card under the finger. */
internal class AccentKey(private val colour: Int, private val d: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val face = RectF()
    private var down = false

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = 12f * d
        val sink = if (down) 2.5f * d else 0f
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = shade(colour, -0.70f)
        face.set(b.left.toFloat(), b.top + 4f * d, b.right.toFloat(), b.bottom.toFloat())
        canvas.drawRoundRect(face, r, r, paint)
        face.set(b.left.toFloat(), b.top + sink, b.right.toFloat(), b.bottom - 4f * d + sink)
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, face.top, 0f, face.bottom,
            intArrayOf(shade(colour, 0.62f), shade(colour, 0.22f), shade(colour, -0.22f), colour,
                shade(colour, 0.38f)),
            floatArrayOf(0f, 0.42f, 0.52f, 0.74f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(face, r, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.shader = null
        paint.color = 0x99FFFFFF.toInt()
        face.inset(1.2f * d, 1.2f * d)
        canvas.drawRoundRect(face, r - d, r - d, paint)
        paint.style = Paint.Style.FILL
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val now = state.contains(android.R.attr.state_pressed)
        if (now == down) return false
        down = now
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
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
