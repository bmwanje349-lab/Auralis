package com.auralis

import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.view.View
import android.view.Gravity
import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType

// Everything the listener can do with songs, playlists and the player, shared by all screens.

internal fun MainActivity.play(tracks: List<MusicTrack>, index: Int, shuffle: Boolean? = null) {
    if (tracks.isEmpty()) return
    withService {
        it.playQueue(tracks, index, shuffle ?: it.isShuffleEnabled())
        openNowPlaying()
    }
}

internal fun MainActivity.shuffle(tracks: List<MusicTrack>) {
    if (tracks.isNotEmpty()) withService { it.shuffleAll(tracks) }
}

internal fun MainActivity.queueTracks(tracks: List<MusicTrack>, next: Boolean) {
    if (tracks.isEmpty()) return
    withService {
        it.addToQueue(tracks, next)
        val what = if (tracks.size == 1) tracks[0].title else songCount(tracks.size)
        toast(if (next) "$what will play next" else "Added $what to the queue")
    }
}

internal fun MainActivity.favourite(tracks: List<MusicTrack>) {
    playlists.addFavourites(tracks.map { it.id })
    toast("Added to favourites")
    service?.refreshControls()
    listsChanged()
}

internal fun MainActivity.trackMenu(track: MusicTrack, inPlaylist: String? = null, fromPlayer: Boolean = false) {
    val liked = playlists.isFavourite(track.id)
    val items = ArrayList<MenuItem>()
    if (!fromPlayer) {
        items.add(MenuItem(R.drawable.ic_play_next, "Play next") { queueTracks(listOf(track), true) })
        items.add(MenuItem(R.drawable.ic_queue, "Add to queue") { queueTracks(listOf(track), false) })
    }
    items.add(MenuItem(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart,
        if (liked) "Remove from favourites" else "Add to favourites") {
        playlists.toggleFavourite(track.id)
        service?.refreshControls()
        listsChanged()
    })
    items.add(MenuItem(R.drawable.ic_playlist_add, "Add to playlist") { addToPlaylist(listOf(track)) })
    if (!fromPlayer) items.add(when {
        GameQueue.current?.id == track.id ->
            MenuItem(R.drawable.ic_game, "Making game… ${(GameQueue.progress * 100).toInt().coerceIn(0, 100)}%") {
                toast("This song's game is being made. It will appear in Songs with game.")
            }
        GameQueue.isQueued(track) ->
            MenuItem(R.drawable.ic_game, "Waiting to make game") { toast("This song is waiting for its turn to be made.") }
        GameStore.isReady(this, track) -> MenuItem(R.drawable.ic_game, "Play the game") { playGame(track) }
        else -> MenuItem(R.drawable.ic_game, "Make a game level") { makeGameLevels(listOf(track)) }
    })
    if (inPlaylist != null) items.add(MenuItem(R.drawable.ic_close, "Remove from this playlist") {
        playlists.removeFromPlaylist(inPlaylist, track.id)
        listsChanged()
    })
    Library.data.albums.firstOrNull { g -> g.tracks.any { it.id == track.id } }?.let {
        items.add(MenuItem(R.drawable.ic_album, "Go to album") {
            if (fromPlayer) closePlayer()
            openGroup(it, GroupKind.ALBUM)
        })
    }
    items.add(MenuItem(R.drawable.ic_artist, "Go to artist") {
        Library.data.artists.firstOrNull { it.key == track.artist }?.let {
            if (fromPlayer) closePlayer()
            openGroup(it, GroupKind.ARTIST)
        }
    })
    if (fromPlayer) items.add(MenuItem(R.drawable.ic_lyrics, "Add or change lyrics") { lyricsSheet() })
    items.add(MenuItem(R.drawable.ic_share, "Share") { share(listOf(track)) })
    items.add(MenuItem(R.drawable.ic_bell, "Set as ringtone") { setRingtone(track) })
    items.add(MenuItem(R.drawable.ic_info, "Song details") { songDetails(track) })
    items.add(MenuItem(R.drawable.ic_delete, "Delete from phone", danger = true) { deleteTracks(listOf(track)) })
    sheets.menu(track.title, artistAndAlbum(track.artist, track.album), cover(track, 52, 12), items)
}

