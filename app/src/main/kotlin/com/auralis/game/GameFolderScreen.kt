package com.auralis

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView

/** The Library playlist that holds every song with a game level. */
internal const val GAME_FOLDER_NAME = "Songs with game"

/** The songs that have a level, and nothing else. */
internal class GameFolderScreen(app: MainActivity) : Screen(app), GameQueue.Listener {
    private lateinit var list: ListView
    private val headerBox by lazy { app.column { layoutParams = AbsListView.LayoutParams(MATCH, WRAP) } }
    private val adapter: TrackAdapter by lazy {
        TrackAdapter(app, false, onClick = { i -> open(adapter.tracks[i]) },
            onMore = { menu(it) }, onLong = { menu(it) })
    }
    private var songs: List<MusicTrack> = emptyList()
    private var shownReady: List<Long>? = null
    private var shownPending: List<Long> = emptyList()
    /** The state line of each song being made or waiting, so a new percentage does not rebuild the page. */
    private val statusViews = HashMap<Long, TextView>()

    override fun create(): View {
        val root = app.column {
            add(app.row {
                setPadding(dp(8), dp(8), dp(8), 0)
                add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            })
            list = app.plainList()
            list.addHeaderView(headerBox, null, false)
            list.adapter = adapter
            add(list, MATCH, 0, 1f)
        }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { GameQueue.add(this@GameFolderScreen); refresh() }
            override fun onViewDetachedFromWindow(v: View) { GameQueue.remove(this@GameFolderScreen) }
        })
        return root
    }

    override fun onGameQueueChanged() = refresh()

    override fun refresh() {
        if (!::list.isInitialized) return
        val ready = GameStore.readyTracks(app, Library.data.tracks)
        val pending = GameQueue.pendingTracks()
        val readyIds = ready.map { it.id }
        val pendingIds = pending.map { it.id }
        if (readyIds == shownReady && pendingIds == shownPending) {
            updateStatus()
            return
        }
        shownReady = readyIds
        shownPending = pendingIds
        songs = ready
        adapter.submit(songs)
        buildHeader(pending)
    }

    override fun playbackChanged() {
        if (::list.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun buildHeader(pending: List<MusicTrack>) {
        headerBox.removeAllViews()
        statusViews.clear()
        headerBox.add(app.iconTile(R.drawable.ic_game, Theme.c.accent, Theme.c.accent2, 32, 36), app.dp(110), app.dp(110), top = 6)
            .let { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
        headerBox.add(app.text(GAME_FOLDER_NAME, 24f, Theme.c.text, 760, 2).apply { gravity = Gravity.CENTER_HORIZONTAL },
            left = 24, right = 24, top = 18)
        val parts = ArrayList<String>()
        if (songs.isNotEmpty()) parts.add(songCount(songs.size) + " ready to play")
        if (pending.isNotEmpty()) parts.add(pending.size.toString() + " being made")
        headerBox.add(app.text(if (parts.isEmpty()) "No games yet" else parts.joinToString(" · "),
            13f, Theme.c.muted, 500, 2).apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 24, right = 24, top = 8)

        if (songs.isEmpty() && pending.isEmpty()) {
            headerBox.add(app.text("Open a song and tap “Make this song a game”.", 13f, Theme.c.muted, 400)
                .apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 32, right = 32, top = 18, bottom = 18)
        }
        if (pending.isNotEmpty()) {
            headerBox.add(app.sectionTitle("Being made"))
            pending.take(MAX_PENDING_ROWS).forEach { headerBox.add(pendingRow(it)) }
            if (pending.size > MAX_PENDING_ROWS) {
                headerBox.add(app.text("and ${pending.size - MAX_PENDING_ROWS} more waiting", 12.5f, Theme.c.muted, 500),
                    left = 20, right = 20, top = 4, bottom = 8)
            }
        }
        if (songs.isNotEmpty()) headerBox.add(app.sectionTitle("Songs"))
    }

    private fun statusText(track: MusicTrack): String =
        if (GameQueue.current?.id == track.id) "Making game · ${(GameQueue.progress * 100).toInt().coerceIn(0, 100)}%"
        else "Waiting"

    private fun updateStatus() {
        for (track in GameQueue.pendingTracks()) statusViews[track.id]?.text = statusText(track)
    }

    /** A song that is being made (turning circle) or waiting for its turn (clock). */
    private fun pendingRow(track: MusicTrack): View {
        val making = GameQueue.current?.id == track.id
        val status = app.text(statusText(track), 12.5f, if (making) Theme.c.accent else Theme.c.muted, 600, 1)
        statusViews[track.id] = status
        return app.row {
            setPadding(dp(20), dp(8), dp(16), dp(8))
            minimumHeight = dp(72)
            add(app.cover(track, 56, 12), dp(56), dp(56), right = 14)
            add(app.column {
                add(app.text(track.title, 15f, Theme.c.text, 600, 1))
                add(status, top = 5)
            }, 0, WRAP, 1f)
            if (making) {
                add(ProgressBar(app).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(Theme.c.accent)
                }, dp(22), dp(22), left = 8)
            } else {
                add(app.icon(R.drawable.ic_clock, Theme.c.muted), dp(20), dp(20), left = 8)
            }
        }
    }

    private fun open(track: MusicTrack) {
        val chart = GameStore.read(app, track)
        if (chart == null) {
            app.toast("That level could not be opened. Make it again from the ⋮ menu.")
            return
        }
        app.openGame(track, chart)
    }

    private companion object {
        const val MAX_PENDING_ROWS = 40
    }

    private fun menu(track: MusicTrack) {
        app.sheets.menu(track.title, track.artist, app.cover(track, 52, 12), listOf(
            MenuItem(R.drawable.ic_game, "Play the game") { open(track) },
            MenuItem(R.drawable.ic_play, "Play the song") { app.play(listOf(track), 0, false) },
            MenuItem(R.drawable.ic_refresh, "Make the level again") {
                GameQueue.enqueue(app, listOf(track), redo = true)
                refresh()
            }
        ))
    }
}
