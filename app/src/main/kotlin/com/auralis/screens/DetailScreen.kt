package com.auralis

import android.view.Gravity
import android.view.View
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView

internal enum class GroupKind { ALBUM, ARTIST, FOLDER }

/** Lists the app builds by itself. */
internal enum class SmartList(val title: String, val icon: Int, val from: Int, val to: Int) {
    // Listed first so that it sits straight below "Songs with game" in the playlists.
    WITH_LYRICS("Songs with lyrics", R.drawable.ic_lyrics, 0xFF2FCB8F.toInt(), 0xFF0F8C86.toInt()),
    FAVOURITES("Favourites", R.drawable.ic_heart_filled, 0xFFFF5A8A.toInt(), 0xFFC026A8.toInt()),
    RECENTLY_PLAYED("Recently played", R.drawable.ic_history, 0xFF22B8E8.toInt(), 0xFF2563D9.toInt()),
    MOST_PLAYED("Most played", R.drawable.ic_chart, 0xFF8B6CFF.toInt(), 0xFF4B35C9.toInt()),
    RECENTLY_ADDED("Just added", R.drawable.ic_clock, 0xFFFFA31F.toInt(), 0xFFF0522B.toInt());

    fun tracks(app: MainActivity, data: LibraryData): List<MusicTrack> = when (this) {
        WITH_LYRICS -> data.tracks.filter { LyricsStore.has(app, it) }.sortedBy { it.title.lowercase() }
        FAVOURITES -> {
            val ids = app.playlists.favourites()
            data.tracks.filter { it.id in ids }
        }
        RECENTLY_PLAYED -> PlayHistory.recentTracks(app, data)
        MOST_PLAYED -> PlayHistory.mostPlayed(app, data)
        RECENTLY_ADDED -> data.recentlyAdded.take(100)
    }
}

internal sealed class DetailSource {
    class Group(val kind: GroupKind, val key: String) : DetailSource()
    class Smart(val list: SmartList) : DetailSource()
    class Playlist(var name: String) : DetailSource()
}

/** An album, artist, folder, playlist or automatic list. */
internal class DetailScreen(app: MainActivity, val source: DetailSource) : Screen(app) {
    private lateinit var list: ListView
    private val headerBox by lazy { app.column { layoutParams = AbsListView.LayoutParams(MATCH, WRAP) } }
    private val adapter: TrackAdapter by lazy {
        TrackAdapter(app, onClick = { i -> app.play(adapter.tracks, i) },
            onMore = { menuFor(it) }, onLong = { menuFor(it) })
    }
    private var headerSignature = ""
    /** Set on coming back to a playlist that was left open; cleared once the list is on the playing song. */
    private var seekPlaying = false

    /** Playlists, the automatic ones included, stay open while the other tabs are visited. */
    val isPlaylist get() = source is DetailSource.Playlist || source is DetailSource.Smart

    fun showPlayingSong() {
        seekPlaying = true
    }

    /** Puts the list where the playing song is, unless that song is already in view. */
    private fun showPlaying() {
        // Right after a restart the player and the songs may not be there yet, so it is tried again.
        if (!seekPlaying || adapter.tracks.isEmpty()) return
        val uri = app.currentUri() ?: return
        seekPlaying = false
        val index = adapter.tracks.indexOfFirst { it.uri == uri }
        if (index < 0) return
        list.post {
            val row = index + list.headerViewsCount
            if (row <= list.firstVisiblePosition || row >= list.lastVisiblePosition) {
                list.setSelectionFromTop(row, if (list.height > 0) list.height / 3 else app.dp(160))
            }
        }
    }

    private fun menuFor(track: MusicTrack) =
        app.trackMenu(track, (source as? DetailSource.Playlist)?.name)

    override fun create(): View = app.column {
        add(app.row {
            setPadding(dp(8), dp(8), dp(8), 0)
            add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            space()
            add(app.iconButton(R.drawable.ic_more, "More options") { pageMenu() }, dp(46), dp(46))
        })
        list = app.plainList()
        list.addHeaderView(headerBox, null, false)
        list.adapter = adapter
        // Once the listener scrolls, the list is theirs and is not moved for them.
        list.setOnTouchListener { _, _ -> seekPlaying = false; false }
        add(list, MATCH, 0, 1f)
        refresh()
    }

