package com.auralis

import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal class LibraryScreen(app: MainActivity) : Screen(app) {
    companion object {
        const val SONGS = 0
        const val ALBUMS = 1
        const val ARTISTS = 2
        const val PLAYLISTS = 3
        const val FOLDERS = 4
        private val TABS = arrayOf("Songs", "Albums", "Artists", "Playlists", "Folders")
        // Indexed by the saved sort id, so choices saved by earlier builds still apply.
        private val SORTS = arrayOf("A to Z", "Artist", "Album", "Newest", "Longest first", "Z to A")
        /** The order the sort ids are offered in. */
        private val SORT_MENU = intArrayOf(3, 0, 5, 1, 2, 4)
    }

    private var tab = app.prefs.libraryTab.coerceIn(0, TABS.lastIndex)
    private lateinit var header: LinearLayout
    /** Offers the free trial; not there once premium is owned. */
    private lateinit var trial: TextView
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private lateinit var chips: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var fade: View
    private lateinit var scroller: FastScroller
    /** The round button above the mini player that jumps to the song playing. */
    private lateinit var locate: View
    private lateinit var pull: PullRefresh
    private lateinit var actions: LinearLayout
    /** What the line under the buttons says while a pull-down scan runs and just after; null shows the song count. */
    private var scanNote: String? = null
    private val clearNote = Runnable {
        scanNote = null
        if (tab == SONGS && !searching) refresh()
    }
    private var edgeOn = false
    /** The page on show. Kept here because the scroll listener fires the moment it is attached, while the page is still being built. */
    private var shownPage: View? = null
    private lateinit var content: FrameLayout
    private lateinit var songCountLabel: TextView
    private lateinit var sortLabel: TextView
    private var chipViews: List<TextView> = emptyList()
    private var chipStrip: android.widget.HorizontalScrollView? = null
    /** Pages that are fading out; each one is taken off the screen when it is gone. */
    private val leaving = ArrayList<View>()
    /** The tab on show, so only a real change of tab is faded. */
    private var shownTab = -1
    /** What the song list was last sorted from, so coming back to the page does not sort again. */
    private var sortedFrom: LibraryData? = null
    private var sortedBy = -1

    private val songs: TrackAdapter by lazy {
        TrackAdapter(app, onClick = { i -> seekPlaying = false; app.play(songs.tracks, i) }, onMore = { app.trackMenu(it) },
            onLong = { startSelecting(it) })
    }
    private val songList by lazy {
        app.plainList().apply {
            addHeaderView(songsHeader(), null, false)
            adapter = songs
            setPadding(0, 0, 0, app.dp(72))
            setOnScrollListener(edgeListener)
            // Once the listener scrolls, the list is theirs and is not moved for them.
            setOnTouchListener { _, _ -> seekPlaying = false; false }
        }
    }
    private val songsPage by lazy { songList }
    private val groups = GroupAdapter()
    private val groupList by lazy { app.plainList().apply { adapter = groups; setOnScrollListener(edgeListener) } }
    private val albums = AlbumAdapter()
    private val albumGrid by lazy {
        GridView(app).apply {
            val widthDp = app.resources.configuration.screenWidthDp
            numColumns = (widthDp / 175).coerceIn(2, 5)
            horizontalSpacing = app.dp(14)
            verticalSpacing = app.dp(16)
            setPadding(app.dp(20), app.dp(6), app.dp(20), app.dp(16))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = albums
            setOnScrollListener(edgeListener)
        }
    }
    private var searching = false
    private lateinit var searchBar: LinearLayout
    private lateinit var field: EditText
    private var titles: List<Pair<MusicTrack, String>> = emptyList()
    private var details: List<Pair<MusicTrack, String>> = emptyList()
    private var indexed: LibraryData? = null
    private val searchTop by lazy { app.column { layoutParams = AbsListView.LayoutParams(MATCH, WRAP) } }
    private val found: TrackAdapter by lazy {
        TrackAdapter(app, onClick = { i ->
            app.stopTyping()
            rememberSearch(field.text.toString())
            app.play(found.tracks, i)
        },
            onMore = { app.trackMenu(it) }, onLong = { app.trackMenu(it) })
    }
    private val searchList by lazy {
        app.plainList().apply {
            addHeaderView(searchTop, null, false)
            adapter = found
        }
    }
    private val playlistColumn by lazy { app.column { setPadding(0, dp(4), 0, dp(16)) } }
    private val playlistPage by lazy { app.scroller(playlistColumn).apply { setOnScrollChangeListener { _, _, _, _, _ -> updateEdge() } } }
    private var lyricsCount: TextView? = null

    override fun create(): View = app.column {
        header = app.row {
            setPadding(dp(20), dp(8), dp(14), dp(8))
            add(app.column {
                add(app.text("Library", 30f, Theme.c.text, 760))
            }, 0, WRAP, 1f)
            trial = app.silverPill("Free trial") { app.offerTrial() }
            add(trial, WRAP, dp(36), right = 12)
            add(app.iconButton(R.drawable.ic_search, "Search songs", Theme.c.onAccent, 52, 30, Theme.c.accent) { openSearch() }, dp(52), dp(52))
        }
        searchBar = searchBar()
        selectionBar = app.row {
            setPadding(dp(8), dp(14), dp(8), dp(8))
            visibility = View.GONE
            add(app.iconButton(R.drawable.ic_close, "Stop selecting") { stopSelecting() }, dp(44), dp(44))
            selectionCount = app.text("", 16f, Theme.c.text, 760, 1)
            add(selectionCount, 0, WRAP, 1f, left = 6)
            add(app.iconButton(R.drawable.ic_select_all, "Select all") { selectAll() }, dp(44), dp(44))
            add(app.iconButton(R.drawable.ic_play_next, "Play next") { useSelection { app.queueTracks(it, true) } }, dp(44), dp(44))
            add(app.iconButton(R.drawable.ic_playlist_add, "Add to playlist") { useSelection { app.addToPlaylist(it) } }, dp(44), dp(44))
            add(app.iconButton(R.drawable.ic_more, "More") { selectionMenu() }, dp(44), dp(44))
        }
        chips = FrameLayout(app)
        // The top of the page has no colour behind it: the title and tabs sit on the plain page background.
        topBar = app.column {
            add(header, MATCH, dp(76))
            add(searchBar, MATCH, dp(68))
            add(selectionBar, MATCH, dp(68))
            add(chips, bottom = 8)
        }
        add(topBar)
        content = FrameLayout(app)
        // Rows that scroll up under the tabs melt into the page instead of being cut off.
        val fadeColors = intArrayOf(Theme.c.bg, alpha(Theme.c.bg, 0))
        fade = View(app).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fadeColors)
            alpha = 0f
        }
        // The scroll handle lies over whichever list is on show; pointScroller() says which.
        scroller = FastScroller(app).apply {
            // Once the handle is used, the list is the listener's and is not moved for them.
            onGrab = { seekPlaying = false }
        }
        pull = PullRefresh(app).apply {
            addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
            canPull = { atTop() }
            onPull = { p -> if (tab == SONGS) dimActions(p) }
            onRefresh = { pulled() }
        }
        add(FrameLayout(app).apply {
            addView(pull, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(fade, FrameLayout.LayoutParams(MATCH, dp(26), Gravity.TOP))
            addView(scroller, FrameLayout.LayoutParams(MATCH, MATCH))
            locate = app.iconButton(R.drawable.ic_locate, "Go to the song playing", Theme.c.muted, 40, 24) { goToPlaying() }
            addView(locate, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(18)
            })
        }, MATCH, 0, 1f)
        showTab(tab)
    }

    private fun atTop(): Boolean {
        if (searching || selectionBar.visibility == View.VISIBLE || !app.hasAudioPermission() || !Library.scanned) return false
        return when (val page = shownPage) {
            null -> false
            is AbsListView -> !page.canScrollList(-1)
            else -> !page.canScrollVertically(-1)
        }
    }

    private fun dimActions(progress: Float) {
        if (!::actions.isInitialized) return
        actions.alpha = 1f - progress
        actions.scaleX = 1f - 0.08f * progress
        actions.scaleY = actions.scaleX
    }

    private fun pulled() {
        val started = android.os.SystemClock.uptimeMillis()
        if (::actions.isInitialized) {
            // Invisible, not gone: the list keeps its place, and a hidden button cannot be pressed.
            actions.animate().cancel()
            actions.animate().alpha(0f).setDuration(120).withEndAction { actions.visibility = View.INVISIBLE }.start()
        }
        note("Looking for new songs…")
        app.pullScan { added ->
            // A quick scan still turns long enough to be seen.
            val wait = (900L - (android.os.SystemClock.uptimeMillis() - started)).coerceAtLeast(0L)
            pull.postDelayed({
                pull.finish { showActions() }
                note(when (added) {
                    0 -> "You're up to date"
                    1 -> "1 new song added"
                    else -> "$added new songs added"
                })
                pull.postDelayed(clearNote, 2_500L)
            }, wait)
        }
    }

    private fun note(text: String) {
        pull.removeCallbacks(clearNote)
        scanNote = text
        if (::songCountLabel.isInitialized) songCountLabel.text = text
    }

    /** Play all and Shuffle come back one after the other. */
    private fun showActions() {
        if (!::actions.isInitialized) return
        actions.animate().cancel()
        actions.visibility = View.VISIBLE
        actions.alpha = 1f
        actions.scaleX = 1f
        actions.scaleY = 1f
        for (i in 0 until actions.childCount) {
            val button = actions.getChildAt(i)
            button.animate().cancel()
            button.alpha = 0f
            button.scaleX = 0.8f
            button.scaleY = 0.8f
            button.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(i * 70L).setDuration(260)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        }
    }

    private val edgeListener = object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) = Unit
        override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) =
            listScrolled(view, firstVisibleItem, visibleItemCount, totalItemCount)
    }

    private fun listScrolled(view: AbsListView?, first: Int, visible: Int, total: Int) {
        updateEdge()
        if (::scroller.isInitialized) scroller.scrolled(view, first, visible, total)
    }

    private val monthFormat by lazy { java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault()) }

    /** Whether the list on show is in letter order (either way round), so the scroll handle can stand on letters. */
    private fun lettered(): Boolean = when (tab) {
        SONGS -> sortedBy == 0 || sortedBy == 1 || sortedBy == 2 || sortedBy == 5
        ALBUMS, ARTISTS, FOLDERS -> true
        else -> false
    }

    /** Points the scroll handle at the list on show, and sets what its bubble says: a letter for lists in name order. */
    private fun pointScroller() {
        if (!::scroller.isInitialized) return
        when {
            searching -> scroller.attach(null, null)
            tab == SONGS -> scroller.attach(songList) { i -> songLabel(i) }
            tab == ALBUMS -> scroller.attach(albumGrid) { i -> indexLetter(Library.data.albums.getOrNull(i)?.name.orEmpty()) }
            tab == ARTISTS -> scroller.attach(groupList) { i -> indexLetter(Library.data.artists.getOrNull(i)?.name.orEmpty()) }
            tab == FOLDERS -> scroller.attach(groupList) { i -> indexLetter(Library.data.folders.getOrNull(i)?.name.orEmpty()) }
            else -> scroller.attach(null, null)
        }
        scroller.setIndexed(lettered())
    }

    /**
     * What the bubble says at song [index]: the letter of whatever the list is ordered by (title, artist or album,
     * A to Z or Z to A), which is the letter the scroll handle stands on; the month when newest first and the length
     * when longest first, where no letter could be right because the songs are not in letter order.
     * It follows the order that was last applied, so changing the sort changes it at once.
     */
    private fun songLabel(index: Int): String {
        val t = songs.tracks.getOrNull(index) ?: return ""
        return when (sortedBy) {
            0, 5 -> indexLetter(t.title)
            1 -> indexLetter(t.artist)
            2 -> indexLetter(t.album)
            3 -> if (t.dateAddedSeconds > 0L) monthFormat.format(java.util.Date(t.dateAddedSeconds * 1000L)) else ""
            4 -> if (t.durationMs > 0L) formatTime(t.durationMs) else ""
            else -> ""
        }
    }

    /** A song with the keys its place in a name order is made from, worked out once instead of at every comparison. */
    private class Keyed(val track: MusicTrack, val a: String, val b: String)

    /** The fade under the tabs only shows once the page has scrolled, so the first row is never dimmed. */
    private fun updateEdge() {
        if (!::fade.isInitialized) return
        val page: View? = if (searching) null else shownPage
        val scrolled = when (page) {
            null -> false
            is AbsListView -> page.canScrollList(-1)
            else -> page.canScrollVertically(-1)
        }
        if (scrolled == edgeOn) return
        edgeOn = scrolled
        fade.animate().cancel()
        fade.animate().alpha(if (scrolled) 1f else 0f).setDuration(160).start()
    }

    /** Set on coming to the page; cleared once the list is on the song that is playing. */
    private var seekPlaying = true

    override fun arrived() {
        seekPlaying = true
        showLocate()
        if (::content.isInitialized) content.post { showPlaying() }
    }

    /** Puts the song list where the playing song is, unless that song is already in view. */
    private fun showPlaying() {
        if (!seekPlaying || searching || tab != SONGS || songs.selection != null) return
        val uri = app.currentUri() ?: return
        val index = songs.tracks.indexOfFirst { it.uri == uri }
        if (index < 0) return
        seekPlaying = false
        songList.post {
            val row = index + songList.headerViewsCount
            when {
                row > songList.firstVisiblePosition && row < songList.lastVisiblePosition -> Unit
                index < 3 -> songList.setSelection(0)
                else -> songList.setSelectionFromTop(row, if (songList.height > 0) songList.height / 3 else app.dp(160))
            }
        }
    }

    /** Shown while there is a song to go to; out of the way while the keyboard is up for a search. */
    private fun showLocate() {
        if (::locate.isInitialized) locate.visibility = if (app.currentUri() != null && !searching) View.VISIBLE else View.GONE
    }

    /** Opens the song list, from whichever tab, with the playing song a third of the way down. */
    private fun goToPlaying() {
        val uri = app.currentUri() ?: return
        if (tab != SONGS) showTab(SONGS)
        content.post {
            val index = songs.tracks.indexOfFirst { it.uri == uri }
            if (index < 0) {
                Toast.makeText(app, "This song is not in your song list.", Toast.LENGTH_SHORT).show()
                return@post
            }
            seekPlaying = false
            // Stops a fling that would carry the list straight past the song.
            songList.smoothScrollBy(0, 0)
            songList.setSelectionFromTop(index + songList.headerViewsCount,
                if (songList.height > 0) songList.height / 3 else app.dp(160))
        }
    }

    /** A sideways swipe changes pill, except while searching or selecting. */
    val canSwipePills: Boolean get() = !searching && !isSelecting

    /** The list follows the finger, as the mini player does; past the first or last pill it gives only a little. */
    fun dragPill(dx: Float) {
        if (!::content.isInitialized) return
        content.animate().cancel()
        content.alpha = 1f
        val there = tab + (if (dx < 0) 1 else -1) in TABS.indices
        content.translationX = if (there) dx else dx * 0.2f
    }

    /** Lets the list glide back to its place. */
    fun settlePill() {
        if (!::content.isInitialized) return
        content.animate().translationX(0f).alpha(1f).setDuration(160)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    /** Goes to the pill beside this one: [step] is 1 for the one on the right, -1 for the left. */
    fun swipePill(step: Int) {
        val next = tab + step
        if (next !in TABS.indices) {
            settlePill()
            return
        }
        showTab(next, swiped = true)
        // As on the mini player: the new list follows the finger in from the side it was pulled from.
        content.animate().cancel()
        content.translationX = content.width * 0.35f * step
        content.alpha = 0.35f
        settlePill()
    }

    fun showTab(index: Int, swiped: Boolean = false) {
        if (index == SONGS) seekPlaying = true
        tab = index
        app.prefs.libraryTab = index
        if (!::content.isInitialized) return
        leaveSearch()
        stopSelecting()
        styleChips()
        val page: View = when (tab) {
            SONGS -> songsPage
            ALBUMS -> albumGrid
            PLAYLISTS -> playlistPage
            else -> groupList
        }
        shownPage = page
        if (page.parent === content && page !in leaving) {
            page.animate().cancel()
            if (shownTab != tab && !swiped) {
                // Artists and Folders share one list: the new contents fade in rather than cut in.
                page.alpha = 0.4f
                page.animate().alpha(1f).setDuration(170).start()
            } else page.alpha = 1f
        } else showPage(page, swiped)
        shownTab = tab
        pointScroller()
        refresh()
        showLocate()
        if (tab == ARTISTS || tab == FOLDERS) groupList.setSelection(0)
        content.post { updateEdge() }
    }

    /** The chips are made once and only restyled, so choosing a tab never rebuilds the strip. */
    private fun styleChips() {
        val first = chipViews.isEmpty()
        if (first) {
            chipViews = TABS.mapIndexed { i, name -> app.chip(name, i == tab) { showTab(i) } }
            val strip = app.strip(20, 8, chipViews)
            chipStrip = strip
            chips.addView(strip)
        } else {
            chipViews.forEachIndexed { i, chip ->
                val on = i == tab
                chip.setTextColor(if (on) Theme.c.onAccent else Theme.c.text)
                chip.pressable(app.box(if (on) Theme.c.accent else Theme.c.raised, 19), 19) { showTab(i) }
            }
        }
        if (Theme.aurum) chipViews.forEachIndexed { i, chip ->
            // Underlined brass tabs in place of pills.
            val on = i == tab
            chip.setTextColor(if (on) Theme.c.accent else Theme.c.muted)
            val bar = android.graphics.drawable.LayerDrawable(arrayOf(app.box(if (on) Theme.c.accent else 0, 2)))
            bar.setLayerInset(0, app.dp(12), app.dp(35), app.dp(12), 0)
            chip.pressable(bar, 4) { showTab(i) }
        }
        if (Theme.tape) chipViews.forEachIndexed { i, chip ->
            // Tabs are deck keys: the chosen one stays pushed down.
            val on = i == tab
            chip.setTextColor(if (on) Theme.c.onAccent else Theme.c.text)
            chip.pressable(app.box(if (on) Theme.c.accent else Theme.c.surface, 4, Theme.c.line), 4) { showTab(i) }
            chip.animate().translationY(if (on) app.dpf(4f) else 0f).setDuration(160).start()
        }
        if (Theme.aurora) {
            (chips.parent as? View)?.let { if (it.background !is AuroraDrawable) it.background = AuroraDrawable() }
            chipViews.forEachIndexed { i, chip ->
                val s = if (i == tab) 1.12f else 0.94f
                chip.animate().scaleX(s).scaleY(s).setDuration(260).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }
        }
        val strip = chipStrip ?: return
        strip.post {
            val x = (chipViews[tab].left - app.dp(40)).coerceAtLeast(0)
            if (first) strip.scrollTo(x, 0) else strip.smoothScrollTo(x, 0)
        }
    }

    /** Puts [page] on show; whatever was showing stays until the page has faded in over it, so nothing blinks. */
    private fun showPage(page: View, atOnce: Boolean = false) {
        page.animate().cancel()
        leaving.remove(page)
        val outgoing = ArrayList<View>()
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !== page && child !in leaving) outgoing.add(child)
        }
        for (old in leaving.toList()) dropLeaving(old)
        val from = if (page.parent === content) page.alpha else 0f
        if (page.parent !== content) content.addView(page)
        if (outgoing.isEmpty() || atOnce) {
            // A swipe moves the whole area itself; a fade underneath would show both lists sliding together.
            for (old in outgoing) {
                old.animate().cancel()
                content.removeView(old)
                old.alpha = 1f
            }
            page.alpha = 1f
            return
        }
        page.alpha = from
        page.animate().alpha(1f).setStartDelay(20).setDuration(170)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        for (old in outgoing) {
            leaving.add(old)
            old.animate().cancel()
            old.animate().alpha(0f).setStartDelay(0).setDuration(120)
                .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction { dropLeaving(old) }.start()
        }
    }

    private fun dropLeaving(view: View) {
        if (!leaving.remove(view)) return
        view.animate().cancel()
        content.removeView(view)
        view.alpha = 1f
    }

    override fun refresh() {
        if (!::content.isInitialized) return
        trial.visibility = if (app.premium.owned) View.GONE else View.VISIBLE
        // An account that has used its trial is not promised another one.
        trial.text = if (app.premium.plan.freeFor == null) "Premium" else "Free trial"
        if (searching) {
            runSearch()
            return
        }
        val data = Library.data
        when (tab) {
            SONGS -> {
                val sort = app.prefs.songSort.coerceIn(0, SORTS.lastIndex)
                if (sortedFrom !== data || sortedBy != sort) {
                    sortedFrom = data
                    sortedBy = sort
                    // Name orders go by nameKey, the same thing the scroll handle's letters go by, so A songs sit together.
                    val sorted = when (sort) {
                        1 -> data.tracks.map { Keyed(it, nameKey(it.artist), nameKey(it.title)) }
                            .sortedWith(compareBy<Keyed>({ it.a }, { it.b })).map { it.track }
                        2 -> data.tracks.map { Keyed(it, nameKey(it.album), "") }
                            .sortedWith(compareBy<Keyed>({ it.a }, { it.track.trackNumber })).map { it.track }
                        3 -> data.recentlyAdded
                        4 -> data.tracks.sortedByDescending { it.durationMs }
                        5 -> data.tracks.map { Keyed(it, nameKey(it.title), "") }.sortedByDescending { it.a }.map { it.track }
                        else -> data.tracks.map { Keyed(it, nameKey(it.title), "") }.sortedBy { it.a }.map { it.track }
                    }
                    songs.submit(sorted, when (sort) {
                        0 -> { t -> t.title }
                        1 -> { t -> t.artist }
                        2 -> { t -> t.album }
                        5 -> { t -> t.title }
                        else -> null
                    })
                } else songs.notifyDataSetChanged()
                songList
                songCountLabel.text = scanNote ?: if (data.tracks.isEmpty()) emptyText() else songCount(data.tracks.size)
                sortLabel.text = SORTS[sort]
                showPlaying()
            }
            ALBUMS -> albums.submit(data.albums)
            ARTISTS -> groups.submit(data.artists, GroupKind.ARTIST)
            FOLDERS -> groups.submit(data.folders, GroupKind.FOLDER)
            PLAYLISTS -> fillPlaylists()
        }
        // The list may have been filled or put in a different order, so the handle works out its letters again.
        if (::scroller.isInitialized) scroller.setIndexed(lettered())
        updateEmpty()
    }

    private var emptyView: View? = null

    private fun emptyText() = when {
        !app.hasAudioPermission() -> "Allow access on the Home page to list your music"
        !Library.scanned -> ""
        else -> "No songs found"
    }

    private fun updateEmpty() {
        emptyView?.let { content.removeView(it) }
        emptyView = null
        if (app.hasAudioPermission() && !Library.scanned) {
            // The songs are still being read: a turning circle, not a word.
            emptyView = app.loadingCircle().also { content.addView(it) }
            return
        }
        val data = Library.data
        val message = when (tab) {
            ALBUMS -> if (data.albums.isEmpty()) "No albums yet" else null
            ARTISTS -> if (data.artists.isEmpty()) "No artists yet" else null
            FOLDERS -> if (data.folders.isEmpty()) "No folders yet" else null
            else -> null
        } ?: return
        emptyView = app.emptyState(R.drawable.ic_library, message, emptyText())
        content.addView(emptyView)
    }

    override fun lyricsFound() {
        if (!::content.isInitialized) return
        // Only the count changes, so the page is not rebuilt while lyrics are still coming in.
        if (!searching && tab == PLAYLISTS) lyricsCount?.text = songCount(SmartList.WITH_LYRICS.tracks(app, Library.data).size)
        else playbackChanged()
    }

    override fun playbackChanged() {
        if (!::content.isInitialized) return
        showLocate()
        if (searching) found.notifyDataSetChanged() else if (tab == SONGS) {
            songs.notifyDataSetChanged()
            // After a restart the player connects later than the page is drawn.
            showPlaying()
        }
    }

    private fun songsHeader(): View {
        songCountLabel = app.text("", 13f, Theme.c.muted, 600, 2)
        sortLabel = app.text("", 13f, Theme.c.text, 600, 1)
        val bar = app.column {
            layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
            actions = app.row {
                add(app.pillButton("Play all", R.drawable.ic_play, false) {
                    if (songs.tracks.isNotEmpty()) app.play(songs.tracks, 0, false)
                }, 0, WRAP, 1f, right = 5)
                add(app.pillButton("Shuffle", R.drawable.ic_shuffle, true) { app.shuffle(songs.tracks) }, 0, WRAP, 1f, left = 5)
            }
            add(actions, left = 20, right = 20, top = 4)
            add(app.row {
                add(songCountLabel, 0, WRAP, 1f)
                add(app.row {
                    setPadding(dp(12), dp(8), dp(10), dp(8))
                    add(app.icon(R.drawable.ic_sort, Theme.c.muted), dp(18), dp(18), right = 8)
                    add(sortLabel, WRAP, WRAP)
                    pressable(null, 12) { chooseSort() }
                }, WRAP, WRAP)
            }, left = 20, right = 8, top = 10, bottom = 2)
        }
        return bar
    }

    private fun chooseSort() {
        app.sheets.menu("Sort songs", null, null, SORT_MENU.map { i ->
            MenuItem(R.drawable.ic_sort, SORTS[i], checked = app.prefs.songSort == i) {
                app.prefs.songSort = i
                refresh()
                songList.setSelection(0)
            }
        })
    }

    // Search ----------------------------------------------------------------

    private fun searchBar(): LinearLayout {
        field = app.inputField("Search your songs", "", InputType.TYPE_CLASS_TEXT).apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(app.dp(4), app.dp(10), app.dp(4), app.dp(10))
        }
        val clear = app.iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
        clear.visibility = View.INVISIBLE
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                if (searching) {
                    runSearch()
                    searchList.setSelection(0)
                }
            }
        })
        field.setOnEditorActionListener { _, _, _ ->
            app.stopTyping()
            rememberSearch(field.text.toString())
            true
        }
        return app.row {
            setPadding(dp(8), dp(8), dp(16), dp(8))
            visibility = View.GONE
            add(app.iconButton(R.drawable.ic_back, "Close search") { closeSearch() }, dp(44), dp(44))
            add(app.row {
                background = context.box(Theme.c.surface, 18, Theme.c.line)
                setPadding(dp(14), 0, dp(4), 0)
                add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
                add(field, 0, WRAP, 1f)
                add(clear, dp(40), dp(40))
            }, 0, MATCH, 1f, left = 4)
        }
    }

    fun openSearch() {
        if (!::content.isInitialized) return
        stopSelecting()
        searching = true
        showLocate()
        pointScroller()
        header.visibility = View.GONE
        chips.visibility = View.GONE
        searchBar.visibility = View.VISIBLE
        updateEdge()
        for (old in leaving.toList()) dropLeaving(old)
        content.removeAllViews()
        searchList.animate().cancel()
        searchList.alpha = 1f
        content.addView(searchList)
        field.setText("")
        field.requestFocus()
        field.postDelayed({
            app.getSystemService(InputMethodManager::class.java).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }, 220L)
    }

    private fun leaveSearch() {
        if (!searching) return
        searching = false
        app.sheets.hideKeyboard(field)
        searchBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        chips.visibility = View.VISIBLE
        showLocate()
    }

    private fun closeSearch() {
        leaveSearch()
        showTab(tab)
    }

    /** Songs that match what is typed; with nothing typed, the words searched for before. */
    private fun runSearch() {
        val data = Library.data
        if (indexed !== data) {
            indexed = data
            titles = data.searchTitles
            details = data.searchDetails
        }
        val typed = field.text.toString().trim()
        searchTop.removeAllViews()
        if (typed.isEmpty()) {
            found.submit(emptyList())
            val history = app.prefs.searchHistory
            if (history.isNotEmpty()) {
                searchTop.add(app.sectionTitle("Recent searches", "Clear") {
                    app.prefs.searchHistory = emptyList()
                    runSearch()
                })
                history.forEach { searchTop.add(historyRow(it)) }
            }
            return
        }
        val songs = searchSongs(titles, details, typed)
        found.submit(songs)
        if (songs.isEmpty()) searchTop.add(searchNote("No song on your phone matches that."))
        else searchTop.add(app.sectionTitle("Songs · ${songs.size}", "Play all") {
            app.stopTyping()
            app.play(songs, 0, false)
        })
    }

    /** Keeps the words that were searched for, newest first, once. */
    private fun rememberSearch(typed: String) {
        val word = typed.trim()
        if (word.length < 2) return
        app.prefs.searchHistory = listOf(word) + app.prefs.searchHistory.filter { !it.equals(word, ignoreCase = true) }
    }

    /** One earlier search: tap to type it again, the cross forgets it. */
    private fun historyRow(word: String): View = app.row {
        minimumHeight = dp(52)
        setPadding(dp(20), 0, dp(8), 0)
        add(app.icon(R.drawable.ic_history, Theme.c.muted), dp(20), dp(20), right = 16)
        add(app.text(word, 15f, Theme.c.text, 500, 1), 0, WRAP, 1f)
        add(app.iconButton(R.drawable.ic_close, "Remove from recent searches", Theme.c.muted, 40, 18) {
            app.prefs.searchHistory = app.prefs.searchHistory.filter { it != word }
            runSearch()
        }, dp(40), dp(40))
        pressable(null, 12) {
            field.setText(word)
            field.setSelection(field.text.length)
        }
    }

    private fun searchNote(text: String): View = app.text(text, 13.5f, Theme.c.muted, 500).apply {
        setPadding(app.dp(20), app.dp(16), app.dp(20), app.dp(8))
    }

    // Multi-selection -----------------------------------------------------

    private fun startSelecting(first: MusicTrack) {
        if (songs.selection == null) songs.selection = LinkedHashSet()
        songs.selection!!.add(first.id)
        header.visibility = View.GONE
        selectionBar.visibility = View.VISIBLE
        songs.notifyDataSetChanged()
        selectionChanged()
    }

    private fun stopSelecting() {
        if (songs.selection == null) return
        songs.selection = null
        header.visibility = View.VISIBLE
        selectionBar.visibility = View.GONE
        songs.notifyDataSetChanged()
    }

    override fun selectionChanged() {
        val chosen = songs.selection ?: return
        if (chosen.isEmpty()) stopSelecting() else selectionCount.text = "${chosen.size} selected"
    }

    private fun selectAll() {
        songs.selection?.addAll(songs.tracks.map { it.id })
        songs.notifyDataSetChanged()
        selectionChanged()
    }

    private fun useSelection(action: (List<MusicTrack>) -> Unit) {
        val chosen = songs.selection?.mapNotNull { Library.data.byId[it] }.orEmpty()
        stopSelecting()
        if (chosen.isNotEmpty()) action(chosen)
    }

    private fun selectionMenu() {
        val n = songs.selection?.size ?: return
        app.sheets.menu(if (n == 1) "1 song" else "$n songs", null, null, listOf(
            MenuItem(R.drawable.ic_play, "Play") { useSelection { app.play(it, 0, false) } },
            MenuItem(R.drawable.ic_queue, "Add to queue") { useSelection { app.queueTracks(it, false) } },
            MenuItem(R.drawable.ic_heart, "Add to favourites") { useSelection { app.favourite(it) } },
            MenuItem(R.drawable.ic_game, "Make game levels") { useSelection { app.makeGameLevels(it) } },
            MenuItem(R.drawable.ic_share, "Share") { useSelection { app.share(it) } },
            MenuItem(R.drawable.ic_delete, "Delete from phone", danger = true) { useSelection { app.deleteTracks(it) } }
        ))
    }

    /** Songs are being picked: a sideways swipe must not leave the page and lose them. */
    val isSelecting: Boolean get() = ::selectionBar.isInitialized && selectionBar.visibility == View.VISIBLE

    override fun back(): Boolean {
        if (searching) {
            closeSearch()
            return true
        }
        if (songs.selection == null) return false
        stopSelecting()
        return true
    }

    // Playlists -------------------------------------------------------------

    private fun fillPlaylists() {
        val data = Library.data
        playlistColumn.removeAllViews()
        playlistColumn.add(app.groupRow(app.iconTile(R.drawable.ic_add, Theme.c.accent,
            blend(Theme.c.accent, 0xFF8B5CF6.toInt(), 0.45f), 14, 16), "New playlist", "Collect songs your way") {
            app.newPlaylist(emptyList())
        })
        val ready = GameStore.readyTracks(app, data.tracks).size
        val gameLine = when {
            GameQueue.busy -> "Making ${GameQueue.pendingTracks().size} · ${songCount(ready)} ready"
            ready == 0 -> "Tap along to your own music"
            else -> "${songCount(ready)} ready to play"
        }
        playlistColumn.add(app.groupRow(app.iconTile(R.drawable.ic_game, Theme.c.accent, Theme.c.accent2, 14, 14),
            GAME_FOLDER_NAME, gameLine) { app.openGameFolder() })
        for (list in SmartList.values()) {
            val n = list.tracks(app, data).size
            val row = app.groupRow(app.iconTile(list.icon, list.from, list.to, 14, 16), list.title, songCount(n)) {
                app.openSmartList(list)
            }
            if (list == SmartList.WITH_LYRICS) lyricsCount = (row.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
            playlistColumn.add(row)
        }
        val names = app.playlists.playlists()
        if (names.isNotEmpty()) playlistColumn.add(app.sectionTitle("Your playlists"))
        for (name in names) {
            val tracks = app.playlists.trackIds(name).mapNotNull { data.byId[it] }
            val cover = app.playlistCover(app.playlists, name, tracks, 56, 14)
            playlistColumn.add(app.groupRow(cover, name, songCount(tracks.size), { app.playlistMenu(name) }) {
                app.openPlaylist(name)
            })
        }
    }

    // Adapters --------------------------------------------------------------

    private inner class GroupAdapter : BaseAdapter(), android.widget.SectionIndexer {
        private var items: List<TrackGroup> = emptyList()
        private var kind = GroupKind.ARTIST
        private var letters = emptyArray<String>()
        private var starts = IntArray(0)

        fun submit(next: List<TrackGroup>, nextKind: GroupKind) {
            if (items === next && kind == nextKind) return
            items = next
            kind = nextKind
            val found = LinkedHashMap<String, Int>()
            if (next.size > 30) next.forEachIndexed { i, g ->
                val ch = g.name.trim().firstOrNull()?.uppercaseChar()
                found.getOrPut(if (ch != null && ch.isLetter()) ch.toString() else "#") { i }
            }
            letters = found.keys.toTypedArray()
            starts = found.values.toIntArray()
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getSections(): Array<Any> = Array(letters.size) { letters[it] }
        override fun getPositionForSection(section: Int) = if (starts.isEmpty()) 0 else starts[section.coerceIn(0, starts.lastIndex)]
        override fun getSectionForPosition(position: Int) = starts.indexOfLast { it <= position }.coerceAtLeast(0)

        override fun getViewTypeCount(): Int = GroupKind.values().size
        override fun getItemViewType(position: Int): Int = kind.ordinal

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val g = items[position]
            val row = (convertView as? GroupRow)?.takeIf { it.kind == kind } ?: GroupRow(kind)
            when (kind) {
                GroupKind.ARTIST -> Artwork.bindGroup(row.cover, g.tracks, g.name, app.dp(56))
                GroupKind.ALBUM ->
                    Artwork.bind(row.cover, g.cover?.uri, g.cover?.uri?.toString() ?: g.name, app.dp(56))
                GroupKind.FOLDER -> Unit
            }
            row.title.text = g.name
            row.subtitle.text = if (kind == GroupKind.FOLDER) "${g.subtitle} · ${shortFolder(g.key)}" else g.subtitle
            row.setOnClickListener { app.openGroup(g, kind) }
            row.setOnLongClickListener { app.groupMenu(g, kind); true }
            return row
        }
    }

    private inner class AlbumAdapter : BaseAdapter() {
        private var items: List<TrackGroup> = emptyList()
        fun submit(next: List<TrackGroup>) {
            if (items === next) return
            items = next
            notifyDataSetChanged()
        }
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val card = convertView as? AlbumCard ?: AlbumCard()
            val g = items[position]
            // A grid card is read at 384 px: sharp enough, and quick to load and to keep.
            Artwork.bind(card.art, g.cover?.uri, g.cover?.uri?.toString() ?: g.name, app.dp(140))
            card.title.text = g.name
            card.subtitle.text = g.subtitle
            card.setOnClickListener { app.openGroup(g, GroupKind.ALBUM) }
            card.setOnLongClickListener { app.groupMenu(g, GroupKind.ALBUM); true }
            return card
        }
    }

    private inner class AlbumCard : LinearLayout(app) {
        val art = SquareImage(app).apply { roundCorners(18) }
        val title = app.text("", 14f, Theme.c.text, 600, 1)
        val subtitle = app.text("", 12f, Theme.c.muted, 400, 1)

        init {
            orientation = VERTICAL
            gravity = Gravity.START
            add(art, MATCH, WRAP)
            add(title, top = 10)
            add(subtitle, top = 4, bottom = 4)
            pressable(null, 16) {}
        }
    }

    /** One row of the Artists and Folders lists. It is reused while scrolling, so its cover is not rebuilt each time. */
    private inner class GroupRow(val kind: GroupKind) : LinearLayout(app) {
        val cover: ImageView = when (kind) {
            GroupKind.ARTIST -> ImageView(app).apply { roundCorners(28) }
            GroupKind.ALBUM -> ImageView(app).apply { roundCorners(12) }
            GroupKind.FOLDER -> app.iconTile(R.drawable.ic_folder, Theme.c.raised, Theme.c.raised, 14, 16)
                .apply { tint(Theme.c.accent) }
        }
        val title = app.text("", 15f, Theme.c.text, 600, 1)
        val subtitle = app.text("", 12.5f, Theme.c.muted, 400, 1)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(app.dp(20), app.dp(8), app.dp(6), app.dp(8))
            minimumHeight = app.dp(72)
            layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
            add(cover, app.dp(56), app.dp(56), right = 14)
            add(app.column {
                add(title)
                add(subtitle, top = 5)
            }, 0, WRAP, 1f)
            add(app.icon(R.drawable.ic_chevron, Theme.c.muted), app.dp(18), app.dp(18), left = 8, right = 14)
            pressable(null, 0) {}
        }
    }
}
