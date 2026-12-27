package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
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
        paint.colorFilter = LightingColorFilter(woodStain(color), 0)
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
            // The glyph, fattened into a solid piece so the wood has room to show.
            val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(mask).let { c ->
                val inset = (u * 2.5f).toInt()
                glyph.setBounds(inset, inset, size - inset, size - inset)
                c.translate(0f, -u)
                for (x in -1..1) for (y in -1..1) {
                    c.save(); c.translate(x * u * 0.9f, y * u * 0.9f); glyph.draw(c); c.restore()
                }
            }
            fun piece(paintIt: (Canvas, Paint) -> Unit): Bitmap {
                val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                c.drawBitmap(mask, 0f, 0f, paint)
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                paintIt(c, paint)
                return out
            }
            // A close cut of the maple, so the grain reads even on a small icon.
            val grain = Art.get(context, R.drawable.wood_grain)
            val cut = Rect(0, 0, grain.width / 3, grain.height / 3)
            val face = Relief.carve(mask, grain, 0xFFFFFF, u * 3.2f, grain.width / 3f / size, 0.45f)
            val side = piece { c, p ->
                p.colorFilter = LightingColorFilter(0x7A4A24, 0)
                c.drawBitmap(grain, cut, Rect(0, 0, size, size), p)
            }
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(out).let { c ->
                val shadow = Paint(Paint.FILTER_BITMAP_FLAG)
                shadow.colorFilter = PorterDuffColorFilter(0x90000000.toInt(), PorterDuff.Mode.SRC_IN)
                c.drawBitmap(mask, u, u * 4f, shadow)
                for (step in 5 downTo 1) c.drawBitmap(side, 0f, u * 0.55f * step, null)
                c.drawBitmap(face, 0f, 0f, null)
            }
            return out
        }
    }
}

/** The stain an icon or a letter takes: always a wood colour, pale, golden or dark, never flat grey. */
private fun woodStain(color: Int): Int =
    if (Color.luminance(color) < 0.12f) 0x6E431F else blend(color, 0xFFFFE4B4.toInt(), 0.45f) and 0xFFFFFF

/**
 * Letters sawn from a block and stood up off the board: end-grain sides under a grained face, casting a shadow.
 * The text's own colour stains the face, so chosen words and highlights still change.
 */
internal class WoodText(context: Context) : TextView(context) {
    private val grain = Art.get(context, R.drawable.wood_grain)
    private var made: Bitmap? = null
    private var madeFor = ""

    /** How far the block stands out, growing with the size of the letters. */
    private val depth get() = (textSize * 0.11f).coerceIn(dpf(1.2f), dpf(3.5f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
            setMeasuredDimension(measuredWidth, measuredHeight + (depth + 0.5f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val color = currentTextColor
        val key = "$text|$width|$height|$scrollX|$scrollY|$color|$textSize|${layout?.getEllipsisCount(0)}"
        if (key != madeFor) {
            val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val c = Canvas(mask)
            c.translate(-scrollX.toFloat(), -scrollY.toFloat())
            super.onDraw(c)
            val carved = Relief.carve(mask, grain, woodStain(color), maxOf(depth * 0.9f, dpf(1.6f)), 0.6f, 0.45f)
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Relief.stand(Canvas(out), carved, depth)
            made = out
            madeFor = key
        }
        made?.let { canvas.drawBitmap(it, scrollX.toFloat(), scrollY.toFloat(), null) }
    }
}

/**
 * A wooden block for pills, chips, buttons and panels: a grained face with a lit top edge, standing on its own
 * thickness. It stays a GradientDrawable so outlines and shadows keep their shape.
 */
internal class WoodBlock(context: Context, private val radius: Float, private val stain: Int) : GradientDrawable() {
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val grain = Art.get(context, R.drawable.wood_grain)

    init { cornerRadius = radius; setColor(stain or (0xFF shl 24)) }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val key = "block ${b.width()} ${b.height()} $radius $stain"
        val made = Relief.cache.get(key) ?: build(b.width(), b.height()).also { Relief.cache.put(key, it) }
        canvas.drawBitmap(made, null, b, paint)
    }

    private fun build(width: Int, height: Int): Bitmap {
        // Big panels are lit at half size to keep scrolling smooth.
        val k = if (width * height > 220_000) 0.5f else 1f
        val w = (width * k).toInt().coerceAtLeast(2)
        val h = (height * k).toInt().coerceAtLeast(2)
        val u = d * k
        val depth = minOf(4f * u, h * 0.1f)
        val r = minOf(radius * k, (h - depth) / 2f)
        fun shape(draw: (Canvas, Paint) -> Unit) =
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { draw(Canvas(it), Paint(Paint.ANTI_ALIAS_FLAG)) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val board = shape { m, p -> m.drawRoundRect(RectF(0f, 0f, w - depth * 0.4f, h - depth * 1.6f), r, r, p) }
        Relief.stand(c, Relief.carve(board, grain, stain and 0xFFFFFF, minOf(7f * u, h * 0.22f), 1.2f / u), depth)
        if (h > 30f * u) {
            // A raised brass bead and, on wide pieces, two domed pins, like the fittings on the arm.
            val inset = 3.5f * u
            val bead = shape { m, p ->
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.8f * u
                val ri = maxOf(r - inset, 0f)
                m.drawRoundRect(RectF(inset, inset, w - depth * 0.4f - inset, h - depth * 1.6f - inset), ri, ri, p)
            }
            Relief.stand(c, Relief.carve(bead, null, 0xC49846, 0.9f * u, 1f, 0.9f), u)
            if (w > h * 2.4f && h < 72f * u) {
                val pins = shape { m, p ->
                    for (x in floatArrayOf(inset + 6f * u, w - inset - 6f * u)) m.drawCircle(x, (h - depth * 1.6f) / 2f, 2.3f * u, p)
                }
                Relief.stand(c, Relief.carve(pins, null, 0xC49846, 2.3f * u, 1f, 0.9f), 1.5f * u)
            }
        }
        return out
    }
}

/** Stands a round artist picture in a turned wooden frame. Other themes leave it bare. */
internal fun ImageView.woodFrame() {
    if (!Theme.aurum) return
    val ring = Art.get(context, R.drawable.wood_frame)
    ring.setHasMipMap(true)
    roundCorners(1000)
    foreground = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun draw(canvas: Canvas) = canvas.drawBitmap(ring, null, bounds, paint)
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
        val pad = ((right - left) * 0.08f).toInt()
        if (v.paddingLeft != pad) v.post { v.setPadding(pad, pad, pad, pad) }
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
