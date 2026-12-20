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

    /**
     * Android's time stretcher (in use for every speed other than normal) turns each sample into a 16-bit number
     * first, so a sample above full scale wraps round to the other side and is heard as a loud crack. At normal speed
     * the same sample is simply cut at full scale, so cutting it here first sounds the same and keeps the stretcher
     * safe. [samples] counts every sample (frames x 2 for stereo) in a float block that is little-endian.
     */
    fun clipToFullScale(block: ByteBuffer, samples: Int) {
        for (i in 0 until samples) {
            val at = i * 4
            val v = block.getFloat(at)
            if (v > 1.0f) block.putFloat(at, 1.0f)
            else if (v < -1.0f) block.putFloat(at, -1.0f)
            else if (v.isNaN()) block.putFloat(at, 0.0f)
        }
    }

    /** How long the sound already handed to the output takes to play: the whole buffer, plus a small margin. */
    fun queuedAudioMs(bufferFrames: Int, sampleRate: Int): Long {
        if (bufferFrames <= 0 || sampleRate <= 0) return 400L
        return (bufferFrames * 1000L / sampleRate + 30L).coerceIn(60L, 1500L)
    }
}
