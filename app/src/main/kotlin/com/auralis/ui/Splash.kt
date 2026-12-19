package com.auralis

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/** The cover shown while the app opens, and the slim loader on it. */
internal class SplashViews(val root: View, val loader: View)

// The cover keeps its own colours whatever theme is chosen, so the opening always looks the same.
private val SPLASH_INK = 0xFF140F1F.toInt()
private val SPLASH_TEXT = 0xFFF8F5FF.toInt()
private val SPLASH_MUTED = 0xFFAFA5C7.toInt()
private val SUN = 0xFFFF8F3F.toInt()
private val ROSE = 0xFFF5356E.toInt()
private val VIOLET = 0xFF6F3DF0.toInt()

/**
 * The Auralis mark on its tile. It pops in, takes one soft sweep of light across the tile and rests on a warm glow.
 * It is drawn from the same artwork the system shows while the app starts, so the two meet without a jump.
 */
internal class SplashMark(context: Context) : View(context) {
    private val artwork: Drawable? = context.getDrawable(R.drawable.ic_splash_mark)
    private val tile = RectF()
    private val tilePath = Path()
    private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var glow: Bitmap? = null
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenShader = LinearGradient(0f, 0f, 1f, 0f,
        intArrayOf(0x00FFFFFF, 0x4DFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    private val sheenMatrix = Matrix()
    private var sheen = -1f
    private var glowAmount = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val side = dpf(120f)
        tile.set((w - side) / 2f, (h - side) / 2f, (w + side) / 2f, (h + side) / 2f)
        val radius = side * 30f / 108f
        tilePath.reset()
        tilePath.addRoundRect(tile, radius, radius, Path.Direction.CW)
        artwork?.setBounds(0, 0, w, h)
        glow?.recycle()
        glow = if (w > 0 && h > 0) makeGlow(w, h, radius) else null
    }

    /** A soft warm light under the tile, painted once so the animation stays cheap. */
    private fun makeGlow(w: Int, h: Int, radius: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ROSE
            setShadowLayer(dpf(34f), 0f, dpf(16f), 0x73F5356E)
        }
        Canvas(bitmap).drawRoundRect(tile, radius, radius, paint)
        return bitmap
    }

    override fun onDraw(canvas: Canvas) {
        glow?.let {
            glowPaint.alpha = (glowAmount * 255f).toInt()
            canvas.drawBitmap(it, 0f, 0f, glowPaint)
        }
        artwork?.draw(canvas)
        if (sheen in 0f..1f) {
            val band = tile.width() * 0.9f
            val centre = tile.left - band * 0.9f + sheen * (tile.width() + band * 1.8f)
            sheenMatrix.reset()
            sheenMatrix.setScale(band, 1f)
            sheenMatrix.postRotate(-16f)
            sheenMatrix.postTranslate(centre - band / 2f, tile.top)
            sheenShader.setLocalMatrix(sheenMatrix)
            sheenPaint.shader = sheenShader
            val saved = canvas.save()
            canvas.clipPath(tilePath)
            canvas.drawRect(tile, sheenPaint)
            canvas.restoreToCount(saved)
        }
    }

    /**
     * The tile is on screen from the first frame, exactly where the system's start-up picture had it, so there is never
     * an empty page. Only the warm glow comes up and the light sweeps across; both finish within the first second.
     */
    fun enter() {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                glowAmount = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 260L
            duration = 740L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                sheen = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    sheen = -1f
                    invalidate()
                }
            })
            start()
        }
    }
}

/** A slim bar that is not a circle: a sunset-coloured pill glides along a faint track while the songs are read. */
internal class SplashBar(context: Context) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shader = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(SUN, ROSE, VIOLET), null, Shader.TileMode.CLAMP)
    private val shaderMatrix = Matrix()
    private val rect = RectF()
    private val clip = Path()
    private var phase = 0f
    private var runner: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runner = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1250L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        runner?.cancel()
        runner = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, track)
        val seg = w * 0.42f
        val x = -seg + (w + seg) * phase
        shaderMatrix.setScale(seg, 1f)
        shaderMatrix.postTranslate(x, 0f)
        shader.setLocalMatrix(shaderMatrix)
        fill.shader = shader
        clip.reset()
        clip.addRoundRect(rect, h / 2f, h / 2f, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipPath(clip)
        canvas.drawRoundRect(x, 0f, x + seg, h, h / 2f, h / 2f, fill)
        canvas.restoreToCount(saved)
    }
}

/** Slides a view up into place while it fades in. */
private fun View.rise(delay: Long) {
    translationY = dpf(10f)
    animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(420L)
        .setInterpolator(DecelerateInterpolator(1.6f)).start()
}

/**
 * The cover shown while the app opens: the mark on its tile (already there from the first frame), the name and the motto under it, and a slim loader that
 * appears once the songs are being read. The mark sits at the exact centre of the screen, where the system's own
 * start-up picture puts it.
 */
internal fun MainActivity.splashViews(): SplashViews {
    val mark = SplashMark(this).apply { contentDescription = "MBS Player" }
    val loader = SplashBar(this).apply { alpha = 0f }
    val title = text("MBS Player", 30f, SPLASH_TEXT, 780).apply {
        letterSpacing = 0.01f
        alpha = 0f
    }
    val motto = text("Music sounding its best", 15f, SPLASH_MUTED, 600).apply { alpha = 0f }
    val words = column {
        gravity = Gravity.CENTER_HORIZONTAL
        add(title, WRAP, WRAP)
        add(motto, WRAP, WRAP, top = 8)
        add(loader, dp(64), dp(4), top = 24)
    }
    val page = FrameLayout(this).apply {
        setBackgroundColor(SPLASH_INK)
        isClickable = true
        addView(mark, FrameLayout.LayoutParams(dp(288), dp(288), Gravity.CENTER))
        // 90 below the tile's lower edge is where the name starts; the block is 100 tall.
        addView(words, FrameLayout.LayoutParams(MATCH, dp(100), Gravity.CENTER_VERTICAL).apply { topMargin = dp(140) })
    }
    page.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            mark.enter()
            title.rise(360L)
            motto.rise(500L)
        }

        override fun onViewDetachedFromWindow(v: View) = Unit
    })
    return SplashViews(page, loader)
}
