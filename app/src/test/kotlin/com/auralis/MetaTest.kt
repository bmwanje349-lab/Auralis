package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaTest {
    // What is sent to Deezer ------------------------------------------------------------

    @Test fun leftoversOfWebDownloadsAreRemoved() {
        assertEquals("Song", QueryClean.title("Song_official_video_mp3"))
        assertEquals("Last Last", QueryClean.title("Last Last (Official Video).mp3"))
        assertEquals("Last Last", QueryClean.title("Last Last official video mp3"))
        assertEquals("Calm Down", QueryClean.title("Calm.Down.Official.Video.mp4"))
        assertEquals("Peru", QueryClean.title("Peru (Official Lyric Video) 1080p"))
        assertEquals("Fall", QueryClean.title("Fall HD"))
        assertEquals("Water", QueryClean.title("Water lyrics"))
        assertEquals("Shape Of You", QueryClean.title("Shape Of You Video Oficial"))
        assertEquals("Calm Down", QueryClean.title("Calm Down [Official Music Video] | Rema"))
        assertEquals("Ke Star", QueryClean.title("Ke Star - naijaloaded.com.ng"))
        assertEquals("Wizkid Ojuelegba", QueryClean.title("Free Download Wizkid Ojuelegba mp3 download"))
        assertEquals("Essence ft. Tems", QueryClean.title("Essence ft. Tems 320kbps"))
    }

    @Test fun wordsThatBelongToTheTitleStay() {
        assertEquals("Love Song", QueryClean.title("Love Song"))
        assertEquals("Video Killed the Radio Star", QueryClean.title("Video Killed the Radio Star"))
        assertEquals("7 Rings", QueryClean.title("7 Rings"))
        assertEquals("Hot Topic", QueryClean.artist("Hot Topic"))
        assertEquals("Jay-Z", QueryClean.artist("Jay-Z"))
    }

    @Test fun aTitleIsNeverEmptied() {
        assertEquals("official", QueryClean.title("official"))
        assertEquals("Lyrics", QueryClean.title("Lyrics"))
        assertEquals("Hello.Ug", QueryClean.title("Hello.Ug"))
    }

    @Test fun artistChannelSuffixesAreRemoved() {
        assertEquals("Tove Lo", QueryClean.artist("Tove Lo - Topic"))
        assertEquals("Rihanna", QueryClean.artist("RihannaVEVO"))
        assertEquals("Burna Boy", QueryClean.artist("Burna Boy Official"))
        assertEquals("artist name", QueryClean.artist("artist_name.mp3"))
    }

    @Test fun extensionsComeOffEveryPlace() {
        assertEquals("Song", QueryClean.stripExtension("Song.mp3"))
        assertEquals("Song", QueryClean.stripExtension("Song.mp3.part"))
        assertEquals("Mr. Eazi", QueryClean.stripExtension("Mr. Eazi"))
    }

    @Test fun anUntaggedFileNameGivesArtistAndCleanTitle() {
        val guess = TitleSplitter.guesses("Burna_Boy_-_Last_Last_official_video_mp3", "Burna_Boy_-_Last_Last_official_video_mp3.mp3")
        assertEquals("Burna Boy", guess[0].artist)
        assertEquals("Last Last", guess[0].title)
        assertEquals("Last Last", guess[1].artist)
        assertEquals("Burna Boy", guess[1].title)
    }

    private class Recording(val hits: List<CatalogHit>) : CatalogProvider {
        override val name = "recording"
        val queries = ArrayList<Pair<String, String>>()
        override fun search(artist: String, title: String): CatalogAnswer {
            queries.add(artist to title)
            return CatalogAnswer(hits, false)
        }
    }

    @Test fun theCatalogueIsAskedWithTheCleanedText() {
        val hit = CatalogHit("Last Last", "Burna Boy", "Love, Damini", 172, emptyList())
        val provider = Recording(listOf(hit))
        val resolver = MetaResolver(listOf(provider)) { null }
        val result = resolver.resolve(ResolveRequest(
            "Burna Boy - Last Last official_video_mp3", "Unknown artist", "Download", 0L,
            "Burna_Boy_-_Last_Last_official_video_mp3.mp3", false
        ))
        assertEquals(listOf("Burna Boy" to "Last Last"), provider.queries)
        val identity = result.identity
        assertNotNull(identity)
        assertEquals("Last Last", identity!!.title)
        assertEquals("Burna Boy", identity.artist)
    }

    @Test fun aKnownArtistWithAMessyTitleIsSearchedAndMatchedCleanly() {
        val hit = CatalogHit("Essence", "Wizkid", "Made in Lagos", 248, emptyList())
        val provider = Recording(listOf(hit))
        val resolver = MetaResolver(listOf(provider)) { null }
        val result = resolver.resolve(ResolveRequest("Essence_official_audio_mp3.mp3", "Wizkid", "Made in Lagos", 248_000L, "x.mp3", false))
        assertEquals(listOf("Wizkid" to "Essence"), provider.queries)
        assertFalse(result.failed)
        assertNull(result.identity)
    }

    @Test fun anArtistRepeatedInTheTitleIsNotSearchedTwice() {
        assertEquals("Last Last", QueryClean.withoutArtist("Burna Boy - Last Last", "Burna Boy"))
        assertEquals("Last Last", QueryClean.withoutArtist("burna boy - Last Last", "Burna Boy"))
        assertEquals("Song - Part 2", QueryClean.withoutArtist("Song - Part 2", "Someone"))
        assertEquals("Last Last", QueryClean.withoutArtist("Last Last", "Burna Boy"))
        val hit = CatalogHit("Last Last", "Burna Boy", "Love, Damini", 172, emptyList())
        val provider = Recording(listOf(hit))
        val resolver = MetaResolver(listOf(provider)) { null }
        resolver.resolve(ResolveRequest("Burna Boy - Last Last (Official Video).mp3", "Burna Boy", "Download", 0L, "x.mp3", false))
        assertEquals(listOf("Burna Boy" to "Last Last"), provider.queries)
    }

    @Test fun aWrongSongIsNotAccepted() {
        val hit = CatalogHit("Another Song Entirely", "Someone Else", "", 200, emptyList())
        val provider = Recording(listOf(hit))
        val resolver = MetaResolver(listOf(provider)) { null }
        val result = resolver.resolve(ResolveRequest("Essence", "Wizkid", "", 0L, "", false))
        assertNull(result.identity)
        assertNull(result.art)
    }

    // Which pictures belong to a song ------------------------------------------------------

    @Test
    fun appAndFolderNamesAreNeverAlbums() {
        assertFalse(ArtRules.mayBeAlbum("WhatsApp Audio"))
        assertFalse(ArtRules.mayBeAlbum("SnapTube Audio"))
        assertFalse(ArtRules.mayBeAlbum("Unknown album"))
        // A real album may sit in a folder of the same name.
        assertTrue(ArtRules.mayBeAlbum("Made in Lagos"))
    }

    @Test fun anAlbumNamedAfterTheFolderIsNotARealAlbum() {
        assertFalse(ArtRules.isRealAlbum("Download", "Download"))
        assertFalse(ArtRules.isRealAlbum("Downloads", "Songs"))
        assertFalse(ArtRules.isRealAlbum("Gospel Mix", "gospel mix"))
        assertFalse(ArtRules.isRealAlbum("Unknown album", "Music"))
        assertFalse(ArtRules.isRealAlbum("<unknown>", "Music"))
        assertFalse(ArtRules.isRealAlbum(null, "Music"))
        assertFalse(ArtRules.isRealAlbum("", "Music"))
    }

    @Test fun aTaggedAlbumIsTrusted() {
        assertTrue(ArtRules.isRealAlbum("Made in Lagos", "Download"))
        assertTrue(ArtRules.isRealAlbum("Love, Damini", "Burna Boy"))
    }

    // Deezer's answers -------------------------------------------------------------------

    @Test fun deezerGreyDefaultPictureIsNotACover() {
        val grey = """{"data":[{"title":"A","duration":100,"artist":{"name":"B"},"album":{"title":"C","cover_xl":"https://cdn-images.dzcdn.net/images/cover//1000x1000-000000-80-0-0.jpg"}}]}"""
        val real = """{"data":[{"title":"A","duration":100,"artist":{"name":"B"},"album":{"title":"C","cover_xl":"https://cdn-images.dzcdn.net/images/cover/0123456789abcdef0123456789abcdef/1000x1000-000000-80-0-0.jpg"}}]}"""
        val http = HttpFetcher { HttpResult(200, "") }
        val deezer = DeezerCatalog(http)
        assertTrue(deezer.parse(grey).hits[0].artUrls.isEmpty())
        assertEquals(1, deezer.parse(real).hits[0].artUrls.size)
    }

    // The name a song's lyrics, cover and "checked" mark are saved under -------------------

    @Test fun songKeyIsTheSameSha1TextAsBefore() {
        // Standard SHA-1 test values: lower-case, 40 digits, leading zeros kept.
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", SongKey.hash(""))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", SongKey.hash("abc"))
        // Anything else must match the standard library's digest written the long way round, so nothing saved
        // under the old names is lost: unicode, a long path, and 300 short keys (digests with bytes below 0x10).
        val keys = listOf("/storage/emulated/0/Music/Wizkid/Essence.mp3", "Tems\nEssence", "日本語 ♪ é", "x".repeat(5000)) +
            (0 until 300).map { "song $it" }
        for (key in keys) {
            val expected = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            assertEquals(expected, SongKey.hash(key))
        }
    }
}
