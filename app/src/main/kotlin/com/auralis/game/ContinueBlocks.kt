package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.min

/**
 * The two offers after a miss, joined as one card: a plain teal block to watch an ad, with a three second count,
 * and a gold block for premium under it.
 */
internal fun Context.continueCard(price: String?, onWatch: () -> Unit, onPremium: () -> Unit): LinearLayout {
    val ring = CountRing(this)
    val title = text("Watch an ad", 17f, WATCH_INK, 780, 1)
    val detail = text("Carry on from this tile", 12f, alpha(WATCH_INK, 200), 600, 2)
    val play = PlayBadge(this)

    val watch = row {
        setPadding(dp(16), dp(12), dp(14), dp(12))
        minimumHeight = dp(72)
        add(play, dp(38), dp(38), right = 14)
        add(column {
            add(title)
            add(detail, top = 5)
        }, 0, WRAP, 1f)
        add(ring, dp(42), dp(42), left = 10)
    }
    watch.background = RippleDrawable(ColorStateList.valueOf(alpha(WATCH_INK, 40)),
        GradientDrawable().apply { setColor(WATCH_FILL) }, null)
    watch.contentDescription = "Watch an ad to continue"
    watch.setOnClickListener {
        ring.stop()
        onWatch()
    }
    ring.onEnd = {
        watch.isClickable = false
        watch.background = GradientDrawable().apply { setColor(SPENT_FILL) }
        title.text = "Time is up"
        title.setTextColor(alpha(Color.WHITE, 150))
        detail.text = "The free continue has passed"
        detail.setTextColor(alpha(Color.WHITE, 100))
        play.spent()
        ring.visibility = View.INVISIBLE
    }

    val premium = row {
        setPadding(dp(16), dp(14), dp(14), dp(14))
        minimumHeight = dp(84)
        add(CrownBadge(context), dp(38), dp(38), right = 14)
        add(column {
            add(text("Go premium", 19f, GOLD_INK, 780, 1))
            add(text("No ads · Unlimited game songs", 12f, alpha(GOLD_INK, 215), 600, 2), top = 5)
        }, 0, WRAP, 1f)
        if (price != null) add(text(price, 13f, GOLD_PALE, 780, 1).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = box(GOLD_INK, 16)
        }, WRAP, dp(32), left = 10)
    }
    premium.background = RippleDrawable(ColorStateList.valueOf(alpha(Color.WHITE, 90)), GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD_PALE, GOLD, GOLD_DEEP)), null)
    premium.foreground = Sheen(this)
    premium.contentDescription = "Go premium" + (price?.let { ", $it" } ?: "")
    premium.setOnClickListener {
        ring.stop()
        onPremium()
    }

    return column {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, dpf(22f))
        }
        clipToOutline = true
        add(watch)
        add(premium)
    }
}

private const val WATCH_FILL = 0xFF22C7A9.toInt()
private const val WATCH_INK = 0xFF03241E.toInt()
private const val SPENT_FILL = 0xFF27222F.toInt()
private const val GOLD_PALE = 0xFFFFEDB0.toInt()
private const val GOLD = 0xFFF6C453.toInt()
private const val GOLD_DEEP = 0xFFD8961F.toInt()
private const val GOLD_INK = 0xFF35210A.toInt()

/** Counts 3, 2, 1 round a ring. It only runs while the page is really being looked at. */
private class CountRing(context: Context) : View(context) {
    var onEnd: () -> Unit = {}
    private var used = 0L
    private var last = 0L
    private var running = true
    private val box = RectF()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(3.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val digit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WATCH_INK
        textAlign = Paint.Align.CENTER
        textSize = dpf(18f)
        typeface = Theme.font(780)
    }

    fun stop() {
        running = false
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        // A long gap (app in the background, the Play sheet on top) does not count against the player.
        if (running && last != 0L && hasWindowFocus()) used += min(now - last, 100L)
        last = now
        val left = (TOTAL - used).coerceAtLeast(0L)
        val half = line.strokeWidth / 2f
        box.set(half, half, width - half, height - half)
        line.color = alpha(WATCH_INK, 50)
        canvas.drawOval(box, line)
        line.color = WATCH_INK
        canvas.drawArc(box, -90f, 360f * left / TOTAL, false, line)
        val number = ceil(left / 1000.0).toInt().coerceAtLeast(1)
        canvas.drawText("$number", width / 2f, height / 2f - (digit.ascent() + digit.descent()) / 2f, digit)
        if (!running) return
        if (left == 0L) {
            running = false
            // Changing the views around us has to wait until this frame is drawn.
            post { onEnd() }
        } else postInvalidateOnAnimation()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        last = 0L
        if (hasWindowFocus) invalidate()
    }

    private companion object {
        const val TOTAL = 3000L
    }
}

private class PlayBadge(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var disc = WATCH_INK
    private var mark = WATCH_FILL

    fun spent() {
        disc = alpha(Color.WHITE, 24)
        mark = alpha(Color.WHITE, 110)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        paint.color = disc
        canvas.drawCircle(w / 2f, w / 2f, w / 2f, paint)
        paint.color = mark
        path.rewind()
        path.moveTo(w * 0.40f, w * 0.31f)
        path.lineTo(w * 0.71f, w * 0.50f)
        path.lineTo(w * 0.40f, w * 0.69f)
        path.close()
        canvas.drawPath(path, paint)
    }
}

private class CrownBadge(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        paint.color = GOLD_INK
        canvas.drawCircle(w / 2f, w / 2f, w / 2f, paint)
        paint.color = GOLD_PALE
        path.rewind()
        path.moveTo(w * 0.24f, w * 0.63f)
        path.lineTo(w * 0.20f, w * 0.35f)
        path.lineTo(w * 0.37f, w * 0.47f)
        path.lineTo(w * 0.50f, w * 0.26f)
        path.lineTo(w * 0.63f, w * 0.47f)
        path.lineTo(w * 0.80f, w * 0.35f)
        path.lineTo(w * 0.76f, w * 0.63f)
        path.close()
        canvas.drawPath(path, paint)
        canvas.drawRoundRect(w * 0.24f, w * 0.67f, w * 0.76f, w * 0.74f, w * 0.02f, w * 0.02f, paint)
    }
}

/** A soft band of light that crosses the gold now and then. */
private class Sheen(private val context: Context) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val move = Matrix()
    private var shader: Shader? = null
    private var band = 0f
    private val start = SystemClock.uptimeMillis()
    private val next = Runnable { invalidateSelf() }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        band = context.dpf(70f)
        shader = LinearGradient(0f, 0f, band, band * 0.45f,
            intArrayOf(0x00FFFFFF, 0x80FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        paint.shader = shader
    }

    override fun draw(canvas: Canvas) {
        val s = shader ?: return
        unscheduleSelf(next)
        val t = (SystemClock.uptimeMillis() - start) % EVERY
        if (t < SWEEP) {
            move.setTranslate(-band * 2 + (bounds.width() + band * 3) * t / SWEEP.toFloat(), 0f)
            s.setLocalMatrix(move)
            canvas.drawRect(bounds, paint)
            scheduleSelf(next, SystemClock.uptimeMillis() + 16)
        } else scheduleSelf(next, SystemClock.uptimeMillis() + (EVERY - t))
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        const val SWEEP = 900L
        const val EVERY = 3200L
    }
}
