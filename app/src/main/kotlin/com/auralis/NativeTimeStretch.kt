package com.auralis

import java.nio.ByteBuffer

/** Auralis's own speed change at the same pitch. Buffers are direct, interleaved stereo float. Output thread only. */
internal class NativeTimeStretch(sampleRate: Int) : AutoCloseable {
    private var handle = nativeCreate(sampleRate)

    init { check(handle != 0L) { "Could not create the time stretcher" } }

    /** Returns the frames written to [out]. At speed 1 with no input, hands out what is still held. */
    fun process(input: ByteBuffer?, frames: Int, speed: Float, out: ByteBuffer, capacity: Int): Int =
        nativeProcess(handle, input, frames, speed, out, capacity)

    /** How far into all the input given so far the output has got, in frames. */
    fun sourcePosition(): Long = nativeSourcePosition(handle)

    override fun close() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    private companion object {
        init { System.loadLibrary("auralis") }

        @JvmStatic external fun nativeCreate(sampleRate: Int): Long
        @JvmStatic external fun nativeDestroy(handle: Long)
        @JvmStatic external fun nativeProcess(handle: Long, input: ByteBuffer?, frames: Int, speed: Float,
                                              out: ByteBuffer, capacity: Int): Int
        @JvmStatic external fun nativeSourcePosition(handle: Long): Long
    }
}
