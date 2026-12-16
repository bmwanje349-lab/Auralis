package com.auralis

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class LyricsTest {
    private val timed = "[00:01.00]first line\n[00:02.50]second line"

    // LRC ------------------------------------------------------------------

    @Test fun lrcTimesFractionsAndRepeatedStamps() {
        val l = LyricsText.parse("[ar:Someone]\n[01:02]a\n[00:03.5]b\n[00:04.25][00:09.125]c\n[00:05:50]d")!!
        assertTrue(l.synced)
        assertEquals(listOf(3500L, 4250L, 5500L, 9125L, 62000L), l.lines.map { it.timeMs })
        assertEquals(listOf("b", "c", "d", "c", "a"), l.lines.map { it.text })
    }

    @Test fun lrcOffsetAppliesWhereverItIs() {
        assertEquals(listOf(500L, 2000L), LyricsText.parse("$timed\n[offset:+500]")!!.lines.map { it.timeMs })
        assertEquals(1300L, LyricsText.parse("[offset: -300]\n$timed")!!.lines[0].timeMs)
    }

    @Test fun falseTimingIsNotDetected() {
        val l = LyricsText.parse("Meet me at [3:00] tonight\nand [4:00] again")!!
        assertFalse(l.synced)
        assertEquals("Meet me at [3:00] tonight", l.lines[0].text)
        assertFalse(LyricsText.parse("[00:01.00]only one\nplain")!!.synced)
        assertNull(LyricsText.parse("[00:01.00]\n[00:02.00]"))
        assertNull(LyricsText.parse("[ti:x]\n\n"))
    }

    @Test fun wordStampsAndBlanks() {
        val l = LyricsText.parse("[00:01.00]<00:01.00>one <00:01.50>two\n[00:03.00]")!!
        assertEquals("one two", l.lines[0].text)
        assertEquals("", l.lines[1].text)
    }

    @Test fun textEncodings() {
        assertEquals("café", LyricsText.decode("café".toByteArray(Charsets.UTF_8)))
        assertEquals("café", LyricsText.decode(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())))
        assertEquals("café", LyricsText.decode(byteArrayOf(-1, -2) + "café".toByteArray(Charsets.UTF_16LE)))
    }

    // Embedded tags ---------------------------------------------------------

    private fun bytes(vararg parts: Any): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) when (p) {
            is ByteArray -> out.write(p)
            is String -> out.write(p.toByteArray(Charsets.UTF_8))
            is Int -> out.write(p)
            else -> error("unsupported")
        }
        return out.toByteArray()
    }
    private fun be(v: Long, n: Int) = ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() }
    private fun le(v: Long, n: Int) = ByteArray(n) { (v shr (8 * it)).toByte() }
    private fun safeSize(v: Int) = ByteArray(4) { ((v shr (7 * (3 - it))) and 0x7F).toByte() }
    private fun read(b: ByteArray) = LyricsTags.read(ArraySource(b))

    private fun id3(version: Int, vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = bytes(*frames.map { (id, data) ->
            when (version) {
                2 -> bytes(id, be(data.size.toLong(), 3), data)
                4 -> bytes(id, safeSize(data.size), be(0, 2), data)
                else -> bytes(id, be(data.size.toLong(), 4), be(0, 2), data)
            }
        }.toTypedArray())
        return bytes("ID3", version, 0, 0, safeSize(body.size), body, ByteArray(32))
    }
    private fun uslt(text: String) = bytes(3, "eng", "desc", 0, text)

    @Test fun id3Versions() {
        assertEquals("hello there", read(id3(3, "USLT" to uslt("hello there"))))
        assertEquals("hello there", read(id3(4, "USLT" to uslt("hello there"))))
        assertEquals("hello there", read(id3(2, "ULT" to uslt("hello there"))))
        val wide = bytes(1, "eng", byteArrayOf(-1, -2, 0, 0), "wide words".toByteArray(Charsets.UTF_16))
        assertEquals("wide words", read(id3(3, "USLT" to wide)))
    }

    @Test fun id3SynchronisedAndUserFrames() {
        val sylt = bytes(3, "eng", 2, 1, 0, "one", 0, be(1000, 4), "two", 0, be(62500, 4))
        assertEquals("[00:01.000]one\n[01:02.500]two", read(id3(3, "SYLT" to sylt)))
        assertEquals(timed, read(id3(3, "USLT" to uslt("plain"), "TXXX" to bytes(3, "SYNCEDLYRICS", 0, timed))))
        assertEquals("custom", read(id3(4, "TXXX" to bytes(3, "Lyrics", 0, "custom"))))
    }

    private fun comments(vararg entries: String) = bytes(le(1, 4), "v", le(entries.size.toLong(), 4),
        *entries.map { bytes(le(it.toByteArray().size.toLong(), 4), it) }.toTypedArray())

    @Test fun flacComments() {
        val block = comments("TITLE=x", "LYRICS=plain words", "SYNCEDLYRICS=$timed")
        assertEquals(timed, read(bytes("fLaC", 0, be(34, 3), ByteArray(34), 0x84, be(block.size.toLong(), 3), block)))
    }

    private fun oggPage(data: ByteArray): ByteArray {
        val table = ByteArrayOutputStream()
        var left = data.size
        while (left >= 255) { table.write(255); left -= 255 }
        table.write(left)
        return bytes("OggS", 0, 0, le(0, 8), le(7, 4), le(0, 4), le(0, 4), table.size(), table.toByteArray(), data)
    }

    @Test fun oggVorbisAndOpus() {
        val long = "la ".repeat(300).trim()
        assertEquals(long, read(bytes(oggPage(bytes(1, "vorbis", ByteArray(20))), oggPage(bytes(3, "vorbis", comments("LYRICS=$long"), 1)))))
        assertEquals("opus words", read(bytes(oggPage(bytes("OpusHead", ByteArray(11))), oggPage(bytes("OpusTags", comments("UNSYNCEDLYRICS=opus words"))))))
    }

    private fun box(type: String, body: ByteArray) = bytes(be(body.size + 8L, 4), type.toByteArray(Charsets.ISO_8859_1), body)

    @Test fun mp4LyricsAtomAndFreeform() {
        val data = box("data", bytes(be(1, 4), be(0, 4), "from mp4"))
        val ftyp = box("ftyp", bytes("M4A ", ByteArray(4)))
        assertEquals("from mp4", read(bytes(ftyp, box("moov", box("©lyr", data)))))
        val free = box("----", bytes(box("mean", bytes(ByteArray(4), "com.apple.iTunes")), box("name", bytes(ByteArray(4), "LYRICS")), data))
        assertEquals("from mp4", read(bytes(ftyp, box("moov", free))))
    }

    @Test fun wavAndAiffWithId3() {
        val tag = id3(3, "USLT" to uslt("wave words"))
        assertEquals("wave words", read(bytes("RIFF", le(0, 4), "WAVE", "fmt ", le(3, 4), ByteArray(4), "id3 ", le(tag.size.toLong(), 4), tag)))
        assertEquals("wave words", read(bytes("FORM", be(0, 4), "AIFF", "ID3 ", be(tag.size.toLong(), 4), tag)))
    }

    @Test fun apeTagAtTheEnd() {
        val item = bytes(le(9, 4), le(0, 4), "Lyrics", 0, "ape words")
        val footer = bytes("APETAGEX", le(2000, 4), le(item.size + 32L, 4), le(1, 4), le(0, 4), ByteArray(8))
        assertEquals("ape words", read(bytes("MAC ", ByteArray(60), item, footer)))
        assertEquals("ape words", read(bytes("MAC ", ByteArray(60), item, footer, "TAG", ByteArray(125))))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun wide(s: String) = (s + "\u0000").toByteArray(Charsets.UTF_16LE)

    @Test fun wmaLyrics() {
        val name = wide("WM/Lyrics")
        val value = wide("wma words")
        val body = bytes(le(1, 2), le(name.size.toLong(), 2), name, le(0, 2), le(value.size.toLong(), 2), value)
        val descriptor = bytes(hex("40a4d0d207e3d21197f000a0c95ea850"), le(body.size + 24L, 8), body)
        assertEquals("wma words", read(bytes(hex("3026b2758e66cf11a6d900aa0062ce6c"), le(descriptor.size + 30L, 8), le(1, 4), 1, 2, descriptor)))
    }

    @Test fun damagedFilesAreRefusedQuietly() {
        val good = listOf(id3(3, "USLT" to uslt("hello there")),
            bytes("fLaC", 0x84, be(16_000_000, 3), le(1, 4)),
            bytes("RIFF", le(0, 4), "WAVE", "junk", le(-1, 4), ByteArray(8)),
            bytes(be(8, 4), "ftyp", be(0x7FFFFFFF, 4), "moov", ByteArray(8)),
            bytes("OggS", ByteArray(22), 255, ByteArray(3)))
        for (file in good) for (cut in file.indices) read(file.copyOf(cut))
        val random = java.util.Random(7)
        for (magic in listOf("ID3\u0003\u0000", "fLaC", "OggS", "\u0000\u0000\u0000\u0008ftyp", "RIFF", "MAC ")) {
            repeat(300) {
                val noise = ByteArray(600).also { random.nextBytes(it) }
                magic.toByteArray(Charsets.ISO_8859_1).copyInto(noise)
                read(noise)
            }
        }
    }

    // Lyric files beside the song --------------------------------------------

    @Test fun sidecarPriorityAndNames() {
        val found = SidecarNames.rank("01 - Artist - Song.mp3", "Song", "Artist",
            listOf("cover.jpg", "01 - Artist - Song.txt", "artist - song.LRC", "01 - ARTIST - SONG.Lrc",
                "01 - Artist - Song.lyrics", "Other.lrc", "Song.lrc"))
        assertEquals(listOf("01 - ARTIST - SONG.Lrc", "01 - Artist - Song.txt", "01 - Artist - Song.lyrics",
            "artist - song.LRC", "Song.lrc"), found)
        assertTrue(SidecarNames.rank("track07.mp3", "Intro", "Someone", listOf("track08.lrc")).isEmpty())
    }

    @Test fun trackNumbers() {
        for (name in listOf("01 - Title", "1. Title", "01 Title", "1-02 Title")) assertEquals("Title", LyricsMatch.stripTrackNumber(name))
        assertEquals("7 Years", LyricsMatch.stripTrackNumber("7 Years"))
        assertEquals("99 Luftballons", LyricsMatch.stripTrackNumber("99 Luftballons"))
    }

    @Test fun storagePlaces() {
        assertEquals("primary:Music/A", StoragePath.locate("/storage/emulated/0/Music/A/s.mp3")!!.documentId)
        assertEquals("1A2B-3C4D:Songs", StoragePath.locate("/storage/1A2B-3C4D/Songs/s.mp3")!!.documentId)
        assertTrue(StoragePath.treeContains("primary:Music", "primary:Music/A"))
        assertFalse(StoragePath.treeContains("primary:Music", "primary:Musical"))
    }

    // Matching ---------------------------------------------------------------

    private fun rate(title: String, artist: String, seconds: Int, t: String, a: String, s: Int) =
        LyricsMatch.rate(TrackInfo(title, artist, durationSec = seconds), Candidate(t, a, "", s))

    @Test fun noiseAccentsAndFeaturedArtists() {
        assertEquals("halo", LyricsMatch.cleanTitle("Halo (Official Video) [HD]").base)
        assertEquals("halo", LyricsMatch.cleanTitle("Halo - Remastered 2011").base)
        assertEquals("halo", LyricsMatch.cleanTitle("Halo ft. Someone").base)
        assertTrue(rate("Déjà Vu (feat. B)", "Beyoncé", 200, "Deja Vu", "Beyonce", 201).accepted)
        assertTrue(rate("Song", "A & B", 200, "Song", "A", 200).accepted)
    }

    @Test fun versionsAndWrongSongs() {
        assertEquals(setOf("remix"), LyricsMatch.cleanTitle("Halo (DJ Remix)").versions)
        assertFalse(rate("Halo - Live", "A", 200, "Halo", "A", 200).accepted)
        assertFalse(rate("Halo", "A", 200, "Halo", "Different", 200).accepted)
        assertFalse(rate("Halo", "A", 200, "Hello World", "A", 200).accepted)
        assertFalse(rate("Symphony Part 1", "A", 200, "Symphony Part 2", "A", 200).accepted)
        assertFalse(rate("Halo", "A", 200, "Halo", "A", 400).accepted)
        assertFalse(rate("Halo", "", 200, "Halo", "Anyone", 230).accepted)
    }

    @Test fun untaggedSongsUseTheFileName() {
        val info = LyricsMatch.info("01 - Artist - Song", "<unknown>", "<unknown>", 200_000L, "01 - Artist - Song.mp3")
        assertEquals("Song", info.title)
        assertEquals("Artist", info.artist)
        assertEquals("", info.album)
    }

    // Services, cache and order ------------------------------------------------

    private class Web(val answer: (String) -> HttpResult) : HttpFetcher {
        val asked = ArrayList<String>()
        override fun get(url: String): HttpResult { asked.add(url); return answer(url) }
    }

    private val track = TrackInfo("Song", "Artist", "Album", 200, "Song.mp3")
    private fun record(synced: String?, plain: String?, seconds: Int = 200, artist: String = "Artist") =
        JSONObject().put("trackName", "Song").put("artistName", artist).put("albumName", "Album")
            .put("duration", seconds).put("instrumental", false)
            .put("syncedLyrics", synced ?: JSONObject.NULL).put("plainLyrics", plain ?: JSONObject.NULL).toString()
    private val none = HttpResult(404, "")
    private val empty = HttpResult(200, "[]")
    private val ovhWords = "fallback words that are long enough"

    private fun providers(web: Web) = listOf(LrclibProvider(web), LyricsOvhProvider(web))
    private fun sources(own: String? = null, files: List<String> = emptyList(), inside: String? = null) =
        LyricsSources({ own }, { files.asSequence().map { Pair("song.lrc", it) } }, { inside })
    private fun folder(): File = Files.createTempDirectory("lyrics").toFile()
    private fun ask(web: Web, cache: LyricsCache? = null, mode: OnlineMode = OnlineMode.AUTO) =
        LyricsResolver.resolve(track, sources(), cache, providers(web), mode)

    @Test fun exactLrclibMatchComesFirst() {
        val web = Web { HttpResult(200, record(timed, "plain")) }
        val found = ask(web).found!!
        assertTrue(found.lyrics.synced)
        assertEquals(LyricsSource.LRCLIB, found.source)
        assertEquals(1, web.asked.size)
        assertTrue(web.asked[0].startsWith("https://lrclib.net/api/get?track_name=Song&artist_name=Artist&album_name=Album&duration=200"))
    }

    @Test fun wrongArtistIsSkippedAndDriftingTimesAreNotUsed() {
        val web = Web { url ->
            if ("/get?" in url) none
            else HttpResult(200, "[${record(timed, "wrong", artist = "Nobody")},${record(timed, "plain words", 212)}]")
        }
        val found = ask(web).found!!
        assertFalse(found.lyrics.synced)
        assertEquals("first line", found.lyrics.lines[0].text)
    }

    @Test fun lyricsOvhIsTheFallback() {
        val web = Web { url ->
            when {
                "lyrics.ovh" in url -> HttpResult(200, JSONObject().put("lyrics", "Paroles de la chanson Song par Artist\r\n$ovhWords").toString())
                "/get?" in url -> none
                else -> empty
            }
        }
        val found = ask(web).found!!
        assertEquals(LyricsSource.LYRICS_OVH, found.source)
        assertEquals(ovhWords, found.lyrics.lines[0].text)
        assertTrue(web.asked.indexOfFirst { "lyrics.ovh" in it } > web.asked.indexOfLast { "lrclib" in it })
    }

    @Test fun orderOfAuthority() {
        fun source(s: LyricsSources) = LyricsResolver.resolve(track, s, null, emptyList(), OnlineMode.OFF).found?.source
        assertEquals(LyricsSource.YOURS, source(sources("mine", listOf(timed), timed)))
        assertEquals(LyricsSource.SIDECAR, source(sources(files = listOf(timed), inside = timed)))
        assertEquals(LyricsSource.EMBEDDED, source(sources(files = listOf("plain"), inside = timed)))
        assertEquals(LyricsSource.SIDECAR, source(sources(files = listOf("plain"), inside = "other")))
        assertEquals(LyricsSource.EMBEDDED, source(sources(inside = "plain")))
        assertNull(source(sources()))
        val broken = LyricsSources({ null }, { throw SecurityException("no") }, { "inside" })
        assertEquals(LyricsSource.EMBEDDED, source(broken))
    }

    @Test fun downloadsWorkOfflineAfterwards() {
        val cache = LyricsCache(folder())
        ask(Web { HttpResult(200, record(timed, "plain")) }, cache)
        val web = Web { HttpResult(-1, "") }
        val again = ask(web, cache, OnlineMode.OFF).found!!
        assertEquals(LyricsSource.CACHED, again.source)
        assertTrue(web.asked.isEmpty())
    }

    @Test fun offlineIsNotRememberedButNoMatchIs() {
        val cache = LyricsCache(folder())
        assertEquals(OnlineStatus.UNAVAILABLE, ask(Web { HttpResult(-1, "") }, cache).online)
        assertNull(cache.get(track))
        val gone = Web { if ("search" in it) empty else none }
        assertEquals(OnlineStatus.NO_MATCH, ask(gone, cache).online)
        val asked = gone.asked.size
        assertEquals(OnlineStatus.NO_MATCH, ask(gone, cache).online)
        assertEquals(asked, gone.asked.size)
        ask(gone, cache, OnlineMode.REFRESH)
        assertTrue(gone.asked.size > asked)
    }

    @Test fun missesExpireAndRejectedWordsGoAway() {
        var time = 1_000L
        val cache = LyricsCache(folder()) { time }
        ask(Web { HttpResult(200, record(timed, "plain")) }, cache)
        cache.reject(track)
        assertTrue(cache.get(track) is CacheEntry.Miss)
        time += LyricsCache.MISS_TTL_MS + 1
        assertNull(cache.get(track))
    }

    @Test fun nothingIsAskedWhenOnlineIsOff() {
        val web = Web { HttpResult(200, record(timed, "plain")) }
        assertEquals(OnlineStatus.OFF, ask(web, null, OnlineMode.OFF).online)
        assertTrue(web.asked.isEmpty())
    }

    // Timed words are preferred -----------------------------------------------

    @Test fun plainExactAnswerStillLooksForTimedWords() {
        val web = Web { url ->
            if ("/get?" in url) HttpResult(200, JSONObject(record(timed, "plain words")).apply { remove("syncedLyrics") }.toString())
            else HttpResult(200, "[${record(timed, "plain")}]")
        }
        assertTrue(ask(web).found!!.lyrics.synced)
    }

    @Test fun onlineTimedWordsBeatAPlainFile() {
        val web = Web { HttpResult(200, record(timed, "plain")) }
        val found = LyricsResolver.resolve(track, sources(files = listOf("plain")), null, providers(web), OnlineMode.AUTO).found!!
        assertTrue(found.lyrics.synced)
        val offline = LyricsResolver.resolve(track, sources(files = listOf("plain")), null, providers(Web { HttpResult(-1, "") }), OnlineMode.AUTO)
        assertEquals(LyricsSource.SIDECAR, offline.found!!.source)
        assertTrue(offline.unreachable)
    }

    @Test fun savedSongWordsSurviveARenamedSong() {
        val book = LyricsBook(folder())
        val words = LyricsText.format(LyricsText.parse(timed)!!)
        assertTrue(book.put("/music/a.mp3", KeptLyrics(LyricsSource.LRCLIB, "", true, words)))
        assertTrue(book.has("/music/a.mp3"))
        val kept = LyricsSources({ null }, { emptySequence() }, { null }, { book.get("/music/a.mp3") })
        val found = LyricsResolver.resolve(track, kept, null, emptyList(), OnlineMode.OFF).found!!
        assertEquals(LyricsSource.CACHED, found.source)
        assertTrue(found.lyrics.synced)
        assertEquals(1, book.removeOnline())
        assertFalse(book.has("/music/a.mp3"))
    }

    @Test fun askingWhetherASongHasWordsNeverWaitsForTheBook() {
        // The lists ask for every row they draw, on the main thread, while the lyrics worker may be reading a file
        // under the book's lock: the answer must come at once.
        val book = LyricsBook(folder())
        book.put("/music/a.mp3", KeptLyrics(LyricsSource.LRCLIB, "", false, "words"))
        val answer = java.util.concurrent.CompletableFuture<Boolean>()
        synchronized(book) {
            Thread { answer.complete(book.has("/music/a.mp3")) }.start()
            assertTrue(answer.get(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        assertFalse(book.has("/music/none.mp3"))
    }
}
