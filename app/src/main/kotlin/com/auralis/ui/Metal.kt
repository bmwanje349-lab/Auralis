package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LightingColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.LruCache
import kotlin.random.Random

/**
 * A vector icon machined out of chrome, for the Cassette theme: bands of reflected light, fine brushing, a bright
 * upper edge, a dark lower one and a shadow. The view's tint colours the metal (silver, copper, red). A dark or
 * see-through tint means the mark is stamped into a metal face, so it stays a flat cut.
 */
internal class MetalIcon(context: Context, res: Int) : Drawable() {
    private val width = context.resources.getDrawable(res, context.theme).intrinsicWidth
    private val size = (width * 2).coerceIn(48, 192)
    private val metal = cache.get(res) ?: forge(context, res, size).also { cache.put(res, it) }
    private val flat = context.resources.getDrawable(res, context.theme).mutate()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var stain: ColorStateList? = null
    private var stamped = false
    private var strength = 255

    override fun draw(canvas: Canvas) {
        if (stamped) {
            flat.bounds = bounds
            flat.draw(canvas)
        } else canvas.drawBitmap(metal, null, bounds, paint)
    }

    override fun getIntrinsicWidth() = width
    override fun getIntrinsicHeight() = width

    override fun setTintList(tint: ColorStateList?) {
        stain = tint
        val color = tint?.getColorForState(state, tint.defaultColor) ?: Color.WHITE
        stamped = color == METAL_LIP || Color.luminance(color) < 0.12f
        if (stamped) flat.setTint(color)
        // Lifted towards white so quiet icons still read as metal, with a little added so highlights stay bright.
        paint.colorFilter = LightingColorFilter(blend(color, Color.WHITE, 0.2f) and 0xFFFFFF, 0x161616)
        paint.alpha = Color.alpha(color) * strength / 255
        invalidateSelf()
    }

    override fun isStateful() = stain?.isStateful == true
    override fun onStateChange(state: IntArray): Boolean { setTintList(stain); return true }
    override fun setAlpha(alpha: Int) {
        strength = alpha
        paint.alpha = strength
        flat.alpha = strength
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val cache = object : LruCache<Int, Bitmap>(4 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
        }

        fun forge(context: Context, res: Int, size: Int): Bitmap {
            val glyph = context.resources.getDrawable(res, context.theme).mutate()
            glyph.setTint(Color.WHITE)
            val u = size / 48f
            fun blank() = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            // The glyph, thickened a little so the reflections have room to show.
            val mask = blank()
            Canvas(mask).let { c ->
                val inset = (u * 2f).toInt()
                glyph.setBounds(inset, inset, size - inset, size - inset)
                for (x in -1..1) for (y in -1..1) {
                    c.save(); c.translate(x * u * 0.55f, y * u * 0.55f - u * 0.5f); glyph.draw(c); c.restore()
                }
            }

            // Chrome: bright sky above, a dark horizon across the middle, bright ground below.
            val face = blank()
            Canvas(face).let { c ->
                c.drawBitmap(mask, 0f, 0f, null)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                p.shader = LinearGradient(0f, 0f, size * 0.18f, size.toFloat(),
                    intArrayOf(0xFFFFFFFF.toInt(), 0xFFE9EDF3.toInt(), 0xFFAAB1BC.toInt(), 0xFF666D78.toInt(),
                        0xFFC6CCD5.toInt(), 0xFFF7F9FC.toInt(), 0xFF969DA8.toInt()),
                    floatArrayOf(0f, 0.24f, 0.45f, 0.53f, 0.62f, 0.8f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
                // Brushing: hair-fine horizontal scratches, the same every time.
                val scratch = Paint()
                scratch.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                val random = Random(res)
                var y = 0f
                while (y < size) {
                    scratch.color = if (random.nextBoolean()) Color.argb(random.nextInt(48), 255, 255, 255)
                        else Color.argb(random.nextInt(40), 20, 24, 32)
                    c.drawRect(0f, y, size.toFloat(), y + u * 0.6f, scratch)
                    y += u * 0.6f
                }
            }

            fun edge(dx: Float, dy: Float, color: Int) {
                val rim = blank()
                val c = Canvas(rim)
                val p = Paint(Paint.FILTER_BITMAP_FLAG)
                c.drawBitmap(mask, 0f, 0f, p)
                p.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                c.drawBitmap(mask, dx, dy, p)
                c.drawColor(color, PorterDuff.Mode.SRC_IN)
                Canvas(face).drawBitmap(rim, 0f, 0f, null)
            }
            edge(u * 1.1f, u * 1.1f, 0xF2FFFFFF.toInt())
            edge(-u * 1.1f, -u * 1.1f, 0xA5242A36.toInt())

            val out = blank()
            Canvas(out).let { c ->
                val p = Paint(Paint.FILTER_BITMAP_FLAG)
                p.colorFilter = PorterDuffColorFilter(0x88000000.toInt(), PorterDuff.Mode.SRC_IN)
                c.drawBitmap(mask, u * 0.5f, u * 2.6f, p)
                // The thickness of the piece.
                p.colorFilter = PorterDuffColorFilter(0xFF555B66.toInt(), PorterDuff.Mode.SRC_IN)
                for (step in 3 downTo 1) c.drawBitmap(mask, 0f, u * 0.45f * step, p)
                c.drawBitmap(face, 0f, 0f, null)
            }
            return out
        }
    }
}
