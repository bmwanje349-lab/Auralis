package com.auralis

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
}
