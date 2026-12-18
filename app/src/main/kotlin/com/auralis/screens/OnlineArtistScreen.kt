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
    private lateinit var spin: Spin
    /** Whether the artist is on the page, which a failed refresh must leave alone. */
    private var filled = false

    private fun country(): String = app.prefs.chartCountry.ifEmpty { Online.detectedCountry(app) }

    override fun create(): View = app.column {
        add(app.row {
            setPadding(dp(8), dp(8), dp(12), 0)
            add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            add(app.text(name, 18f, Theme.c.text, 760, 1), 0, WRAP, 1f, left = 4)
            val arrow = app.iconButton(R.drawable.ic_refresh, "Refresh", Theme.c.muted, 42, 20) { refreshPage() }
            spin = Spin(arrow)
            add(arrow, dp(42), dp(42))
        })
        body = app.column { setPadding(0, 0, 0, dp(18)) }
        scroll = app.scroller(body)
        add(scroll, MATCH, 0, 1f)
        load()
    }

    private fun load() {
        val request = ++wanted
        rows.clear()
        filled = false
        body.removeAllViews()
        body.add(app.loadingCircle(), MATCH, app.dp(280))
        fetch(false, { render(Loaded(null, OnlineProblem.UNAVAILABLE, false, country())) }) { result ->
            if (request == wanted) render(result)
        }
    }

    /** The refresh arrow: it turns while asking, and the page stays until there is something new. */
    private fun refreshPage() {
        if (!spin.start()) return
        if (Online.isOffline(app)) {
            spin.finish { app.toast(Online.OFFLINE_MESSAGE) }
            return
        }
        val request = wanted
        val failed = { spin.finish { app.toast(Online.problemMessage(OnlineProblem.UNAVAILABLE)) } }
        fetch(true, failed) { result ->
            spin.finish {
                if (request != wanted) return@finish
                result.failure?.let { app.toast(Online.problemMessage(it)) }
                if (!filled || (result.value != null && result.failure == null)) {
                    val at = scroll.scrollY
                    render(result)
                    scroll.post { scroll.scrollTo(0, at) }
                }
            }
        }
    }

    private fun fetch(force: Boolean, failed: () -> Unit, done: (Loaded<ArtistPage>) -> Unit) {
        val code = country()
        val known = artistId
        Online.load(app, { music ->
            // Songs from a chart or the library may only carry the artist's name.
            var id = known
            var problem: OnlineProblem? = null
            if (id <= 0L) {
                // The record with songs of its own, not just whichever artist Apple lists first.
                val found = music.findArtist(code, name)
                id = found.value?.id ?: 0L
                problem = found.problem
            }
            if (id <= 0L) id to Loaded<ArtistPage>(null, problem ?: OnlineProblem.UNAVAILABLE, false, code)
            else id to music.artist(code, id, force, name)
        }, failed) { (id, result) ->
            artistId = id
            done(result)
        }
    }

    private fun render(result: Loaded<ArtistPage>) {
        rows.clear()
        body.removeAllViews()
        val page = result.value
        filled = page != null && !page.isEmpty
        if (page == null || page.isEmpty) {
            body.add(app.problemState(result.problem) { refreshPage() })
            return
        }
        val songs = page.hits + page.latest
        val newest = page.newest
        // Only songs the artist recorded may stand for them: a song that just features them wears someone else's cover and genre.
        val mine = songs.filter { it.artistId == artistId }
        val picture = page.picture.ifEmpty { mine.firstOrNull { it.artUrl.isNotEmpty() }?.artUrl ?: newest?.artUrl.orEmpty() }
        val genre = page.genre.ifEmpty { mine.firstOrNull { it.genre.isNotEmpty() }?.genre.orEmpty() }
        val top = page.hits.firstOrNull()
        val title = page.name.ifEmpty { name }
        val buttons = ArrayList<View>()
        if (top != null) buttons.add(app.glassButton("Top song", R.drawable.ic_play, true) { app.playOnline(top) })
        buttons.add(app.glassButton("YouTube", R.drawable.ic_search, false) { app.findOnYouTube(title) })
        body.add(app.heroCard(picture, title, genre.ifEmpty { "ARTIST" }.uppercase(), title,
            if (result.stale) "Saved copy · no connection" else if (page.latest.isEmpty()) "Greatest hits" else "Latest songs and greatest hits", 280, buttons) {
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
            // The day each came out is shown in full, so a wrong date is noticed at once.
            shown.forEach { addRow(it, null, exactDate = true) }
        }
        if (page.hits.isNotEmpty()) {
            body.add(app.sectionTitle("Greatest hits"))
            page.hits.forEachIndexed { i, song -> addRow(song, i + 1) }
        }
        val (singles, full) = page.albums.partition { ArtistShelves.isSingle(it) }
        for ((heading, releases) in listOf("Albums" to full, "Singles and EPs" to singles, "Collaborations" to page.collabs)) {
            if (releases.isEmpty()) continue
            body.add(app.sectionTitle(heading))
            // Singles are many and short-lived on a shelf; a cut at 30 hid half of a busy artist's own.
            body.add(app.strip(20, 14, releases.take(if (heading == "Albums") 30 else 60).map { album ->
                val line = if (heading == "Collaborations") album.artist else album.released.take(4)
                app.onlineCard(album.artUrl, album.title, line, 128) { openAlbum(album) }
            }))
        }
        if (page.more.isNotEmpty()) {
            body.add(app.sectionTitle("More songs"))
            page.more.forEach { addRow(it, null) }
        }
        if (page.features.isNotEmpty()) {
            body.add(app.sectionTitle("Appears on"))
            // These are other artists' songs, so each row says whose.
            page.features.forEach { addRow(it, null, fromArtist = false) }
        }
        body.add(app.onlineCredit())
    }

    private fun addRow(song: OnlineSong, rank: Int?, fromArtist: Boolean = true, exactDate: Boolean = false) {
        val row = OnlineRow(app, song, rank, fromArtist, exactDate)
        rows.add(row)
        body.add(row.view)
    }

    private fun albumLine(album: OnlineAlbum): String = listOf(releaseDate(album.released),
        if (album.songs > 0) songCount(album.songs) else "").filter { it.isNotEmpty() }.joinToString(" · ")

    private fun openAlbum(album: OnlineAlbum) {
        val code = country()
        app.sheets.show { close ->
            add(app.text(album.title, 18f, Theme.c.text, 760, 2), left = 22, right = 22)
            add(app.text(albumLine(album), 13f, Theme.c.muted, 500, 1), left = 22, right = 22, top = 5, bottom = 8)
            val list = app.column { add(app.loadingCircle(), MATCH, app.dp(160)) }
            add(list)
            if (album.storeUrl.isNotEmpty()) add(app.pillButton("Get it on Apple Music / iTunes", R.drawable.ic_note, false) {
                close()
                app.openWeb(album.storeUrl)
            }, MATCH, app.dp(48), left = 20, right = 20, top = 10)
            Online.load(app, { it.albumSongs(code, album.id) }) { result ->
                list.removeAllViews()
                val tracks = result.value
                if (tracks.isNullOrEmpty()) list.add(app.problemState(result.problem) {
                    if (Online.isOffline(app)) app.toast(Online.OFFLINE_MESSAGE)
                    else {
                        close()
                        openAlbum(album)
                    }
                })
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
