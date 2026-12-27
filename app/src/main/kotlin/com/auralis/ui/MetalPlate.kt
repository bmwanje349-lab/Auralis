package com.auralis

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.roundToInt

internal const val METAL_INK = 0xFF17181C.toInt()
internal const val METAL_LIP = 0xA0FFFFFF.toInt()

internal const val METAL_STEEL = 0
internal const val METAL_BRASS = 1
internal const val METAL_COPPER = 2

/**
 * A solid block of brushed metal like Home's, cut to any pill, tab, button or tile. The corners, sides and screws
 * keep their shape and only the middle stretches. Copper marks the chosen one, steel the rest. It gives under the
 * finger.
 */
internal class MetalBlock(private val context: Context, metal: Int, private val inset: Int = 0) : Drawable() {
    var metal = metal
        set(value) { if (field != value) { field = value; invalidateSelf() } }
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val from = Rect()
    private val to = Rect()
    private var down = false

    /** A grey leaves the metal bare; a colour is laid into it, with the brushing still showing through. */
    fun anodise(color: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        val strength = ((hsv[1] - 0.12f) / 0.4f).coerceIn(0f, 1f)
        paint.colorFilter = if (strength == 0f) null else LightingColorFilter(
            blend(Color.WHITE, color, strength) and 0xFFFFFF, blend(Color.BLACK, 0xFF1C1208.toInt(), strength) and 0xFFFFFF)
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width() - 2 * inset
        val h = bounds.height() - 2 * inset
        if (w <= 0 || h <= 0) return
        // Screws only where there is room for them to read as screws.
        val art = Art.get(context, (if (minOf(w, h) >= d * 41) SLABS else KEYS)[metal])
        val k = minOf(d * 0.30f, h / 115f, w / 100f)
        val left = bounds.left + inset
        val top = bounds.top + inset
        val sink = if (down) (8 * k).roundToInt() else 0
        val side = (SIDE * k).roundToInt()
        val xs = intArrayOf(0, SIDE, art.width - SIDE, art.width)
        val ys = intArrayOf(0, TOP, art.height - FOOT, art.height)
        val dx = intArrayOf(left, left + side, left + w - side, left + w)
        val dy = intArrayOf(top + sink, top + sink + (TOP * k).roundToInt(), top + h - (FOOT * k).roundToInt(), top + h)
        for (i in 0..2) for (j in 0..2) {
            from.set(xs[i], ys[j], xs[i + 1], ys[j + 1])
            to.set(dx[i], dy[j], dx[i + 1], dy[j + 1])
            if (!to.isEmpty) canvas.drawBitmap(art, from, to, paint)
        }
    }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val now = android.R.attr.state_pressed in state
        if (now == down) return false
        down = now
        invalidateSelf()
        return true
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset, d * 10)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        // Where the pictures are cut, in their own pixels.
        const val SIDE = 42
        const val TOP = 41
        const val FOOT = 55
        val SLABS = intArrayOf(R.drawable.slab_steel, R.drawable.slab_brass, R.drawable.slab_copper)
        val KEYS = intArrayOf(R.drawable.key_steel, R.drawable.key_brass, R.drawable.key_copper)
    }
}

/** The metal block behind a view, if it has one. */
internal fun View.metalBlock(): MetalBlock? =
    (background as? RippleDrawable)?.takeIf { it.numberOfLayers > 1 }?.getDrawable(0) as? MetalBlock
        ?: background as? MetalBlock

/** Lifts a block's words or mark onto its face, which sits above the block's side. */
internal fun View.seatOnMetal() {
    if (Theme.tape) setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom + context.dp(4))
}

/** A mark stamped into a small block of its own, for menus and lists. */
internal fun Context.metalBadge(res: Int, stain: Int? = null): ImageView = icon(res, METAL_INK).apply {
    background = MetalBlock(context, METAL_STEEL).apply { if (stain != null) anodise(stain) }
    setPadding(dp(7), dp(5), dp(7), dp(9))
}

/** Letters in polished metal of the text's own colour. Dark letters are stamped into a plate instead. */
internal class MetalText(context: Context) : TextView(context) {
    private var shine: Shader? = null
    private var shineColor = 0
    private var shineHeight = 0

    override fun onDraw(canvas: Canvas) {
        val color = currentTextColor
        if (Color.luminance(color) < 0.12f) {
            paint.shader = null
            paint.setShadowLayer(dpf(0.6f), 0f, dpf(1f), METAL_LIP)
        } else {
            if (shine == null || color != shineColor || lineHeight != shineHeight) {
                shineColor = color
                shineHeight = lineHeight
                val solid = color or 0xFF000000.toInt()
                shine = LinearGradient(0f, 0f, 0f, lineHeight.toFloat(),
                    intArrayOf(blend(solid, Color.WHITE, 0.7f), solid, blend(solid, Color.BLACK, 0.3f),
                        blend(solid, Color.WHITE, 0.45f)),
                    floatArrayOf(0f, 0.45f, 0.62f, 1f), Shader.TileMode.REPEAT)
            }
            paint.shader = shine
            paint.setShadowLayer(dpf(0.8f), 0f, dpf(1.1f), 0xE0000000.toInt())
        }
        super.onDraw(canvas)
    }
}

/** The fill of a pill or tab in the theme in use. */
internal fun Context.pillFill(on: Boolean, radius: Int): Drawable =
    if (Theme.tape) MetalBlock(this, if (on) METAL_COPPER else METAL_STEEL)
    else box(if (on) Theme.c.accent else Theme.c.raised, radius)

/** The colour of what is written or drawn on that fill. */
internal fun pillInk(normal: Int): Int = if (Theme.tape) METAL_INK else normal
