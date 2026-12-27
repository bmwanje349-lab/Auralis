package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.widget.ImageView
import android.widget.TextView
import android.view.View
import android.view.ViewGroup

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
            val grain = Art.get(context, R.drawable.wood_raw)
            // Every icon is sawn from its own part of the plank.
            val ox = (res * 37 and 0x7FFFFFFF) % (grain.width - 170)
            val oy = (res * 91 and 0x7FFFFFFF) % (grain.height - 170)
            val cut = Rect(ox, oy, ox + 170, oy + 170)
            val face = piece { c, p ->
                p.colorFilter = LightingColorFilter(0xFFF4F0, 0x22140C)
                c.drawBitmap(grain, cut, Rect(0, 0, size, size), p)
            }
            Canvas(face).drawBitmap(Art.get(context, R.drawable.wood_scratch), Rect(ox % 200, 0, ox % 200 + 128, 128),
                Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                })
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
            edge(u * 1.4f, u * 1.4f, 0x90FFE6C4.toInt())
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

/**
 * Letters sawn from a board and stood up off it: dark sawn sides under a raw grained face, casting a shadow.
 * The text's own colour stains the face, so chosen words and highlights still change.
 */
internal class WoodText(context: Context) : TextView(context) {
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_raw), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        .apply { setLocalMatrix(Matrix().apply { setScale(dpf(0.2f), dpf(0.2f)) }) }

    /** How far the block stands out, growing with the size of the letters. */
    private val depth get() = (textSize * 0.12f).coerceIn(dpf(1.3f), dpf(4f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
            setMeasuredDimension(measuredWidth, measuredHeight + (depth + 0.5f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val color = currentTextColor
        val dark = Color.luminance(color) < 0.12f
        val layers = (depth / dpf(0.6f)).toInt().coerceIn(2, 7)
        paint.shader = grain
        paint.colorFilter = LightingColorFilter(if (dark) 0x2A1208 else 0x542C1C, 0)
        for (i in layers downTo 1) {
            if (i == layers) paint.setShadowLayer(depth, depth * 0.35f, depth * 0.8f, 0xF0080200.toInt())
            else paint.clearShadowLayer()
            canvas.save()
            canvas.translate(depth * 0.3f * i / layers, depth * i / layers)
            super.onDraw(canvas)
            canvas.restore()
        }
        paint.clearShadowLayer()
        // The sharp sawn edge along the top, then the raw face.
        paint.colorFilter = LightingColorFilter(0xFFF0E8, 0x342014)
        canvas.save(); canvas.translate(0f, -dpf(0.5f)); super.onDraw(canvas); canvas.restore()
        paint.colorFilter = if (dark) LightingColorFilter(0x5C3830, 0) else LightingColorFilter(woodStain(color), 0x1E1008)
        super.onDraw(canvas)
    }
}

/** The pieces that have come loose: they hang from their one remaining nail. */
private val LOOSE = setOf("Albums", "Folders", "Shuffle", "Sleep timer", "Save preset", "Discover", "Add band")

/**
 * A weathered block of raw wood for pills, chips, buttons and panels, standing on its own thickness. Each one is
 * cut from its own part of the plank and has its own nails, scratches, cracks or dark patches. It stays a
 * GradientDrawable so outlines and shadows keep their shape.
 */
internal class WoodBlock(private val context: Context, private val radius: Float, private val stain: Int,
                         private val varnished: Boolean = false) : GradientDrawable() {
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_raw), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
    private val place = Matrix()
    private val face = RectF()
    private val box = RectF()
    private val shape = Path()
    private var seed = next++
    private var loose = false

    init { cornerRadius = radius; setColor(stain or (0xFF shl 24)) }

    /** Gives the block a wear that stays with [view]'s name, and hangs it askew if it is one of the loose ones. */
    fun dress(view: View, key: CharSequence) {
        seed = key.toString().hashCode() and 0x7FFFFFFF
        loose = !varnished && key.toString() in LOOSE
        invalidateSelf()
        view.post {
            view.pivotX = 9f * d
            view.pivotY = view.height / 2f
            view.rotation = if (!loose) 0f else if (view.width > view.height * 1.8f) 4.5f else 9f
            if (loose) {
                var parent = view.parent
                repeat(3) { (parent as? ViewGroup)?.clipChildren = false; parent = parent?.parent }
            }
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val depth = minOf(5f * d, b.height() * 0.13f)
        val lift = 1.5f * d
        val r = minOf(radius, (b.height() - depth - lift) / 2f)
        place.setScale(d * 0.42f, d * 0.42f)
        place.postTranslate(b.left - (seed % 293) * d, b.top - (seed % 131) * d * 0.5f)
        grain.setLocalMatrix(place)
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.colorFilter = null
        paint.color = 0x90000000.toInt()
        box.set(b.left + lift, b.top + depth + lift, b.right.toFloat(), b.bottom.toFloat())
        canvas.drawRoundRect(box, r, r, paint)
        paint.color = Color.BLACK
        paint.shader = grain
        paint.colorFilter = LightingColorFilter(blend(stain or (0xFF shl 24), Color.BLACK, 0.5f) and 0xFFFFFF, 0)
        box.set(b.left.toFloat(), b.top + depth, b.right - lift, b.bottom - lift)
        canvas.drawRoundRect(box, r, r, paint)
        face.set(b.left.toFloat(), b.top.toFloat(), b.right - lift, b.bottom - depth - lift)
        paint.colorFilter = LightingColorFilter(stain and 0xFFFFFF, 0)
        canvas.drawRoundRect(face, r, r, paint)
        paint.shader = null
        paint.colorFilter = null
        val wide = face.width() > face.height() * 2.1f
        val panel = face.height() > 80f * d
        val damage = when (seed / 3 % 4) {
            0 -> R.drawable.wood_stain
            1 -> R.drawable.wood_scratch
            2 -> if (wide) R.drawable.wood_crack else R.drawable.wood_stain
            else -> 0
        }
        if (damage != 0 && !varnished) {
            shape.rewind(); shape.addRoundRect(face, r, r, Path.Direction.CW)
            canvas.save(); canvas.clipPath(shape)
            canvas.drawBitmap(Art.get(context, damage), null, face, paint)
            canvas.restore()
        }
        // The edges: light along the top, shade along the bottom. Only the varnished piece shines.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * d
        box.set(face); box.inset(0.7f * d, 0.7f * d)
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, face.top, 0f, face.bottom,
            intArrayOf(if (varnished) 0xF0FFF6DA.toInt() else 0x70FFC89C, 0x10FFC89C, 0x20200A00, 0xB0200A00.toInt()),
            floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, paint)
        paint.style = Paint.Style.FILL
        if (varnished) {
            paint.shader = LinearGradient(0f, face.top, 0f, face.centerY(), 0x90FFFFFF.toInt(), 0x10FFFFFF,
                Shader.TileMode.CLAMP)
            box.set(face.left + 3f * d, face.top + 2f * d, face.right - 3f * d, face.centerY())
            canvas.drawRoundRect(box, r, r, paint)
        }
        paint.shader = null
        if (varnished) return
        val inset = 8f * d
        if (loose) nail(canvas, face.left + 9f * d, face.centerY(), 13f * d)
        else if (panel) {
            for (x in floatArrayOf(face.left + 11f * d, face.right - 11f * d))
                for (y in floatArrayOf(face.top + 11f * d, face.bottom - 11f * d)) nail(canvas, x, y, 12f * d)
        } else if (seed % 3 != 0) {
            if (wide) {
                nail(canvas, face.left + inset, face.centerY(), 11f * d)
                nail(canvas, face.right - inset, face.centerY(), 11f * d)
            } else nail(canvas, face.left + 7f * d, face.top + 7f * d, 10f * d)
        }
    }

    private fun nail(canvas: Canvas, x: Float, y: Float, size: Float) {
        box.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f)
        paint.color = Color.BLACK
        canvas.drawBitmap(Art.get(context, R.drawable.wood_nail), null, box, paint)
    }

    private companion object { var next = 7 }
}

