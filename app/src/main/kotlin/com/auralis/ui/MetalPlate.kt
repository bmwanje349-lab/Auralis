package com.auralis

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.widget.TextView

internal const val METAL_INK = 0xFF17181C.toInt()
internal const val METAL_LIP = 0xA0FFFFFF.toInt()

/** Home's brushed metal blocks, cut to any pill, tab or button. Copper marks the chosen one, steel the rest. */
internal class MetalPlate(context: Context, private val radius: Float, chosen: Boolean) : GradientDrawable() {
    private val face = Art.get(context, if (chosen) R.drawable.metal_copper else R.drawable.metal_steel)
    private val d = context.resources.displayMetrics.density
    private val shader = BitmapShader(face, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val move = Matrix()
    private val rect = RectF()

    init {
        cornerRadius = radius
        setColor(Color.TRANSPARENT)
    }

    override fun draw(canvas: Canvas) {
        rect.set(bounds)
        // One scale both ways, cropped to fit, so the brushing is never stretched.
        val scale = maxOf(rect.width() / face.width, rect.height() / face.height)
        move.setScale(scale, scale)
        move.postTranslate(rect.centerX() - face.width * scale / 2, rect.centerY() - face.height * scale / 2)
        shader.setLocalMatrix(move)
        paint.shader = shader
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(rect, radius, radius, paint)
        // A dark rim with a bright line inside it, so the plate stands off the page.
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        rect.inset(d / 2, d / 2)
        paint.color = 0xC0202228.toInt()
        canvas.drawRoundRect(rect, radius, radius, paint)
        rect.inset(d, d)
        paint.color = 0x80FFFFFF.toInt()
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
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
internal fun Context.pillFill(on: Boolean, radius: Int): GradientDrawable =
    if (Theme.tape) MetalPlate(this, dpf(radius * 0.75f), on)
    else box(if (on) Theme.c.accent else Theme.c.raised, radius)

/** The colour of what is written or drawn on that fill. */
internal fun pillInk(normal: Int): Int = if (Theme.tape) METAL_INK else normal
