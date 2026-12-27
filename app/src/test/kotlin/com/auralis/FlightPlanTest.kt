package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FlightPlanTest {
    private val lengths = listOf(25f, 90f, 200f, 420f)

    @Test fun itStartsAndEndsStandingOnTheRunway() {
        for (length in lengths) {
            val plan = FlightPlan(length)
            for (t in listOf(0f, plan.stop)) {
                assertEquals(0f, plan.altitude(t), 0.001f)
                assertEquals(0f, plan.speed(t), 0.001f)
                assertEquals(1f, plan.gear(t), 0.001f)
                assertEquals(0f, plan.pitch(t), 0.1f)
            }
        }
    }

    @Test fun itCruisesWithTheWheelsUpAndLandsAsTheSongEnds() {
        for (length in lengths) {
            val plan = FlightPlan(length)
            assertEquals(1f, plan.altitude(length / 2f), 0.001f)
            assertEquals(0f, plan.gear(length / 2f), 0.001f)
            assertEquals(1f, plan.gear(plan.touchdown), 0.001f)
            assertTrue(plan.touchdown > length * 0.9f && plan.touchdown < length)
        }
    }

    @Test fun nothingJumps() {
        for (length in lengths) {
            val plan = FlightPlan(length)
            var t = 0f
            while (t < length) {
                val next = t + 1f / 60f
                assertTrue("altitude at $t", abs(plan.altitude(next) - plan.altitude(t)) < 0.03f)
                assertTrue("speed at $t", abs(plan.speed(next) - plan.speed(t)) < 0.03f)
                assertTrue("pitch at $t", abs(plan.pitch(next) - plan.pitch(t)) < 0.6f)
                assertTrue("gear at $t", abs(plan.gear(next) - plan.gear(t)) < 0.05f)
                assertTrue("distance at $t", plan.distance(next) >= plan.distance(t))
                t = next
            }
        }
    }
}