/** A square picture frame: four raw boards mitred at the corners. */
internal class SquareFrame(context: Context) : Drawable() {
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = BitmapShader(Art.get(context, R.drawable.wood_raw), Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        .apply { setLocalMatrix(Matrix().apply { setScale(d * 0.3f, d * 0.3f) }) }
    private val nail = Art.get(context, R.drawable.wood_nail)
    private val board = Path()
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        val side = minOf(bounds.width(), bounds.height()).toFloat()
        if (side <= 0f) return
        val thick = maxOf(3.5f * d, side * 0.095f)
        canvas.save()
        canvas.translate(bounds.exactCenterX() - side / 2f, bounds.exactCenterY() - side / 2f)
        board.rewind()
        board.moveTo(0f, 0f); board.lineTo(side, 0f); board.lineTo(side - thick, thick); board.lineTo(thick, thick)
        board.close()
        // Top, right, bottom, left: the light comes from the upper left.
        for ((i, shade) in SHADES.withIndex()) {
            canvas.save()
            canvas.rotate(90f * i, side / 2f, side / 2f)
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            paint.shader = grain
            paint.colorFilter = LightingColorFilter(shade, 0)
            canvas.drawPath(board, paint)
            paint.shader = null
            paint.colorFilter = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = 0xD0200A02.toInt()
            canvas.drawPath(board, paint)
            paint.strokeWidth = maxOf(d, thick * 0.14f)
            paint.color = 0xB0140602.toInt()
            canvas.drawLine(thick, thick, side - thick, thick, paint)
            canvas.restore()
        }
        if (side > 90f * d) {
            val s = thick * 0.75f
            for (x in floatArrayOf(thick * 0.55f, side - thick * 0.55f)) for (y in floatArrayOf(thick * 0.55f, side - thick * 0.55f)) {
                box.set(x - s / 2f, y - s / 2f, x + s / 2f, y + s / 2f)
                paint.style = Paint.Style.FILL
                paint.color = Color.BLACK
                canvas.drawBitmap(nail, null, box, paint)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object { val SHADES = intArrayOf(0xD89478, 0x8C5A48, 0x6E4436, 0xB87C62) }
}

/** Frames a picture in wood: a turned ring for artists, mitred boards for covers. Other themes leave it bare. */
internal fun ImageView.woodFrame(round: Boolean = false) {
    if (!Theme.aurum) return
    val bare = foreground == null
    roundCorners(if (round) 1000 else 3)
    foreground = if (!round) SquareFrame(context) else object : Drawable() {
        private val ring = Art.get(context, R.drawable.wood_frame).apply { setHasMipMap(true) }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun draw(canvas: Canvas) = canvas.drawBitmap(ring, null, bounds, paint)
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    if (bare) addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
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
