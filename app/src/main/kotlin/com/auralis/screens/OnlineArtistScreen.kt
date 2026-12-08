package com.auralis

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** One artist on the internet: new release, latest songs, greatest hits, albums and the rest. */
internal class OnlineArtistScreen(app: MainActivity, private var artistId: Long, private val name: String) : Screen(app) {
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private val rows = ArrayList<OnlineRow>()
    private var wanted = 0
    private var allLatest = false

    private fun country(): String = app.prefs.chartCountry.ifEmpty { Online.detectedCountry(app) }

    override fun create(): View = app.column {
        add(app.row {
            setPadding(dp(8), dp(8), dp(12), 0)
            add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            add(app.text(name, 18f, Theme.c.text, 760, 1), 0, WRAP, 1f, left = 4)
            add(app.iconButton(R.drawable.ic_refresh, "Refresh", Theme.c.muted, 42, 20) { load(true) }, dp(42), dp(42))
        })
        body = app.column { setPadding(0, 0, 0, dp(18)) }
        scroll = app.scroller(body)
        add(scroll, MATCH, 0, 1f)
        load(false)
    }

    private fun load(force: Boolean) {
        val request = ++wanted
        val code = country()
        val known = artistId
        rows.clear()
        body.removeAllViews()
        body.add(app.loadingShapes(true))
        Online.load(app, { music ->
            // Songs from a chart or the library may only carry the artist's name.
            var id = known
            var problem: OnlineProblem? = null
            if (id <= 0L) {
                val found = music.searchArtists(code, name)
                id = ArtistShelves.match(name, found.value.orEmpty())?.id ?: 0L
                problem = found.problem
            }
            if (id <= 0L) id to Loaded<ArtistPage>(null, problem ?: OnlineProblem.UNAVAILABLE, false, code)
            else id to music.artist(code, id, force)
        }) { (id, result) ->
            if (request != wanted) return@load
            artistId = id
            render(result)
        }
    }

    private fun render(result: Loaded<ArtistPage>) {
        rows.clear()
        body.removeAllViews()
        val page = result.value
        if (page == null || page.isEmpty) {
            body.add(app.problemState(result.problem) { load(true) })
            return
        }
        val songs = page.hits + page.latest
        val newest = page.albums.firstOrNull()
        val picture = page.hits.firstOrNull()?.artUrl ?: newest?.artUrl.orEmpty()
        val genre = songs.firstOrNull()?.genre.orEmpty()
        val top = page.hits.firstOrNull()
        val buttons = ArrayList<View>()
        if (top != null) buttons.add(app.glassButton("Top song", R.drawable.ic_play, true) { app.playOnline(top) })
        buttons.add(app.glassButton("YouTube", R.drawable.ic_search, false) { app.findOnYouTube(name) })
        body.add(app.heroCard(picture, name, genre.ifEmpty { "ARTIST" }.uppercase(), name,
            if (result.stale) "Saved copy · no connection" else "Latest songs and greatest hits", 280, buttons) {
            if (top != null) app.playOnline(top)
        }, MATCH, app.dp(280), left = 20, right = 20, top = 8)

        if (newest != null) {
            body.add(app.sectionTitle("Newest release"))
            val art = ImageView(app).apply { roundCorners(12) }
            RemoteArt.bind(art, newest.artUrl, newest.title, app.dp(56))
            body.add(app.groupRow(art, newest.title, albumLine(newest)) { openAlbum(newest) })
        }
        // A short list at first, so the greatest hits are not pushed far down.
        if (page.latest.isNotEmpty()) {
            val shown = if (allLatest) page.latest else page.latest.take(4)
            body.add(app.sectionTitle("Latest songs",
                if (page.latest.size > 4) (if (allLatest) "Show less" else "Show more") else null) {
                allLatest = !allLatest
                val at = scroll.scrollY
                render(result)
                scroll.post { scroll.scrollTo(0, at) }
            })
            shown.forEach { addRow(it, null) }
        }
        if (page.hits.isNotEmpty()) {
            body.add(app.sectionTitle("Greatest hits"))
            page.hits.forEachIndexed { i, song -> addRow(song, i + 1) }
        }
        if (page.albums.size > 1) {
            body.add(app.sectionTitle("Albums and singles"))
            body.add(app.strip(20, 14, page.albums.take(30).map { album ->
                app.onlineCard(album.artUrl, album.title, album.released.take(4), 128) { openAlbum(album) }
            }))
        }
        if (page.more.isNotEmpty()) {
            body.add(app.sectionTitle("More songs"))
            page.more.forEach { addRow(it, null) }
        }
        body.add(app.onlineCredit())
    }

    private fun addRow(song: OnlineSong, rank: Int?) {
        val row = OnlineRow(app, song, rank, fromArtist = true)
        rows.add(row)
        body.add(row.view)
    }

    private fun albumLine(album: OnlineAlbum): String = listOf(album.released.take(4),
        if (album.songs > 0) songCount(album.songs) else "").filter { it.isNotEmpty() }.joinToString(" · ")

    private fun openAlbum(album: OnlineAlbum) {
        val code = country()
        app.sheets.show { close ->
            add(app.text(album.title, 18f, Theme.c.text, 760, 2), left = 22, right = 22)
            add(app.text(albumLine(album), 13f, Theme.c.muted, 500, 1), left = 22, right = 22, top = 5, bottom = 8)
            val list = app.column { add(app.loadingShapes(false)) }
            add(list)
            if (album.storeUrl.isNotEmpty()) add(app.pillButton("Get it on Apple Music / iTunes", R.drawable.ic_note, false) {
                close()
                app.openWeb(album.storeUrl)
            }, MATCH, app.dp(48), left = 20, right = 20, top = 10)
            Online.load(app, { it.albumSongs(code, album.id) }) { result ->
                list.removeAllViews()
                val tracks = result.value
                if (tracks.isNullOrEmpty()) list.add(app.problemState(result.problem) { close(); openAlbum(album) })
                else tracks.forEachIndexed { i, song ->
                    val row = OnlineRow(app, song, i + 1, fromArtist = true)
                    rows.add(row)
                    list.add(row.view)
                }
            }
        }
    }

    override fun previewChanged() {
        rows.forEach { it.update() }
    }
}
