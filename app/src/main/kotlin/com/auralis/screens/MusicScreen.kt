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
 * The Discover tab, also opened to search online: what is most popular in the country the listener chose,
 * by genre, and a search over artists and songs on the internet. The first visit asks for the country.
 */
internal class MusicScreen(app: MainActivity, private val startQuery: String = "",
                           private val isTab: Boolean = false) : Screen(app) {
    private lateinit var field: EditText
    private lateinit var clear: ImageView
    private lateinit var place: TextView
    private lateinit var refreshArrow: ImageView
    private lateinit var spin: Spin
    private lateinit var chips: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    /** The search box, genres and list; hidden while the country is still being asked. */
    private lateinit var page: LinearLayout
    private lateinit var question: FrameLayout
    private val handler = Handler(Looper.getMainLooper())
    private val search = Runnable { runSearch() }
    private val rows = ArrayList<OnlineRow>()
    private var genre = ChartGenres.ALL.id
    /** Answers that arrive after the page has moved on are ignored. */
    private var wanted = 0
    private var shownCountry = ""
    /** Whether songs or results are on the page, which a failed refresh must leave alone. */
    private var filled = false
    /** Genres that have songs in [presentFor]'s chart, once it has loaded. */
    private var present: Set<Int>? = null
    private var presentFor = ""

    /** The chosen country, or empty until the listener has chosen one. There is no default. */
    private fun country(): String = app.prefs.chartCountry

    override fun create(): View = app.column {
        place = app.text("", 13f, Theme.c.text, 700, 1).apply {
            setPadding(dp(13), dp(9), dp(13), dp(9))
            maxWidth = dp(180)
            contentDescription = "Change country"
            pressable(app.box(Theme.c.raised, 18), 18) { chooseCountry() }
        }
        refreshArrow = app.iconButton(R.drawable.ic_refresh, "Refresh", Theme.c.muted, 42, 20) { refreshPage() }
        spin = Spin(refreshArrow)
        add(app.row {
            setPadding(dp(8), dp(10), dp(12), 0)
            if (!isTab) add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            add(app.text(if (isTab) "Discover" else "Music", if (isTab) 30f else 28f, Theme.c.text, 780, 1),
                0, WRAP, 1f, left = if (isTab) 12 else 4)
            add(place, WRAP, WRAP)
            add(refreshArrow, dp(42), dp(42), left = 2)
        })
        field = app.inputField("Search any artist or song", startQuery, InputType.TYPE_CLASS_TEXT).apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(4), dp(13), dp(4), dp(13))
        }
        clear = app.iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
        clear.visibility = if (startQuery.isEmpty()) View.INVISIBLE else View.VISIBLE
        chips = FrameLayout(app)
        body = app.column { setPadding(0, 0, 0, dp(18)) }
        scroll = app.scroller(body)
        page = app.column {
            add(app.row {
                background = context.box(Theme.c.surface, 18, Theme.c.line)
                setPadding(dp(16), 0, dp(6), 0)
                add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
                add(field, 0, WRAP, 1f)
                add(clear, dp(40), dp(40))
            }, left = 20, right = 20, top = 10, bottom = 10)
            add(chips, MATCH, WRAP, bottom = 4)
            add(scroll, MATCH, 0, 1f)
        }
        add(page, MATCH, 0, 1f)
        question = FrameLayout(app)
        add(question, MATCH, 0, 1f)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                handler.removeCallbacks(search)
                // Wait for a pause in typing: the service allows only a few searches a minute.
                if (query().length >= 2) handler.postDelayed(search, 700L)
                else if (query().isEmpty()) showChart()
            }
        })
        field.setOnEditorActionListener { _, _, _ ->
            app.sheets.hideKeyboard(field)
            handler.removeCallbacks(search)
            if (query().isNotEmpty()) runSearch()
            true
        }
        if (country().isEmpty()) askCountry() else {
            showPage()
            reload()
        }
    }

    private fun query() = field.text.toString().trim()

    private fun askCountry() {
        page.visibility = View.GONE
        place.visibility = View.GONE
        refreshArrow.visibility = View.GONE
        question.visibility = View.VISIBLE
        question.removeAllViews()
        question.addView(app.column {
            add(app.text("Select your country", 20f, Theme.c.text, 760), left = 20, right = 20, top = 12)
            add(app.text("Discover shows the charts of the country you pick. You can change it at any time.",
                13.5f, Theme.c.muted), left = 20, right = 20, top = 8, bottom = 6)
            add(app.countryPicker("", false) { setCountry(it) }, MATCH, 0, 1f)
        })
    }

    private fun showPage() {
        question.removeAllViews()
        question.visibility = View.GONE
        page.visibility = View.VISIBLE
        place.visibility = View.VISIBLE
        refreshArrow.visibility = View.VISIBLE
        showPlace()
    }

    private fun showPlace() {
        place.text = "${ChartCountry.flag(country())} ${Online.countryName(country())} ▾"
    }

    private fun reload() {
        if (query().isNotEmpty()) runSearch() else showChart()
    }

    /** The refresh arrow: it turns while asking, and what is on the page stays until there is something new. */
    private fun refreshPage() {
        if (country().isEmpty() || !spin.start()) return
        handler.removeCallbacks(search)
        if (Online.isOffline(app)) {
            spin.finish { app.toast(Online.OFFLINE_MESSAGE) }
            return
        }
        val request = wanted
        val term = query()
        val code = country()
        val chosen = genre
        val failed = { spin.finish { app.toast(Online.problemMessage(OnlineProblem.UNAVAILABLE)) } }
        if (term.isNotEmpty()) Online.load(app, { it.search(code, term, true) }, failed) { result ->
            spin.finish { settle(request, result.failure, result.value != null) { renderSearch(term, result) } }
        } else Online.load(app, { it.chart(code, chosen, true) }, failed) { result ->
            spin.finish { settle(request, result.failure, result.value != null) { renderChart(code, chosen, result) } }
        }
    }

    private fun settle(request: Int, failure: OnlineProblem?, answered: Boolean, render: () -> Unit) {
        // The listener has moved to another list while the arrow was turning.
        if (request != wanted) return
        if (failure != null) app.toast(Online.problemMessage(failure))
        if (!filled || (answered && failure == null)) render()
    }

    private fun buildChips(code: String) {
        chips.removeAllViews()
        var genres = ChartGenres.forCountry(code, present.takeIf { presentFor == code })
        // Without a chart of its own there are no top hits or genres to offer, only the wider charts.
        if (code in withoutChart) genres = genres.filter { it.id < 0 }
        chips.addView(app.strip(20, 8, genres.map { g ->
            app.chip(g.name, g.id == genre) {
                if (genre != g.id) {
                    genre = g.id
                    showChart()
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
        filled = false
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        return ++wanted
    }

    private fun widerChart(code: String): Int =
        if (Regions.of(code) != null) ChartGenres.CONTINENT else ChartGenres.INTERNATIONAL

    private fun showChart() {
        val code = country()
        if (code.isEmpty()) return
        if (code in withoutChart && genre >= 0) genre = widerChart(code)
        val chosen = genre
        shownCountry = code
        showPlace()
        chips.visibility = View.VISIBLE
        showChips(code)
        val request = start()
        body.add(loadingCircle(), MATCH, app.dp(280))
        Online.load(app, { it.chart(code, chosen, false) }) { result ->
            if (request != wanted) return@load
            renderChart(code, chosen, result)
        }
    }

    private fun renderChart(asked: String, chosen: Int, result: Loaded<List<OnlineSong>>) {
        if (result.noChart && chosen >= 0) {
            withoutChart.add(asked)
            genre = widerChart(asked)
            showChart()
            return
        }
        body.removeAllViews()
        rows.clear()
        filled = false
        val request = wanted
        val songs = result.value
        if (songs == null) {
            body.add(app.problemState(result.problem) { refreshPage() })
            return
        }
        val genreName = ChartGenres.forCountry(asked).firstOrNull { it.id == chosen }?.name ?: ChartGenres.ALL.name
        if (songs.isEmpty()) {
            body.add(app.emptyState(R.drawable.ic_chart, "No $genreName chart right now",
                "Apple Music has no $genreName list for ${Online.countryName(asked)} at the moment."))
            return
        }
        filled = true
        if (chosen == ChartGenres.ALL.id) {
            present = songs.flatMap { it.genres }.toSet()
            presentFor = asked
            showChips(asked)
        }
        if (asked in withoutChart) note("Apple Music publishes no chart for ${Online.countryName(asked)}, " +
            "so this is what is popular ${if (chosen == ChartGenres.CONTINENT) "across ${Regions.of(asked)?.place}" else "worldwide"}.")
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
        }
        val from = when (chosen) {
            ChartGenres.CONTINENT -> "Combined from the Apple Music charts of ${result.sources} ${region?.adjective} countries."
            ChartGenres.INTERNATIONAL -> "Combined from the Apple Music charts of ${result.sources} countries worldwide."
            else -> "Most played on Apple Music in ${Online.countryName(asked)}."
        }
        // The long list goes on the page a few rows at a time, so the tabs answer a tap while it fills.
        addRows(request, rest, 4) { body.add(app.onlineCredit("$from Covers and previews courtesy of iTunes.")) }
    }

    /** The circle that turns while songs are on their way. */
    private fun loadingCircle(): View = app.loadingCircle()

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

    /**
     * Puts song rows on the page a dozen at a time, then runs [then]. A hundred rows built in one go hold the screen
     * still for as long as that takes, and a tap on Home or Library waits behind them. A list that has been
     * replaced meanwhile is dropped. [firstRank] numbers the rows from there, or leaves them unnumbered.
     */
    private fun addRows(request: Int, songs: List<OnlineSong>, firstRank: Int?, then: () -> Unit) {
        var next = 0
        fun batch() {
            if (request != wanted) return
            val end = minOf(next + ROWS_PER_FRAME, songs.size)
            while (next < end) {
                addRow(songs[next], firstRank?.let { it + next })
                next++
            }
            if (next < songs.size) handler.postDelayed({ batch() }, 16L) else then()
        }
        batch()
    }

    private fun runSearch() {
        val term = query()
        val code = country()
        if (term.isEmpty() || code.isEmpty()) return
        shownCountry = code
        showPlace()
        chips.visibility = View.GONE
        val request = start()
        body.add(loadingCircle(), MATCH, app.dp(280))
        Online.load(app, { it.search(code, term) }) { result ->
            if (request != wanted) return@load
            renderSearch(term, result)
        }
    }

    private fun renderSearch(term: String, result: Loaded<SearchFound>) {
        body.removeAllViews()
        rows.clear()
        filled = false
        val request = wanted
        val found = result.value
        if (found == null) {
            body.add(app.problemState(result.problem) { refreshPage() })
            return
        }
        if (found.artists.isEmpty() && found.songs.isEmpty()) {
            body.add(app.emptyState(R.drawable.ic_search, "No matches", "Nothing online matches “$term”. Check the spelling."))
            return
        }
        filled = true
        // The artist's own picture, found for each artist by itself. A cover from the song results is the backup:
        // used when that picture cannot be loaded, and as the picture when none was found.
        fun coverFor(artist: OnlineArtist) = found.songs.firstOrNull { it.artistId == artist.id }?.artUrl.orEmpty()
        if (found.artists.isNotEmpty()) {
            body.add(app.sectionTitle("Artists"))
            found.artists.forEach { artist ->
                val art = ImageView(app).apply { roundCorners(28) }
                val cover = coverFor(artist)
                RemoteArt.bind(art, found.pictures[artist.id] ?: cover, artist.name, app.dp(56), fallback = cover)
                body.add(app.groupRow(art, artist.name, artist.genre.ifEmpty { "Artist" }) {
                    app.openOnlineArtist(artist.id, artist.name)
                })
            }
        }
        if (found.songs.isNotEmpty()) body.add(app.sectionTitle("Songs"))
        addRows(request, found.songs, null) { body.add(app.onlineCredit()) }
    }

    private fun chooseCountry() {
        app.sheets.show(fill = true) { close ->
            add(app.text("Select your country", 18f, Theme.c.text, 760), left = 22, right = 22, bottom = 4)
            add(app.countryPicker(country(), true) { code ->
                close()
                if (code != country()) setCountry(code)
            }, MATCH, 0, 1f)
        }
    }

    private fun setCountry(code: String) {
        app.prefs.chartCountry = code
        genre = ChartGenres.ALL.id
        chips.removeAllViews()
        showPage()
        reload()
    }

    override fun refresh() {
        if (!::body.isInitialized || country().isEmpty()) return
        // The country may have been chosen or changed on another copy of this page.
        if (question.visibility == View.VISIBLE) {
            showPage()
            reload()
        } else if (shownCountry != country()) {
            genre = ChartGenres.ALL.id
            chips.removeAllViews()
            reload()
        }
    }

    override fun previewChanged() {
        rows.forEach { it.update() }
    }

    override fun back(): Boolean {
        if (!::field.isInitialized || startQuery.isNotEmpty() || country().isEmpty() || query().isEmpty()) return false
        field.setText("")
        return true
    }

    private companion object {
        /** Song rows put on the page per frame while a long list fills. */
        const val ROWS_PER_FRAME = 12
        /** Countries found to have no chart, so they are not asked again while the app is open. */
        val withoutChart: MutableSet<String> = HashSet()
    }
}
