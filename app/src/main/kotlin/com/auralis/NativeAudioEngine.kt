package com.auralis

import java.nio.ByteBuffer

/** ReplayGain values read from a track's tags; null gain or peak means the tag was absent. */
internal data class ReplayGainTags(
    val albumAvailable: Boolean = false,
    val albumGainDb: Double? = null,
    val albumPeakLinear: Double? = null,
    val trackAvailable: Boolean = false,
    val trackGainDb: Double? = null,
    val trackPeakLinear: Double? = null
)

/** Thin JNI owner. Native queues and DSP state are created once per decoded stream. */
internal class NativeAudioEngine(val sampleRate: Int) : AutoCloseable {
    private var handle: Long = nativeCreate(sampleRate)

    /** How many custom EQ bands this engine was last sent. */
    var customBandCount = 0

    init {
        check(handle != 0L) { "Could not create the native audio engine" }
    }

    fun enqueueInput(buffer: ByteBuffer, frames: Int): Boolean = nativeEnqueueInput(handle, buffer, frames)
    fun processOne(): Int = nativeProcessOne(handle)
    // The Bass knob's filter holds a little audio back while it is up: after the last input has been processed,
    // call this again while it returns -1. It returns 0 when everything has been handed on.
    fun flushTail(): Int = nativeFlushTail(handle)
    // Synchronized with close(): the output thread also reads the preloaded song's engine, which
    // cleanup may destroy at any moment. A closed engine (handle 0) returns no audio.
    @Synchronized fun dequeueOutput(buffer: ByteBuffer, capacityFrames: Int): Int = nativeDequeueOutput(handle, buffer, capacityFrames)
    @Synchronized fun setStereoWide(enabled: Boolean, sliderPercent: Double) = nativeSetStereoWide(handle, enabled, sliderPercent)
    @Synchronized fun setCrossfeed(enabled: Boolean, sliderPercent: Double) = nativeSetCrossfeed(handle, enabled, sliderPercent)
    @Synchronized fun setBalance(enabled: Boolean, normalized: Double) = nativeSetBalance(handle, enabled, normalized.coerceIn(-1.0, 1.0))
    @Synchronized fun setMono(enabled: Boolean) = nativeSetMono(handle, enabled)
    @Synchronized fun setBassBoost(enabled: Boolean, amount: Double) = nativeSetBassBoost(handle, enabled, amount.coerceIn(0.0, 1.0))
    /** The Bass knob of the equalizer page: a one-sided amount from 0.0 to 1.0, Muso's Bass Booster (its curve, FIR filter and limiter). */
    @Synchronized fun setBassTone(enabled: Boolean, amount: Double) = nativeSetBassTone(handle, enabled, amount.coerceIn(0.0, 1.0))
    @Synchronized fun setReverbEnabled(enabled: Boolean) = nativeSetReverbEnabled(handle, enabled)
    @Synchronized fun setReverbParameter(index: Int, value: Double) {
        require(index in 0..2)
        nativeSetReverbParameter(handle, index, value.coerceIn(0.0, 1.0))
    }
    @Synchronized fun setEqBand(index: Int, enabled: Boolean, type: Int, frequencyHz: Int, q: Double, gainDb: Double, channel: Int = 0): Boolean =
        nativeSetEqBand(handle, index, enabled, type, frequencyHz, q, gainDb, channel)
    @Synchronized fun setReplayGain(type: Int, source: Int, defaultGainMb: Int, preampMb: Int) =
        nativeSetReplayGain(handle, type, source, defaultGainMb, preampMb)
    @Synchronized fun setMasterGainDb(db: Double) = nativeSetMasterGainDb(handle, db.coerceIn(-30.0, 30.0))
    @Synchronized fun setNoDvcMb(millibels: Int) = nativeSetNoDvcMb(handle, millibels.coerceIn(-1000, 0))
    @Synchronized fun setEqVolumeMatch(enabled: Boolean) = nativeSetEqVolumeMatch(handle, enabled)
    @Synchronized fun setVolumeBoostDb(db: Double) = nativeSetVolumeBoostDb(handle, db.coerceIn(0.0, 15.0))
    @Synchronized fun setReplayGainMetadata(tags: ReplayGainTags) = nativeSetReplayGainMetadata(
        handle, tags.albumAvailable, tags.albumGainDb ?: 0.0, tags.albumPeakLinear ?: 0.0,
        tags.trackAvailable, tags.trackGainDb ?: 0.0, tags.trackPeakLinear ?: 0.0
    )

    @Synchronized override fun close() {
        val old = handle
        if (old != 0L) {
            handle = 0L
            nativeDestroy(old)
        }
    }

    companion object {
        init { System.loadLibrary("auralis") }

        /** Parses ReplayGain tags from the leading bytes of a file (or an MP4 moov box); null when absent. */
        fun parseReplayGain(bytes: ByteArray, length: Int): ReplayGainTags? {
            val v = nativeParseReplayGain(bytes, length) ?: return null
            if (v.size < 6) return null
            return ReplayGainTags(v[0] != 0.0, v[1], v[2], v[3] != 0.0, v[4], v[5])
        }

        @JvmStatic private external fun nativeCreate(sampleRate: Int): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeEnqueueInput(handle: Long, buffer: ByteBuffer, frames: Int): Boolean
        @JvmStatic private external fun nativeProcessOne(handle: Long): Int
        @JvmStatic private external fun nativeFlushTail(handle: Long): Int
        @JvmStatic private external fun nativeDequeueOutput(handle: Long, buffer: ByteBuffer, capacityFrames: Int): Int
        @JvmStatic private external fun nativeSetStereoWide(handle: Long, enabled: Boolean, sliderPercent: Double)
        @JvmStatic private external fun nativeSetCrossfeed(handle: Long, enabled: Boolean, sliderPercent: Double)
        @JvmStatic private external fun nativeSetBalance(handle: Long, enabled: Boolean, normalized: Double)
        @JvmStatic private external fun nativeSetBassBoost(handle: Long, enabled: Boolean, amount: Double)
        @JvmStatic private external fun nativeSetBassTone(handle: Long, enabled: Boolean, amount: Double)
        @JvmStatic private external fun nativeSetMono(handle: Long, enabled: Boolean)
        @JvmStatic private external fun nativeSetReverbEnabled(handle: Long, enabled: Boolean)
        @JvmStatic private external fun nativeSetReverbParameter(handle: Long, index: Int, value: Double)
        @JvmStatic private external fun nativeSetEqBand(handle: Long, index: Int, enabled: Boolean, type: Int,
                                                        frequencyHz: Int, q: Double, gainDb: Double, channel: Int): Boolean
        @JvmStatic private external fun nativeSetReplayGain(handle: Long, type: Int, source: Int,
                                                            defaultGainMb: Int, preampMb: Int)
        @JvmStatic private external fun nativeSetMasterGainDb(handle: Long, db: Double)
        @JvmStatic private external fun nativeSetNoDvcMb(handle: Long, millibels: Int)
        @JvmStatic private external fun nativeSetEqVolumeMatch(handle: Long, enabled: Boolean)
        @JvmStatic private external fun nativeSetVolumeBoostDb(handle: Long, db: Double)
        @JvmStatic private external fun nativeParseReplayGain(bytes: ByteArray, length: Int): DoubleArray?
        @JvmStatic private external fun nativeSetReplayGainMetadata(handle: Long,
            albumAvailable: Boolean, albumGainDb: Double, albumPeakLinear: Double,
            trackAvailable: Boolean, trackGainDb: Double, trackPeakLinear: Double)
    }
}
