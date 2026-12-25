package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeScaleTest {
    @Test fun upToFullVolumeThereIsNoBoost() {
        assertEquals(0f, VolumeScale.boostDbAt(0), 0f)
        assertEquals(0f, VolumeScale.boostDbAt(60), 0f)
        assertEquals(0f, VolumeScale.boostDbAt(100), 0f)
    }

    @Test fun twoHundredPercentIsFifteenDecibelsAndNothingGoesPastIt() {
        assertEquals(15f, SoundPresets.MAX_BOOST_DB, 0f)
        assertEquals(15f, VolumeScale.boostDbAt(200), 0.0001f)
        assertEquals(15f, VolumeScale.boostDbAt(350), 0.0001f)
    }

    @Test fun oneHundredFiftyPercentIsNineDecibels() {
        assertEquals(9f, VolumeScale.boostDbAt(150), 0.0001f)
    }

    @Test fun theFirstHalfAddsNineDecibelsAndTheSecondHalfSixMore() {
        assertEquals(4.5f, VolumeScale.boostDbAt(125), 0.0001f)
        assertEquals(12f, VolumeScale.boostDbAt(175), 0.0001f)
        assertEquals(9f, VolumeScale.boostDbAt(150) - VolumeScale.boostDbAt(100), 0.0001f)
        assertEquals(6f, VolumeScale.boostDbAt(200) - VolumeScale.boostDbAt(150), 0.0001f)
    }

    @Test fun theBoostAlwaysRisesAsThePercentRises() {
        for (p in 100 until 200) assertTrue(VolumeScale.boostDbAt(p + 1) > VolumeScale.boostDbAt(p))
    }

    @Test fun thePhoneVolumeStepMatchesThePercent() {
        assertEquals(0, VolumeScale.systemIndexAt(0, 15))
        assertEquals(8, VolumeScale.systemIndexAt(50, 15))
        assertEquals(15, VolumeScale.systemIndexAt(100, 15))
        assertEquals(15, VolumeScale.systemIndexAt(180, 15))
    }

    @Test fun belowFullPhoneVolumeTheBoostIsIgnored() {
        assertEquals(0, VolumeScale.percentOf(0, 15, 9f))
        assertEquals(47, VolumeScale.percentOf(7, 15, 0f))
        assertEquals(93, VolumeScale.percentOf(14, 15, 9f))
        assertEquals(99, VolumeScale.percentOf(99, 100, 0f))
    }

    @Test fun atFullPhoneVolumeTheBoostFillsOneHundredToTwoHundred() {
        assertEquals(100, VolumeScale.percentOf(15, 15, 0f))
        assertEquals(150, VolumeScale.percentOf(15, 15, 9f))
        assertEquals(200, VolumeScale.percentOf(15, 15, SoundPresets.MAX_BOOST_DB))
    }

    @Test fun everyPercentFromOneHundredToTwoHundredComesBackAsItself() {
        for (p in 100..200) assertEquals(p, VolumeScale.percentOf(15, 15, VolumeScale.boostDbAt(p)))
    }

    @Test fun aSystemWithNoVolumeStepsReadsZero() {
        assertEquals(0, VolumeScale.percentOf(0, 0, 5f))
        assertEquals(0f, VolumeScale.keyStepPercent(0), 0f)
    }

    @Test fun volumeUpPressesFillTheBoostInTheSameNumberOfStepsAsThePhone() {
        var boost = 0f
        repeat(15) { boost = VolumeScale.steppedBoostDb(boost, true, 15) }
        assertEquals(SoundPresets.MAX_BOOST_DB, boost, 0.0001f)
        assertEquals(SoundPresets.MAX_BOOST_DB, VolumeScale.steppedBoostDb(boost, true, 15), 0.0001f)
    }

    @Test fun volumeUpPressesFollowTheSameTwoStretchesAsTheSlider() {
        var boost = 0f
        repeat(15) { press ->
            boost = VolumeScale.steppedBoostDb(boost, true, 15)
            val percent = 100f + (press + 1) * 100f / 15f
            assertEquals(VolumeScale.boostDbAt(Math.round(percent)), boost, 0.1f)
        }
    }

    @Test fun volumeDownPressesTakeTheBoostBackToZeroAndStopThere() {
        var boost = SoundPresets.MAX_BOOST_DB
        repeat(15) { boost = VolumeScale.steppedBoostDb(boost, false, 15) }
        assertEquals(0f, boost, 0f)
        assertEquals(0f, VolumeScale.steppedBoostDb(boost, false, 15), 0f)
    }

    @Test fun theVolumeColourMeltsFromGreenThroughOrangeToRed() {
        for (p in 0..75) assertEquals(VolumeScale.SAFE_COLOR, VolumeScale.colorAt(p))
        assertEquals(VolumeScale.BOOST_COLOR, VolumeScale.colorAt(125))
        for (p in 175..200) assertEquals(VolumeScale.LOUD_COLOR, VolumeScale.colorAt(p))
        // No step anywhere: neighbouring percents are all but the same colour.
        for (p in 1..200) for (shift in intArrayOf(16, 8, 0)) {
            val before = (VolumeScale.colorAt(p - 1) shr shift) and 0xFF
            val here = (VolumeScale.colorAt(p) shr shift) and 0xFF
            assertTrue(Math.abs(here - before) <= 5)
        }
    }

    @Test fun theThreeColoursAreDifferent() {
        assertTrue(VolumeScale.SAFE_COLOR != VolumeScale.BOOST_COLOR)
        assertTrue(VolumeScale.BOOST_COLOR != VolumeScale.LOUD_COLOR)
        assertTrue(VolumeScale.SAFE_COLOR != VolumeScale.LOUD_COLOR)
    }

    @Test fun thePanelScaleComesBackAsItself() {
        for (max in intArrayOf(15, 25, 100)) for (units in 0..2 * max) {
            val boost = VolumeScale.boostDbAtUnits(units, max)
            assertEquals(units, VolumeScale.unitsOf(VolumeScale.indexAtUnits(units, max), max, boost))
        }
    }

    @Test fun everyPressOfAVolumeButtonMovesThePanelByExactlyOneUnit() {
        for (max in intArrayOf(15, 25, 100)) {
            var boost = 0f
            for (press in 1..max) {
                boost = VolumeScale.steppedBoostDb(boost, true, max)
                assertEquals(max + press, VolumeScale.unitsOf(max, max, boost))
            }
            assertEquals(SoundPresets.MAX_BOOST_DB, boost, 0f)
            for (press in 1..max) {
                boost = VolumeScale.steppedBoostDb(boost, false, max)
                assertEquals(2 * max - press, VolumeScale.unitsOf(max, max, boost))
            }
            assertEquals(0f, boost, 0f)
        }
    }

    @Test fun belowFullPhoneVolumeThePanelFollowsThePhoneStepByStep() {
        assertEquals(0, VolumeScale.unitsOf(0, 15, 9f))
        assertEquals(7, VolumeScale.unitsOf(7, 15, 9f))
        assertEquals(15, VolumeScale.unitsOf(15, 15, 0f))
        assertEquals(30, VolumeScale.unitsOf(15, 15, SoundPresets.MAX_BOOST_DB))
    }
}
