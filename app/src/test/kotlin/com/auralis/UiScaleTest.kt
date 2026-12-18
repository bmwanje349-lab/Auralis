package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class UiScaleTest {
    @Test fun aPhoneThatIsBigEnoughIsLeftAlone() {
        assertEquals(1f, UiScale.factor(411, 830), 0f)
        assertEquals(1f, UiScale.factor(360, 560), 0f)
        assertEquals(420, UiScale.dpi(420, 1f))
    }

    @Test fun aNarrowPhoneIsShrunkToTheWidthThePagesNeed() {
        assertEquals(320f / 360f, UiScale.factor(320, 800), 1e-6f)
    }

    @Test fun aShortPhoneIsShrunkToTheHeightThePagesNeed() {
        assertEquals(500f / 560f, UiScale.factor(400, 500), 1e-6f)
    }

    @Test fun theTighterOfTheTwoLimitsWins() {
        assertEquals(320f / 360f, UiScale.factor(320, 520), 1e-6f)
    }

    @Test fun thePagesAreNeverShrunkBelowTheFloor() {
        assertEquals(UiScale.FLOOR, UiScale.factor(200, 300), 0f)
    }

    @Test fun anUnknownSizeChangesNothing() {
        assertEquals(1f, UiScale.factor(0, 0), 0f)
        assertEquals(0, UiScale.dpi(0, 0.8f))
    }

    @Test fun theDensityShrinksByTheFactor() {
        assertEquals(210, UiScale.dpi(420, 0.5f))
        assertEquals(373, UiScale.dpi(420, 320f / 360f))
    }
}
