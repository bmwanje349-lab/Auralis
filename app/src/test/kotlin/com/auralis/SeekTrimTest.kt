package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekTrimTest {
    @Test fun aBufferThatStartsOnTheSpotIsPlayedWhole() {
        val step = SeekTrim.step(10_000_000L, 1_000, 44_100, 10_000_000L)
        assertTrue(step.done)
        assertEquals(0, step.skipFrames)
        assertEquals(10_000_000L, step.playsFromUs)
    }

    @Test fun theSoundBeforeTheSpotIsLeftOutOfTheBufferThatHoldsIt() {
        // 0.2 s of a one second buffer comes before the spot.
        val step = SeekTrim.step(9_800_000L, 44_100, 44_100, 10_000_000L)
        assertTrue(step.done)
        assertEquals(8_820, step.skipFrames)
        assertEquals(10_000_000L, step.playsFromUs)
    }

    @Test fun aBufferWhollyBeforeTheSpotIsThrownAway() {
        val step = SeekTrim.step(9_000_000L, 1_000, 44_100, 10_000_000L)
        assertFalse(step.done)
        assertEquals(1_000, step.skipFrames)
    }

    @Test fun landingAfterTheSpotPlaysFromWhereItLanded() {
        val step = SeekTrim.step(12_000_000L, 1_000, 48_000, 10_000_000L)
        assertTrue(step.done)
        assertEquals(0, step.skipFrames)
        assertEquals(12_000_000L, step.playsFromUs)
    }

    @Test fun timesThatCannotBeTrustedAreNotWaitedOn() {
        // A seek that failed lands at the start of a long song: it plays from there instead of decoding minutes.
        val step = SeekTrim.step(0L, 1_000, 44_100, 200_000_000L)
        assertTrue(step.done)
        assertEquals(0, step.skipFrames)
        assertEquals(0L, step.playsFromUs)
    }

    @Test fun theSpotIsReachedInTheBufferAfterTheOnesThrownAway() {
        var from = 9_500_000L
        var thrown = 0
        while (true) {
            val step = SeekTrim.step(from, 4_410, 44_100, 10_000_000L)
            if (step.done) {
                assertEquals(10_000_000L, step.playsFromUs)
                break
            }
            thrown++
            from += 100_000L
        }
        assertEquals(5, thrown)
    }
}
