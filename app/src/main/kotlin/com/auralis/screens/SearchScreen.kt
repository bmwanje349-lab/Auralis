package com.auralis

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import java.text.Normalizer

internal class SearchScreen(app: MainActivity) : Screen(app) {
    private lateinit var field: EditText
    private lateinit var results: LinearLayout
    private lateinit var clear: ImageView
    private val handler = Handler(Looper.getMainLooper())
    private val run = Runnable { render() }
    private var songLimit = 30
    private var shownRows = ArrayList<Pair<TrackRow, MusicTrack>>()
    private var index: List<Pair<MusicTrack, String>> = emptyList()
    private var indexed: LibraryData? = null

    override fun create(): View = app.column {
        add(app.text("Search", 30f, Theme.c.text, 760), left = 20, top = 22)
        field = app.inputField("Songs, artists, albums", "", InputType.TYPE_CLASS_TEXT).apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(4), dp(14), dp(4), dp(14))
        }
        clear = app.iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
        clear.visibility = View.INVISIBLE
        add(app.row {
            background = context.box(Theme.c.surface, 18, Theme.c.line)
            setPadding(dp(16), 0, dp(6), 0)
            add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
            add(field, 0, WRAP, 1f)
            add(clear, dp(40), dp(40))
        }, left = 20, right = 20, top = 14, bottom = 6)
        results = app.column { setPadding(0, 0, 0, dp(18)) }
        add(app.scroller(results), MATCH, 0, 1f)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                songLimit = 30
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                handler.removeCallbacks(run)
                handler.postDelayed(run, 140)
            }
        })
        field.setOnEditorActionListener { _, _, _ -> remember(); app.sheets.hideKeyboard(field); true }
        render()
    }

    private fun remember() {
        val q = field.text.toString().trim()
        if (q.length < 2) return
        app.prefs.searches = listOf(q) + app.prefs.searches.filter { !it.equals(q, true) }
    }

    private fun fold(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    override fun refresh() {
        if (::results.isInitialized) render()
    }

    private fun render() {
        val data = Library.data
        if (indexed !== data) {
            indexed = data
            index = data.tracks.map { it to fold("${it.title}\n${it.artist}\n${it.album}") }
        }
        results.removeAllViews()
        shownRows.clear()
        val query = fold(field.text.toString().trim())
        if (query.isEmpty()) {
            renderStart(data)
            return
        }
        val words = query.split(Regex("\\s+"))
        fun hit(text: String) = words.all { it in text }
        val songs = index.filter { hit(it.second) }.map { it.first }
            .sortedBy { if (fold(it.title).startsWith(words[0])) 0 else 1 }
        val albums = data.albums.filter { hit(fold("${it.name} ${it.subtitle}")) }.take(20)
        val artists = data.artists.filter { hit(fold(it.name)) }.take(20)
        val lists = app.playlists.playlists().filter { hit(fold(it)) }
        val typed = field.text.toString().trim()
        if (songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && lists.isEmpty()) {
            results.add(app.emptyState(R.drawable.ic_search, "Not on your phone", "Look for “$typed” on the internet instead.",
                "Search online") { remember(); app.openMusic(typed) })
            return
        }
        results.add(app.groupRow(app.iconTile(R.drawable.ic_search, Theme.c.accent, Theme.c.accent2, 14, 16),
            "Search online", "Latest songs and hits for “$typed”") { remember(); app.openMusic(typed) })
        if (artists.isNotEmpty()) {
            results.add(app.sectionTitle("Artists"))
            results.add(app.strip(20, 14, artists.map { g ->
                app.coverCard(g.cover, g.name, "", 96, round = true) { remember(); app.openGroup(g, GroupKind.ARTIST) }
            }))
        }
        if (albums.isNotEmpty()) {
            results.add(app.sectionTitle("Albums"))
            results.add(app.strip(20, 14, albums.map { g ->
                app.coverCard(g.cover, g.name, g.subtitle, 120) { remember(); app.openGroup(g, GroupKind.ALBUM) }
            }))
        }
        if (lists.isNotEmpty()) {
            results.add(app.sectionTitle("Playlists"))
            lists.forEach { name ->
                results.add(app.groupRow(app.iconTile(R.drawable.ic_queue, Theme.c.raised, Theme.c.raised, 14, 16)
                    .apply { tint(Theme.c.accent) }, name, songCount(app.playlists.trackIds(name).size)) { app.openPlaylist(name) })
            }
        }
        if (songs.isNotEmpty()) {
            results.add(app.sectionTitle("Songs · ${songs.size}", "Play all") { remember(); app.play(songs, 0, false) })
            songs.take(songLimit).forEachIndexed { i, track ->
                val row = TrackRow(app)
                val current = app.currentUri() == track.uri
                row.bind(track, current, current && app.isPlaying())
                row.pressable(null, 0) { remember(); app.sheets.hideKeyboard(field); app.play(songs, i) }
                row.setOnLongClickListener { app.trackMenu(track); true }
                row.more.setOnClickListener { app.trackMenu(track) }
                results.add(row)
                shownRows.add(row to track)
            }
            if (songs.size > songLimit) results.add(app.pillButton("Show more", null, false) { songLimit += 60; render() },
                MATCH, app.dp(48), left = 20, right = 20, top = 10)
        }
    }

    /** The way into the online Music page: what is popular where the listener is. */
    private fun musicCard(): View = android.widget.FrameLayout(app).apply {
        val code = app.prefs.chartCountry.ifEmpty { Online.detectedCountry(app) }
        roundCorners(24)
        background = app.accentFill(24)
        addView(View(app).apply { background = PlaceholderCover("Music", false); alpha = 0.35f },
            android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
        addView(app.row {
            setPadding(dp(20), dp(18), dp(18), dp(18))
            add(app.column {
                add(app.text("Music", 26f, 0xFFFFFFFF.toInt(), 780, 1))
                add(app.text("${ChartCountry.flag(code)} Top songs in ${Online.countryName(code)}", 13.5f,
                    0xFFFFFFFF.toInt(), 700, 2), top = 8)
                add(app.text("Charts by genre · Find any artist", 12f, 0xDDFFFFFF.toInt(), 550, 1), top = 5)
            }, 0, WRAP, 1f, right = 12)
            add(app.icon(R.drawable.ic_chart, 0xFFFFFFFF.toInt()).apply {
                background = app.box(0x40FFFFFF, 30)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }, dp(60), dp(60))
        }, android.widget.FrameLayout.LayoutParams(MATCH, WRAP))
        contentDescription = "Music"
        setOnClickListener { app.openMusic() }
    }

    private fun renderStart(data: LibraryData) {
        results.add(musicCard(), left = 20, right = 20, top = 10)
        val recent = app.prefs.searches
        if (recent.isNotEmpty()) {
            results.add(app.sectionTitle("Recent searches", "Clear") { app.prefs.searches = emptyList(); render() })
            results.add(app.strip(20, 8, recent.map { q -> app.chip(q, false) { field.setText(q); field.setSelection(q.length) } }))
        }
        val genres = data.genres.filter { !it.name.equals("Music", true) }.sortedByDescending { it.tracks.size }.take(10)
        val browse: List<Pair<String, () -> Unit>> = if (genres.isNotEmpty())
            genres.map { g -> g.name to { app.openGroup(g, GroupKind.GENRE) } }
        else data.artists.filter { !it.name.equals("Music", true) }.sortedByDescending { it.tracks.size }.take(10).map { g -> g.name to { app.openGroup(g, GroupKind.ARTIST) } }
        if (browse.isEmpty()) {
            results.add(app.emptyState(R.drawable.ic_search, "Search your music", "Find any song, artist, album or playlist."))
            return
        }
        results.add(app.sectionTitle(if (genres.isNotEmpty()) "Browse genres" else "Browse artists"))
        browse.chunked(2).forEach { pair ->
            results.add(app.row {
                pair.forEachIndexed { i, (name, open) ->
                    add(browseTile(name, open), 0, dp(92), 1f, left = if (i == 0) 0 else 5, right = if (i == 0) 5 else 0)
                }
                if (pair.size == 1) add(View(context), 0, 1, 1f, left = 5)
            }, left = 20, right = 20, bottom = 10)
        }
    }

    private fun browseTile(name: String, open: () -> Unit): View = android.widget.FrameLayout(app).apply {
        roundCorners(18)
        addView(View(app).apply { background = PlaceholderCover(name, false) }, android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
        addView(app.text(name, 15f, 0xFFFFFFFF.toInt(), 760, 2).apply { setPadding(dp(14), dp(12), dp(14), dp(12)) },
            android.widget.FrameLayout.LayoutParams(MATCH, WRAP, android.view.Gravity.BOTTOM))
        setOnClickListener { open() }
    }

    override fun playbackChanged() {
        shownRows.forEach { (row, track) ->
            val current = app.currentUri() == track.uri
            row.bind(track, current, current && app.isPlaying())
        }
    }
}
