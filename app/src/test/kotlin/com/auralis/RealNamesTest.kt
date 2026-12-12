package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names of songs saved from the web, as they really come: underscores, bitrate tags, flags, mixed spellings. */
class RealNamesTest {
    private fun first(name: String): SplitGuess {
        val base = QueryClean.stripExtension(name)
        return TitleSplitter.guesses(base, name).first()
    }

    private fun search(guess: SplitGuess) =
        LyricsMatch.cleanTitle(QueryClean.withoutArtist(QueryClean.title(guess.title), QueryClean.artist(guess.artist))).search

    @Test fun bitrateTagFromTheDownloaderIsRemoved() {
        val g = first("Dokta_Brain_-_Bikyaganye__Official_Audio_(256k).mp3")
        assertEquals("Dokta Brain", g.artist)
        assertEquals("Bikyaganye", g.title)
        assertEquals("FYNO", first("NZIBILAKO_-_FYNO(256k).mp3").title)
    }

    @Test fun officialWithExtraWordsAndMisspellingsIsRemoved() {
        assertEquals("Anaconda", first("Lutty Neika ft. Bravion Emcee - Anaconda (Official 4K Music Video).opus").title)
        assertEquals("MITWE", first("Alien_skin_X_Dax_Kartel_-_MITWE__Official_Audio_Music__(256k).mp3").title)
        assertEquals("Bye Bye DADDY By Ann Taylor",
            first("ANN TAYLOR UG - Bye Bye DADDY _By_Ann Taylor_ Offical Audio mp3.opus").title)
    }

    @Test fun lyricsLabelInTheMiddleIsRemoved() {
        val g = first("French_Montana_-_Unforgettable__Lyrics__ft._Swae_Lee(256k).mp3")
        assertEquals("French Montana", g.artist)
        assertEquals("Unforgettable", search(g))
    }

    @Test fun aDashWithASpaceOnOneSideSplits() {
        val g = first("Ceaserous_-Dangerous_Official_Music_Video__UGANDAN_MUSIC_(256k).mp3")
        assertEquals("Ceaserous", g.artist)
        assertEquals("Dangerous", g.title)
    }

    @Test fun hyphenatedNamesAreNotCut() {
        val g = first("Jay-Z - 99 Problems.mp3")
        assertEquals("Jay-Z", g.artist)
        assertEquals("99 Problems", g.title)
        assertTrue(TitleSplitter.guesses("Anti-Hero", "Anti-Hero.mp3").isEmpty())
    }

    @Test fun flagsAndEmojiAreNotSearched() {
        val g = first("Mr.Tee\uD83C\uDDF0\uD83C\uDDEA, Joshua Baraka\uD83C\uDDFA\uD83C\uDDEC and TENORBOY\uD83C\uDDF3\uD83C\uDDEC - DIGII IV (Official Video).opus")
        assertEquals("Mr.Tee, Joshua Baraka and TENORBOY", g.artist)
        assertEquals("DIGII IV", g.title)
    }

    @Test fun fullWidthBarEndsTheTitle() {
        val guesses = TitleSplitter.guesses(
            "Headlights - Alok & Alan Walker \uFF5C EDM Cover Version \uFF5C Full Bass Remix 2026", "")
        assertEquals("Alok & Alan Walker", guesses[1].artist)
        assertEquals("Headlights", guesses[1].title)
    }

    @Test fun titleThenArtistIsTheSecondReading() {
        val guesses = TitleSplitter.guesses("Ready_-_Spice_Diana_X_Fik_Fameica__Official_Music_Video_(256k)", "")
        assertEquals("Spice Diana X Fik Fameica", guesses[1].artist)
        assertEquals("Ready", guesses[1].title)
    }
}
