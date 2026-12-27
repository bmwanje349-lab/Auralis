package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * An icon for the Cassette theme, machined out of metal. A light tint gives polished metal of that colour: a lit
 * upper edge, a solid side below and bands of reflection across the face. A dark tint is stamped into a metal
 * face. METAL_LIP is the light copy of a stamped pair and stays flat.
 */
internal class MetalIcon(context: Context, res: Int) : Drawable() {
    private val width = context.resources.getDrawable(res, context.theme).intrinsicWidth
    private val mask = masks.get(res)
        ?: cut(context, res, (width * 2).coerceIn(48, 192)).also { masks.put(res, it) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var stain: ColorStateList? = null
    private var color = Color.WHITE
    private var face: Shader? = null
    private var fade = 255

    init {
        setTintList(ColorStateList.valueOf(Color.WHITE))
    }

    private val stamped get() = Color.luminance(color) < 0.12f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        // One dp of a 24 dp icon, measured on the mask.
        val u = mask.width / 24f
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width() / mask.width.toFloat(), b.height() / mask.height.toFloat())
        if (color == METAL_LIP) layer(canvas, color, 0f)
        else {
            if (stamped) layer(canvas, METAL_LIP, u * 1.1f)
            else {
                layer(canvas, 0xB0000000.toInt(), u * 1.6f)
                layer(canvas, blend(color, Color.BLACK, 0.55f), u * 0.8f)
                layer(canvas, blend(color, Color.WHITE, 0.85f), -u * 0.45f)
            }
            paint.color = Color.BLACK
            paint.alpha = Color.alpha(color) * fade / 255
            paint.shader = face
            canvas.drawBitmap(mask, 0f, 0f, paint)
        }
        canvas.restore()
    }

    private fun layer(canvas: Canvas, ink: Int, down: Float) {
        paint.shader = null
        paint.color = ink
        paint.alpha = Color.alpha(ink) * Color.alpha(color) / 255 * fade / 255
        canvas.drawBitmap(mask, 0f, down, paint)
    }

    override fun getIntrinsicWidth() = width
    override fun getIntrinsicHeight() = width

    override fun setTintList(tint: ColorStateList?) {
        stain = tint
        color = tint?.getColorForState(state, tint.defaultColor) ?: Color.WHITE
        val solid = color or 0xFF000000.toInt()
        val top = mask.height * 4 / 24f
        val foot = mask.height * 20 / 24f
        face = if (stamped) LinearGradient(0f, top, 0f, foot,
            intArrayOf(0xFF08090B.toInt(), solid, 0xFF3B3E46.toInt()), null, Shader.TileMode.CLAMP)
        else LinearGradient(0f, top, 0f, foot,
            intArrayOf(blend(solid, Color.WHITE, 0.8f), blend(solid, Color.WHITE, 0.25f),
                blend(solid, Color.BLACK, 0.34f), blend(solid, Color.BLACK, 0.12f),
                blend(solid, Color.WHITE, 0.55f), blend(solid, Color.BLACK, 0.22f)),
            floatArrayOf(0f, 0.3f, 0.5f, 0.56f, 0.76f, 1f), Shader.TileMode.CLAMP)
        invalidateSelf()
    }

    override fun isStateful() = stain?.isStateful == true
    override fun onStateChange(state: IntArray): Boolean { setTintList(stain); return true }
    override fun setAlpha(alpha: Int) { fade = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val masks = object : LruCache<Int, Bitmap>(2 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
        }

        /** The glyph's shape alone, drawn a hair heavier than the vector so thin lines still carry a shine. */
        fun cut(context: Context, res: Int, size: Int): Bitmap {
            val glyph = context.resources.getDrawable(res, context.theme).mutate()
            glyph.setTint(Color.WHITE)
            glyph.setBounds(0, 0, size, size)
            val full = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(full)
            val weight = size / 80f
            for ((x, y) in listOf(-weight to 0f, weight to 0f, 0f to -weight, 0f to weight)) {
                canvas.save()
                canvas.translate(x, y)
                glyph.draw(canvas)
                canvas.restore()
            }
            return full.extractAlpha().also { full.recycle() }
        }
    }
}
