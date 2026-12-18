package com.auralis

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundHintsTest {
    @Test fun theSoundButtonBlinksUntilItHasBeenTapped() {
        assertTrue(SoundHints.buttonBlinks(false))
        assertFalse(SoundHints.buttonBlinks(true))
    }

    @Test fun theStereoWidenerBlinksOnlyAfterTheSoundButtonWasTappedAndUntilTheWidenerIsTouched() {
        assertFalse(SoundHints.widenerBlinks(buttonTapped = false, widenerTouched = false))
        assertTrue(SoundHints.widenerBlinks(buttonTapped = true, widenerTouched = false))
        assertFalse(SoundHints.widenerBlinks(buttonTapped = true, widenerTouched = true))
    }
}
