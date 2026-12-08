package com.auralis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineMusicTest {
    private class MemoryCache : PageCache {
        val pages = HashMap<String, Pair<String, Long>>()
        var time = 1_000L
        override fun read(key: String) = pages[key]
        override fun write(key: String, body: String) { pages[key] = body to time }
    }

    private fun entry(title: String, artist: String, artistLink: String = "https://music.apple.com/ug/artist/x/123456?uo=2") = """
        {"im:name":{"label":"$title"},
         "im:image":[{"label":"https://a.example/x/55x55bb.png"},{"label":"https://a.example/x/170x170bb.png"}],
         "im:collection":{"im:name":{"label":"The Album"}},
         "im:artist":{"label":"$artist","attributes":{"href":"$artistLink"}},
         "id":{"label":"https://music.apple.com/ug/album/y/99?i=100","attributes":{"im:id":"100"}},
         "link":[{"attributes":{"rel":"alternate","href":"https://music.apple.com/ug/album/y/99?i=100"}},
                 {"attributes":{"rel":"enclosure","im:assetType":"preview","href":"https://a.example/p.m4a"}}],
         "category":{"attributes":{"label":"African"}},
         "im:releaseDate":{"label":"2026-11-20T00:00:00-07:00"}}
    """

    private fun feed(vararg entries: String) = """{"feed":{"entry":[${entries.joinToString(",")}]}}"""

    private fun song(title: String, date: String, artistId: Long = 7) = """
        {"wrapperType":"track","kind":"song","trackId":1,"trackName":"$title","artistName":"Singer","artistId":$artistId,
         "releaseDate":"${date}T12:00:00Z","artworkUrl100":"https://a.example/x/100x100bb.jpg",
         "previewUrl":"https://a.example/p.m4a","trackViewUrl":"https://music.apple.com/t"}
    """

    private fun results(vararg items: String) = """{"resultCount":${items.size},"results":[${items.joinToString(",")}]}"""

    @Test fun readsAChartBestFirst() {
        val songs = ItunesParser.chart(feed(entry("First", "A"), entry("Second", "B", "")))!!
        assertEquals(listOf("First", "Second"), songs.map { it.title })
        val top = songs[0]
        assertEquals(123456L, top.artistId)
        assertEquals(100L, top.id)
        assertEquals("https://a.example/p.m4a", top.previewUrl)
        assertEquals("https://a.example/x/170x170bb.png", top.artUrl)
        assertEquals("2026-11-20", top.released)
        assertEquals("African", top.genre)
        assertEquals(0L, songs[1].artistId)
    }

    @Test fun readsAChartWithOneSongOrNone() {
        assertEquals(1, ItunesParser.chart("""{"feed":{"entry":${entry("Only", "A")}}}""")!!.size)
        assertTrue(ItunesParser.chart("""{"feed":{}}""")!!.isEmpty())
        assertNull(ItunesParser.chart("<html>error</html>"))
    }

    @Test fun chartAsksForTheCountryAndGenre() {
        val asked = ArrayList<String>()
        val music = OnlineMusic(HttpFetcher { asked.add(it); HttpResult(200, feed(entry("S", "A"))) }, MemoryCache(), { 1_000L })
        music.chart("ug", 1203)
        music.chart("ke", 0)
        assertEquals("https://itunes.apple.com/ug/rss/topsongs/limit=50/genre=1203/json", asked[0])
        assertEquals("https://itunes.apple.com/ke/rss/topsongs/limit=50/json", asked[1])
    }

    @Test fun aSavedChartIsReusedAndShownWhenOffline() {
        var online = true
        var calls = 0
        val cache = MemoryCache()
        var time = 1_000L
        val music = OnlineMusic(HttpFetcher {
            calls++
            if (online) HttpResult(200, feed(entry("S", "A"))) else HttpResult(-1, "")
        }, cache, { time })
        music.chart("ug", 0)
        music.chart("ug", 0)
        assertEquals(1, calls)
        online = false
        time += 24L * 60 * 60 * 1000
        val old = music.chart("ug", 0)
        assertTrue(old.stale)
        assertEquals(1, old.value!!.size)
        val none = music.chart("tz", 0)
        assertNull(none.value)
        assertEquals(OnlineProblem.OFFLINE, none.problem)
    }

    @Test fun aCountryWithoutAStoreGetsTheUsChart() {
        val music = OnlineMusic(HttpFetcher {
            if ("/us/" in it) HttpResult(200, feed(entry("Worldwide", "A"))) else HttpResult(400, "")
        }, MemoryCache(), { 1_000L })
        val chart = music.chart("so", 0)
        assertEquals("us", chart.country)
        assertEquals("Worldwide", chart.value!![0].title)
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

    @Test fun genresSuitTheCountry() {
        assertEquals(listOf("Top hits", "African"), ChartGenres.forCountry("ug").take(2).map { it.name })
        assertEquals("Latin", ChartGenres.forCountry("mx")[1].name)
        assertEquals("K-Pop", ChartGenres.forCountry("kr")[1].name)
        assertEquals("Pop", ChartGenres.forCountry("us")[1].name)
        val all = ChartGenres.forCountry("ug")
        assertEquals(all.size, all.map { it.id }.distinct().size)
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
