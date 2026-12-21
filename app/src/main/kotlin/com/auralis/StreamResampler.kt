package com.auralis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming stereo windowed-sinc resampler (Kaiser window, 512 phases with linear phase
 * interpolation, DC gain 1). The filter has 96 taps, and proportionally more when converting down,
 * so that it stays equally sharp in Hz (96 kHz to 44.1 kHz keeps the treble and lets nothing fold back).
 * It is used only when a queued song's sample rate differs
 * from the open AudioTrack, so gapless and crossfade transitions can stay on one output.
 */
internal class StreamResampler(inRate: Int, outRate: Int) {
    private val step: Double
    private val taps: Int
    private val half: Int
    private val table: Array<FloatArray>
    private var bufL = FloatArray(INITIAL)
    private var bufR = FloatArray(INITIAL)
    private var count: Int
    private var pos: Double

    init {
        require(inRate > 0 && outRate > 0) { "Invalid sample rate" }
        step = inRate.toDouble() / outRate.toDouble()
        half = ceil(BASE_HALF * max(1.0, step)).toInt().coerceAtMost(MAX_HALF)
        taps = half * 2
        // Leading zeros give the filter its history at stream start.
        count = half
        pos = half.toDouble()
        val cutoff = min(1.0, outRate.toDouble() / inRate.toDouble()) * 0.95
        val norm = bessel0(BETA)
        table = Array(PHASES + 1) { p ->
            val frac = p.toDouble() / PHASES
            val row = DoubleArray(taps)
            var sum = 0.0
            for (k in 0 until taps) {
                val x = (k - half + 1) - frac
                val t = cutoff * x
                val sinc = if (abs(t) < 1e-9) 1.0 else sin(PI * t) / (PI * t)
                val r = x / half
                val w = if (abs(r) >= 1.0) 0.0 else bessel0(BETA * sqrt(1.0 - r * r)) / norm
                row[k] = cutoff * sinc * w
                sum += row[k]
            }
            FloatArray(taps) { (row[it] / sum).toFloat() }
        }
    }

    /** Where resampled frames go. A plain interface, so no number is boxed for every frame. */
    interface Sink {
        fun put(l: Float, r: Float)
    }

    fun push(l: Float, r: Float, sink: Sink) {
        if (count == bufL.size) {
            val drop = pos.toInt() - half + 1
            if (drop > 0) {
                System.arraycopy(bufL, drop, bufL, 0, count - drop)
                System.arraycopy(bufR, drop, bufR, 0, count - drop)
                count -= drop
                pos -= drop
            } else {
                bufL = bufL.copyOf(bufL.size * 2)
                bufR = bufR.copyOf(bufR.size * 2)
            }
        }
        bufL[count] = l
        bufR[count] = r
        count++
        while (true) {
            val i0 = pos.toInt()
            if (i0 + half >= count) break
            val ph = (pos - i0) * PHASES
            val p = ph.toInt()
            val a = (ph - p).toFloat()
            val c0 = table[p]
            val c1 = table[p + 1]
            val base = i0 - half + 1
            var accL = 0f
            var accR = 0f
            for (k in 0 until taps) {
                val c = c0[k] + (c1[k] - c0[k]) * a
                accL += c * bufL[base + k]
                accR += c * bufR[base + k]
            }
            sink.put(accL, accR)
            pos += step
        }
    }

    /** Pushes out what the filter still holds, at the end of a song. */
    fun drain(sink: Sink) {
        repeat(half) { push(0f, 0f, sink) }
    }

    private companion object {
        const val BASE_HALF = 48
        const val MAX_HALF = 480
        const val PHASES = 512
        const val BETA = 10.0
        const val INITIAL = 4096

        fun bessel0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val q = x * x / 4.0
            var k = 1
            while (k < 60) {
                term *= q / (k.toDouble() * k)
                sum += term
                if (term < 1e-12 * sum) break
                k++
            }
            return sum
        }
    }
}
