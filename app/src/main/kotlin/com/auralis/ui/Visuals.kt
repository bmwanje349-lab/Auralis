package com.auralis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Keeps the last few seconds of output so the visualizer can draw what is being heard. */
internal class SpectrumTap {
    private val ring = FloatArray(SIZE)
    @Volatile private var written = 0L
    @Volatile var watching = false

    fun reset() {
        written = 0L
        ring.fill(0f)
    }

    /** Called on the output thread with interleaved stereo float frames. */
    fun push(block: ByteBuffer, frames: Int, startFrame: Long) {
        if (!watching) return
        val base = block.position()
        for (i in 0 until frames) {
            val at = base + i * 8
            ring[((startFrame + i) and MASK).toInt()] = (block.getFloat(at) + block.getFloat(at + 4)) * 0.5f
        }
        written = startFrame + frames
    }

    /** Copies the samples that end at [frame] into [out]; false when they are not available. */
    fun read(frame: Long, out: FloatArray): Boolean {
        val end = frame.coerceAtMost(written)
        val start = end - out.size
        if (start < 0L || written - start > SIZE) return false
        for (i in out.indices) out[i] = ring[((start + i) and MASK).toInt()]
        return true
    }

    private companion object {
        const val SIZE = 1 shl 17
        const val MASK = (SIZE - 1).toLong()
    }
}

/** A row of bars that move with the music. */
internal class SpectrumView(context: Context, private val source: () -> PlaybackService?) : View(context) {
    // About 30 pictures a second: smooth to the eye at a fraction of the work of every screen refresh.
    private val FRAME_MS = 33L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val samples = FloatArray(FFT)
    private val re = FloatArray(FFT)
    private val im = FloatArray(FFT)
    private val window = FloatArray(FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / (FFT - 1))).toFloat() }
    private val levels = FloatArray(BARS)
    private var running = false
    var color = Theme.c.accent
        set(v) { field = v; invalidate() }

    fun start() {
        running = true
        source()?.spectrum?.watching = true
        invalidate()
    }

    fun stop() {
        running = false
        source()?.spectrum?.watching = false
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val service = source()
        val live = running && service != null && service.isPlaying() && service.spectrum.read(service.audibleFrame(), samples)
        if (live) analyse()
        var moving = live
        val slot = width / BARS.toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = slot * 0.46f
        val half = paint.strokeWidth / 2f
        for (i in 0 until BARS) {
            if (!live) {
                levels[i] *= 0.67f
                if (levels[i] > 0.01f) moving = true
            }
            val h = (height - half * 2) * levels[i]
            val x = slot * (i + 0.5f)
            paint.color = alpha(color, 90 + (levels[i] * 165).toInt().coerceIn(0, 165))
            canvas.drawLine(x, height - half, x, height - half - h, paint)
        }
        if (running && (moving || service?.isPlaying() == true) && isShown) postInvalidateDelayed(FRAME_MS)
        else if (running) postInvalidateDelayed(250L)
    }

    private fun analyse() {
        for (i in 0 until FFT) {
            re[i] = samples[i] * window[i]
            im[i] = 0f
        }
        fft()
        val first = 2.0
        val last = FFT / 2.0 * 0.72
        var low = first
        for (b in 0 until BARS) {
            val high = first * (last / first).pow((b + 1.0) / BARS)
            var peak = 0f
            var i = low.toInt()
            val stop = max(high.toInt(), i + 1)
            while (i < stop) {
                peak = max(peak, re[i] * re[i] + im[i] * im[i])
                i++
            }
            low = high
            // Decibels, tilted so quiet high notes still show.
            val db = (10.0 * ln(peak / (FFT * FFT / 16.0) + 1e-12) / ln(10.0)).toFloat() + b * 0.55f
            val target = ((db + 52f) / 46f).coerceIn(0f, 1f)
            levels[b] = if (target > levels[b]) levels[b] + (target - levels[b]) * 0.88f else levels[b] + (target - levels[b]) * 0.33f
        }
    }

    private fun fft() {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
                val u = im[i]; im[i] = im[j]; im[j] = u
            }
        }
        var size = 2
        while (size <= FFT) {
            val angle = -2.0 * PI / size
            val stepRe = cos(angle).toFloat()
            val stepIm = sin(angle).toFloat()
            var start = 0
            while (start < FFT) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until size / 2) {
                    val a = start + k
                    val b = a + size / 2
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    val next = wr * stepRe - wi * stepIm
                    wi = wr * stepIm + wi * stepRe
                    wr = next
                }
                start += size
            }
            size = size shl 1
        }
    }

    private companion object {
        const val FFT = 2048
        const val BARS = 36
    }
}

/** The seek bar: a line filled up to the playing position. */
internal class WaveSeekBar(
    context: Context,
    private val onScrub: (Float) -> Unit,
    private val onSeek: (Float) -> Unit
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    var scrubbing = false
        private set
    var progress = 0f
        set(v) { if (!scrubbing) { field = v.coerceIn(0f, 1f); invalidate() } }
    var color = Theme.c.accent
        set(v) { field = v; invalidate() }
    private var shown = 0f

    init { contentDescription = "Seek bar" }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(52))

    override fun onDraw(canvas: Canvas) {
        val p = if (scrubbing) shown else progress
        val mid = height / 2f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dpf(5f)
        val left = dpf(8f)
        val right = width - dpf(8f)
        paint.color = alpha(Theme.c.text, 55)
        canvas.drawLine(left, mid, right, mid, paint)
        paint.color = color
        val x = left + (right - left) * p
        canvas.drawLine(left, mid, x, mid, paint)
        canvas.drawCircle(x, mid, dpf(if (scrubbing) 10f else 7f), paint)
    }

    /** The bar is drawn from 8dp to 8dp short of the right edge, so a finger is measured along that line. */
    private fun fraction(x: Float): Float {
        val left = dpf(8f)
        val span = width - 2f * left
        return if (span <= 0f) 0f else ((x - left) / span).coerceIn(0f, 1f)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scrubbing && abs(e.x - downX) > slop / 2) {
                    scrubbing = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (scrubbing) { shown = fraction(e.x); onScrub(shown); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                val target = fraction(e.x)
                scrubbing = false
                progress = target
                onSeek(target)
            }
            MotionEvent.ACTION_CANCEL -> { scrubbing = false; invalidate() }
        }
        return true
    }
}
