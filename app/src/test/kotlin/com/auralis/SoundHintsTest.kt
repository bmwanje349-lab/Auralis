package com.auralis

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundHintsTest {
    @Test fun theSoundButtonBlinksUntilItHasBeenTapped() {
        assertTrue(SoundHints.buttonBlinks(buttonTapped = false, widenerTouched = false))
        assertFalse(SoundHints.buttonBlinks(buttonTapped = true, widenerTouched = false))
    }

    @Test fun theSoundButtonStopsBlinkingOnceTheWidenerHasBeenTouched() {
        assertFalse(SoundHints.buttonBlinks(buttonTapped = false, widenerTouched = true))
        assertFalse(SoundHints.buttonBlinks(buttonTapped = true, widenerTouched = true))
    }

    @Test fun theSoundButtonStaysLightGreenOnceTheWidenerHasBeenTouched() {
        assertTrue(SoundHints.buttonStaysGreen(widenerTouched = true))
        assertFalse(SoundHints.buttonStaysGreen(widenerTouched = false))
    }

    @Test fun theStereoWidenerBlinksUntilItHasBeenTouchedWhateverTheSoundButtonDid() {
        assertTrue(SoundHints.widenerBlinks(widenerTouched = false))
        assertFalse(SoundHints.widenerBlinks(widenerTouched = true))
    }
}
