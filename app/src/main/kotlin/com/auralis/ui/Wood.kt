package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.widget.ImageView
import android.widget.TextView

/** Sets an icon: carved from wood in Aurum, machined from metal in Cassette, the flat glyph elsewhere. */
internal fun ImageView.glyph(res: Int) {
    when {
        res == R.drawable.ic_crown_gold -> setImageResource(res)
        Theme.aurum -> setImageDrawable(WoodIcon(context, res))
        Theme.tape -> setImageDrawable(MetalIcon(context, res))
        else -> setImageResource(res)
    }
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
            val face = piece { c, p -> c.drawBitmap(grain, cut, Rect(0, 0, size, size), p) }
            val side = piece { c, p ->
                p.colorFilter = LightingColorFilter(0x7A4A24, 0)
                c.drawBitmap(grain, cut, Rect(0, 0, size, size), p)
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
            edge(u * 1.4f, u * 1.4f, 0xE0FFF4D6.toInt())
            edge(-u * 1.4f, -u * 1.4f, 0xB03A1C06.toInt())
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

/** The stain a letter takes: aged ivory and honey, softer than the icons; dark coffee on the pale blocks. */
private fun letterStain(color: Int): Int =
    if (Color.luminance(color) < 0.12f) 0x3A2210 else blend(color, 0xFFCB9F66.toInt(), 0.5f) and 0xFFFFFF

/** The maple grain, softened around [stain] so it never breaks up the shape of a letter. */
private fun grainTint(stain: Int): ColorMatrixColorFilter {
    val k = 0.6f
    val r = Color.red(stain).toFloat()
    val g = Color.green(stain).toFloat()
    val b = Color.blue(stain).toFloat()
    // 222, 181, 123 is the average colour of wood_grain.
    return ColorMatrixColorFilter(floatArrayOf(
        k * r / 222f, 0f, 0f, 0f, (1f - k) * r,
        0f, k * g / 181f, 0f, 0f, (1f - k) * g,
        0f, 0f, k * b / 123f, 0f, (1f - k) * b,
        0f, 0f, 0f, 1f, 0f))
}

/**
 * Letters inlaid on the board: a low end-grain side, a fine wood-burnt line round each letter to lift it off the
 * grain behind, and a soft ivory face. The text's own colour stains the face, so highlights still change.
 */
internal class WoodText(context: Context) : TextView(context) {
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_grain), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)

    /** How far the letters stand out, growing with their size. */
    private val depth get() = (textSize * 0.09f).coerceIn(dpf(1.1f), dpf(2.8f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
            setMeasuredDimension(measuredWidth, measuredHeight + (depth + 0.5f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val color = currentTextColor
        val dark = Color.luminance(color) < 0.12f
        // Dark letters are burnt into pale blocks, so their edge is a warm light rather than more shadow.
        val side = if (dark) 0xD9B77F else 0x54321A
        val layers = (depth / dpf(0.6f)).toInt().coerceIn(2, 4)
        paint.shader = null
        paint.colorFilter = LightingColorFilter(0, side)
        for (i in layers downTo 1) {
            if (i == layers && !dark) paint.setShadowLayer(depth * 1.3f, 0f, depth * 0.6f, 0xD0080300.toInt())
            else paint.clearShadowLayer()
            canvas.save()
            canvas.translate(depth * 0.15f * i / layers, depth * i / layers)
            super.onDraw(canvas)
            canvas.restore()
        }
        paint.clearShadowLayer()
        if (!dark) {
            // The burnt line: what keeps thin strokes clear of the grain.
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = (textSize * 0.075f).coerceIn(dpf(1.1f), dpf(2.2f))
            paint.colorFilter = LightingColorFilter(0, 0x231104)
            super.onDraw(canvas)
            paint.style = Paint.Style.FILL
        }
        paint.shader = grain
        paint.colorFilter = grainTint(letterStain(color))
        super.onDraw(canvas)
    }
}

/**
 * A wooden block for pills, chips, buttons and panels: a grained face with a lit top edge, standing on its own
 * thickness. It stays a GradientDrawable so outlines and shadows keep their shape.
 */
internal class WoodBlock(context: Context, private val radius: Float, private val stain: Int) : GradientDrawable() {
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_grain), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        .apply { setLocalMatrix(Matrix().apply { setScale(d * 0.9f, d * 0.55f) }) }
    private val face = RectF()

    init { cornerRadius = radius; setColor(stain or (0xFF shl 24)) }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val depth = minOf(4f * d, b.height() * 0.1f)
        val r = minOf(radius, (b.height() - depth) / 2f)
        paint.style = Paint.Style.FILL
        paint.shader = grain
        paint.colorFilter = LightingColorFilter(blend(stain or (0xFF shl 24), Color.BLACK, 0.55f) and 0xFFFFFF, 0)
        face.set(b.left.toFloat(), b.top + depth, b.right.toFloat(), b.bottom.toFloat())
        canvas.drawRoundRect(face, r, r, paint)
        paint.colorFilter = LightingColorFilter(stain and 0xFFFFFF, 0)
        face.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom - depth)
        canvas.drawRoundRect(face, r, r, paint)
        // The bevel: light catching the top edge, shade gathering along the bottom one.
        paint.colorFilter = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * d
        face.inset(0.8f * d, 0.8f * d)
        paint.shader = LinearGradient(0f, face.top, 0f, face.bottom,
            intArrayOf(0xB0FFEBC0.toInt(), 0x20FFEBC0, 0x20200D00, 0xA0200D00.toInt()),
            floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(face, r, r, paint)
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
