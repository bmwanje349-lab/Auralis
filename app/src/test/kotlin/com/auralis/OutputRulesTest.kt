package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OutputRulesTest {
    private val rates = intArrayOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000,
        88_200, 96_000, 176_400, 192_000)

    @Test fun bufferIsAlwaysAWholeNumberOfFrames() {
        for (rate in rates) for (min in intArrayOf(-2, 0, 3_528, 7_064, 40_001)) {
            val bytes = OutputRules.bufferBytes(rate, min)
            assertEquals("$rate/$min", 0, bytes % OutputRules.BYTES_PER_FRAME)
            assertTrue(bytes >= rate * OutputRules.BYTES_PER_FRAME / 4)
        }
    }

    @Test fun ratesOutsideTheOutputRangeAreBroughtInside() {
        assertEquals(22_050, OutputRules.playableRate(22_050))
        assertEquals(176_400, OutputRules.playableRate(352_800))
        assertEquals(192_000, OutputRules.playableRate(384_000))
        assertEquals(8_000, OutputRules.playableRate(4_000))
    }

    @Test fun aSlowSongNeverDragsTheNextOneDownToItsRate() {
        assertEquals(44_100, OutputRules.preloadRate(44_100, 22_050))
        assertEquals(48_000, OutputRules.preloadRate(44_100, 48_000))
        assertEquals(44_100, OutputRules.preloadRate(48_000, 44_100))
        assertEquals(44_100, OutputRules.preloadRate(22_050, 44_100))
        assertEquals(32_000, OutputRules.preloadRate(32_000, 0))
    }

    @Test fun samplesBeyondFullScaleAreCutBeforeTheStretcherSeesThem() {
        val values = floatArrayOf(0.25f, 1.5f, -2.0f, 1.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        val block = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) block.putFloat(v)
        OutputRules.clipToFullScale(block, values.size)
        val expected = floatArrayOf(0.25f, 1.0f, -1.0f, 1.0f, -1.0f, 0.0f, 1.0f, -1.0f)
        for (i in expected.indices) assertEquals("sample $i", expected[i], block.getFloat(i * 4), 0.0f)
        assertEquals(values.size * 4, block.position())
        assertEquals(values.size * 4, block.limit())
    }

    @Test fun cuttingOnlyTouchesTheSamplesAskedFor() {
        val block = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
        for (v in floatArrayOf(3.0f, -3.0f, 3.0f, -3.0f)) block.putFloat(v)
        OutputRules.clipToFullScale(block, 2)
        assertEquals(1.0f, block.getFloat(0), 0.0f)
        assertEquals(-1.0f, block.getFloat(4), 0.0f)
        assertEquals(3.0f, block.getFloat(8), 0.0f)
        assertEquals(-3.0f, block.getFloat(12), 0.0f)
    }

    @Test fun bufferedSoundTimeFollowsTheBufferAndStaysInRange() {
        assertEquals(280L, OutputRules.queuedAudioMs(12_000, 48_000))
        assertEquals(400L, OutputRules.queuedAudioMs(0, 48_000))
        assertEquals(400L, OutputRules.queuedAudioMs(12_000, 0))
        assertEquals(60L, OutputRules.queuedAudioMs(10, 48_000))
        assertEquals(1_500L, OutputRules.queuedAudioMs(10_000_000, 48_000))
    }
}
