package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedClockTest {
    @Test fun normalSpeedCountsFrameForFrame() {
        val clock = SpeedClock()
        clock.add(1024, 1024)
        assertEquals(500L, clock.sourceAt(500))
        assertEquals(1024L, clock.sourceAt(1024))
    }

    @Test fun doubleSpeedMovesTwiceAsFastFromWhereItStarted() {
        val clock = SpeedClock()
        clock.add(1000, 1000)
        clock.add(2000, 3000)
        assertEquals(1000L, clock.sourceAt(1000))
        assertEquals(2000L, clock.sourceAt(1500))
        assertEquals(3000L, clock.sourceAt(2000))
    }
}
