package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineMusicTest {
    private class MemoryCache : PageCache {
        val pages = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
        var time = 1_000L
        override fun read(key: String) = pages[key]
        override fun write(key: String, body: String) { pages[key] = body to time }
    }

    private fun entry(title: String, artist: String, id: Int = 100, genre: Int = 1203) = """
        {"id":"$id","name":"$title","artistName":"$artist","artistId":"123456","releaseDate":"2026-11-20",
         "artworkUrl100":"https://a.example/x/100x100bb.jpg","url":"https://music.apple.com/ug/album/y/99?i=$id",
         "genres":[{"genreId":"$genre","name":"G"},{"genreId":"34","name":"Music"}]}
    """

    private fun feed(vararg entries: String) = """{"feed":{"results":[${entries.joinToString(",")}]}}"""

    private fun song(title: String, date: String, artistId: Long = 7, genre: String = "") = """
        {"wrapperType":"track","kind":"song","trackId":1,"trackName":"$title","artistName":"Singer","artistId":$artistId,
         "primaryGenreName":"$genre","releaseDate":"${date}T12:00:00Z","artworkUrl100":"https://a.example/x/100x100bb.jpg",
         "previewUrl":"https://a.example/p.m4a","trackViewUrl":"https://music.apple.com/t"}
    """

    private fun results(vararg items: String) = """{"resultCount":${items.size},"results":[${items.joinToString(",")}]}"""

    private fun music(answer: (String) -> HttpResult) =
        OnlineMusic(HttpFetcher { answer(it) }, MemoryCache(), { 1_000L })

    private fun countryOf(url: String) = url.substringAfter("/api/v2/").substringBefore('/')

    @Test fun readsAChartBestFirst() {
        val songs = AppleMusicParser.chart(feed(entry("First", "A"), entry("Second", "B", 101)))!!
        assertEquals(listOf("First", "Second"), songs.map { it.title })
        assertEquals(123456L, songs[0].artistId)
        assertEquals(setOf(1203), songs[0].genres)
        assertTrue(AppleMusicParser.chart(feed())!!.isEmpty())
        assertNull(AppleMusicParser.chart("<html>error</html>"))
    }

    @Test fun topHitsAreTheCountrysOwnAndGetPreviews() {
        val chart = music {
            if ("/lookup?" in it) HttpResult(200, results(song("S", "2026-01-01").replace("\"trackId\":1,", "\"trackId\":100,")))
            else HttpResult(200, feed(entry(countryOf(it), "A")))
        }.chart("ug", ChartGenres.ALL.id)
        assertEquals("ug", chart.value!!.single().title)
        assertEquals("https://a.example/p.m4a", chart.value!!.single().previewUrl)
    }

    @Test fun aCountryWithoutAChartNeverGetsAnothers() {
        val asked = ArrayList<String>()
        val chart = music { asked.add(it); HttpResult(404, "") }.chart("so", ChartGenres.ALL.id)
        assertTrue(chart.value!!.isEmpty())
        assertTrue(asked.all { "/so/" in it })
    }

    @Test fun aShorterListIsAskedForWhenTheLongOneFails() {
        val chart = music {
            if ("/100/" in it) HttpResult(-1, "") else HttpResult(200, feed(entry("S", "A")))
        }.chart("us", ChartGenres.ALL.id)
        assertEquals("S", chart.value!!.single().title)
    }

    @Test fun aGenreShowsOnlyThatGenre() {
        val chart = music {
            HttpResult(200, feed(entry("Rap", "A", 1, 18), entry("Pop", "B", 2, 14)))
        }.chart("ug", 18)
        assertEquals(listOf("Rap"), chart.value!!.map { it.title })
    }

    @Test fun continentAndWorldCombineTheirOwnCountries() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val service = music {
            if ("/lookup?" in it) HttpResult(200, results())
            else {
                val code = countryOf(it)
                asked.add(code)
                HttpResult(200, feed(entry("Shared", "A", 1), entry("Only $code", "B", 2)))
            }
        }
        val europe = service.chart("de", ChartGenres.CONTINENT)
        assertEquals(listOf("Shared"), europe.value!!.map { it.title })
        assertTrue(asked.all { Regions.of(it)?.place == "Europe" })
        assertEquals(asked.size, europe.sources)
        val world = service.chart("de", ChartGenres.INTERNATIONAL)
        assertEquals(Regions.world.size, world.sources)
    }

    @Test fun oneAnswerIsNotAContinent() {
        val chart = music {
            if ("/ug/" in it) HttpResult(200, feed(entry("S", "A"))) else HttpResult(-1, "")
        }.chart("ug", ChartGenres.CONTINENT)
        assertNull(chart.value)
        assertEquals(OnlineProblem.OFFLINE, chart.problem)
    }

    @Test fun aSavedChartIsShownWhenOffline() {
        var online = true
        var time = 1_000L
        val service = OnlineMusic(HttpFetcher {
            if (online) HttpResult(200, feed(entry("S", "A"))) else HttpResult(-1, "")
        }, MemoryCache(), { time })
        service.chart("ug", 0)
        online = false
        time += 24L * 60 * 60 * 1000
        val old = service.chart("ug", 0)
        assertTrue(old.stale)
        assertEquals(1, old.value!!.size)
        assertEquals(OnlineProblem.OFFLINE, service.chart("tz", 0).problem)
    }

    @Test fun artistPageSeparatesNewSongsFromHits() {
        // "Latest" is this year's music, so the dates follow the calendar and this test does not age.
        val year = java.text.SimpleDateFormat("yyyy", java.util.Locale.US).format(java.util.Date())
        val popular = results("""{"wrapperType":"artist","artistId":7,"artistName":"Singer"}""",
            song("Big Hit", "2019-01-01"), song("Other Hit", "2021-05-05"), song("Big Hit (Remastered)", "2024-01-01"))
        val recent = results(song("Brand New", "$year-01-01"))
        val albums = results(
            """{"wrapperType":"collection","collectionId":1,"collectionName":"Old","releaseDate":"2019-01-01T00:00:00Z"}""",
            """{"wrapperType":"collection","collectionId":2,"collectionName":"New","releaseDate":"$year-01-01T00:00:00Z"}""")
        val music = OnlineMusic(HttpFetcher {
            HttpResult(200, if ("entity=album" in it) albums else if ("sort=recent" in it) recent else popular)
        }, MemoryCache(), { 1_000L })
        val page = music.artist("ug", 7).value!!
        assertEquals(listOf("Big Hit", "Other Hit", "Brand New"), page.hits.map { it.title })
        assertEquals("Brand New", page.latest[0].title)
        assertEquals("New", page.albums[0].title)
    }

    @Test fun searchFindsArtistsAndSongs() {
        val music = OnlineMusic(HttpFetcher {
            HttpResult(200, if ("entity=musicArtist" in it)
                results("""{"wrapperType":"artist","artistId":7,"artistName":"Singer","primaryGenreName":"Pop"}""")
            else results(song("Tune", "2026-01-01")))
        }, MemoryCache(), { 1_000L })
        val found = music.search("ug", "sing").value
        assertNotNull(found)
        assertEquals("Singer", found!!.artists[0].name)
        assertEquals("Tune", found.songs[0].title)
    }

    @Test fun aBusyServiceSaysSo() {
        val music = OnlineMusic(HttpFetcher { HttpResult(403, "") }, MemoryCache(), { 1_000L })
        assertEquals(OnlineProblem.BUSY, music.search("ug", "x").problem)
    }

    @Test fun countryFollowsThePhone() {
        assertEquals("ug", ChartCountry.pick("UG", "ke", "TZ", "US"))
        assertEquals("ke", ChartCountry.pick("", "ke", "TZ", "US"))
        assertEquals("tz", ChartCountry.pick(null, "", "TZ", "US"))
        assertEquals("gb", ChartCountry.pick(null, null, "001", "GB"))
        assertEquals("us", ChartCountry.pick(null, null, null, ""))
    }

    @Test fun chipsFollowTheCountry() {
        fun first(code: String) = ChartGenres.forCountry(code).take(3).map { it.name }
        assertEquals(listOf("Top hits", "African", "International"), first("ug"))
        assertEquals(listOf("Top hits", "European", "International"), first("de"))
        assertEquals(listOf("Top hits", "South American", "International"), first("br"))
        assertEquals(listOf("Top hits", "African", "International", "Hip-Hop"),
            ChartGenres.forCountry("ug", setOf(18)).map { it.name })
    }

    @Test fun everyCountryCanBeChosenAndHasAContinent() {
        assertTrue(Countries.all.size > 240)
        assertEquals(emptyList<String>(), Countries.all.filter { it.continent.isEmpty() }.map { it.code })
        assertEquals(Countries.all.size, Countries.all.map { it.code }.toSet().size)
        assertTrue((Regions.world + "ug").all { ChartStores.has(it) })
    }

    @Test fun typingFindsTheCountry() {
        fun first(typed: String) = Countries.search(typed).firstOrNull()?.code
        assertEquals("ug", first("Uga"))
        assertEquals("gb", first("uk"))
        assertEquals("us", first("usa"))
        assertEquals("ci", first("ivory"))
        assertEquals("ci", first("cote d"))
        assertEquals("cd", first("dr co"))
        assertEquals(listOf("ne", "ng"), Countries.search("niger").map { it.code })
        assertTrue(Countries.search("africa").any { it.code == "ke" })
        assertTrue(Countries.search("africa").none { it.code == "fr" })
        assertEquals(Countries.all.size, Countries.search("  ").size)
        assertTrue(Countries.search("zzzz").isEmpty())
    }

    @Test fun appleSayingErrorForACountryItHasNoChartForIsNotAFault() {
        val none = music { HttpResult(500, "") }.chart("so", ChartGenres.ALL.id)
        assertTrue(none.noChart)
        assertNull(none.problem)
        val fault = music { HttpResult(500, "") }.chart("ug", ChartGenres.ALL.id)
        assertEquals(OnlineProblem.UNAVAILABLE, fault.problem)
    }

    @Test fun aRefreshWithNoConnectionSaysSo() {
        var online = true
        val service = OnlineMusic(HttpFetcher {
            if (!online) HttpResult(-1, "")
            else if ("/search?" in it) HttpResult(200, results(song("S", "2026-01-01")))
            else HttpResult(200, feed(entry("S", "A")))
        }, MemoryCache(), { 1_000L })
        assertNull(service.chart("ug", 0).failure)
        service.search("ug", "s")
        online = false
        val chart = service.chart("ug", 0, true)
        assertEquals(OnlineProblem.OFFLINE, chart.failure)
        assertEquals(1, chart.value!!.size)
        assertEquals(OnlineProblem.OFFLINE, service.search("ug", "s", true).failure)
    }

    @Test fun recognisesASongTheListenerAlreadyHas() {
        assertEquals(SongNames.key("Calm Down", "Rema"), SongNames.key("Calm Down (with Selena Gomez)", "Rema & Selena Gomez"))
        assertEquals(SongNames.key("Beyoncé Song", "Beyoncé"), SongNames.key("beyonce song feat. Someone", "Beyonce"))
        assertTrue(SongNames.key("One", "A") != SongNames.key("Two", "A"))
    }

    @Test fun picturesAreAskedForInTheSizeNeeded() {
        assertEquals("https://a.example/x/400x400bb.png", ArtUrls.sized("https://a.example/x/170x170bb.png", 400))
        assertEquals("https://a.example/x/200x200bb.jpg", ArtUrls.sized("https://a.example/x/100x100bb.jpg", 200))
        assertEquals("🇺🇬", ChartCountry.flag("ug"))
    }

    // ---- Artists in search results: who they are, what they play and whose face is shown ----

    private val hash1 = "a".repeat(32)
    private val hash2 = "b".repeat(32)

    private fun photo(hash: String) = "https://cdn.example/images/artist/$hash/500x500-000000-80-0-0.jpg"

    private fun deezerArtist(name: String, hash: String, fans: Int = 10, id: Long = 1) =
        """{"id":$id,"name":"$name","nb_fan":$fans,"picture_big":"${photo(hash)}",""" +
            """"picture_xl":"https://cdn.example/images/artist/$hash/1000x1000-000000-80-0-0.jpg"}"""

    private fun deezer(vararg artists: String) = """{"data":[${artists.joinToString(",")}],"total":${artists.size}}"""

    private fun deezerTrack(title: String) = """{"title":"$title","title_short":"$title"}"""

    private fun deezerTop(vararg titles: String) =
        """{"data":[${titles.joinToString(",") { deezerTrack(it) }}],"total":${titles.size}}"""

    private fun itunesArtist(id: Long, name: String, genre: String = "Pop") =
        """{"wrapperType":"artist","artistId":$id,"artistName":"$name","primaryGenreName":"$genre"}"""

    private fun listed(name: String, id: Long = 1, genre: String = "") = OnlineArtist(id, name, genre)

    private fun sung(genre: String) = OnlineSong(1, "T", "A", 7, "", "", "", "", genre, "")

    /** Answers artist search, song search, Deezer and lookups separately, as the real services do. */
    private fun searchMusic(artists: List<String>, songs: List<String>, photos: (String) -> HttpResult,
                            lookup: (String) -> HttpResult = { HttpResult(200, results()) }) =
        OnlineMusic(HttpFetcher {
            when {
                "api.deezer.com" in it -> photos(it)
                "/lookup?" in it -> lookup(it)
                "entity=musicArtist" in it -> HttpResult(200, results(*artists.toTypedArray()))
                else -> HttpResult(200, results(*songs.toTypedArray()))
            }
        }, MemoryCache(), { 1_000L })

    @Test fun readsTheNamedArtistsPhotosFromDeezer() {
        val body = deezer(deezerArtist("Calm Down Ace", hash2), deezerArtist("Rema", hash1, 500), deezerArtist("Rema", hash2, 5, 2))
        assertEquals(listOf(photo(hash1), photo(hash2)), ArtistPictures.candidates("Rema", body).map { it.picture })
        assertTrue(ArtistPictures.candidates("Someone Else", body).isEmpty())
        // Only the whole name counts: "Tyler" is not "Tyler, The Creator".
        assertTrue(ArtistPictures.candidates("Tyler", deezer(deezerArtist("Tyler, The Creator", hash1))).isEmpty())
        assertEquals(1, ArtistPictures.candidates("tyler the creator", deezer(deezerArtist("Tyler, The Creator", hash1))).size)
        // Deezer's grey default picture has no hash in its address.
        val grey = deezer("""{"id":1,"name":"Rema","picture_big":"https://cdn.example/images/artist//500x500-000000-80-0-0.jpg"}""")
        assertTrue(ArtistPictures.candidates("Rema", grey).isEmpty())
        assertTrue(ArtistPictures.candidates("Rema", "<html>error</html>").isEmpty())
        assertTrue(ArtistPictures.valid(body))
        assertTrue(!ArtistPictures.valid("""{"error":{"type":"Exception","code":4}}"""))
    }

    @Test fun aPhotoIsUsedOnlyWhenTheSameArtistsSongsAreThere() {
        // Two Deezer artists are called Rema and the better known one is a different person.
        val music = searchMusic(listOf(itunesArtist(7, "Rema")), emptyList(), { url ->
            when {
                "/artist/1/top" in url -> HttpResult(200, deezerTop("Some Other Song"))
                "/artist/2/top" in url -> HttpResult(200, deezerTop("Calm Down (feat. Selena Gomez)"))
                else -> HttpResult(200, deezer(deezerArtist("Rema", hash1, 500, 1), deezerArtist("Rema", hash2, 5, 2)))
            }
        }, { HttpResult(200, results(song("Calm Down", "2026-01-01", artistId = 7, genre = "Afrobeats"))) })
        assertEquals(photo(hash2), music.search("ug", "rema").value!!.pictures[7L])
    }

    @Test fun aPhotoNobodyCanVouchForIsNotUsed() {
        val music = searchMusic(listOf(itunesArtist(7, "Rema")), emptyList(), { url ->
            if ("/top" in url) HttpResult(200, deezerTop("Some Other Song"))
            else HttpResult(200, deezer(deezerArtist("Rema", hash1, 500, 1)))
        }, { HttpResult(200, results(song("Calm Down", "2026-01-01", artistId = 7))) })
        // The artist's own cover stands in; the famous stranger's face does not.
        assertEquals("https://a.example/x/100x100bb.jpg", music.search("ug", "rema").value!!.pictures[7L])
    }

    @Test fun withoutADeezerPhotoTheArtistsOwnCoverIsUsed() {
        val music = searchMusic(listOf(itunesArtist(7, "Calm Down")), listOf(song("Tune", "2026-01-01", artistId = 99)),
            { HttpResult(200, deezer()) },
            { HttpResult(200, results(itunesArtist(7, "Calm Down"), song("Own", "2026-01-01", artistId = 7)
                .replace("100x100bb", "300x300bb"))) })
        assertEquals("https://a.example/x/300x300bb.jpg", music.search("ug", "calm down").value!!.pictures[7L])
    }

    @Test fun aCoverFromTheSongResultsIsUsedWhenNothingBetterIsFound() {
        val music = searchMusic(listOf(itunesArtist(7, "Singer")), listOf(song("Tune", "2026-01-01", artistId = 7)),
            { HttpResult(500, "") })
        assertEquals("https://a.example/x/100x100bb.jpg", music.search("ug", "sing").value!!.pictures[7L])
    }

    @Test fun aSongThatOnlyFeaturesTheArtistGivesNeitherPictureNorGenre() {
        val featuring = song("Gutujja (feat. Rema)", "2026-01-01", artistId = 99, genre = "Hip-Hop/Rap")
            .replace("x/100x100bb", "other/100x100bb")
        val music = searchMusic(listOf(itunesArtist(7, "Rema", "Pop")), emptyList(), { HttpResult(200, deezer()) },
            { HttpResult(200, results(featuring)) })
        val found = music.search("ug", "rema").value!!
        assertNull(found.pictures[7L])
        assertEquals("Pop", found.artists.single().genre)
    }

    @Test fun anArtistRecordWithNoSongsOfItsOwnIsLeftOut() {
        val own = song("Calm Down", "2026-01-01", artistId = 7, genre = "Afrobeats")
        val featuring = song("Gutujja (feat. Rema)", "2026-01-01", artistId = 99, genre = "Worldwide")
            .replace("x/100x100bb", "other/100x100bb")
        val music = searchMusic(
            listOf(itunesArtist(8, "Rema", "R&B/Soul"), itunesArtist(7, "Rema", "Afrobeats"), itunesArtist(9, "Rema", "Latin Urban")),
            emptyList(), { HttpResult(200, deezer()) }, { HttpResult(200, results(own, featuring)) })
        val found = music.search("ug", "rema").value!!
        assertEquals(listOf(7L), found.artists.map { it.id })
        assertEquals("https://a.example/x/100x100bb.jpg", found.pictures[7L])
    }

    @Test fun anArtistsGenreIsWhatTheirSongsMostlyAre() {
        val songs = results(
            song("One", "2026-01-01", genre = "Afrobeats"), song("Two", "2026-01-01", genre = "Afrobeats"),
            song("Three", "2026-01-01", genre = "Worldwide"), song("Four", "2026-01-01", genre = "Hip-Hop/Rap"))
        val music = searchMusic(listOf(itunesArtist(7, "Singer", "Pop")), emptyList(), { HttpResult(200, deezer()) },
            { HttpResult(200, songs) })
        assertEquals("Afrobeats", music.search("ug", "singer").value!!.artists.single().genre)
    }

    @Test fun genreFollowsTheSongsAndFallsBackToApplesLabel() {
        assertEquals("Afrobeats", ArtistGenres.pick(listOf(sung("Afrobeats"), sung("Afrobeats"), sung("Pop")), "Pop"))
        assertEquals("Pop", ArtistGenres.pick(emptyList(), "Pop"))
        assertEquals("", ArtistGenres.pick(emptyList(), "Music"))
        assertEquals("Reggae", ArtistGenres.pick(listOf(sung("Worldwide")), "Reggae"))
        assertEquals("Reggae", ArtistGenres.pick(listOf(sung("Pop"), sung("Reggae")), "Reggae"))
        assertEquals("Pop", ArtistGenres.pick(listOf(sung("Pop"), sung("Reggae")), "Rock"))
    }

    @Test fun namesThatHaveNothingToDoWithTheSearchAreLeftOut() {
        val found = listOf(listed("Sidhu Moose Wala", 1), listed("Bentley Boy Burna", 2), listed("Burna Boy", 3), listed("City Boy", 4))
        assertEquals(listOf("Burna Boy", "Bentley Boy Burna"), ArtistResults.relevant("burna boy", found).map { it.name })
        // When nothing is close, nothing is thrown away.
        assertEquals(listOf("Sidhu Moose Wala", "City Boy"), ArtistResults.relevant("zzz", found.filter { it.id == 1L || it.id == 4L }).map { it.name })
    }

    @Test fun anArtistIsNeverMatchedOnTheFirstWordOfItsName() {
        val found = listOf(listed("Tyler", 1), listed("Tyler, The Creator", 2))
        assertEquals(2L, ArtistShelves.match("Tyler, The Creator", found)!!.id)
        assertEquals(1L, ArtistShelves.match("Tyler", found)!!.id)
    }

    @Test fun anArtistLookedUpByNameIsTheRecordThatHasSongs() {
        val music = searchMusic(listOf(itunesArtist(8, "Rema", "R&B/Soul"), itunesArtist(7, "Rema", "Afrobeats")), emptyList(),
            { HttpResult(200, deezer()) },
            { HttpResult(200, results(song("Calm Down", "2026-01-01", artistId = 7, genre = "Afrobeats"))) })
        assertEquals(7L, music.findArtist("ug", "Rema").value!!.id)
    }

    @Test fun theArtistPageShowsTheArtistsOwnPictureAndGenre() {
        val featuring = song("Gutujja (feat. Singer)", "2026-01-01", artistId = 99, genre = "Hip-Hop/Rap")
            .replace("x/100x100bb", "other/100x100bb")
        val popular = results(featuring, song("Own One", "2026-01-01", genre = "Afrobeats"),
            song("Own Two", "2026-01-01", genre = "Afrobeats"))
        val music = OnlineMusic(HttpFetcher {
            when {
                "api.deezer.com" in it ->
                    if ("/top" in it) HttpResult(200, deezerTop("Own One")) else HttpResult(200, deezer(deezerArtist("Singer", hash1, 9, 5)))
                "entity=album" in it -> HttpResult(200, results())
                "sort=recent" in it -> HttpResult(200, results())
                else -> HttpResult(200, popular)
            }
        }, MemoryCache(), { 1_000L })
        val page = music.artist("ug", 7, name = "Singer").value!!
        assertEquals("Afrobeats", page.genre)
        assertEquals(photo(hash1), page.picture)
        // Without a name there is no way to find the photo, and the page still opens.
        assertEquals("", music.artist("ug", 7).value!!.picture)
    }

    @Test fun aFailingPictureServiceNeverFailsTheSearch() {
        val music = searchMusic(listOf(itunesArtist(7, "Singer")), listOf(song("Tune", "2026-01-01", artistId = 99)),
            { HttpResult(-1, "") }, { HttpResult(403, "") })
        val result = music.search("ug", "sing")
        assertNull(result.problem)
        assertNull(result.failure)
        assertEquals("Singer", result.value!!.artists[0].name)
        assertTrue(result.value!!.pictures.isEmpty())
    }

    private fun by(artist: String, title: String, artistId: Long = 7, released: String = "2020-01-01") =
        OnlineSong(1, title, artist, artistId, "", "", "", "", "", released)

    @Test fun greatestHitsFollowRealPopularity() {
        val songs = listOf(by("Singer", "Deep Cut"), by("Singer", "Smash"), by("Singer", "Unknown"))
        val page = ArtistShelves.arrange(songs, emptyList(), emptyList(), 7, "Singer",
            mapOf(SongNames.title("Smash") to 900, SongNames.title("Deep Cut") to 100))
        assertEquals(listOf("Smash", "Deep Cut", "Unknown"), page.hits.map { it.title })
    }

    @Test fun someoneElsesSongsAreNotTheArtistsHits() {
        val songs = listOf(by("Other", "Guest Spot (feat. Singer)", 99), by("Singer", "Mine"),
            by("Singer & Friend", "Duet"), by("Band, Another, Singer", "Crowd", 99))
        val page = ArtistShelves.arrange(songs, emptyList(), emptyList(), 7, "Singer")
        assertEquals(listOf("Mine", "Duet"), page.hits.map { it.title })
        assertEquals(listOf("Guest Spot (feat. Singer)", "Crowd"), page.features.map { it.title })
    }

    @Test fun aReissueDoesNotMakeAnOldSongNew() {
        val page = ArtistShelves.arrange(listOf(by("Singer", "Old (Instrumental)", released = "2026-01-01"),
            by("Singer", "Old", released = "2015-01-01"), by("Singer", "Fresh", released = "2025-01-01")),
            emptyList(), emptyList(), 7, "Singer")
        assertEquals(listOf("Fresh", "Old"), page.latest.map { it.title })
    }

    @Test fun onlyTheArtistsOwnReleasesAreListed() {
        fun album(id: Long, title: String, artist: String) = OnlineAlbum(id, title, artist, "", "", "2020-01-01", 1)
        val page = ArtistShelves.arrange(emptyList(), emptyList(), listOf(album(1, "Record", "Singer"),
            album(2, "Theirs (feat. Singer) - Single", "Other"), album(3, "Song - Single", "Singer"),
            album(4, "Song (Instrumental) - Single", "Singer")), 7, "Singer")
        assertEquals(listOf(1L, 3L), page.albums.map { it.id }.sorted())
    }

    @Test fun aSingleOrEpThatSomeoneElseHeadsIsACollaborationNotTheArtistsOwn() {
        fun album(id: Long, title: String, artist: String, songs: Int = 1) = OnlineAlbum(id, title, artist, "", "", "2020-01-01", songs)
        val page = ArtistShelves.arrange(emptyList(), emptyList(), listOf(
            album(1, "Mine - Single", "Singer"), album(2, "Duet - Single", "Singer & Guest"),
            album(3, "Theirs - Single", "Star & Singer"), album(4, "Their Tape - EP", "Star & Singer", 5),
            album(5, "Joint Album", "Star & Singer", 12)), 7, "Singer")
        assertEquals(listOf(1L, 2L, 5L), page.albums.map { it.id }.sorted())
        assertEquals(listOf(3L, 4L), page.collabs.map { it.id }.sorted())
    }

    @Test fun aRecordOfAFewSongsIsASingleEvenWithoutTheWordInItsName() {
        fun album(songs: Int) = OnlineAlbum(1, "Song (Single Version)", "Singer", "", "", "2020-01-01", songs)
        assertTrue(ArtistShelves.isSingle(album(1)))
        assertTrue(ArtistShelves.isSingle(album(3)))
        assertTrue(!ArtistShelves.isSingle(album(12)))
        assertTrue(!ArtistShelves.isSingle(album(0)))
    }

    @Test fun aSingleAndAnEpOfTheSameNameAreTwoReleases() {
        fun album(id: Long, title: String, songs: Int) = OnlineAlbum(id, title, "Singer", "", "", "2020-01-01", songs)
        val page = ArtistShelves.arrange(emptyList(), emptyList(),
            listOf(album(1, "Heaven - Single", 1), album(2, "Heaven - EP", 5), album(3, "Heaven - Single", 1)), 7, "Singer")
        assertEquals(listOf(1L, 2L), page.albums.map { it.id }.sorted())
    }

    @Test fun headliningMeansWholeCreditOrNamedFirst() {
        assertTrue(ArtistCredits.headlines("Singer", "Singer"))
        assertTrue(ArtistCredits.headlines("Singer & Guest", "Singer"))
        assertTrue(ArtistCredits.headlines("Singer, Guest & Other", "Singer"))
        assertTrue(!ArtistCredits.headlines("Guest & Singer", "Singer"))
        assertTrue(!ArtistCredits.headlines("Guest, Singer & Other", "Singer"))
    }

    @Test fun namesWithCommasStillLeadTheirOwnSongs() {
        assertTrue(ArtistCredits.leads("Tyler, The Creator & Guest", "Tyler, The Creator"))
        assertTrue(!ArtistCredits.leads("Tyler, The Creator", "Tyler"+" Childers"))
        assertTrue(!ArtistCredits.names("Remady", "Rema"))
    }

    private fun copy(title: String, album: String, albumId: Long, released: String, albumArtist: String = "", id: Long = 1) =
        OnlineSong(id, title, "Singer", 7, album, "https://a.example/$albumId/100x100bb.jpg", "", "", "", released,
            albumId = albumId, albumArtist = albumArtist)

    private fun onAlbum(title: String, date: String, album: String, albumId: Long, albumArtist: String = "", id: Long = 1) = """
        {"wrapperType":"track","kind":"song","trackId":$id,"trackName":"$title","artistName":"Singer","artistId":7,
         "collectionId":$albumId,"collectionName":"$album","collectionArtistName":"$albumArtist",
         "primaryGenreName":"Hip-Hop/Rap","releaseDate":"${date}T12:00:00Z","artworkUrl100":"https://a.example/$albumId/100x100bb.jpg",
         "previewUrl":"https://a.example/p.m4a","trackViewUrl":"https://music.apple.com/t"}
    """

    @Test fun readsWhichRecordASongIsOn() {
        val parsed = ItunesParser.songs(results(onAlbum("Pop Out", "2019-06-07", "Die a Legend", 20, "Various Artists")))!!.single()
        assertEquals(20L, parsed.albumId)
        assertEquals("Various Artists", parsed.albumArtist)
    }

    @Test fun aSongShowsItsOwnRecordAndYearNotACompilations() {
        val songs = listOf(copy("Pop Out", "Bad Boys & Bottles", 30, "2023-05-05", "Various Artists", 1),
            copy("Pop Out", "Die a Legend", 20, "2019-06-07", id = 2))
        val shown = ArtistShelves.arrange(songs, emptyList(), emptyList(), 7, "Singer").hits.single()
        assertEquals("Die a Legend", shown.album)
        assertEquals("2019-06-07", shown.released)
        assertTrue("/20/" in shown.artUrl)
    }

    @Test fun theRecordDeezerNamesDecidesBetweenCopies() {
        val songs = listOf(copy("Pop Out", "Hits Of 2019", 30, "2019-01-01", id = 1), copy("Pop Out", "Die a Legend (Deluxe)", 20, "2019-06-07", id = 2))
        val page = ArtistShelves.arrange(songs, emptyList(), emptyList(), 7, "Singer", emptyMap(),
            mapOf(SongNames.title("Pop Out") to "Die a Legend"))
        assertEquals("Die a Legend (Deluxe)", page.hits.single().album)
    }

    @Test fun searchShowsEachSongOnceFromItsOwnRecordAndKeepsRemixes() {
        val found = SongVersions.collapse(listOf(
            copy("Pop Out", "Bad Boys & Bottles", 30, "2023-05-05", "Various Artists", 1),
            copy("Pop Out", "Die a Legend", 20, "2019-06-07", id = 2),
            copy("Pop Out (Remix)", "Pop Out (Remix) - Single", 40, "2020-01-01", id = 3)))
        assertEquals(listOf("Die a Legend", "Pop Out (Remix) - Single"), found.map { it.album })
    }

    @Test fun aSongFoundOnlyOnACompilationIsLookedUpByName() {
        val compilation = onAlbum("Pop Out", "2023-05-05", "Bad Boys & Bottles", 30, "Various Artists", 1)
        val original = onAlbum("Pop Out", "2019-06-07", "Die a Legend", 20, "", 2)
        val record = """{"wrapperType":"collection","collectionId":20,"collectionName":"Die a Legend","artistName":"Singer",""" +
            """"releaseDate":"2019-06-07T00:00:00Z"}"""
        val music = OnlineMusic(HttpFetcher {
            when {
                "entity=album" in it -> HttpResult(200, results(record))
                "sort=recent" in it -> HttpResult(200, results())
                // The artist's song list only has the compilation; a search for the song itself finds the album.
                "attribute=artistTerm" in it -> HttpResult(200, results(compilation))
                "/search?" in it -> HttpResult(200, results(compilation, original))
                else -> HttpResult(200, results(compilation))
            }
        }, MemoryCache(), { 1_000L })
        val shown = music.artist("ug", 7, name = "Singer").value!!.hits.single()
        assertEquals("Die a Legend", shown.album)
        assertEquals("2019", shown.released.take(4))
        assertTrue("/20/" in shown.artUrl)
    }

    // ---- One artist, one row: Apple's duplicate and collaboration records are folded away ----

    private fun recorded(artistId: Long, count: Int, genre: String = "") =
        (1..count).map { OnlineSong(artistId * 100 + it, "Song $artistId-$it", "A", artistId, "", "", "", "", genre, "") }

    private fun distinctNames(term: String, artists: List<OnlineArtist>, own: Map<Long, List<OnlineSong>>) =
        ArtistRecords.distinct(term, artists, own).artists.map { it.id }

    @Test fun recordsWithTheSameNameAreOneArtistWhoKeepsTheirSongs() {
        val artists = listOf(listed("Burna Boy", 8), listed("Burna Boy", 7), listed("BURNA BOY", 9), listed("BurnaBoy", 10))
        val own = mapOf(7L to recorded(7, 5), 8L to recorded(8, 1), 9L to recorded(9, 2))
        val result = ArtistRecords.distinct("burna boy", artists, own)
        assertEquals(listOf(7L), result.artists.map { it.id })
        assertEquals(8, result.own[7L]!!.size)
    }

    @Test fun aStrangerWithTheSameNameAndMoreSongsDoesNotReplaceTheStar() {
        // Apple puts the star first; fewer of the star's songs come back under their own id.
        val artists = listOf(listed("Drake", 1), listed("drake", 2), listed("Drake", 3))
        val own = mapOf(1L to recorded(1, 7), 2L to recorded(2, 12), 3L to recorded(3, 1))
        val result = ArtistRecords.distinct("drake", artists, own)
        assertEquals(listOf(1L), result.artists.map { it.id })
        // The stray record is folded in; the other established one is another person.
        assertEquals(8, result.own[1L]!!.size)
    }

    @Test fun aRecordForACollaborationIsNotTheArtistAndIsLeftOut() {
        val artists = listOf(listed("Burna Boy", 1), listed("Burna Boy & Ed Sheeran", 2), listed("Burna Boy, Wizkid", 3),
            listed("Burna Boy feat. Zlatan", 4), listed("Wizkid x Burna Boy", 5))
        val own = mapOf(1L to recorded(1, 6), 2L to recorded(2, 1), 3L to recorded(3, 2), 4L to recorded(4, 1), 5L to recorded(5, 1))
        assertEquals(listOf(1L), distinctNames("burna boy", artists, own))
    }

    @Test fun aNameThatHasACommaIsNotACollaborationWhenItIsTheBiggerOne() {
        val artists = listOf(listed("Tyler, The Creator", 2), listed("Tyler", 1))
        val own = mapOf(1L to recorded(1, 1), 2L to recorded(2, 3))
        assertEquals(listOf(2L, 1L), distinctNames("tyler", artists, own))
        assertEquals(listOf(2L, 1L), distinctNames("tyler the creator", artists, own))
    }

    @Test fun aCollaborationIsKeptWhenItIsWhatWasTyped() {
        val artists = listOf(listed("Simon & Garfunkel", 1), listed("Simon", 2))
        val own = mapOf(1L to recorded(1, 2), 2L to recorded(2, 5))
        assertTrue(1L in distinctNames("simon and garfunkel", artists, own))
    }

    @Test fun onceOneArtistClearlyAnswersTheSearchRecordsWithASingleSongAreNoise() {
        val artists = listOf(listed("Burna Boy", 1), listed("Burna Bee", 2), listed("Burna Beats", 3), listed("Burna Kid", 4))
        val own = mapOf(1L to recorded(1, 9), 2L to recorded(2, 1), 3L to recorded(3, 3), 4L to recorded(4, 1))
        assertEquals(listOf(1L, 3L), distinctNames("burna", artists, own))
        // Nobody stands out, so nobody is thrown away.
        val modest = mapOf(1L to recorded(1, 2), 2L to recorded(2, 1), 3L to recorded(3, 1), 4L to recorded(4, 1))
        assertEquals(listOf(1L, 2L, 3L, 4L), distinctNames("burna", artists, modest))
    }

    @Test fun withNoSongsKnownOnlyRecordsWithTheSameNameAreFolded() {
        val artists = listOf(listed("Rema", 1), listed("Rema", 2), listed("Rema & Selena Gomez", 3))
        assertEquals(listOf(1L, 3L), distinctNames("rema", artists, emptyMap()))
    }

    @Test fun searchShowsTheSameArtistOnceWhateverAppleCallsThem() {
        val genres = listOf(
            song("One", "2026-01-01", artistId = 7, genre = "Afrobeats"), song("Two", "2026-01-01", artistId = 7, genre = "Afrobeats"),
            song("Three", "2026-01-01", artistId = 7, genre = "Afrobeats"), song("Four", "2026-01-01", artistId = 7, genre = "Afrobeats"),
            song("Five", "2026-01-01", artistId = 8, genre = "Hip-Hop/Rap"), song("Six", "2026-01-01", artistId = 9, genre = "Pop"),
            song("Seven", "2026-01-01", artistId = 10, genre = "Reggae"), song("Eight", "2026-01-01", artistId = 11, genre = "Dance"))
        val music = searchMusic(
            listOf(itunesArtist(8, "Burna Boy", "Hip-Hop/Rap"), itunesArtist(7, "Burna Boy", "Afrobeats"),
                itunesArtist(9, "Burna Boy & Ed Sheeran", "Pop"), itunesArtist(10, "BURNA BOY", "Reggae"),
                itunesArtist(11, "Burna Boy feat. Zlatan", "Dance")),
            emptyList(), { HttpResult(200, deezer()) }, { HttpResult(200, results(*genres.toTypedArray())) })
        val found = music.search("ug", "burna boy").value!!
        assertEquals(listOf(7L), found.artists.map { it.id })
        assertEquals("Afrobeats", found.artists.single().genre)
    }

    // ---- A search that finds what was meant, and artist pages whose dates can be trusted ----

    @Test fun aMisspeltSearchIsCorrectedFromWhatTheSuggestionsSay() {
        val lights = SearchCorrection.fix("blinding lites", listOf("blinding lights", "blinding lights the weeknd"))!!
        assertEquals("blinding lights", lights.text)
        assertTrue(lights.changed)
        assertEquals("bohemian rhapsody", SearchCorrection.fix("bohemian rapsody", listOf("bohemian rhapsody queen"))!!.text)
        assertEquals("ed sheeran perfect", SearchCorrection.fix("ed sheran perfec", listOf("ed sheeran perfect", "ed sheeran perfect lyrics"))!!.text)
        // Words the suggestion adds are not taken over.
        assertEquals("ojuelegba wizkid", SearchCorrection.fix("ojuelegba wizkd", listOf("ojuelegba by wizkid", "ojuelegba lyrics"))!!.text)
        // The exact word wins over a near one that comes first.
        assertEquals("like", SearchCorrection.fix("like", listOf("lake like"))!!.text)
    }

    @Test fun aSearchThatIsAlreadyRightIsLeftAlone() {
        val right = SearchCorrection.fix("sitya loss", listOf("sitya loss eddy kenzo", "sitya loss remix"))!!
        assertTrue(!right.changed)
        // Words that are not near anything offered say nothing about what was meant.
        assertNull(SearchCorrection.fix("zzzz qqqq", listOf("blinding lights")))
        assertNull(SearchCorrection.fix("blinding lites", emptyList()))
        // A short word must be exact, and the first letter must agree.
        assertNull(SearchCorrection.fix("up", listOf("us")))
        assertNull(SearchCorrection.fix("palm", listOf("calm")))
    }

    @Test fun suggestionsAreReadOutOfTheirAnswer() {
        assertEquals(listOf("blinding lights", "blinding lights lyrics"),
            SearchCorrection.suggestions("""["blinding lites",["blinding lights","","blinding lights lyrics"]]"""))
        assertNull(SearchCorrection.suggestions(results(song("Tune", "2026-01-01"))))
        assertNull(SearchCorrection.suggestions("<html>nope</html>"))
    }

    @Test fun deezersFuzzierSearchGivesASecondOpinion() {
        val body = """{"data":[{"title":"Other","artist":{"name":"Someone"}},""" +
            """{"title":"Calm Down","title_short":"Calm Down","artist":{"name":"Rema"}}],"total":2}"""
        val meant = SearchCorrection.fromTracks("calm down reema", body)!!
        assertEquals("Calm Down Rema", meant.text)
        assertTrue(meant.changed)
        assertTrue(!SearchCorrection.fromTracks("calm down rema", body)!!.changed)
        assertNull(SearchCorrection.fromTracks("something else entirely", body))
        assertNull(SearchCorrection.fromTracks("calm down reema", "<html>error</html>"))
    }

    @Test fun aMisspeltSongSearchAlsoSearchesWhatWasMeantAndShowsThatFirst() {
        val music = OnlineMusic(HttpFetcher {
            when {
                "suggestqueries" in it -> HttpResult(200, """["blinding lites",["blinding lights","blinding lights the weeknd"]]""")
                "entity=musicArtist" in it -> HttpResult(200, results())
                "term=blinding+lights" in it -> HttpResult(200, results(song("Blinding Lights", "2019-11-29")))
                else -> HttpResult(200, results(song("Blinding Lies", "2020-01-01")))
            }
        }, MemoryCache(), { 1_000L })
        val found = music.search("ug", "blinding lites").value!!
        assertEquals(listOf("Blinding Lights", "Blinding Lies"), found.songs.map { it.title })
    }

    @Test fun aSearchThatIsRightIsAskedOnlyOnce() {
        val asked = ArrayList<String>()
        val music = OnlineMusic(HttpFetcher {
            asked.add(it)
            when {
                "suggestqueries" in it -> HttpResult(200, """["sing",["sing","sing a song"]]""")
                "entity=musicArtist" in it -> HttpResult(200, results())
                else -> HttpResult(200, results(song("Sing", "2020-01-01")))
            }
        }, MemoryCache(), { 1_000L })
        assertEquals("Sing", music.search("ug", "sing").value!!.songs[0].title)
        // The US store is asked too, for songs the listener's store does not sell; the listener's own store is asked once.
        assertEquals(1, asked.count { "/search?" in it && "entity=song" in it && "country=ug" in it })
    }

    @Test fun aSearchStillWorksWhenNoSuggestionCanBeHad() {
        val music = OnlineMusic(HttpFetcher {
            when {
                "suggestqueries" in it -> HttpResult(503, "")
                "api.deezer.com" in it -> HttpResult(503, "")
                "entity=musicArtist" in it -> HttpResult(200, results())
                else -> HttpResult(200, results(song("Tune", "2026-01-01")))
            }
        }, MemoryCache(), { 1_000L })
        assertEquals("Tune", music.search("ug", "tunne").value!!.songs[0].title)
    }

    private fun own(title: String, date: String, album: String = "Record", albumArtist: String = "Singer",
                    artist: String = "Singer", artistId: Long = 7, id: Long = 1L) =
        OnlineSong(id, title, artist, artistId, album, "", "", "", "", date, albumId = 5L, albumArtist = albumArtist)

    @Test fun aDjMixIsNotASongOfTheArtist() {
        assertTrue(SongVersions.isMix(own("Update (Mixed)", "2026-12-04")))
        assertTrue(SongVersions.isMix(own("Update", "2026-12-04", album = "Africa Now: December 2026 (DJ Mix)")))
        assertTrue(!SongVersions.isMix(own("Mixed Feelings", "2020-01-01")))
        assertTrue(!SongVersions.isMix(own("Remix Culture", "2020-01-01", album = "Mix Tape Vol 1")))
    }

    @Test fun theLatestSongsAreRealReleases() {
        val page = ArtistShelves.arrange(listOf(
            own("Real New", "2026-12-01", id = 1),
            own("Update (Mixed)", "2026-12-04", album = "Africa Now: December 2026 (DJ Mix)", id = 2),
            own("Only On A Compilation", "2026-11-20", album = "Hits 2026", albumArtist = "Various Artists", id = 3),
            own("Ye / Hollywood Swinging", "2026-08-22", artist = "Kool & The Gang & Singer", id = 4),
            own("Coming Soon", "2027-03-01", id = 5),
            own("Older", "2020-01-01", id = 6)
        ), emptyList(), emptyList(), 7, "Singer", today = "2026-12-15")
        assertEquals(listOf("Real New", "Older"), page.latest.map { it.title })
        // Someone else's record with the artist on it is not theirs, and the mix is nobody's.
        assertEquals(listOf("Ye / Hollywood Swinging"), page.features.map { it.title })
        assertTrue(page.hits.none { it.title == "Update (Mixed)" })
    }

    @Test fun aPageNamedForAWholeCreditStillOwnsItsRecordsSongs() {
        val page = ArtistShelves.arrange(listOf(
            own("Solo", "2026-11-01", artist = "Singer", id = 1),
            own("Elsewhere", "2026-10-01", artist = "Kool & The Gang & Singer & Other", id = 2)
        ), emptyList(), emptyList(), 7, "Singer & Other", today = "2026-12-15")
        assertEquals(listOf("Solo"), page.hits.map { it.title })
    }

    @Test fun aSongOnACompilationIsDatedByItsRealRecord() {
        val page = ArtistShelves.arrange(listOf(
            own("Hit", "2026-11-20", album = "Soundtrack", albumArtist = "Various Artists", id = 1),
            own("Hit", "2026-11-19", album = "Hit - Single", id = 2)
        ), emptyList(), emptyList(), 7, "Singer", today = "2026-12-15")
        assertEquals("2026-11-19", page.latest.single().released)
        assertEquals("Hit - Single", page.latest.single().album)
    }

    @Test fun aSongIsDatedByItsSingleWhenTheAlbumCameLater() {
        val page = ArtistShelves.arrange(listOf(
            own("Change Your Mind (feat. Guest)", "2025-07-11", album = "Big Record", id = 1)
        ), emptyList(), listOf(
            OnlineAlbum(1, "Change Your Mind (feat. Guest) - Single", "Singer", "", "", "2025-07-08", 1),
            OnlineAlbum(2, "Big Record", "Singer", "", "", "2025-07-09", 16)
        ), 7, "Singer", today = "2026-12-15")
        assertEquals("2025-07-08", page.latest.single().released)
    }

    @Test fun aReleaseIsDatedWhenItFirstCameOut() {
        fun album(id: Long, title: String, date: String, songs: Int = 1) = OnlineAlbum(id, title, "Singer", "", "", date, songs)
        val page = ArtistShelves.arrange(emptyList(), emptyList(), listOf(
            album(1, "Duet - Single", "2026-08-07", 4), album(2, "Duet - Single", "2026-05-14"),
            album(3, "Duet (Instrumental) - Single", "2026-05-15"),
            album(4, "Big Record (Deluxe)", "2026-06-01", 20), album(5, "Big Record", "2025-07-09", 16),
            album(6, "Future Record", "2027-01-01", 12)
        ), 7, "Singer", today = "2026-12-15")
        // One entry per release, dated by its first edition and named by it; what is still to come is not shown.
        assertEquals(listOf(2L, 5L), page.albums.map { it.id })
        assertEquals(listOf("2026-05-14", "2025-07-09"), page.albums.map { it.released })
    }

    private fun cut(title: String, date: String, album: String, albumId: Long) =
        OnlineSong(albumId * 100 + title.length, title, "Singer", 7, album, "", "", "", "", date, albumId = albumId)

    private fun record(id: Long, title: String, date: String, songs: Int) =
        OnlineAlbum(id, title, "Singer", "", "", date, songs)

    @Test fun oldSongsPutOutAgainAreNeitherTheNewestReleaseNorLatestSongs() {
        val old = listOf(cut("Exodus", "1977-06-03", "Exodus", 1), cut("Jamming", "1977-06-03", "Exodus", 1))
        val tape = listOf(cut("Exodus (Live At The Odeon, 1976)", "2026-08-28", "Live At The Odeon", 2))
        val film = listOf(cut("Exodus", "1977-06-03", "Songs From The Film", 3), cut("Jamming", "2026-04-24", "Songs From The Film", 3))
        val remix = listOf(cut("Jamming (Salaam Remi Remix)", "2026-09-18", "Jamming (Salaam Remi Remix) - Single", 4))
        val records = listOf(record(1, "Exodus", "1977-06-03", 2), record(2, "Live At The Odeon", "2026-08-28", 18),
            record(3, "Songs From The Film", "2026-04-24", 14), record(4, "Jamming (Salaam Remi Remix) - Single", "2026-09-18", 1))
        val page = ArtistShelves.arrange(old + tape + film + remix, emptyList(), records, 7, "Singer",
            today = "2026-12-17", tracks = mapOf(1L to old, 3L to film))
        assertEquals("Exodus", page.newest!!.title)
        assertEquals(setOf("Exodus", "Jamming"), page.latest.map { it.title }.toSet())
        assertTrue(page.latest.all { it.released == "1977-06-03" })
        // They are still on the shelf.
        assertEquals(4, page.albums.size)
    }

    @Test fun aNewSingleStaysNewWithASpedUpCopyOrNoTrackList() {
        val love = listOf(cut("Love", "2025-07-10", "Love - Single", 5), cut("Love (Sped Up)", "2025-07-10", "Love - Single", 5))
        val records = listOf(record(5, "Love - Single", "2025-08-12", 2), record(6, "Bigger - Single", "2026-11-19", 1))
        val page = ArtistShelves.arrange(love, emptyList(), records, 7, "Singer", today = "2026-12-17",
            tracks = mapOf(5L to love, 6L to emptyList()))
        assertEquals("Bigger - Single", page.newest!!.title)
        assertEquals("Love", page.latest.first().title)
    }

    @Test fun anArtistWithNothingNewThisYearHasNoNewestAndNoLatest() {
        val page = ArtistShelves.arrange(listOf(
            own("Old Hit", "2019-05-01", id = 1),
            own("Bonus", "2026-03-01", album = "Legends (5 Year Anniversary Edition)", id = 2)
        ), emptyList(), listOf(record(1, "Old Record", "2019-05-01", 12),
            record(2, "Legends (5 Year Anniversary Edition)", "2026-03-01", 26)),
            7, "Singer", today = "2026-12-15", thisYear = "2026")
        assertTrue(page.latest.isEmpty())
        assertNull(page.newest)
        // They are still on the page, under the day they came out.
        assertEquals(2, page.albums.size)
        assertTrue(page.hits.any { it.title == "Old Hit" })
    }

    @Test fun anArtistWithMusicThisYearHasNewestAndLatest() {
        val page = ArtistShelves.arrange(listOf(
            own("Fresh", "2026-12-01", album = "Fresh - Single", id = 1), own("Old Hit", "2019-05-01", id = 2)
        ), emptyList(), listOf(record(1, "Fresh - Single", "2026-12-01", 1), record(2, "Old Record", "2019-05-01", 12)),
            7, "Singer", today = "2026-12-15", thisYear = "2026")
        assertEquals(listOf("Fresh"), page.latest.map { it.title })
        assertEquals("Fresh - Single", page.newest!!.title)
    }

    @Test fun oldSongsPutOutAgainThisYearAreNotNewWhenThereIsAYear() {
        val old = listOf(cut("Exodus", "1977-06-03", "Exodus", 1), cut("Jamming", "1977-06-03", "Exodus", 1))
        val tape = listOf(cut("Exodus (Live At The Odeon, 1976)", "2026-08-28", "Live At The Odeon", 2))
        val film = listOf(cut("Exodus", "1977-06-03", "Songs From The Film", 3), cut("Jamming", "2026-04-24", "Songs From The Film", 3))
        val remix = listOf(cut("Jamming (Salaam Remi Remix)", "2026-09-18", "Jamming (Salaam Remi Remix) - Single", 4))
        val records = listOf(record(1, "Exodus", "1977-06-03", 2), record(2, "Live At The Odeon", "2026-08-28", 18),
            record(3, "Songs From The Film", "2026-04-24", 14), record(4, "Jamming (Salaam Remi Remix) - Single", "2026-09-18", 1))
        val page = ArtistShelves.arrange(old + tape + film + remix, emptyList(), records, 7, "Singer",
            today = "2026-12-17", tracks = mapOf(1L to old, 3L to film), thisYear = "2026")
        assertNull(page.newest)
        assertTrue(page.latest.isEmpty())
    }

    @Test fun aNewerSingleBilledSecondIsTheNewestRelease() {
        val duet = OnlineAlbum(2, "Duet - Single", "Star & Singer", "", "", "2026-11-13", 1)
        val page = ArtistShelves.arrange(listOf(own("Solo", "2026-06-26", album = "Solo - Single", id = 1)), emptyList(),
            listOf(record(1, "Solo - Single", "2026-06-26", 1), duet), 7, "Singer", today = "2026-12-15", thisYear = "2026")
        assertEquals("Duet - Single", page.newest!!.title)
        assertEquals(listOf(2L), page.collabs.map { it.id })
    }

    @Test fun songsAddedByADeluxeEditionMakeItTheNewestRelease() {
        val page = ArtistShelves.arrange(listOf(cut("First", "2026-05-15", "Tape", 1), cut("Bonus", "2026-10-02", "Tape (Deluxe)", 2)),
            emptyList(), listOf(record(1, "Tape", "2026-05-15", 12), record(2, "Tape (Deluxe)", "2026-10-02", 16)),
            7, "Singer", today = "2026-12-15", thisYear = "2026")
        assertEquals(2L, page.newest!!.id)
        assertEquals("2026-10-02", page.newest!!.released)
    }

    @Test fun aNewSingleAppleLeavesOutOfTheRecordsIsStillTheNewestRelease() {
        val page = ArtistShelves.arrange(listOf(cut("Early", "2026-01-29", "Early - Single", 1), cut("Late", "2026-05-27", "Late - Single", 2)),
            emptyList(), listOf(record(1, "Early - Single", "2026-01-29", 1)), 7, "Singer", today = "2026-12-15", thisYear = "2026")
        assertEquals("Late - Single", page.newest!!.title)
    }

    @Test fun aCopyOnAnAnniversaryEditionIsLookedUpForItsRealDate() {
        val copy = own("The Way", "2025-07-11", album = "Legends Never Die (5 Year Anniversary Edition)")
        assertTrue(SongVersions.doubtful(copy, "Singer", setOf(5L), null))
        assertTrue(!SongVersions.doubtful(own("The Way", "2020-07-10"), "Singer", setOf(5L), null))
        assertTrue(Repackages.named("Legends Never Die (5 Year Anniversary Edition)"))
    }

    @Test fun aBoxOfOldTakesIsNotNew() {
        val tracks = listOf(cut("Beat It", "1982-11-29", "Thriller 40", 8), cut("Toy (Demo)", "2022-11-18", "Thriller 40", 8))
        assertTrue(Repackages.mostlyOld("2022-11-18", tracks, emptyMap()))
        // Singles sent ahead of a new album are part of it, not old songs.
        val album = listOf(cut("Lead", "2023-12-16", "Album", 9), cut("Fresh", "2024-11-29", "Album", 9))
        assertTrue(!Repackages.mostlyOld("2024-11-29", album, emptyMap()))
        assertTrue(Repackages.altered("Opalite (Track by Track)"))
        assertTrue(!Repackages.altered("Live Your Life"))
    }

    @Test fun aSongIsDatedByItsSingleWhenAppleDatesTheTrackWeeksEarlier() {
        val song = cut("We Don't Get Along", "2026-02-13", "We Don't Get Along - Single", 10)
        val page = ArtistShelves.arrange(listOf(song), emptyList(),
            listOf(record(10, "We Don't Get Along - Single", "2026-03-05", 1)), 7, "Singer", today = "2026-12-17")
        assertEquals("2026-03-05", page.latest.single().released)
    }

    private fun stored(id: Long, title: String) =
        OnlineSong(id, title, "Singer", 7, "Record", "", "", "", "", "2025-01-01", albumId = 1)

    @Test fun songsOnlyTheWiderStoreHasStillShowInASearchInItsRankedPlace() {
        val home = listOf(stored(2, "Home Only"), stored(3, "Both"))
        val wider = listOf(stored(1, "Abroad"), stored(3, "Both"), stored(4, "Also Abroad"))
        assertEquals(listOf(1L, 3L, 4L, 2L), StoreMerge.songs(home, wider).map { it.id })
        // A song both stores have is the listener's own store's copy.
        val own = stored(3, "Both").copy(released = "2024-06-01")
        assertEquals("2024-06-01", StoreMerge.songs(listOf(own), wider).first { it.id == 3L }.released)
    }

    @Test fun aSearchWithNothingFromTheWiderStoreIsUnchanged() {
        val home = listOf(stored(2, "Home Only"), stored(3, "Both"))
        assertEquals(home, StoreMerge.songs(home, emptyList()))
    }

    @Test fun aSongOnDeezerAndNotOnAppleIsFoundByTheWordsTyped() {
        val body = """{"data":[
            {"id":4222858602,"title":"Sikiwa","type":"track","preview":"https://cdn.example/p.mp3","artist":{"name":"Fik Fameica"},
             "album":{"title":"Sikiwa","cover_medium":"https://cdn.example/c.jpg"}},
            {"id":5,"title":"Babydoll","type":"track","preview":"","artist":{"name":"Dominic Fike"},"album":{"title":"Sunburn"}}]}"""
        val deezer = DeezerSongs.songs(body)
        assertEquals(2, deezer.size)
        assertEquals(-4222858602L, deezer[0].id)
        assertEquals(0L, deezer[0].artistId)
        assertEquals("https://cdn.example/p.mp3", deezer[0].previewUrl)
        val apple = listOf(stored(1, "Marry Me"))
        // Only the song with every typed word comes in, and ahead of Apple's loose matches; "by" is not a word of the song.
        assertEquals(listOf("Sikiwa", "Marry Me"), DeezerSongs.place(apple, deezer, listOf("sikiwa by fik fameica")).map { it.title })
        assertEquals(listOf("Sikiwa", "Marry Me"), DeezerSongs.place(apple, deezer, listOf("sikiwa")).map { it.title })
    }

    @Test fun aSongAppleAlreadyHasIsNotAddedFromDeezer() {
        val deezer = listOf(OnlineSong(-9, "Sikiwa", "Fik Fameica", 0, "Sikiwa", "", "", "", "", ""))
        val apple = listOf(OnlineSong(1, "Sikiwa", "Fik Fameica", 7, "Sikiwa - Single", "", "", "", "", "2026-01-01"))
        assertEquals(apple, DeezerSongs.place(apple, deezer, listOf("sikiwa")))
        assertEquals(apple, DeezerSongs.place(apple, emptyList(), listOf("sikiwa")))
    }

    // ---- A search shows what answers the words typed, not everything that looks a little like it ----

    private fun heard(title: String, artist: String = "Singer", album: String = "Record", id: Long = 1) =
        OnlineSong(id, title, artist, 7, album, "", "", "", "", "2025-01-01")

    private fun appleTrack(id: Long, title: String, artist: String, album: String = "Record", artistId: Long = 50) = """
        {"wrapperType":"track","kind":"song","trackId":$id,"trackName":"$title","artistName":"$artist","artistId":$artistId,
         "collectionName":"$album","primaryGenreName":"Pop","releaseDate":"2026-01-01T12:00:00Z",
         "artworkUrl100":"https://a.example/x/100x100bb.jpg","previewUrl":"https://a.example/p.m4a","trackViewUrl":"https://music.apple.com/t"}
    """

    @Test fun songsThatHaveNothingToDoWithTheWordsTypedAreLeftOut() {
        val found = listOf(heard("Marry Me", "Dominic Fike"), heard("Sikiwa", "Fik Fameica"), heard("Sikiwa (Remix)", "Fik Fameica"),
            heard("Gutujja", "Rema", "Sikiwa Riddim"), heard("Babydoll", "Dominic Fike"))
        assertEquals(listOf("Sikiwa", "Sikiwa (Remix)", "Gutujja"), SongRelevance.arrange("sikiwa", null, found).map { it.title })
    }

    @Test fun aSearchForAnArtistKeepsTheirSongsAndTitlesNamedLikeThem() {
        val found = listOf(heard("Last Last", "Burna Boy"), heard("Boy Burna Blues", "Someone"), heard("Calm Down", "Rema"),
            heard("Ye", "Burna Boy & Ed Sheeran"), heard("Burna Boy", "Tribute Band"))
        assertEquals(listOf("Burna Boy", "Boy Burna Blues", "Last Last", "Ye"),
            SongRelevance.arrange("burna boy", null, found).map { it.title })
    }

    @Test fun aSlipOfSpellingFindsASongOnlyWhenNothingMatchesProperly() {
        assertEquals(listOf("Sikwa"), SongRelevance.arrange("sikiwa", null, listOf(heard("Sikwa", "Someone"), heard("Marry Me"))).map { it.title })
        val both = listOf(heard("Sikwa", "Someone"), heard("Sikiwa", "Fik Fameica"))
        assertEquals(listOf("Sikiwa"), SongRelevance.arrange("sikiwa", null, both).map { it.title })
    }

    @Test fun wordsThatOnlyDescribeASearchDoNotHideTheSong() {
        val found = listOf(heard("Sikiwa", "Fik Fameica"), heard("Other", "Fik Fameica"))
        assertEquals(listOf("Sikiwa"), SongRelevance.arrange("sikiwa lyrics mp3", null, found).map { it.title })
        assertEquals(listOf("Sikiwa"), SongRelevance.arrange("sikiwa by fik fameica", null, found).map { it.title })
        assertEquals(listOf("sikiwa"), SongRelevance.typedWords("Sikiwa official audio"))
    }

    @Test fun oneWordTooManyOfThreeOrMoreIsForgivenOnlyForWhatWasTyped() {
        val found = listOf(heard("Calm Down", "Rema"), heard("Calm Down", "Someone Else"))
        assertEquals(listOf("Rema"), SongRelevance.arrange("calm down rema remix", null, found).map { it.artist })
        // A guess at what was meant never gets that allowance.
        assertTrue(SongRelevance.arrange("zzz", "calm down rema remix", found).isEmpty())
    }

    @Test fun aSearchShowsNoArtistThatIsNotNamedLikeIt() {
        val found = listOf(listed("Sidhu Moose Wala", 1), listed("Zlatan", 2))
        assertTrue(ArtistResults.answering(listOf("sikiwa", "Sikiwa Fik Fameica"), found).isEmpty())
        val named = listOf(listed("Bentley Boy Burna", 2), listed("Burna Boy", 3), listed("City Boy", 4))
        assertEquals(listOf("Burna Boy", "Bentley Boy Burna"), ArtistResults.answering(listOf("burna boy"), named).map { it.name })
        // A slip of spelling still finds the artist.
        assertEquals(listOf("Wizkid"), ArtistResults.answering(listOf("wizkd"), listOf(listed("Wizkid", 1), listed("Zlatan", 2))).map { it.name })
    }

    @Test fun searchingForASongShowsTheSongAndNeitherUnrelatedArtistsNorUnrelatedSongs() {
        val deezerBody = """{"data":[{"id":4222858602,"title":"Sikiwa","type":"track","preview":"https://cdn.example/p.mp3",
            "artist":{"name":"Fik Fameica"},"album":{"title":"Sikiwa","cover_medium":"https://cdn.example/c.jpg"}}]}"""
        val music = searchMusic(
            listOf(itunesArtist(1, "Sidhu Moose Wala"), itunesArtist(2, "Zlatan")),
            listOf(appleTrack(11, "Marry Me", "Dominic Fike"), appleTrack(12, "Babydoll", "Dominic Fike")),
            { HttpResult(200, deezerBody) })
        val found = music.search("ug", "sikiwa").value!!
        assertTrue(found.artists.isEmpty())
        assertEquals(listOf("Sikiwa"), found.songs.map { it.title })
    }
}
