package com.auralis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Cassette: the picture of a song that has none. A reel of wound tape on its deck, the tape running off over a
 * guide roller. The plate and the light stay still while the tape, hub and roller turn.
 */
internal object TapeReel {
    private class Layers(val deck: Bitmap, val tape: Bitmap, val hub: Bitmap, val light: Bitmap)

    @Volatile private var layers: Layers? = null

    val active: Boolean get() = layers != null

    /** Reads the pictures when the Cassette theme is on and lets them go when it is not. */
    fun use(context: Context, on: Boolean) {
        if (!on) { layers = null; return }
        if (layers != null) return
        fun read(res: Int) = BitmapFactory.decodeResource(context.resources, res).apply { setHasMipMap(true) }
        layers = Layers(read(R.drawable.reel_deck), read(R.drawable.reel_tape), read(R.drawable.reel_hub),
            read(R.drawable.reel_light))
    }

    /**
     * Draws the reel in the square [box]. [turn] is in degrees, [wound] is how full the reel is (1 down to 0.75),
     * and [ink] is the song's own colour, which the plate is anodised with.
     */
    fun draw(canvas: Canvas, paint: Paint, box: RectF, turn: Float, wound: Float, ink: Int) {
        val art = layers ?: return
        val save = canvas.save()
        canvas.translate(box.left, box.top)
        canvas.scale(box.width() / SIDE, box.width() / SIDE)
        val whole = RectF(0f, 0f, SIDE, SIDE)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.isFilterBitmap = true
        paint.colorFilter = LightingColorFilter(blend(Color.WHITE, ink, 0.45f) and 0xFFFFFF, 0)
        canvas.drawBitmap(art.deck, null, whole, paint)
        paint.colorFilter = null

        canvas.save()
        canvas.scale(wound, wound, X, Y)
        canvas.save(); canvas.rotate(turn, X, Y); canvas.drawBitmap(art.tape, null, whole, paint); canvas.restore()
        canvas.drawBitmap(art.light, null, whole, paint)
        canvas.restore()
        canvas.save(); canvas.rotate(turn, X, Y); canvas.drawBitmap(art.hub, null, whole, paint); canvas.restore()

        strand(canvas, paint, PACK * wound)
        roller(canvas, paint, turn * PACK * wound / ROLLER)
        canvas.restoreToCount(save)
    }

    /** The tape leaving the top of the reel, round the roller and down off the plate. */
    private fun strand(canvas: Canvas, paint: Paint, radius: Float) {
        val dx = ROLLER_X - X
        val dy = ROLLER_Y - Y
        val at = atan2(dy, dx) - acos((radius - ROLLER) / hypot(dx, dy))
        val arc = RectF(ROLLER_X - ROLLER, ROLLER_Y - ROLLER, ROLLER_X + ROLLER, ROLLER_Y + ROLLER)
        val from = Math.toDegrees(at.toDouble()).toFloat()
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        for ((color, width) in STRAND) {
            paint.color = color
            paint.strokeWidth = width
            canvas.drawLine(X + radius * cos(at), Y + radius * sin(at), ROLLER_X + ROLLER * cos(at), ROLLER_Y + ROLLER * sin(at), paint)
            canvas.drawArc(arc, from, -from, false, paint)
            canvas.drawLine(ROLLER_X + ROLLER, ROLLER_Y, ROLLER_X + ROLLER, SIDE, paint)
        }
        paint.style = Paint.Style.FILL
    }

    private fun roller(canvas: Canvas, paint: Paint, turn: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = RadialGradient(ROLLER_X - 14f, ROLLER_Y - 18f, ROLLER * 1.5f,
            intArrayOf(Color.WHITE, 0xFFB9BDC5.toInt(), 0xFF51545B.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(ROLLER_X, ROLLER_Y, ROLLER - 7f, paint)
        paint.shader = null
        paint.color = 0xFF2A2B30.toInt()
        canvas.drawCircle(ROLLER_X, ROLLER_Y, 13f, paint)
        canvas.save()
        canvas.rotate(turn, ROLLER_X, ROLLER_Y)
        for (i in 0 until 3) {
            canvas.drawCircle(ROLLER_X, ROLLER_Y - 27f, 6f, paint)
            canvas.rotate(120f, ROLLER_X, ROLLER_Y)
        }
        canvas.restore()
    }

    private const val SIDE = 1000f
    private const val X = 465f
    private const val Y = 545f
    private const val PACK = 372f
    private const val ROLLER_X = 845f
    private const val ROLLER_Y = 190f
    private const val ROLLER = 52f
    private val STRAND = arrayOf(0xFF2E1B11.toInt() to 15f, 0xFF6A432C.toInt() to 9f, 0xFFB98A68.toInt() to 2.5f)
}
