package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlanPeriodTest {
    @Test fun periodsReadAsWords() {
        assertEquals("1 month", PlanPeriod.words("P1M"))
        assertEquals("30 days", PlanPeriod.words("P30D"))
        assertNull(PlanPeriod.words("soon"))
    }

    @Test fun pricesSayHowOften() {
        assertEquals("a month", PlanPeriod.every("P1M"))
        assertEquals("every 3 months", PlanPeriod.every("P3M"))
    }
}
