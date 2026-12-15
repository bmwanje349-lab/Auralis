package com.auralis

/**
 * Seeking to an exact spot. The extractor can only start at a frame boundary a little before the wanted spot, so the
 * decoder starts there and what comes before the spot is thrown away. Kept free of Android classes so it can be unit tested.
 */
internal object SeekTrim {
    /** How far before the wanted spot decoding starts, so the first sound played is clean. */
    const val PREROLL_MS = 400L

    /** Further back than this the file's times cannot be trusted (a seek that failed lands at the start). */
    const val MAX_PREROLL_US = 60_000_000L

    /**
     * What to do with one decoded buffer: leave [skipFrames] out of its start. [done] says the wanted spot has been
     * reached, and [playsFromUs] is then the time of the first frame that plays; before that the buffer is thrown away whole.
     */
    class Step(val skipFrames: Int, val done: Boolean, val playsFromUs: Long)

    fun step(bufferStartUs: Long, frames: Int, rate: Int, wantUs: Long): Step {
        val perSecond = rate.coerceAtLeast(1).toLong()
        // Landed at or after the wanted spot, or so far before it that the times mean nothing: play from here.
        if (bufferStartUs >= wantUs || wantUs - bufferStartUs > MAX_PREROLL_US) return Step(0, true, bufferStartUs)
        val skip = (wantUs - bufferStartUs) * perSecond / 1_000_000L
        if (skip >= frames) return Step(frames.coerceAtLeast(0), false, -1L)
        return Step(skip.toInt(), true, bufferStartUs + skip * 1_000_000L / perSecond)
    }
}
