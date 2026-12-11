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

    private fun song(title: String, date: String, artistId: Long = 7) = """
        {"wrapperType":"track","kind":"song","trackId":1,"trackName":"$title","artistName":"Singer","artistId":$artistId,
         "releaseDate":"${date}T12:00:00Z","artworkUrl100":"https://a.example/x/100x100bb.jpg",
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
        val popular = results("""{"wrapperType":"artist","artistId":7,"artistName":"Singer"}""",
            song("Big Hit", "2019-01-01"), song("Other Hit", "2021-05-05"), song("Big Hit (Remastered)", "2024-01-01"))
        val recent = results(song("Brand New", "2026-12-01"))
        val albums = results(
            """{"wrapperType":"collection","collectionId":1,"collectionName":"Old","releaseDate":"2019-01-01T00:00:00Z"}""",
            """{"wrapperType":"collection","collectionId":2,"collectionName":"New","releaseDate":"2026-12-01T00:00:00Z"}""")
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
}
