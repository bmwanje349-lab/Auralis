package com.auralis

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundHintsTest {
    @Test fun theSoundButtonBlinksUntilItHasBeenTapped() {
        assertTrue(SoundHints.buttonBlinks(false))
        assertFalse(SoundHints.buttonBlinks(true))
    }

    @Test fun theStereoWidenerBlinksUntilItHasBeenTouchedWhateverTheSoundButtonDid() {
        assertTrue(SoundHints.widenerBlinks(widenerTouched = false))
        assertFalse(SoundHints.widenerBlinks(widenerTouched = true))
    }
}
