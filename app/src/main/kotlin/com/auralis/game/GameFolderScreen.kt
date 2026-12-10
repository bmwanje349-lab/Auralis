package com.auralis

import android.view.Gravity
import android.view.View
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListView

/** The Library folder that holds every song with a game level. */
internal const val GAME_FOLDER_KEY = "\u0000auralis.game.folder"
internal const val GAME_FOLDER_NAME = "Songs with game"

/** The songs that have a level, with progress on the ones being made. */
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
            if (songs.isEmpty()) "Tap tiles to the beat of your own music" else songCount(songs.size) + " ready to play",
            13f, Theme.c.muted, 500, 2).apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 24, right = 24, top = 8)

        val current = GameQueue.current
        if (current != null) {
            val percent = (GameQueue.progress * 100).toInt().coerceIn(0, 100)
            headerBox.add(app.column {
                background = app.box(Theme.c.raised, 20)
                setPadding(dp(18), dp(16), dp(18), dp(16))
                add(app.row {
                    add(app.column {
                        add(app.text("Making a level…", 12f, Theme.c.accent, 760, 1))
                        add(app.text(current.title, 15f, Theme.c.text, 640, 1), top = 5)
                    }, 0, WRAP, 1f)
                    add(app.text("$percent%", 14f, Theme.c.text, 700, 1), WRAP, WRAP, left = 10)
                })
                add(app.row {
                    background = app.box(Theme.c.line, 4)
                    val done = GameQueue.progress.coerceIn(0.02f, 1f)
                    add(View(app).apply { background = app.accentFill(4) }, 0, dp(6), done)
                    add(View(app), 0, dp(6), 1f - done)
                }, MATCH, dp(6), top = 14)
                add(app.row {
                    val waiting = GameQueue.waitingCount
                    add(app.text(if (waiting > 0) "$waiting more waiting · one song at a time" else "Last one", 12f,
                        Theme.c.muted, 500, 1), 0, WRAP, 1f)
                    add(app.text("Stop", 13f, Theme.c.accent, 700, 1).apply {
                        setPadding(dp(10), dp(6), dp(2), dp(6))
                        pressable(null, 10) { GameQueue.clear() }
                    }, WRAP, WRAP)
                }, top = 10)
            }, left = 20, right = 20, top = 22)
        } else {
            headerBox.add(app.pillButton("Make levels for all my songs", R.drawable.ic_game, true) {
                app.sheets.confirm("Make levels for every song?",
                    "Auralis listens to your songs one at a time in the background, so music keeps playing smoothly. " +
                        "A big library can take a while, and you can keep using the app.", "Start") {
                    GameQueue.enqueue(app, Library.data.tracks)
                }
            }, MATCH, app.dp(50), left = 20, right = 20, top = 22)
        }
        if (GameQueue.failedCount > 0 && current == null) {
            headerBox.add(app.text("${songCount(GameQueue.failedCount)} could not be used (too short, too long or unreadable).",
                12f, Theme.c.muted, 500).apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 28, right = 28, top = 12)
        }
        if (songs.isEmpty() && current == null) {
            headerBox.add(app.text("Or press and hold songs in your library and choose “Make game levels”. " +
                "Finished songs appear here.", 13f, Theme.c.muted, 400)
                .apply { gravity = Gravity.CENTER_HORIZONTAL }, left = 32, right = 32, top = 18, bottom = 18)
        } else if (songs.isNotEmpty()) {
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
