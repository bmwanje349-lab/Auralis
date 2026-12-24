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
}