internal fun MainActivity.groupMenu(group: TrackGroup, kind: GroupKind) {
    val songs = group.tracks
    sheets.menu(group.name, group.subtitle,
        if (kind == GroupKind.ARTIST) groupCover(group.tracks, group.name, 52, 26) else cover(group.cover, 52, 12), listOf(
        MenuItem(R.drawable.ic_play, "Play") { play(songs, 0, false) },
        MenuItem(R.drawable.ic_shuffle, "Shuffle") { shuffle(songs) },
        MenuItem(R.drawable.ic_play_next, "Play next") { queueTracks(songs, true) },
        MenuItem(R.drawable.ic_queue, "Add to queue") { queueTracks(songs, false) },
        MenuItem(R.drawable.ic_playlist_add, "Add to playlist") { addToPlaylist(songs) },
        MenuItem(R.drawable.ic_game, "Make game levels") { makeGameLevels(songs) },
        MenuItem(R.drawable.ic_share, "Share songs") { share(songs) }
    ))
}

// Playlists -----------------------------------------------------------------

internal fun MainActivity.newPlaylist(tracks: List<MusicTrack>) {
    sheets.prompt("New playlist", "Playlist name", "", "Create") { name ->
        when {
            name.isEmpty() -> false
            !playlists.createPlaylist(name) -> { toast("A playlist with that name already exists"); false }
            else -> {
                val clean = name.take(48).trim()
                if (tracks.isNotEmpty()) {
                    playlists.addToPlaylist(clean, tracks.map { it.id })
                    toast("Saved to $clean")
                }
                listsChanged()
                if (tracks.isEmpty()) openPlaylist(clean)
                true
            }
        }
    }
}

internal fun MainActivity.addToPlaylist(tracks: List<MusicTrack>) {
    val items = ArrayList<MenuItem>()
    items.add(MenuItem(R.drawable.ic_add, "New playlist") { newPlaylist(tracks) })
    for (name in playlists.playlists()) {
        items.add(MenuItem(R.drawable.ic_queue, name) {
            val added = playlists.addToPlaylist(name, tracks.map { it.id })
            toast(if (added == 0) "Already in $name" else "Added ${songCount(added)} to $name")
            listsChanged()
        })
    }
    sheets.menu("Add to playlist", songCount(tracks.size), null, items)
}

/** Opens the page for choosing songs from the library to put into this playlist. */
internal fun MainActivity.addSongsTo(playlist: String) {
    sheets.closeAll()
    push(AddSongsScreen(this, playlist))
}

internal fun MainActivity.playlistMenu(name: String) {
    val songs = playlists.trackIds(name).mapNotNull { Library.data.byId[it] }
    sheets.menu(name, songCount(songs.size), null, listOf(
        MenuItem(R.drawable.ic_add, "Add songs") { addSongsTo(name) },
        MenuItem(R.drawable.ic_play, "Play") { play(songs, 0, false) },
        MenuItem(R.drawable.ic_shuffle, "Shuffle") { shuffle(songs) },
        MenuItem(R.drawable.ic_queue, "Add to queue") { queueTracks(songs, false) },
        MenuItem(R.drawable.ic_drag, "Change the order") { reorderPlaylist(name) },
        MenuItem(R.drawable.ic_edit, "Rename") { renamePlaylist(name) {} },
        MenuItem(R.drawable.ic_delete, "Delete playlist", danger = true) { deletePlaylist(name) {} }
    ))
}

internal fun MainActivity.renamePlaylist(name: String, done: (String) -> Unit) {
    sheets.prompt("Rename playlist", "Playlist name", name, "Rename") { next ->
        val clean = next.take(48).trim()
        when {
            clean.isEmpty() -> false
            clean == name -> true
            !playlists.renamePlaylist(name, clean) -> { toast("A playlist with that name already exists"); false }
            else -> { done(clean); listsChanged(); true }
        }
    }
}

internal fun MainActivity.deletePlaylist(name: String, done: () -> Unit) {
    sheets.confirm("Delete “$name”?", "The songs stay on your phone.", "Delete") {
        playlists.deletePlaylist(name)
        done()
        listsChanged()
    }
}

internal fun MainActivity.clearHistory() {
    sheets.confirm("Clear listening history?", "Recently played and Most played start again from empty.", "Clear") {
        PlayHistory.clear(this)
        listsChanged()
    }
}

