package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeScaleTest {
    @Test fun upToFullVolumeThereIsNoBoost() {
        assertEquals(0f, VolumeScale.boostDbAt(0), 0f)
        assertEquals(0f, VolumeScale.boostDbAt(60), 0f)
        assertEquals(0f, VolumeScale.boostDbAt(100), 0f)
    }

    @Test fun twoHundredPercentIsTheWholeBoostAndNothingGoesPastIt() {
        assertEquals(SoundPresets.MAX_BOOST_DB, VolumeScale.boostDbAt(200), 0.0001f)
        assertEquals(SoundPresets.MAX_BOOST_DB, VolumeScale.boostDbAt(350), 0.0001f)
    }

    @Test fun oneHundredFiftyPercentIsHalfTheBoost() {
        assertEquals(SoundPresets.MAX_BOOST_DB / 2, VolumeScale.boostDbAt(150), 0.0001f)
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
        assertEquals(150, VolumeScale.percentOf(15, 15, SoundPresets.MAX_BOOST_DB / 2))
        assertEquals(200, VolumeScale.percentOf(15, 15, SoundPresets.MAX_BOOST_DB))
    }

    @Test fun everyPercentFromOneHundredToTwoHundredComesBackAsItself() {
        for (p in 100..200) assertEquals(p, VolumeScale.percentOf(15, 15, VolumeScale.boostDbAt(p)))
    }

    @Test fun aSystemWithNoVolumeStepsReadsZero() {
        assertEquals(0, VolumeScale.percentOf(0, 0, 5f))
        assertEquals(0f, VolumeScale.keyStepDb(0), 0f)
    }

    @Test fun volumeUpPressesFillTheBoostInTheSameNumberOfStepsAsThePhone() {
        var boost = 0f
        repeat(15) { boost = VolumeScale.steppedBoostDb(boost, true, 15) }
        assertEquals(SoundPresets.MAX_BOOST_DB, boost, 0.0001f)
        assertEquals(SoundPresets.MAX_BOOST_DB, VolumeScale.steppedBoostDb(boost, true, 15), 0.0001f)
    }

    @Test fun volumeDownPressesTakeTheBoostBackToZeroAndStopThere() {
        var boost = SoundPresets.MAX_BOOST_DB
        repeat(15) { boost = VolumeScale.steppedBoostDb(boost, false, 15) }
        assertEquals(0f, boost, 0f)
        assertEquals(0f, VolumeScale.steppedBoostDb(boost, false, 15), 0f)
    }
}
