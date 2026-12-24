package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class GraphicEqTest {
    private fun check(sliders: FloatArray) {
        for (rate in intArrayOf(44_100, 48_000, 96_000)) {
            val gains = GraphicEq.fit(sliders, rate)
            for (i in sliders.indices) {
                val hz = SoundPresets.BAND_FREQUENCIES[i].toDouble()
                assertEquals("$rate Hz output, slider $hz", sliders[i].toDouble(), GraphicEq.responseDb(gains, hz, rate), 0.5)
            }
        }
    }

    @Test fun allSlidersUpGiveWhatTheyShow() = check(FloatArray(10) { 6f })

    @Test fun everyBuiltInPresetGivesWhatItShows() = SoundPresets.builtIn.forEach { check(it.gains) }

    @Test fun flatStaysFlat() = check(FloatArray(10))

    @Test fun theCurveStaysNearTheLineBetweenTwoSliders() {
        val gains = GraphicEq.fit(FloatArray(10) { 6f }, 48_000)
        for (n in 0..72) assertEquals(6.0, GraphicEq.responseDb(gains, GraphicEq.frequencyAt(n / 8.0), 48_000), 1.0)
    }
}