internal fun MainActivity.reorderPlaylist(name: String) {
    val ids = playlists.trackIds(name).toMutableList()
    sheets.show(fill = true, onClose = { listsChanged() }) { close ->
        add(text("Order of “$name”", 19f, Theme.c.text, 760, 1), left = 22, right = 22, bottom = 10)
        lateinit var list: DragList
        lateinit var adapter: DragAdapter
        val save = { playlists.setTracks(name, ids); adapter.reload() }
        list = DragList(context) { from, to ->
            val visible = ids.filter { Library.data.byId.containsKey(it) }.toMutableList()
            if (from in visible.indices && to in visible.indices) {
                visible.add(to, visible.removeAt(from))
                val hidden = ids.filter { !Library.data.byId.containsKey(it) }
                ids.clear()
                ids.addAll(visible + hidden)
                save()
            }
        }
        adapter = DragAdapter(context, {
            ids.mapNotNull { Library.data.byId[it] }.map { DragItem(it.id, it.title, it.artist, it) }
        }, { -1 }, {}, { i ->
            val visible = ids.filter { Library.data.byId.containsKey(it) }
            visible.getOrNull(i)?.let { ids.remove(it); save() }
        }, { list })
        list.adapter = adapter
        add(list, MATCH, 0, 1f)
        add(pillButton("Done", R.drawable.ic_check, true) { close() }, MATCH, dp(48), left = 22, right = 22, top = 8, bottom = 12)
    }
}

// Queue -----------------------------------------------------------------------

internal fun MainActivity.queueSheet() {
    val current = service ?: return
    if (current.queueSize() == 0) return
    lateinit var list: DragList
    lateinit var adapter: DragAdapter
    var listener: (() -> Unit)? = null
    sheets.show(fill = true, onClose = { listener?.let { current.removeListener(it) } }) { close ->
        val count = text("", 12.5f, Theme.c.muted, 500, 1)
        fun summary() {
            val queue = current.queueSnapshot()
            val left = queue.drop(current.currentQueueIndex() + 1).sumOf { it.durationMs }
            count.text = songCount(queue.size) + if (left > 0) " · ${durationWords(left)} still to come" else ""
        }
        add(row {
            add(column {
                add(text("Queue", 20f, Theme.c.text, 760))
                add(count, top = 5)
            }, 0, WRAP, 1f)
            add(iconButton(R.drawable.ic_save, "Save queue as playlist") {
                val songs = current.queueSnapshot().mapNotNull { Library.data.byUri[it.uri] }
                if (songs.isEmpty()) toast("These songs are not in your library") else newPlaylist(songs)
            }, dp(46), dp(46))
            add(iconButton(R.drawable.ic_clear_all, "Clear upcoming songs") {
                current.clearUpcoming()
                toast("Cleared the other songs")
            }, dp(46), dp(46))
        }, left = 22, right = 10, bottom = 8)
        list = DragList(context) { from, to -> current.moveQueueItem(from, to); adapter.reload() }
        adapter = DragAdapter(context, {
            current.queueSnapshot().map { DragItem(it.uri, it.title, it.artist, Library.data.byUri[it.uri]) }
        }, { current.currentQueueIndex() }, { current.skipToQueueIndex(it) }, { i ->
            current.removeFromQueue(i)
            adapter.reload()
            if (current.queueSize() == 0) close()
        }, { list })
        list.adapter = adapter
        add(list, MATCH, 0, 1f)
        summary()
        list.setSelection((current.currentQueueIndex() - 1).coerceAtLeast(0))
        var seen = ""
        val watch = {
            val state = "${current.currentQueueIndex()}|${current.queueSnapshot().map { it.uri to it.order }.hashCode()}"
            if (state != seen) {
                seen = state
                adapter.reload()
                summary()
            }
        }
        listener = watch
        current.addListener(watch)
    }
}

// Sleep timer and speed ---------------------------------------------------------

