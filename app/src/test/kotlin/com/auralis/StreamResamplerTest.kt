package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class StreamResamplerTest {
    /** One second of a half-scale tone, converted; returns the output. */
    private fun convert(inRate: Int, outRate: Int, hz: Double): List<Float> {
        val out = ArrayList<Float>(outRate + 16)
        val sink = object : StreamResampler.Sink {
            override fun put(l: Float, r: Float) { out.add(l) }
        }
        val resampler = StreamResampler(inRate, outRate)
        for (n in 0 until inRate) {
            val v = (0.5 * sin(2.0 * PI * hz * n / inRate)).toFloat()
            resampler.push(v, v, sink)
        }
        resampler.drain(sink)
        return out
    }

    /** The level of the middle of the output compared with the input tone, away from both ends. */
    private fun gain(out: List<Float>): Double {
        val middle = out.subList(out.size / 4, out.size * 3 / 4)
        return sqrt(middle.sumOf { (it * it).toDouble() } / middle.size) / (0.5 / sqrt(2.0))
    }

    @Test fun trebleSurvivesConvertingDown() {
        for (inRate in intArrayOf(48_000, 96_000, 192_000)) {
            assertEquals("19 kHz from $inRate", 1.0, gain(convert(inRate, 44_100, 19_000.0)), 0.005)
        }
    }

    @Test fun whatTheOutputCannotHoldDoesNotFoldBack() {
        assertTrue(gain(convert(96_000, 44_100, 30_000.0)) < 0.0002)
        assertTrue(gain(convert(192_000, 48_000, 40_000.0)) < 0.0002)
    }

    @Test fun theLengthIsKept() {
        for ((inRate, outRate) in listOf(44_100 to 48_000, 96_000 to 44_100, 192_000 to 48_000)) {
            assertTrue(kotlin.math.abs(convert(inRate, outRate, 1_000.0).size - outRate) <= 2)
        }
    }
}
