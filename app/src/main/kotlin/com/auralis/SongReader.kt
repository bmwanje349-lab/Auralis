package com.auralis

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * The open file and decoder of one song. A seek hands them to the session that follows, so the file is not
 * opened, its tags read and a decoder made all over again while the listener waits in silence.
 */
internal class SongReader(val uri: Uri) {
    /** Held by whoever is reading and decoding, so two sessions never use them at once. */
    val inUse = Semaphore(1)
    private val holders = AtomicInteger(1)
    /** The file is being opened right now, which on a long mix takes a while. */
    @Volatile var opening = false
    var extractor: MediaExtractor? = null
    var format: MediaFormat? = null
    @Volatile var replayGain: ReplayGainTags? = null
    var codec: MediaCodec? = null
    /** The decoder has put out sound, so it can be emptied and used again. */
    var warm = false
    @Volatile var broken = false

    /** One more session holds this; each of them calls [drop] once. */
    fun share(): SongReader {
        holders.incrementAndGet()
        return this
    }

    /** The last session to let go closes the file and the decoder. */
    fun drop() {
        if (holders.decrementAndGet() != 0) return
        closeDecoder()
        try { extractor?.release() } catch (_: Throwable) { }
        extractor = null
    }

    fun closeDecoder() {
        val old = codec ?: return
        codec = null
        warm = false
        try { old.stop() } catch (_: Throwable) { }
        try { old.release() } catch (_: Throwable) { }
    }
}
