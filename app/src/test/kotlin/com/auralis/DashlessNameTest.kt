package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashlessNameTest {
    private val name = "Nigina_Hoozambe_D_star_Musik__Official_4Music_Video_(256k)"

    @Test fun clutterIsRemoved() {
        assertEquals("Nigina Hoozambe D star Musik", TitleSplitter.whole(name, ""))
    }

    @Test fun bothArtistAndTitleMustBeInTheName() {
        val text = TitleSplitter.whole(name, "")
        assertTrue(TitleSplitter.names(text, "Hoozambe", "Nigina"))
        assertFalse(TitleSplitter.names(text, "Hoozambe", "Someone Else"))
    }

    @Test fun anArtistAlreadyInTheLibrarySplitsTheName() {
        val found = TitleSplitter.byKnownArtist(name, "", listOf("Nigina"))!!
        assertEquals("Nigina", found.artist)
        assertEquals("Hoozambe D star Musik", found.title)
    }

    @Test fun theLongestKnownArtistWins() {
        val found = TitleSplitter.Known(listOf("Star", "Nigina Star")).split("Nigina Star Hoozambe", "")!!
        assertEquals("Nigina Star", found.artist)
        assertEquals("Hoozambe", found.title)
    }

    @Test fun aSmallSpellingDifferenceStillMatches() {
        val text = TitleSplitter.whole(name, "")
        assertTrue(TitleSplitter.names(text, "Hoozambe (Remix)", "D Star Music"))
        assertTrue("Hoozambe" in TitleSplitter.queries(text))
    }
}
