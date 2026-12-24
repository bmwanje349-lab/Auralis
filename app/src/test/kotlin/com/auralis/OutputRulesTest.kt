package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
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

    private fun block(frames: Int, sample: (Int) -> Float): ByteBuffer {
        val b = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            b.putFloat(i * 8, sample(i))
            b.putFloat(i * 8 + 4, -sample(i))
        }
        return b
    }

    private fun tone(i: Int, level: Float) = (level * sin(2.0 * PI * 55.0 * i / 48_000)).toFloat()

    @Test fun soundInsideFullScaleIsNotTouched() {
        val b = block(1024) { tone(it, 0.9f) }
        PeakGuard(48_000).process(b, 1024)
        for (i in 0 until 1024) assertEquals("frame $i", tone(i, 0.9f), b.getFloat(i * 8), 0.0f)
    }

    @Test fun loudSoundIsTurnedDownToFitWithoutFlatTops() {
        val guard = PeakGuard(48_000)
        var flat = 0
        var last = 0.0f
        for (n in 0 until 100) {
            val b = block(1024) { tone(n * 1024 + it, 2.0f) }
            guard.process(b, 1024)
            for (i in 0 until 1024) {
                val v = b.getFloat(i * 8)
                assertTrue(abs(v) <= PeakGuard.CEILING)
                assertEquals(-v, b.getFloat(i * 8 + 4), 0.0f)
                if (n > 10 && abs(v) == PeakGuard.CEILING && v == last) flat++
                last = v
            }
        }
        // Cutting the tops off would leave hundreds of equal samples in every cycle.
        assertTrue("flat samples: $flat", flat < 100)
    }

    @Test fun theLevelComesBackAfterAPeak() {
        val guard = PeakGuard(48_000)
        guard.process(block(1024) { 3.0f }, 1024)
        var quiet = block(1024) { 0.5f }
        for (n in 0 until 200) {
            quiet = block(1024) { 0.5f }
            guard.process(quiet, 1024)
        }
        assertEquals(0.5f, quiet.getFloat(1023 * 8), 0.0f)
    }

    @Test fun damagedSamplesBecomeSilenceAndOnlyTheFramesAskedForChange() {
        val b = block(4) { floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 3.0f, 3.0f)[it] }
        PeakGuard(48_000).process(b, 2)
        assertEquals(0.0f, b.getFloat(0), 0.0f)
        assertEquals(0.0f, b.getFloat(8), 0.0f)
        assertEquals(3.0f, b.getFloat(16), 0.0f)
        assertEquals(3.0f, b.getFloat(24), 0.0f)
    }

    @Test fun aBudgetPhoneKeepsMoreSoundReady() {
        assertEquals(9_600, OutputRules.bufferFrames(48_000, 7_680, 1.0f, budgetPhone = true))
        assertTrue(OutputRules.isBudgetPhone(false, 3_800_000_000L))
        assertTrue(OutputRules.isBudgetPhone(true, 8_000_000_000L))
        assertTrue(!OutputRules.isBudgetPhone(false, 5_700_000_000L))
    }

    @Test fun theOutputBufferIsShortButNeverUnderWhatThePhoneNeeds() {
        assertEquals(3_840, OutputRules.bufferFrames(48_000, 7_680, 1.0f))
        assertEquals(7_680, OutputRules.bufferFrames(48_000, 7_680, 2.0f))
        assertEquals(3_840, OutputRules.bufferFrames(48_000, 7_680, 0.5f))
        assertEquals(6_000, OutputRules.bufferFrames(48_000, 48_000, 1.0f))
    }
}
