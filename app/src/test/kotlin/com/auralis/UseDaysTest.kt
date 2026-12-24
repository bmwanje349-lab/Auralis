package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UseDaysTest {
    @Test fun manyOpensInOneDayCountOnce() {
        var days = 0
        var last = Long.MIN_VALUE
        repeat(40) {
            days = UseDays.count(days, last, 100L)
            last = 100L
        }
        assertEquals(1, days)
    }

    @Test fun daysNotOpenedDoNotCount() {
        assertEquals(2, UseDays.count(1, 100L, 130L))
    }

    @Test fun bannerStartsAfterFifteenDaysOfUse() {
        assertFalse(UseDays.bannerDue(1))
        assertFalse(UseDays.bannerDue(15))
        assertTrue(UseDays.bannerDue(16))
    }

    @Test fun effectsNeedAPassAfterFifteenDaysOfUse() {
        assertTrue(EffectsPass.allows(premium = false, useDays = 15, watched = false))
        assertFalse(EffectsPass.allows(premium = false, useDays = 16, watched = false))
        assertTrue(EffectsPass.allows(premium = true, useDays = 16, watched = false))
        assertTrue(EffectsPass.allows(premium = false, useDays = 16, watched = true))
    }
}
