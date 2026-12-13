package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