    private fun group(): TrackGroup? {
        val s = source as? DetailSource.Group ?: return null
        val data = Library.data
        val all = when (s.kind) {
            GroupKind.ALBUM -> data.albums
            GroupKind.ARTIST -> data.artists
            GroupKind.FOLDER -> data.folders
        }
        return all.firstOrNull { it.key == s.key }
    }

    private fun tracks(): List<MusicTrack> = when (val s = source) {
        is DetailSource.Group -> group()?.tracks.orEmpty()
        is DetailSource.Smart -> s.list.tracks(app, Library.data)
        is DetailSource.Playlist -> app.playlists.trackIds(s.name).mapNotNull { Library.data.byId[it] }
    }

    private fun title(): String = when (val s = source) {
        is DetailSource.Group -> group()?.name ?: ""
        is DetailSource.Smart -> s.list.title
        is DetailSource.Playlist -> s.name
    }

    override fun refresh() {
        if (!::list.isInitialized) return
        val songs = tracks()
        adapter.submit(songs)
        val signature = "${title()}|${songs.joinToString(",") { it.id.toString() }}"
        if (signature != headerSignature) {
            headerSignature = signature
            buildHeader(songs)
        }
        showPlaying()
    }

    /** Shows the first of these songs that has a picture. */
    private fun bindFirstCover(view: ImageView, songs: List<MusicTrack>, i: Int) {
        Artwork.bind(view, songs.getOrNull(i)?.uri, title(), app.dp(200)) { bitmap ->
            if (bitmap == null && i + 1 < minOf(songs.size, 12)) bindFirstCover(view, songs, i + 1)
        }
    }

