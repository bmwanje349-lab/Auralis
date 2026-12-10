package com.auralis

import android.view.Gravity
import android.view.View
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListView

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
        songs = GameStore.readyTracks(app, Library.data.tracks)
        adapter.submit(songs)
        buildHeader()
    }

    override fun playbackChanged() {
        if (::list.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun buildHeader() {
        headerBox.removeAllViews()
        headerBox.add(app.iconTile(R.drawable.ic_game, Theme.c.accent, Theme.c.accent2, 32, 36), app.dp(110), app.dp(110), top = 6)
            .let { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
        headerBox.add(app.text(GAME_FOLDER_NAME, 24f, Theme.c.text, 760, 2).apply { gravity = Gravity.CENTER_HORIZONTAL },
            left = 24, right = 24, top = 18)
        headerBox.add(app.text(
            if (songs.isEmpty()) "No games yet" else songCount(songs.size) + " ready to play",
            13f, Theme.c.muted, 500, 2).apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 24, right = 24, top = 8)

        if (songs.isEmpty()) {
            headerBox.add(app.text("Open a song and tap “Make this song a game”.", 13f, Theme.c.muted, 400)
                .apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 32, right = 32, top = 18, bottom = 18)
        } else {
            headerBox.add(app.sectionTitle("Songs"))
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
