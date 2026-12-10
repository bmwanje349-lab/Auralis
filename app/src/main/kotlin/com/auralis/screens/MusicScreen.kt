package com.auralis

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The Discover tab, also opened to search online: what is most popular where the listener is, by genre, and a search over
 * artists and songs on the internet.
 */
internal class MusicScreen(app: MainActivity, private val startQuery: String = "",
                           private val isTab: Boolean = false) : Screen(app) {
    private lateinit var field: EditText
    private lateinit var clear: ImageView
    private lateinit var place: TextView
    private lateinit var chips: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val search = Runnable { runSearch() }
    private val rows = ArrayList<OnlineRow>()
    private var genre = ChartGenres.ALL.id
    /** Answers that arrive after the page has moved on are ignored. */
    private var wanted = 0
    private var shownCountry = ""
    /** Genres that have songs in [presentFor]'s chart, once it has loaded. */
    private var present: Set<Int>? = null
    private var presentFor = ""

    private fun country(): String = app.prefs.chartCountry.ifEmpty { Online.detectedCountry(app) }

    override fun create(): View = app.column {
        place = app.text("", 13f, Theme.c.text, 700, 1).apply {
            setPadding(dp(13), dp(9), dp(13), dp(9))
            contentDescription = "Change country"
            pressable(app.box(Theme.c.raised, 18), 18) { chooseCountry() }
        }
        add(app.row {
            setPadding(dp(8), dp(10), dp(12), 0)
            if (!isTab) add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            add(app.text(if (isTab) "Discover" else "Music", if (isTab) 30f else 28f, Theme.c.text, 780, 1),
                0, WRAP, 1f, left = if (isTab) 12 else 4)
            add(place, WRAP, WRAP)
            add(app.iconButton(R.drawable.ic_refresh, "Refresh", Theme.c.muted, 42, 20) { reload(true) }, dp(42), dp(42), left = 2)
        })
        field = app.inputField("Search any artist or song", startQuery, InputType.TYPE_CLASS_TEXT).apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(4), dp(13), dp(4), dp(13))
        }
        clear = app.iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
        clear.visibility = if (startQuery.isEmpty()) View.INVISIBLE else View.VISIBLE
        add(app.row {
            background = context.box(Theme.c.surface, 18, Theme.c.line)
            setPadding(dp(16), 0, dp(6), 0)
            add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
            add(field, 0, WRAP, 1f)
            add(clear, dp(40), dp(40))
        }, left = 20, right = 20, top = 10, bottom = 10)
        chips = FrameLayout(app)
        add(chips, MATCH, WRAP, bottom = 4)
        body = app.column { setPadding(0, 0, 0, dp(18)) }
        scroll = app.scroller(body)
        add(scroll, MATCH, 0, 1f)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                handler.removeCallbacks(search)
                // Wait for a pause in typing: the service allows only a few searches a minute.
                if (query().length >= 2) handler.postDelayed(search, 700L)
                else if (query().isEmpty()) showChart(false)
            }
        })
        field.setOnEditorActionListener { _, _, _ ->
            app.sheets.hideKeyboard(field)
            handler.removeCallbacks(search)
            if (query().isNotEmpty()) runSearch()
            true
        }
        reload(false)
    }

    private fun query() = field.text.toString().trim()

    private fun reload(force: Boolean) {
        if (query().isNotEmpty()) runSearch() else showChart(force)
    }

    private fun buildChips(code: String) {
        chips.removeAllViews()
        chips.addView(app.strip(20, 8, ChartGenres.forCountry(code, present.takeIf { presentFor == code }).map { g ->
            app.chip(g.name, g.id == genre) {
                if (genre != g.id) {
                    genre = g.id
                    showChart(false)
                }
            }
        }))
    }

    /** Rebuilds the strip and keeps its sideways position. */
    private fun showChips(code: String) {
        val before = (chips.getChildAt(0) as? android.widget.HorizontalScrollView)?.scrollX ?: 0
        buildChips(code)
        chips.getChildAt(0)?.let { strip -> strip.post { strip.scrollTo(before, 0) } }
    }

    private fun start(): Int {
        rows.clear()
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        return ++wanted
    }

    private fun showChart(force: Boolean) {
        val code = country()
        val chosen = genre
        shownCountry = code
        place.text = "${ChartCountry.flag(code)} ${Online.countryName(code)} ▾"
        chips.visibility = View.VISIBLE
        showChips(code)
        val request = start()
        body.add(app.loadingShapes(true))
        Online.load(app, { it.chart(code, chosen, force) }) { result ->
            if (request != wanted) return@load
            renderChart(code, chosen, result)
        }
    }

    private fun renderChart(asked: String, chosen: Int, result: Loaded<List<OnlineSong>>) {
        body.removeAllViews()
        rows.clear()
        val songs = result.value
        if (songs == null) {
            body.add(app.problemState(result.problem) { showChart(true) })
            return
        }
        val genreName = ChartGenres.forCountry(asked).firstOrNull { it.id == chosen }?.name ?: ChartGenres.ALL.name
        if (songs.isEmpty()) {
            body.add(app.emptyState(R.drawable.ic_chart, "No $genreName chart right now",
                "Apple Music has no $genreName list for ${Online.countryName(asked)} at the moment."))
            return
        }
        if (chosen == ChartGenres.ALL.id) {
            present = songs.flatMap { it.genres }.toSet()
            presentFor = asked
            showChips(asked)
        }
        if (result.stale) note("Couldn't refresh. Showing a chart saved earlier on your phone.")

        val top = songs[0]
        val region = Regions.of(asked)
        val badge = "#1 " + when (chosen) {
            ChartGenres.ALL.id -> "IN ${Online.countryName(asked).uppercase()}"
            ChartGenres.CONTINENT -> "IN ${region?.place.orEmpty().uppercase()}"
            ChartGenres.INTERNATIONAL -> "WORLDWIDE"
            else -> genreName.uppercase()
        }
        val buttons = ArrayList<View>()
        val owned = OwnedSongs.find(top) != null
        if (owned) buttons.add(app.glassButton("Play", R.drawable.ic_play, true) { app.playOnline(top) })
        else if (top.previewUrl.isNotEmpty()) buttons.add(app.glassButton("Preview", R.drawable.ic_play, true) { app.preview.toggle(top) })
        buttons.add(app.glassButton("Artist", R.drawable.ic_artist, false) { app.openOnlineArtist(top.artistId, top.artist) })
        buttons.add(app.glassButton("More", R.drawable.ic_more, false) { app.onlineMenu(top) })
        body.add(app.heroCard(top.artUrl, top.album, badge, top.title, top.artist, 320, buttons) { app.playOnline(top) },
            MATCH, app.dp(320), left = 20, right = 20, top = 8)

        val second = songs.drop(1).take(2)
        if (second.isNotEmpty()) {
            body.add(app.row {
                gravity = Gravity.TOP
                second.forEachIndexed { i, song ->
                    add(app.heroCard(song.artUrl, song.album, "#${i + 2}", song.title, song.artist, 176, emptyList()) {
                        app.playOnline(song)
                    }.apply { setOnLongClickListener { app.onlineMenu(song); true } },
                        0, dp(176), 1f, left = if (i == 0) 0 else 6, right = if (i == 0) 6 else 0)
                }
                if (second.size == 1) add(View(context), 0, 1, 1f, left = 6)
            }, left = 20, right = 20, top = 12)
        }

        val artists = songs.distinctBy { SongNames.artist(it.artist) }.take(14)
        if (artists.size > 2) {
            body.add(app.sectionTitle("Hot artists"))
            body.add(app.strip(20, 14, artists.map { s ->
                app.onlineCard(s.artUrl, s.artist, "", 92, round = true) { app.openOnlineArtist(s.artistId, s.artist) }
            }))
        }

        val rest = songs.drop(3)
        if (rest.isNotEmpty()) {
            body.add(app.sectionTitle(if (chosen == 0) "Top ${songs.size}" else "Top ${songs.size} $genreName"))
            rest.forEachIndexed { i, song -> addRow(song, i + 4) }
        }
        val from = when (chosen) {
            ChartGenres.CONTINENT -> "Combined from the Apple Music charts of ${result.sources} ${region?.adjective} countries."
            ChartGenres.INTERNATIONAL -> "Combined from the Apple Music charts of ${result.sources} countries worldwide."
            else -> "Most played on Apple Music in ${Online.countryName(asked)}."
        }
        body.add(app.onlineCredit("$from Covers and previews courtesy of iTunes."))
    }

    private fun note(text: String) {
        body.add(app.text(text, 12.5f, Theme.c.text, 550).apply {
            background = app.box(alpha(Theme.c.accent, 28), 14)
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }, left = 20, right = 20, top = 6, bottom = 4)
    }

    private fun addRow(song: OnlineSong, rank: Int?) {
        val row = OnlineRow(app, song, rank)
        rows.add(row)
        body.add(row.view)
    }

    private fun runSearch() {
        val term = query()
        if (term.isEmpty()) return
        val code = country()
        chips.visibility = View.GONE
        val request = start()
        body.add(app.loadingShapes(false))
        Online.load(app, { it.search(code, term) }) { result ->
            if (request != wanted) return@load
            renderSearch(term, result)
        }
    }

    private fun renderSearch(term: String, result: Loaded<SearchFound>) {
        body.removeAllViews()
        rows.clear()
        val found = result.value
        if (found == null) {
            body.add(app.problemState(result.problem) { runSearch() })
            return
        }
        if (found.artists.isEmpty() && found.songs.isEmpty()) {
            body.add(app.emptyState(R.drawable.ic_search, "No matches", "Nothing online matches “$term”. Check the spelling."))
            return
        }
        fun pictureFor(artist: OnlineArtist) = found.songs.firstOrNull { it.artistId == artist.id }?.artUrl.orEmpty()
        if (found.artists.isNotEmpty()) {
            body.add(app.sectionTitle("Artists"))
            found.artists.forEach { artist ->
                val art = ImageView(app).apply { roundCorners(28) }
                RemoteArt.bind(art, pictureFor(artist), artist.name, app.dp(56))
                body.add(app.groupRow(art, artist.name, artist.genre.ifEmpty { "Artist" }) {
                    app.openOnlineArtist(artist.id, artist.name)
                })
            }
        }
        if (found.songs.isNotEmpty()) {
            body.add(app.sectionTitle("Songs"))
            found.songs.forEach { addRow(it, null) }
        }
        body.add(app.onlineCredit())
    }

    private fun chooseCountry() {
        val chosen = app.prefs.chartCountry
        val here = Online.detectedCountry(app)
        val items = ArrayList<MenuItem>()
        items.add(MenuItem(R.drawable.ic_refresh, "Automatic · ${Online.countryName(here)}", checked = chosen.isEmpty()) { setCountry("") })
        ChartCountry.choices.sortedBy { Online.countryName(it) }.forEach { code ->
            items.add(MenuItem(R.drawable.ic_chart, "${ChartCountry.flag(code)}  ${Online.countryName(code)}", checked = chosen == code) {
                setCountry(code)
            })
        }
        app.sheets.menu("Whose charts?", "Automatic follows the country your phone is in.", null, items)
    }

    private fun setCountry(code: String) {
        app.prefs.chartCountry = code
        genre = ChartGenres.ALL.id
        chips.removeAllViews()
        reload(false)
    }

    override fun refresh() {
        // The phone may have crossed a border since the page was opened.
        if (::body.isInitialized && query().isEmpty() && shownCountry.isNotEmpty() && shownCountry != country()) showChart(false)
    }

    override fun previewChanged() {
        rows.forEach { it.update() }
    }

    override fun back(): Boolean {
        if (!::field.isInitialized || startQuery.isNotEmpty() || query().isEmpty()) return false
        field.setText("")
        return true
    }
}
