package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * An icon for the Cassette theme, drawn like the marks on Home's metal blocks: the clean vector shape at its own
 * proportions, with a thin edge below it. A dark tint is cut into a metal face (light edge); any other tint is a
 * flat mark in that colour on the dark page (dark edge).
 */
internal class MetalIcon(context: Context, res: Int) : Drawable() {
    private val glyph = context.resources.getDrawable(res, context.theme).mutate()
    private val edge = context.resources.getDrawable(res, context.theme).mutate()
    private val drop = context.resources.displayMetrics.density * 1.2f
    private var stain: ColorStateList? = null

    init {
        setTintList(ColorStateList.valueOf(Color.WHITE))
    }

    override fun draw(canvas: Canvas) {
        // The edge copy under the face is what Home's blocks do, so every icon matches them.
        glyph.bounds = bounds
        edge.bounds = bounds
        canvas.save()
        canvas.translate(0f, drop)
        edge.draw(canvas)
        canvas.restore()
        glyph.draw(canvas)
    }

    override fun getIntrinsicWidth() = glyph.intrinsicWidth
    override fun getIntrinsicHeight() = glyph.intrinsicHeight

    override fun setTintList(tint: ColorStateList?) {
        stain = tint
        val color = tint?.getColorForState(state, tint.defaultColor) ?: Color.WHITE
        glyph.setTint(color)
        edge.setTint(when {
            // The light copy of a stamped pair needs no edge of its own.
            color == METAL_LIP -> Color.TRANSPARENT
            Color.luminance(color) < 0.12f -> METAL_LIP
            else -> 0x99000000.toInt()
        })
        invalidateSelf()
    }

    override fun isStateful() = stain?.isStateful == true
    override fun onStateChange(state: IntArray): Boolean { setTintList(stain); return true }
    override fun setAlpha(alpha: Int) {
        glyph.alpha = alpha
        edge.alpha = alpha
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) { glyph.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
