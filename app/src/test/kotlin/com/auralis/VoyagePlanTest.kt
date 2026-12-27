package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VoyagePlanTest {
    private val lengths = floatArrayOf(25f, 90f, 200f, 420f)

    @Test fun theRocketStandsOnThePadThenHasLandedWhenTheSongEnds() {
        for (length in lengths) {
            val plan = VoyagePlan(length)
            assertEquals(0f, plan.lift(0f), 0f)
            assertEquals(0f, plan.thrust(0f), 0f)
            assertEquals(1f, plan.land(length), 0f)
            assertEquals(0f, plan.thrust(length), 0f)
            assertEquals(0f, plan.speed(length), 0f)
            assertTrue(plan.stop < length)
        }
    }

    @Test fun everyPlaceIsVisitedInOrder() {
        for (length in lengths) {
            val plan = VoyagePlan(length)
            var before = plan.cruise - 0.001f
            for (stage in VoyagePlan.Stage.values()) {
                assertTrue(plan.start(stage) > before)
                assertEquals(stage, plan.stage(plan.start(stage) + plan.span(stage) / 2f))
                before = plan.start(stage)
            }
            assertTrue(before < plan.descent)
        }
    }

    @Test fun nothingJumps() {
        for (length in lengths) {
            val plan = VoyagePlan(length)
            var t = 0f
            while (t < length) {
                val next = t + 1f / 60f
                assertTrue(abs(plan.lift(next) - plan.lift(t)) < 0.03f)
                assertTrue(abs(plan.land(next) - plan.land(t)) < 0.03f)
                assertTrue(abs(plan.speed(next) - plan.speed(t)) < 0.2f)
                assertTrue(abs(plan.thrust(next) - plan.thrust(t)) < 0.06f)
                assertTrue(plan.travel(next) >= plan.travel(t))
                t = next
            }
        }
    }
}