internal fun MainActivity.sleepSheet() {
    val current = service ?: return
    val items = ArrayList<MenuItem>()
    val remaining = current.sleepTimerRemainingMs()
    for (minutes in intArrayOf(10, 15, 30, 45, 60, 90)) {
        items.add(MenuItem(R.drawable.ic_timer, "$minutes minutes") {
            current.setSleepTimer(minutes)
            toast("Music will pause in $minutes minutes")
        })
    }
    items.add(MenuItem(R.drawable.ic_note, "At the end of this song", checked = current.sleepsAtEndOfTrack()) {
        current.sleepAtEndOfTrack()
        toast("Music will stop after this song")
    })
    items.add(MenuItem(R.drawable.ic_edit, "Choose the minutes") {
        sheets.prompt("Sleep timer", "Minutes", "", "Start") { value ->
            val minutes = value.toIntOrNull()
            if (minutes == null || minutes !in 1..600) { toast("Enter 1 to 600 minutes"); false }
            else { current.setSleepTimer(minutes); toast("Music will pause in $minutes minutes"); true }
        }
    })
    if (remaining > 0 || current.sleepsAtEndOfTrack()) items.add(MenuItem(R.drawable.ic_close, "Turn the timer off", danger = true) {
        current.setSleepTimer(0)
        toast("Sleep timer off")
    })
    sheets.menu("Sleep timer", if (remaining > 0) "${formatTime(remaining)} left" else "Drift off without leaving music on all night",
        null, items)
}

internal fun MainActivity.speedSheet() {
    val current = service ?: return
    val speeds = floatArrayOf(0.5f, 0.75f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f)
    val items = speeds.map { s ->
        MenuItem(R.drawable.ic_speed, if (s == 1.0f) "Normal" else speedLabel(s), checked = current.playbackSpeed() == s) {
            current.setPlaybackSpeed(s)
            playbackChanged()
        }
    }
    sheets.menu("Playback speed", "The pitch of voices stays natural", null, items)
}

/** The volume on a scale of 0 to 200 percent: the phone's volume up to 100, then the Volume boost. */
internal fun MainActivity.volumeSheet() {
    if (service == null) return
    sheets.show(onClose = { volumeListener = null; volumeChanged() }) { _ ->
        setPadding(dp(22), 0, dp(22), dp(18))
        val percent = text("", 30f, Theme.c.text, 800, 1)
        // The colour is the only sign of how loud it is: green to 100, orange to 150, red past it. No warning text.
        fun showValue(value: Int) {
            percent.text = "$value%"
            percent.setTextColor(VolumeScale.colorAt(value))
        }
        add(text("Volume", 18f, Theme.c.text, 760, 1))
        add(percent, top = 10)
        val slider = SliderView(this@volumeSheet, 0, VolumeScale.MAX_PERCENT, volumePercent(), { v ->
            setVolumePercent(v)
            showValue(v)
        }, onDone = { volumeChanged() })  // when the finger lifts, show where the phone volume really settled
        slider.zoneEdges = intArrayOf(VolumeScale.FULL_PERCENT, VolumeScale.HALFWAY_PERCENT)
        slider.zoneColor = { VolumeScale.colorAt(it) }
        add(slider, top = 14)
        showValue(volumePercent())
        // The phone's buttons, its volume panel and other apps change the volume too: the slider follows them.
        // A finger on the slider wins while it is there.
        volumeListener = { now ->
            if (!slider.touching) {
                slider.value = now
                showValue(now)
            }
        }
    }
}

// Lyrics --------------------------------------------------------------------

/** Edits the words of the song that is playing. */
internal fun MainActivity.editLyrics(current: String) = lyricsEditor(current)

/**
 * A box for the words of the song that is playing: empty to type or paste them, or filled with the words it has now
 * to change them. Saving keeps them as the listener's own lyrics for the song.
 */