    private fun buildHeader(songs: List<MusicTrack>) {
        headerBox.removeAllViews()
        val s = source
        val art: View = when {
            s is DetailSource.Smart -> app.iconTile(s.list.icon, s.list.from, s.list.to, 28, 56)
            else -> ImageView(app).apply {
                val round = s is DetailSource.Group && s.kind == GroupKind.ARTIST
                roundCorners(if (round) 100 else 24)
                elevation = app.dpf(10f)
                when {
                    round -> Artwork.bindGroup(this, songs, title(), app.dp(200))
                    s is DetailSource.Playlist -> Artwork.bindPlaylist(this, app.playlists, s.name, songs, app.dp(200))
                    else -> bindFirstCover(this, songs, 0)
                }
            }
        }
        headerBox.add(art, app.dp(200), app.dp(200), top = 4).let {
            (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        }
        headerBox.add(app.text(title(), 24f, Theme.c.text, 760, 2).apply { gravity = Gravity.CENTER_HORIZONTAL },
            left = 24, right = 24, top = 18)
        val total = songs.sumOf { it.durationMs }
        val parts = ArrayList<String>()
        if (s is DetailSource.Group && s.kind == GroupKind.ALBUM) {
            group()?.subtitle?.let { parts.add(it) }
            songs.maxOfOrNull { it.year }?.takeIf { it > 0 }?.let { parts.add("$it") }
        }
        parts.add(songCount(songs.size))
        if (total > 0) parts.add(durationWords(total))
        headerBox.add(app.text(parts.joinToString(" · "), 13f, Theme.c.muted, 500, 2).apply { gravity = Gravity.CENTER_HORIZONTAL },
            left = 24, right = 24, top = 8)
        if (songs.isEmpty()) {
            val hint = when {
                s is DetailSource.Playlist -> "Use the ⋮ menu on any song and choose “Add to playlist”."
                s is DetailSource.Smart && s.list == SmartList.FAVOURITES -> "Tap the heart while a song plays to keep it here."
                s is DetailSource.Smart && s.list == SmartList.WITH_LYRICS -> "Songs appear here as their lyrics are found."
                else -> "Songs will appear here as you listen."
            }
            if (s is DetailSource.Playlist) {
                headerBox.add(app.emptyState(R.drawable.ic_note, "No songs yet",
                    "Add songs from your library. You can also use the ⋮ menu on any song and choose “Add to playlist”.",
                    "Add songs") { app.addSongsTo(s.name) })
            } else headerBox.add(app.emptyState(R.drawable.ic_note, "Nothing here yet", hint))
            return
        }
        headerBox.add(app.row {
            add(app.pillButton("Play", R.drawable.ic_play, true) { app.play(tracks(), 0, false) }, 0, dp(48), 1f, right = 5)
            add(app.pillButton("Shuffle", R.drawable.ic_shuffle, false) { app.shuffle(tracks()) }, 0, dp(48), 1f, left = 5)
        }, left = 20, right = 20, top = 18, bottom = 10)
        if (s is DetailSource.Playlist) {
            headerBox.add(app.pillButton("Add songs", R.drawable.ic_add, false) { app.addSongsTo(s.name) },
                MATCH, app.dp(46), left = 20, right = 20, bottom = 8)
        }
        if (s is DetailSource.Group && s.kind == GroupKind.ARTIST) {
            headerBox.add(app.pillButton("Latest songs and hits online", R.drawable.ic_chart, false) {
                app.openOnlineArtist(0L, title())
            }, MATCH, app.dp(46), left = 20, right = 20, bottom = 8)
            val albums = Library.data.albums.filter { g -> g.tracks.any { it.artist == s.key } }
            if (albums.size > 1) {
                headerBox.add(app.sectionTitle("Albums"))
                headerBox.add(app.strip(20, 14, albums.map { g ->
                    app.coverCard(g.cover, g.name, songCount(g.tracks.size), 124) { app.openGroup(g, GroupKind.ALBUM) }
                }))
                headerBox.add(app.sectionTitle("Songs"))
            }
        }
    }

    private fun pageMenu() {
        val songs = tracks()
        val items = ArrayList<MenuItem>()
        if (songs.isNotEmpty()) {
            items.add(MenuItem(R.drawable.ic_play_next, "Play next") { app.queueTracks(songs, true) })
            items.add(MenuItem(R.drawable.ic_queue, "Add to queue") { app.queueTracks(songs, false) })
            items.add(MenuItem(R.drawable.ic_playlist_add, "Add all to playlist") { app.addToPlaylist(songs) })
            items.add(MenuItem(R.drawable.ic_share, "Share songs") { app.share(songs) })
        }
        val s = source
        if (s is DetailSource.Playlist) {
            items.add(MenuItem(R.drawable.ic_add, "Add songs") { app.addSongsTo(s.name) })
            if (songs.size > 1) items.add(MenuItem(R.drawable.ic_drag, "Change the order") { app.reorderPlaylist(s.name) })
            items.add(MenuItem(R.drawable.ic_edit, "Rename playlist") {
                app.renamePlaylist(s.name) { s.name = it; headerSignature = ""; refresh() }
            })
            items.add(MenuItem(R.drawable.ic_delete, "Delete playlist", danger = true) { app.deletePlaylist(s.name) { app.pop() } })
        }
        if (s is DetailSource.Smart && (s.list == SmartList.RECENTLY_PLAYED || s.list == SmartList.MOST_PLAYED)) {
            items.add(MenuItem(R.drawable.ic_delete, "Clear listening history", danger = true) { app.clearHistory() })
        }
        if (items.isEmpty()) app.toast("Nothing to do here yet")
        else app.sheets.menu(title(), songCount(songs.size), null, items)
    }

    override fun lyricsFound() {
        if (source is DetailSource.Smart && source.list == SmartList.WITH_LYRICS) refresh() else playbackChanged()
    }

    override fun playbackChanged() {
        if (!::list.isInitialized) return
        adapter.notifyDataSetChanged()
        showPlaying()
    }
}

internal fun durationWords(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "${minutes.coerceAtLeast(1)} min"
}
