package com.auralis

import java.nio.ByteBuffer

/** Native two-context transition mixer. Buffers must be direct, interleaved stereo float PCM. */
internal class NativeTransitionMixer(sampleRate: Int) : AutoCloseable {
    private var handle: Long = nativeCreate(sampleRate)

    init { check(handle != 0L) { "Could not create the transition mixer" } }

    @Synchronized fun startCrossfade(durationMs: Int, blockFrames: Int = 1024): Boolean =
        nativeStartCrossfade(handle, durationMs, blockFrames)

    @Synchronized fun startSingleFade(startGain: Float, endGain: Float, durationMs: Int,
                        blockFrames: Int = 1024): Boolean =
        nativeStartSingleFade(handle, startGain, endGain, durationMs, blockFrames)

    /** False, with nothing written, when the mixer has already been closed. */
    @Synchronized fun processCrossfade(outgoing: ByteBuffer?, incoming: ByteBuffer?, output: ByteBuffer, frames: Int): Boolean {
        if (handle == 0L) return false
        nativeProcessCrossfade(handle, outgoing, incoming, output, frames)
        return true
    }

    /** False, with nothing written, when the mixer has already been closed. */
    @Synchronized fun processSingle(input: ByteBuffer, output: ByteBuffer, frames: Int): Boolean {
        if (handle == 0L) return false
        nativeProcessSingle(handle, input, output, frames)
        return true
    }

    val crossfadeComplete: Boolean @Synchronized get() = nativeCrossfadeComplete(handle)
    val singleFadeComplete: Boolean @Synchronized get() = nativeSingleFadeComplete(handle)

    @Synchronized fun reset() = nativeReset(handle)

    @Synchronized override fun close() {
        val old = handle
        if (old != 0L) {
            handle = 0L
            nativeDestroy(old)
        }
    }

    companion object {
        init { System.loadLibrary("auralis") }
        @JvmStatic private external fun nativeCreate(sampleRate: Int): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeStartCrossfade(handle: Long, durationMs: Int, blockFrames: Int): Boolean
        @JvmStatic private external fun nativeStartSingleFade(handle: Long, startGain: Float, endGain: Float,
                                                               durationMs: Int, blockFrames: Int): Boolean
        @JvmStatic private external fun nativeProcessCrossfade(handle: Long, outgoing: ByteBuffer?,
                                                               incoming: ByteBuffer?, output: ByteBuffer, frames: Int)
        @JvmStatic private external fun nativeProcessSingle(handle: Long, input: ByteBuffer,
                                                            output: ByteBuffer, frames: Int)
        @JvmStatic private external fun nativeCrossfadeComplete(handle: Long): Boolean
        @JvmStatic private external fun nativeSingleFadeComplete(handle: Long): Boolean
        @JvmStatic private external fun nativeReset(handle: Long)
    }
}