private fun MainActivity.lyricsEditor(initial: String) {
    val entry = service?.currentEntry() ?: return
    val editing = initial.isNotBlank()
    sheets.show { close ->
        setPadding(dp(22), 0, dp(22), dp(14))
        add(text(if (editing) "Edit lyrics" else "Lyrics for ${entry.title}", 18f, Theme.c.text, 760, 2))
        if (editing) {
            add(text(entry.title, 13f, Theme.c.muted, 500, 1), top = 4)
            if (LyricsText.parse(initial)?.synced == true) {
                add(text("Keep the time at the start of a line, like [00:12.00], so the words move with the music.",
                    12.5f, Theme.c.muted, 500), top = 8)
            }
        }
        val field = inputField("Paste the words here. Timed [00:12.00] lines will scroll with the music.", initial,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        field.gravity = android.view.Gravity.TOP
        field.minLines = if (editing) 10 else 8
        field.maxLines = if (editing) 14 else 12
        if (editing) field.setSelection(0)
        add(field, top = 14)
        add(pillButton(if (editing) "Save changes" else "Save lyrics", R.drawable.ic_check, true) {
            if (LyricsStore.save(this@lyricsEditor, entry.uri, entry.title, entry.artist, field.text.toString())) {
                close()
                lyricsChanged()
            } else toast("There are no words to save")
        }, MATCH, dp(48), top = 14)
    }
}

internal fun MainActivity.lyricsSheet() {
    val entry = service?.currentEntry() ?: return
    val items = arrayListOf(
        MenuItem(R.drawable.ic_folder, "Import an .lrc or text file") { importLyrics(entry.uri, entry.title, entry.artist) },
        MenuItem(R.drawable.ic_edit, "Type or paste lyrics") { lyricsEditor("") }
    )
    if (!LyricsStore.hasOwn(this, entry.title, entry.artist)) {
        items.add(0, MenuItem(R.drawable.ic_search, "Search online") { lyricsSearchOnline() })
        if (LyricsStore.showsOnline(entry.uri)) items.add(MenuItem(R.drawable.ic_close, "These online lyrics are wrong") {
            LyricsStore.reject(this, entry.uri)
            lyricsChanged()
        })
    }
    if (LyricsStore.hasOwn(this, entry.title, entry.artist)) {
        items.add(MenuItem(R.drawable.ic_delete, "Remove added lyrics", danger = true) {
            LyricsStore.remove(this, entry.uri, entry.title, entry.artist)
            lyricsChanged()
        })
    }
    sheets.menu("Lyrics", entry.title, null, items)
}

// Sharing, ringtones, details and deleting ------------------------------------

internal fun MainActivity.share(tracks: List<MusicTrack>) {
    val songs = tracks.take(100)
    if (songs.isEmpty()) return
    val intent = if (songs.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, songs[0].uri)
            .putExtra(Intent.EXTRA_TEXT, "${songs[0].title} — ${songs[0].artist}")
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(songs.map { it.uri }))
    }
    intent.type = "audio/*"
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val clip = ClipData.newUri(contentResolver, "Music", songs[0].uri)
    songs.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
    intent.clipData = clip
    runCatching { startActivity(Intent.createChooser(intent, "Share music")) }
        .onFailure { toast("No app can share this") }
}

internal fun MainActivity.setRingtone(track: MusicTrack) {
    if (!Settings.System.canWrite(this)) {
        sheets.confirm("Allow ringtone changes", "Android asks you to let MBS Player change system settings. Turn it on, " +
            "come back and choose “Set as ringtone” again.", "Open settings") {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            }.onFailure { toast("Could not open that setting") }
        }
        return
    }
    runCatching { RingtoneManager.setActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE, track.uri) }
        .onSuccess { toast("${track.title} is now your ringtone") }
        .onFailure { toast("This song could not be set as ringtone") }
}

internal fun MainActivity.songDetails(track: MusicTrack) {
    val plays = PlayHistory.playCount(this, track.uri)
    val rows = listOf(
        "Title" to track.title, "Artist" to track.artist, "Album" to track.album, "Genre" to track.genre,
        "Year" to if (track.year > 0) "${track.year}" else "",
        "Length" to formatTime(track.durationMs),
        "Format" to track.mime.substringAfter('/').uppercase(),
        "Size" to if (track.sizeBytes > 0) fileSizeLabel(track.sizeBytes) else "",
        "Bit rate" to if (track.sizeBytes > 0 && track.durationMs > 0) "about ${track.sizeBytes * 8 / track.durationMs} kbps" else "",
        "Times played" to "$plays",
        "File" to shortFolder(track.path)
    )
    sheets.show { _ ->
        setPadding(dp(22), 0, dp(22), dp(14))
        add(text("Song details", 19f, Theme.c.text, 760), bottom = 6)
        for ((name, value) in rows) {
            if (value.isBlank()) continue
            add(text(name, 12f, Theme.c.muted, 600), top = 12)
            add(text(value, 14.5f, Theme.c.text, 500).apply { setTextIsSelectable(true) }, top = 4)
        }
    }
}

