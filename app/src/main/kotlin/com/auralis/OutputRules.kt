package com.auralis

import java.nio.ByteBuffer
import kotlin.math.max

/** The sizes and rates of the audio output. Kept free of Android classes so they can be unit tested. */
internal object OutputRules {
    /** Stereo, 32-bit float. */
    const val BYTES_PER_FRAME = 8
    const val FALLBACK_RATE = 48_000

    /**
     * A quarter of a second, or twice what the phone asks for if that is more. Android refuses a size
     * that is not a whole number of frames ("Invalid audio buffer size"), so it is rounded up.
     */
    fun bufferBytes(sampleRate: Int, minBytes: Int): Int {
        val wanted = max((if (minBytes > 0) minBytes else 16_384) * 2, sampleRate * BYTES_PER_FRAME / 4)
        return (wanted + BYTES_PER_FRAME - 1) / BYTES_PER_FRAME * BYTES_PER_FRAME
    }

    /**
     * How much of the output buffer is filled, in frames. What is in it already has its effects, so it is kept short:
     * 80 ms, or what the phone needs at least. Faster speeds use it up faster and get proportionally more.
     * A budget phone gets 200 ms from the start: it can be busy for longer than 80 ms, which is heard as a stutter.
     */
    fun bufferFrames(sampleRate: Int, minBytes: Int, speed: Float, budgetPhone: Boolean = false): Int {
        val least = max((if (minBytes > 0) minBytes else 16_384) / BYTES_PER_FRAME, if (budgetPhone) sampleRate / 5 else sampleRate * 2 / 25)
        return (least * max(1.0f, speed)).toInt()
    }

    /** 4 GB of memory or less (which the system reports as a little under), or marked low-memory by its maker. */
    fun isBudgetPhone(lowRam: Boolean, totalBytes: Long): Boolean = lowRam || totalBytes in 1..4_300_000_000L

    /** The rate to open the output at for a song decoded at [sourceRate]. */
    fun playableRate(sourceRate: Int): Int {
        var rate = sourceRate
        while (rate > 192_000) rate /= 2
        return rate.coerceAtLeast(8_000)
    }

    /**
     * The next song joins the open output (no gap, crossfade) only when that costs nothing to hear:
     * the output is at least as fast as the song, or at least CD rate. Otherwise it gets its own.
     */
    fun preloadRate(sourceRate: Int, openRate: Int): Int =
        if (openRate > 0 && (openRate >= sourceRate || openRate >= 44_100)) openRate else playableRate(sourceRate)
}

/**
 * Keeps two songs that are being crossfaded inside full scale.
 *
 * Cutting the tops off would be a harsh crackle on loud bass, so this turns the level down smoothly around each peak
 * instead: down just before it, held there long enough to span a whole wave of the deepest bass (so the wave keeps its
 * shape), then slowly back up. Sound that never reaches full scale passes through bit for bit. No delay is added.
 * Output thread only.
 */
internal class PeakGuard(sampleRate: Int) {
    private val rate = sampleRate.coerceAtLeast(8_000)
    private val attackStep = 1.0f / (rate * ATTACK_SECONDS)
    private val release = 1.0 - kotlin.math.exp(-1.0 / (rate * RELEASE_SECONDS))
    private val holdFrames = (rate * HOLD_SECONDS).toInt()
    // Double: in Float the slow way back up stalls short of 1.
    private var gain = 1.0
    private var held = 0
    private var wanted = FloatArray(1024)

    /** [block] holds [frames] stereo frames of little-endian floats from its first byte. */
    fun process(block: ByteBuffer, frames: Int) {
        if (frames <= 0) return
        if (wanted.size < frames) wanted = FloatArray(frames)
        var needed = false
        for (i in 0 until frames) {
            var left = block.getFloat(i * 8)
            var right = block.getFloat(i * 8 + 4)
            // "Not a number" or endless values come from a damaged file: silence, rather than a bang.
            if (!left.isFinite()) { left = 0.0f; block.putFloat(i * 8, left) }
            if (!right.isFinite()) { right = 0.0f; block.putFloat(i * 8 + 4, right) }
            val peak = max(kotlin.math.abs(left), kotlin.math.abs(right))
            if (peak > CEILING) {
                wanted[i] = CEILING / peak
                needed = true
            } else {
                wanted[i] = 1.0f
            }
        }
        if (!needed && gain == 1.0) return
        // Backwards, so the level is already on its way down when a peak arrives.
        for (i in frames - 2 downTo 0) wanted[i] = kotlin.math.min(wanted[i], wanted[i + 1] + attackStep)
        for (i in 0 until frames) {
            // Forwards: straight to what is wanted when that is lower, then held, then slowly back up.
            val want = wanted[i].toDouble()
            // A peak about as high as the last one starts the hold again, so a steady loud note keeps a steady level.
            if (want < 1.0 && want <= gain * NEARLY_AS_HIGH) {
                gain = kotlin.math.min(gain, want)
                held = holdFrames
            } else if (held > 0) {
                held--
            } else if (gain < 1.0) {
                gain = kotlin.math.min(want, gain + (1.0 - gain) * release)
                if (gain > 0.9999) gain = 1.0
            }
            if (gain == 1.0) continue
            val g = gain.toFloat()
            block.putFloat(i * 8, (block.getFloat(i * 8) * g).coerceIn(-CEILING, CEILING))
            block.putFloat(i * 8 + 4, (block.getFloat(i * 8 + 4) * g).coerceIn(-CEILING, CEILING))
        }
    }

    companion object {
        /** The largest 16-bit value, so it fits however the phone scales the sound into 16 bits. */
        const val CEILING = 32767.0f / 32768.0f
        private const val ATTACK_SECONDS = 0.003f
        private const val HOLD_SECONDS = 0.025f
        private const val NEARLY_AS_HIGH = 1.02
        private const val RELEASE_SECONDS = 0.2
    }
}
