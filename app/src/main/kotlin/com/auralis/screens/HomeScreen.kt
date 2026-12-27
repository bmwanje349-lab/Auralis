package com.auralis

import android.graphics.drawable.BitmapDrawable
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.util.Calendar

internal class HomeScreen(app: MainActivity) : Screen(app) {
    private val body by lazy { app.column { setPadding(0, 0, 0, dp(20)) } }
    private var signature = ""

    // The parts that change while the page stays: only they are touched, so the rest is not built again.
    private var favouritesLabel: TextView? = null
    private var recentBox: LinearLayout? = null
    private var recentShown = ""
    private var albumStrip: HorizontalScrollView? = null
    private var artistStrip: HorizontalScrollView? = null

    /** The covers on the shuffle card; they are dealt while music plays. */
    private val swing = CoverSwing { app.isPlaying() && !app.nowPlayingOpen() }

    /** Cassette's shuffle card has its own rack of tapes instead of the fan. */
    private var changer: TapeChanger? = null

    /** The search box in the page itself; null while the page has nothing to search. */
    private var search: View? = null

    /** The same box kept at the top of the screen, brought back when the listener scrolls up. */
    private val floating by lazy {
        app.column {
            setBackgroundColor(Theme.c.bg)
            setPadding(0, dp(8), 0, dp(8))
            visibility = View.GONE
            isClickable = true
            add(searchBox(), MATCH, dp(52), left = 20, right = 20)
        }
    }
    private var floatingShown = false
    private var travelled = 0