/** Deleting is permanent, so Auralis (or Android itself) always asks first. */
internal fun MainActivity.deleteTracks(tracks: List<MusicTrack>) {
    if (tracks.isEmpty()) return
    val uris = tracks.map { it.uri }
    if (Build.VERSION.SDK_INT >= 30) {
        // Android shows its own confirmation for this request.
        runCatching {
            val request = MediaStore.createDeleteRequest(contentResolver, uris)
            startDeletion(request.intentSender, uris, false)
        }.onFailure { toast("These songs could not be deleted") }
        return
    }
    val what = if (tracks.size == 1) "“${tracks[0].title}”" else songCount(tracks.size)
    sheets.confirm("Delete $what?", "The file is removed from this phone. This cannot be undone.", "Delete") {
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestDeletePermission(uris)
        } else removeFiles(uris)
    }
}

internal fun MainActivity.removeFiles(uris: List<Uri>) {
    val gone = ArrayList<Uri>()
    for (uri in uris) {
        try {
            if (contentResolver.delete(uri, null, null) > 0) gone.add(uri)
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                if (gone.isNotEmpty()) deleted(gone)
                try {
                    startDeletion(e.userAction.actionIntent.intentSender, uris - gone.toSet(), true)
                } catch (_: IntentSender.SendIntentException) {
                    toast("This song could not be deleted")
                }
                return
            }
        } catch (_: Exception) {
        }
    }
    if (gone.isEmpty()) toast("Nothing could be deleted") else deleted(gone)
}

internal fun MainActivity.deleted(uris: List<Uri>) {
    service?.forget(uris.toSet())
    toast(if (uris.size == 1) "Song deleted" else "${songCount(uris.size)} deleted")
    rescan(false)
}

internal const val REQUEST_DELETE = 31
internal const val REQUEST_OPEN = 32
internal const val REQUEST_LYRICS = 33
internal const val REQUEST_LYRICS_FOLDER = 34
internal const val REQUEST_AUDIO_PERMISSION = 41
internal const val REQUEST_NOTIFICATION_PERMISSION = 42
internal const val REQUEST_DELETE_PERMISSION = 43

internal fun Activity.pickDocument(type: String, request: Int) {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    @Suppress("DEPRECATION")
    startActivityForResult(intent, request)
}

/** Asks the listener to allow one folder; Android remembers the choice so lyric files in it can be read. */
internal fun Activity.pickFolder(request: Int) {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    @Suppress("DEPRECATION")
    startActivityForResult(intent, request)
}

// The rhythm game ---------------------------------------------------------------

internal fun MainActivity.playGame(track: MusicTrack) {
    val chart = GameStore.read(this, track)
    if (chart == null) {
        toast("That level could not be opened. Make it again from Songs with game.")
        return
    }
    openGame(track, chart)
}

/** Queues songs for analysis; they are made one at a time in the background and then appear in Songs with game. */
internal fun MainActivity.makeGameLevels(tracks: List<MusicTrack>) {
    val todo = tracks.filter { !GameStore.isReady(this, it) }
    if (todo.isEmpty()) {
        toast(if (tracks.size == 1) "This song already has a game level" else "Those songs already have game levels")
        return
    }
    val fresh = todo.filter { !GameQueue.isQueued(it) }
    if (fresh.isEmpty()) {
        toast(when {
            todo.size == 1 && GameQueue.current?.id == todo[0].id -> "This song's game is already being made"
            todo.size == 1 -> "This song is already waiting its turn"
            else -> "Those songs are already being made or waiting"
        })
        return
    }
    // Songs made before, the levels on the phone and the ones in line all count towards the free songs.
    val made = GameQuota.made(this)
    val used = made + GameStore.readyKeys(this) + GameQueue.pendingTracks().map { GameStore.keyOf(it) }
    val (again, unused) = fresh.partition { GameStore.keyOf(it) in used }
    val left = if (premium.owned) unused.size else (GameQuota.FREE + GameQuota.credits(this) - used.size).coerceAtLeast(0)
    val locked = unused.drop(left)
    startGameLevels(again + unused.take(left))
    if (locked.isNotEmpty()) offerMoreGameSongs(locked)
}

/** One effect after the free days: its ad opens that one alone until the app is fully closed. */
internal fun MainActivity.offerEffectsPass(effect: PaidEffect, opened: () -> Unit) {
    ads.loadRewarded()
    sheets.menu(effect.title, "Your ${UseDays.EFFECTS_FREE_DAYS} free days are over.", null, listOf(
        MenuItem(R.drawable.ic_play, "Watch an ad to use it until you close the app") {
            ads.showRewarded {
                EffectsPass.adEarned(effect)
                service?.refreshEffects()
                opened()
            }
        },
        MenuItem(R.drawable.ic_equalizer, "Go premium, both for good · ${premium.price}") { premium.buy() }
    ))
}

