package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.ImageView
import android.widget.TextView

/** Sets an icon: carved from wood in Aurum, the flat glyph everywhere else. */
internal fun ImageView.glyph(res: Int) {
    if (Theme.aurum && res != R.drawable.ic_crown_gold) setImageDrawable(WoodIcon(context, res)) else setImageResource(res)
}

/**
 * A vector icon cut out of maple: a shadow under it, grain across its face, a lit upper edge and a shaded lower
 * one. The view's tint stains the wood, so chosen and quiet icons still read apart.
 */
internal class WoodIcon(context: Context, res: Int) : Drawable() {
    private val size = (context.resources.getDrawable(res, context.theme).intrinsicWidth * 2).coerceIn(48, 192)
    private val width = context.resources.getDrawable(res, context.theme).intrinsicWidth
    private val carved = cache.get(res) ?: carve(context, res, size).also { cache.put(res, it) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var stain: ColorStateList? = null

    override fun draw(canvas: Canvas) = canvas.drawBitmap(carved, null, bounds, paint)
    override fun getIntrinsicWidth() = width
    override fun getIntrinsicHeight() = width

    override fun setTintList(tint: ColorStateList?) {
        stain = tint
        val color = tint?.getColorForState(state, tint.defaultColor) ?: Color.WHITE
        paint.colorFilter = LightingColorFilter(color and 0xFFFFFF, 0)
        paint.alpha = Color.alpha(color)
        invalidateSelf()
    }

    override fun isStateful() = stain?.isStateful == true
    override fun onStateChange(state: IntArray): Boolean { setTintList(stain); return true }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val cache = object : LruCache<Int, Bitmap>(4 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
        }

        fun carve(context: Context, res: Int, size: Int): Bitmap {
            val glyph = context.resources.getDrawable(res, context.theme).mutate()
            glyph.setTint(Color.WHITE)
            val u = size / 48f
            // The glyph, very slightly fattened so thin strokes have room to show their grain.
            val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(mask).let { c ->
                val inset = (u * 1.5f).toInt()
                glyph.setBounds(inset, inset, size - inset, size - inset)
                for ((dx, dy) in listOf(0f to 0f, 0.45f to 0f, -0.45f to 0f, 0f to 0.45f, 0f to -0.45f)) {
                    c.save(); c.translate(dx * u, dy * u); glyph.draw(c); c.restore()
                }
            }
            val face = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(face).let { c ->
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                c.drawBitmap(mask, 0f, 0f, paint)
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                val grain = Art.get(context, R.drawable.wood_grain)
                c.drawBitmap(grain, Rect(0, 0, grain.width / 2, grain.height / 2), Rect(0, 0, size, size), paint)
            }
            fun edge(dx: Float, dy: Float, color: Int) {
                val rim = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val c = Canvas(rim)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                c.drawBitmap(mask, 0f, 0f, paint)
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                c.drawBitmap(mask, dx, dy, paint)
                c.drawColor(color, PorterDuff.Mode.SRC_IN)
                Canvas(face).drawBitmap(rim, 0f, 0f, null)
            }
            edge(u, u, 0xB0FFF0CC.toInt())
            edge(-u, -u, 0xA03A1C06.toInt())
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(out).let { c ->
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                paint.colorFilter = PorterDuffColorFilter(0xC0140A02.toInt(), PorterDuff.Mode.SRC_IN)
                c.drawBitmap(mask, u * 0.6f, u * 1.3f, paint)
                c.drawBitmap(face, 0f, 0f, null)
            }
            return out
        }
    }
}

/** A heading inlaid in maple. The text's own colour stains the grain, so highlights still change it. */
internal class WoodText(context: Context) : TextView(context) {
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_grain), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
    private var stained = 0
    private var stain: ColorFilter? = null

    override fun onDraw(canvas: Canvas) {
        val color = currentTextColor and 0xFFFFFF
        if (stain == null || color != stained) { stained = color; stain = LightingColorFilter(color, 0) }
        paint.shader = grain
        paint.colorFilter = stain
        super.onDraw(canvas)
    }
}

/** The turned-wood tonearm both records share, pictured in its playing position. */
internal class WoodArm(context: Context) {
    private val arm = Art.get(context, R.drawable.wood_arm)
    private val shade = Art.get(context, R.drawable.wood_arm_shadow)
    private val base = Art.get(context, R.drawable.wood_arm_base)
    private val rest = Art.get(context, R.drawable.wood_arm_rest)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()

    init { listOf(arm, base, rest).forEach { it.setHasMipMap(true) } }

    fun drawRest(c: Canvas, x: Float, y: Float, s: Float) {
        box.set(x - 0.05f * s, y - 0.05f * s, x + 0.05f * s, y + 0.05f * s)
        c.drawBitmap(rest, null, box, paint)
    }

    /**
     * The arm on a view of side [s] with its pivot at [px], [py], turned [angle] degrees from the playing picture.
     * [height] runs from 0 (stylus down) to 1 (lifted): the arm comes a touch closer and its shadow drifts away.
     */
    fun draw(c: Canvas, s: Float, px: Float, py: Float, angle: Float, height: Float) {
        box.set(px - 0.12f * s, py - 0.12f * s, px + 0.12f * s, py + 0.12f * s)
        c.drawBitmap(base, null, box, paint)
        // Where the arm's picture sits, measured from the pivot it was drawn around.
        box.set(px - 0.287f * s, py - 0.173f * s, px + 0.113f * s, py + 0.677f * s)
        c.save()
        c.translate(-(0.012f + 0.022f * height) * s, (0.018f + 0.028f * height) * s)
        c.rotate(angle, px, py)
        paint.alpha = (255 - 90 * height).toInt()
        c.drawBitmap(shade, null, box, paint)
        paint.alpha = 255
        c.restore()
        c.save()
        c.rotate(angle, px, py)
        c.scale(1f + 0.016f * height, 1f + 0.016f * height, px, py)
        c.drawBitmap(arm, null, box, paint)
        c.restore()
    }
}