    override fun create(): View {
        val scroll = app.scroller(body)
        refresh()
        scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            swing.scrolled()
            changer?.scrolled()
            followScroll(y, y - oldY)
        }
        return FrameLayout(app).apply {
            addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(floating, FrameLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun searchBox(): View = app.row {
        setPadding(dp(16), 0, dp(16), 0)
        add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 12)
        add(app.text("Search your songs", 14f, Theme.c.muted, 500, 1), 0, WRAP, 1f)
        pressable(app.box(Theme.c.surface, 18, Theme.c.line), 18) { app.openLibrarySearch() }
    }

    /** Scrolling down puts the search box away; scrolling up brings it back without going to the top. */
    private fun followScroll(y: Int, moved: Int) {
        val inPage = search
        // Freshly rebuilt and not yet laid out: its place is not known.
        if (inPage != null && inPage.height == 0) return
        // Where the floating box would sit exactly over the one in the page, the page's own takes over.
        if (inPage == null || y <= inPage.top - app.dp(8)) {
            travelled = 0
            floatingShown = false
            floating.animate().cancel()
            floating.visibility = View.GONE
            return
        }
        // Small back and forth movements of a finger are not a change of direction.
        travelled = if ((moved > 0) == (travelled > 0)) travelled + moved else moved
        if (travelled > app.dp(8)) slide(false)
        else if (travelled < -app.dp(8) && y > inPage.bottom) slide(true)
    }

    private fun slide(show: Boolean) {
        if (show == floatingShown) return
        floatingShown = show
        floating.animate().cancel()
        val away = -app.dpf(68f)
        if (show) {
            if (floating.visibility != View.VISIBLE) floating.translationY = away
            floating.visibility = View.VISIBLE
            floating.animate().translationY(0f).setDuration(180).withEndAction(null).start()
        } else {
            floating.animate().translationY(away).setDuration(180)
                .withEndAction { if (!floatingShown) floating.visibility = View.GONE }.start()
        }
    }

    override fun playbackChanged() {
        swing.wake()
        changer?.wake()
    }

    /** Called by the activity's ticker, so a start that sent no notice is still picked up. */
    fun tick() = playbackChanged()

    override fun paused() {
        swing.rest()
        changer?.rest()
    }

    override fun refresh() {
        val data = Library.data
        val next = "${app.hasAudioPermission()}|${Library.scanned}|${System.identityHashCode(data)}"
        if (next == signature) {
            update(data)
            return
        }
        signature = next
        // A rebuild leaves every row of covers where the listener had scrolled it.
        val recentAt = (recentBox?.getChildAt(1) as? HorizontalScrollView)?.scrollX ?: 0
        val albumsAt = albumStrip?.scrollX ?: 0
        val artistsAt = artistStrip?.scrollX ?: 0
        albumStrip = null
        artistStrip = null
        swing.clear()
        changer = null
        body.removeAllViews()
        search = null
        favouritesLabel = null
        recentBox = null
        recentShown = ""

        body.add(app.row {
            setPadding(dp(20), dp(14), dp(10), dp(4))
            add(app.column {
                add(app.text("MBS Player", 30f, if (Theme.painted) Theme.c.accent else Theme.c.text, 760))
            }, 0, WRAP, 1f)
            val gear = app.iconButton(R.drawable.ic_settings, "Settings", Theme.c.text, 46, 23) { app.openSettings() }
            if (Theme.tape) {
                gear.tint(0xFF17181C.toInt())
                gear.pressable(metal(R.drawable.metal_steel), 10) { app.openSettings() }
                gear.setPadding(app.dp(11), app.dp(11), app.dp(11), app.dp(11))
            }
            add(gear, dp(46), dp(46))
        })

        if (!app.hasAudioPermission()) {
            body.add(app.emptyState(R.drawable.ic_library, "Let's find your music",
                "MBS Player needs permission to see the audio files on this phone. Your music files stay on this phone.",
                "Allow access") { app.requestAudioPermission() })
            body.add(app.pillButton("Open a single file", R.drawable.ic_folder, false) { app.openFile() }, WRAP, WRAP,
                left = 20).let { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
            return
        }
        if (!Library.scanned) {
            body.add(app.loadingCircle(), MATCH, WRAP, top = 160)
            return
        }
        if (data.tracks.isEmpty()) {
            body.add(app.emptyState(R.drawable.ic_note, "No music found yet",
                "Copy songs to your phone, then scan again. Short clips can be shown from Settings.",
                "Scan again") { app.rescan(true) })
            return
        }

        search = searchBox().also { body.add(it, MATCH, app.dp(52), left = 20, right = 20, top = 12) }

        body.add(if (Theme.tape) metalHero(data) else hero(data), MATCH, WRAP, left = 20, right = 20, top = 16)

        val favourites = favouriteCount(data)
        val tall = app.dp(if (Theme.tape) 128 else 112)
        body.add(app.row {
            val liked = tile(SmartList.FAVOURITES, "Favourites", songCount(favourites))
            favouritesLabel = liked.getChildAt(liked.childCount - 1) as TextView
            add(liked, 0, tall, 1f, right = 5)
            add(tile(SmartList.MOST_PLAYED, "Most played", "Your top songs"), 0, tall, 1f, left = 5, right = 5)
            add(tile(SmartList.RECENTLY_ADDED, "Just added", "Newest first"), 0, tall, 1f, left = 5)
        }, left = 20, right = 20, top = 10)

        recentBox = app.column().also {
            body.add(it)
            fillRecent(PlayHistory.recentTracks(app, data).take(12), recentAt)
        }

        val albums = data.albums.sortedByDescending { g -> g.tracks.maxOf { it.dateAddedSeconds } }.take(12)
        if (albums.isNotEmpty()) {
            body.add(app.sectionTitle("Albums", "All albums") { app.openLibrary(LibraryScreen.ALBUMS) })
            albumStrip = app.strip(20, 14, albums.map { g ->
                app.coverCard(g.cover, g.name, g.subtitle, 150, onLong = { app.groupMenu(g, GroupKind.ALBUM) }) {
                    app.openGroup(g, GroupKind.ALBUM)
                }
            }).also { body.add(it); keepAcross(it, albumsAt) }
        }

        val artists = data.artists.sortedByDescending { it.tracks.size }.take(12)
        body.add(app.sectionTitle("Your artists", "All artists") { app.openLibrary(LibraryScreen.ARTISTS) })
        artistStrip = app.strip(20, 14, artists.map { g ->
            app.coverCard(g.cover, g.name, songCount(g.tracks.size), 104, round = true, songs = g.tracks) { app.openGroup(g, GroupKind.ARTIST) }
        }).also { body.add(it); keepAcross(it, artistsAt) }
    }

    private fun favouriteCount(data: LibraryData) = app.playlists.favourites().count { it in data.byId }

    /** Brings the changing parts up to date, leaving the page, its covers and its scroll places as they are. */
    private fun update(data: LibraryData) {
        favouritesLabel?.text = songCount(favouriteCount(data))
        if (recentBox != null) fillRecent(PlayHistory.recentTracks(app, data).take(12))
    }

    /** "Jump back in"; built again only when the songs in it change, and left where it was scrolled to. */
    private fun fillRecent(recent: List<MusicTrack>, keptAt: Int = 0) {
        val box = recentBox ?: return
        val shown = recent.joinToString { it.id.toString() }
        if (shown == recentShown) return
        recentShown = shown
        val across = (box.getChildAt(1) as? HorizontalScrollView)?.scrollX ?: keptAt
        box.removeAllViews()
        if (recent.isEmpty()) return
        box.add(app.sectionTitle("Jump back in", "See all") { app.openSmartList(SmartList.RECENTLY_PLAYED) })
        val strip = app.strip(20, 12, recent.mapIndexed { i, t ->
            app.coverCard(t, t.title, t.artist, 128, onLong = { app.trackMenu(t) }) { app.play(recent, i) }
        })
        box.add(strip)
        keepAcross(strip, across)
    }

    /** Put back before the first frame is drawn, so the row is never seen jumping from its start. */
    private fun keepAcross(strip: HorizontalScrollView, x: Int) {
        if (x <= 0) return
        strip.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                strip.viewTreeObserver.removeOnPreDrawListener(this)
                strip.scrollTo(x, 0)
                return true
            }
        })
    }

    /** The big "just play something" card. */
    private fun hero(data: LibraryData): View = FrameLayout(app).apply {
        roundCorners(28)
        // At least the designed height, but taller when a bigger font or a wider system font needs the room.
        minimumHeight = app.dp(148)
        val covers = todaysCovers(data)
        addView(View(app).apply { background = if (Theme.aurum) app.box(Theme.c.raised, 28) else app.gradient(Theme.c.accent, Theme.c.accent2, 28) },
            FrameLayout.LayoutParams(MATCH, MATCH))
        // A little fan of covers from the listener's own music, on a layer of its own under the words.
        val deck = FrameLayout(app)
        covers.reversed().forEachIndexed { i, track ->
            val place = covers.size - 1 - i
            val cover = app.cover(track, 92, 16)
            swing.add(cover, place)
            // All laid out in the front place; the swing moves each one to its own.
            deck.addView(cover, FrameLayout.LayoutParams(app.dp(92), app.dp(92), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = app.dp(22)
            })
        }
        swing.apply()
        addView(deck, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(app.column {
            setPadding(dp(20), dp(18), dp(20), dp(18))
            add(app.text("Shuffle my music", 20f, Color.WHITE, 780, 2), dp(160), WRAP)
            add(app.text(songCount(data.tracks.size), 13f, Color.argb(215, 255, 255, 255), 600, 1), top = 6)
            space()
            add(app.row {
                setPadding(dp(14), dp(6), dp(18), dp(6))
                minimumHeight = dp(42)
                background = context.box(if (Theme.aurum) Theme.c.accent else Color.WHITE, 21)
                add(app.icon(R.drawable.ic_play, Theme.c.accent), dp(18), dp(18), right = 7)
                add(app.text("Play", 14f, 0xFF1B1429.toInt(), 780, 1), WRAP, WRAP)
            }, WRAP, WRAP)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        contentDescription = "Shuffle all songs"
        foreground = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, app.box(Color.WHITE, 28))
        setOnClickListener { app.shuffle(data.tracks) }
    }

    /** The three albums shown on the shuffle card; another three each day. */
    private fun todaysCovers(data: LibraryData) = data.tracks.distinctBy { it.albumId }.let { list ->
        if (list.size <= 3) list else list.shuffled(java.util.Random(Calendar.getInstance().get(Calendar.DAY_OF_YEAR).toLong())).take(3)
    }

    /**
     * Cassette: the shuffle card as the face of a tape deck, a block of orange metal with the covers standing as
     * tapes in a bay cut into it, and a steel Play key.
     */
    private fun metalHero(data: LibraryData): View = app.row {
        val ink = 0xFF17181C.toInt()
        minimumHeight = app.dp(188)
        setPadding(dp(18), dp(16), dp(14), dp(20))
        add(app.column {
            add(View(app).apply { background = ShuffleDial() }, dp(36), dp(36))
            add(app.text("Shuffle my music", 20f, ink, 780, 2), top = 10)
            add(app.text(songCount(data.tracks.size), 13f, ink, 700, 1), top = 4)
            space()
            add(app.row {
                setPadding(dp(13), dp(6), dp(17), dp(10))
                minimumHeight = dp(44)
                background = MetalBlock(app, METAL_STEEL)
                // The key goes down with the card under the finger.
                isDuplicateParentStateEnabled = true
                add(app.icon(R.drawable.ic_play, ink), dp(17), dp(17), right = 6)
                add(app.text("Play", 14f, ink, 780, 1), WRAP, WRAP)
            }, WRAP, WRAP, top = 10)
        }, 0, MATCH, 0.8f, right = 8)
        val tapes = todaysCovers(data).map { Tape(app.cover(it, 180, 0), it.title) }
        val rack = TapeChanger(app, tapes) { app.isPlaying() && !app.nowPlayingOpen() }
        changer = rack
        add(rack, 0, MATCH, 1.3f)
        // The steel block with the theme's orange laid into the metal; its corners and screws keep their shape.
        val face = MetalBlock(app, METAL_STEEL).apply { anodise(Theme.c.accent) }
        contentDescription = "Shuffle all songs"
        pressable(face, 14) { app.shuffle(data.tracks) }
    }

    private fun metal(res: Int) = BitmapDrawable(app.resources, Art.get(app, res))

    /** Cassette: the shortcut as a solid block of brushed metal, its mark and name stamped into the face. */
    private fun metalTile(list: SmartList, title: String, detail: String): LinearLayout = app.column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(8), dp(14), dp(8), dp(30))
        val ink = 0xFF17181C.toInt()
        val lip = 0xA0FFFFFF.toInt()
        // A light copy just below the dark one reads as a cut into the metal.
        add(FrameLayout(app).apply {
            addView(app.icon(list.icon, lip).apply { translationY = app.dpf(1.2f) })
            addView(app.icon(list.icon, ink))
        }, dp(26), dp(26))
        space()
        add(app.text(title, 12.5f, ink, 780, 1).apply { setShadowLayer(app.dpf(0.6f), 0f, app.dpf(1f), lip) })
        add(app.text(detail, 10.5f, 0xFF2A2B30.toInt(), 700, 1).apply { setShadowLayer(app.dpf(0.6f), 0f, app.dpf(1f), lip) }, WRAP, WRAP, top = 4)
        val block = when (list) {
            SmartList.FAVOURITES -> R.drawable.metal_copper
            SmartList.MOST_PLAYED -> R.drawable.metal_brass
            else -> R.drawable.metal_steel
        }
        pressable(metal(block), 14) { app.openSmartList(list) }
    }

    private fun tile(list: SmartList, title: String, detail: String): LinearLayout = if (Theme.tape) metalTile(list, title, detail) else app.column {
        setPadding(dp(13), dp(13), dp(10), dp(13))
        add(app.icon(list.icon, Color.WHITE), dp(24), dp(24))
        space()
        add(app.text(title, 13.5f, Color.WHITE, 780, 1))
        add(app.text(detail, 11.5f, Color.argb(215, 255, 255, 255), 600, 1), top = 4)
        pressable(app.gradient(list.from, list.to, 22), 22) { app.openSmartList(list) }
    }
}