/** What the trial gives and what it costs, said in full before Google Play's own sheet. */
internal fun MainActivity.offerTrial() {
    val plan = premium.plan
    val free = plan.freeFor
    val cost = "${plan.price} ${PlanPeriod.every(plan.period)}"
    sheets.show { close ->
        setPadding(dp(22), 0, dp(22), dp(14))
        add(text(if (free != null) "$free free" else "Auralis Premium", 26f, Theme.c.text, 780))
        add(text(if (free != null) "Then $cost." else "$cost.", 15f, Theme.c.text, 600), top = 8)
        for (line in listOf("No banner ads", "Bass boost and stereo widener", "Unlimited game songs",
            "Continue games without ads")) {
            add(row {
                add(icon(R.drawable.ic_check, Theme.c.text), dp(18), dp(18), right = 12)
                add(text(line, 14.5f, Theme.c.text, 550), 0, WRAP, 1f)
            }, top = 14)
        }
        add(silverPill(if (free != null) "Start free trial" else "Subscribe", 24) { close(); premium.subscribe() },
            MATCH, dp(48), top = 22)
        add(text("Renews automatically until you cancel. Cancel any time in Google Play" +
            if (free != null) "; cancel before the free time ends and you pay nothing." else ".",
            12.5f, Theme.c.muted), top = 12)

        // What paying once gives stays folded away above the card until the card is tapped.
        val perks = column {
            visibility = View.GONE
            for (line in listOf("No banner ads, ever", "Bass boost and stereo widener", "Unlimited game songs",
                "Continue games without ads", "One payment, nothing renews")) {
                add(row {
                    add(icon(R.drawable.ic_check, 0xFFE0AC32.toInt()), dp(20), dp(20), right = 12)
                    add(text(line, 14.5f, Theme.c.text, 650), 0, WRAP, 1f)
                }, top = 13)
            }
        }
        var arrow: View? = null
        var hint: TextView? = null
        // The first tap shows what paying once gives; the next one opens Google Play.
        val (card, chevron) = goldCard("Pay once, yours forever", "Tap to see what you get", premium.price) {
            if (perks.visibility == View.VISIBLE) {
                close(); premium.buy()
            } else {
                perks.visibility = View.VISIBLE
                hint?.text = "Tap again to pay"
                arrow?.animate()?.rotation(0f)?.setDuration(180)?.start()
                for (i in 0 until perks.childCount) perks.getChildAt(i).apply {
                    alpha = 0f
                    translationY = dpf(14f)
                    animate().alpha(1f).translationY(0f).setStartDelay(i * 55L).setDuration(220).start()
                }
                // The sheet may now be taller than the screen allows: keep the card in view.
                val sheet = parent as? ScrollView
                sheet?.post { sheet.smoothScrollTo(0, height) }
            }
        }
        arrow = chevron
        hint = (card.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        add(perks, MATCH, WRAP, top = 6)
        add(card, MATCH, WRAP, top = 18)
    }
}

private fun MainActivity.offerMoreGameSongs(locked: List<MusicTrack>) {
    ads.loadRewarded()
    val waiting = if (locked.size == 1) "1 song is waiting" else "${locked.size} songs are waiting"
    sheets.menu("Free game songs used up", "You get ${GameQuota.FREE} free. $waiting.", null, listOf(
        MenuItem(R.drawable.ic_play, "Watch an ad to make 1 song") {
            ads.showRewarded {
                GameQuota.addCredit(this)
                makeGameLevels(locked)
            }
        },
        MenuItem(R.drawable.ic_game, "Go premium · ${premium.price}") { premium.buy() }
    ))
}

private fun MainActivity.startGameLevels(fresh: List<MusicTrack>) {
    if (fresh.isEmpty()) return
    val wasBusy = GameQueue.busy
    GameQueue.enqueue(this, fresh)
    toast(when {
        wasBusy && fresh.size == 1 -> "Waiting. It will be made after the song being made now."
        wasBusy -> "${fresh.size} songs are waiting. They will be made one at a time."
        fresh.size == 1 -> "Making a game level. It will appear in Songs with game."
        else -> "Making ${fresh.size} game levels, one at a time. They will appear in Songs with game."
    })
}
