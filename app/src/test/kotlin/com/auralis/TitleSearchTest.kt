package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleSearchTest {
    private val titles = listOf("Tonight", "One Night Only", "Night Shift", "Éclair Nights", "Morning", "Shift at Night", "Nandi")
        .map { it to foldTitle(it) }

    @Test fun titlesStartingWithTheTextComeFirst() {
        assertEquals(listOf("Night Shift", "Éclair Nights", "One Night Only", "Shift at Night", "Tonight"),
            searchTitles(titles, "night"))
    }

    @Test fun oneLetterListsTitlesStartingWithItFirst() {
        assertEquals(listOf("Nandi", "Night Shift"), searchTitles(titles, "N").take(2))
    }

    @Test fun accentsAndWordOrderDoNotMatter() {
        assertEquals(listOf("Éclair Nights"), searchTitles(titles, "eclair"))
        assertEquals(listOf("Night Shift", "Shift at Night"), searchTitles(titles, "shift night"))
    }

    @Test fun nothingTypedFindsNothing() {
        assertEquals(emptyList<String>(), searchTitles(titles, "  "))
    }
}
