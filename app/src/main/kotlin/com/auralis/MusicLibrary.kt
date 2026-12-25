package com.auralis

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

internal data class MusicTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val dateAddedSeconds: Long,
    val path: String = "",
    val genre: String = "",
    val trackNumber: Int = 0,
    val year: Int = 0,
    val sizeBytes: Long = 0L,
    val mime: String = ""
) {
    val folderPath: String get() = path.substringBeforeLast('/', "")
    val folderName: String get() = folderPath.substringAfterLast('/').ifBlank { "Storage" }
}

internal fun formatTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val h = total / 3600L
    return if (h > 0) "%d:%02d:%02d".format(h, total / 60 % 60, total % 60)
    else "%d:%02d".format(total / 60, total % 60)
}

internal fun songCount(n: Int): String = if (n == 1) "1 song" else "$n songs"

/** A named group of songs: an album, artist or folder. */
internal class TrackGroup(val key: String, val name: String, val subtitle: String, val tracks: List<MusicTrack>) {
    val cover: MusicTrack? get() = tracks.firstOrNull()
    val durationMs: Long get() = tracks.sumOf { it.durationMs }
}

/** What the library screens show, built once per scan. */
internal class LibraryData(val all: List<MusicTrack>, val tracks: List<MusicTrack>) {
    val byId: Map<Long, MusicTrack> = all.associateBy { it.id }
    val byUri: Map<Uri, MusicTrack> = all.associateBy { it.uri }

    val albums: List<TrackGroup> by lazy {
        tracks.filterNot { Names.isUnknownAlbum(it.album) }
            .groupBy { if (it.albumId > 0) "${it.albumId}" else it.album }.map { (key, list) ->
            val sorted = list.sortedWith(compareBy({ it.trackNumber }, { it.title.lowercase() }))
            val artists = list.map { it.artist }.distinct()
            TrackGroup(key, list[0].album, if (artists.size == 1) artists[0] else "Various artists", sorted)
        }.sortedBy { nameKey(it.name) }
    }
    val artists: List<TrackGroup> by lazy {
        tracks.groupBy { it.artist }.map { (name, list) ->
            val albums = list.map { it.album }.filterNot { Names.isUnknownAlbum(it) }.distinct().size
            val count = if (albums == 0) "" else " · $albums ${if (albums == 1) "album" else "albums"}"
            TrackGroup(name, name, songCount(list.size) + count,
                list.sortedWith(compareBy({ it.album.lowercase() }, { it.trackNumber }, { it.title.lowercase() })))
        }.sortedBy { nameKey(it.name) }
    }
    val folders: List<TrackGroup> by lazy {
        tracks.groupBy { it.folderPath }.map { (path, list) ->
            TrackGroup(path, list[0].folderName, songCount(list.size), list.sortedBy { it.path.lowercase() })
        }.sortedBy { nameKey(it.name) }
    }
    /** Every folder that holds audio, including hidden ones, for the folder filter in Settings. */
    val allFolders: List<Pair<String, Int>> by lazy {
        all.groupBy { it.folderPath }.map { it.key to it.value.size }.sortedBy { it.first.lowercase() }
    }
    val recentlyAdded: List<MusicTrack> by lazy { tracks.sortedByDescending { it.dateAddedSeconds } }

    /** What search looks through, built once per scan (in the background, see [Library.warmSearch]) so the first search does not wait for it. */
    val searchTitles: List<Pair<MusicTrack, String>> by lazy { tracks.map { it to foldTitle(it.title) } }
    val searchDetails: List<Pair<MusicTrack, String>> by lazy {
        tracks.sortedBy { it.title.lowercase() }.map { t ->
            val artist = t.artist.takeUnless { it == "<unknown>" }.orEmpty()
            t to foldTitle("${t.title} $artist ${t.album} ${t.folderName} ${t.path.substringAfterLast('/')}")
        }
    }
}

/** Which songs the listener wants to see. */
internal class LibraryFilter(context: Context) {
    private val prefs = context.getSharedPreferences("auralis.filter", Context.MODE_PRIVATE)
    var minSeconds: Int
        get() = prefs.getInt("min_seconds", 60)
        set(v) = prefs.edit().putInt("min_seconds", v).apply()
    var hiddenFolders: Set<String>
        get() = prefs.getStringSet("hidden", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("hidden", v).apply()

    fun apply(all: List<MusicTrack>): List<MusicTrack> {
        val min = minSeconds * 1000L
        val hidden = hiddenFolders
        return all.filter { (it.durationMs <= 0L || it.durationMs >= min) && it.folderPath !in hidden }
    }
}

/** The scanned library, shared by every screen. */
internal object Library {
    @Volatile var data = LibraryData(emptyList(), emptyList())
        private set
    @Volatile var scanned = false
        private set
    /** When the last scan finished (elapsed realtime), so coming back to the app can tell how old the list is. */
    @Volatile var scannedAt = 0L
        private set

    /** True when no scan has finished yet, or the last one finished more than [ms] ago. */
    fun olderThan(ms: Long): Boolean = !scanned || SystemClock.elapsedRealtime() - scannedAt > ms

    private val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
    /** True while a scan is queued or running, so coming back to the app does not start a second one on top of it. */
    val scanning: Boolean get() = inFlight.get() > 0
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "Auralis-scan").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** The songs exactly as the phone's library lists them, before any artist was read out of a title. */
    @Volatile private var rawTracks: List<MusicTrack> = emptyList()
    /** The [MetaEngine.stamp] the titles and artists in [data] were worked out under. Scan thread only. */
    private var shownStamp = ""

    /** Rescans in the background; [done] gets true when the visible library changed. */
    fun refresh(context: Context, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        inFlight.incrementAndGet()
        executor.execute {
            try {
                scan(app, done)
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    /** Builds the search text now, on the scan thread, rather than on the main thread at the first key typed. */
    private fun warmSearch() {
        runCatching {
            val d = data
            d.searchTitles.size
            d.searchDetails.size
            // Home sorts these as it opens; done here they do not hold up the screen.
            d.albums.size
            d.artists.size
        }
    }

    private fun scan(app: Context, done: (Boolean) -> Unit) {
        if (!scanned) showSaved(app, done)
        val listed = runCatching { MediaLibraryRepository.load(app) }.getOrNull()
        if (listed == null) {
            main.post { done(false) }
            return
        }
        // Nothing saved to show (the first opening): the songs go up as the phone lists them, and the slower work of
        // reading album tags and titles follows while they can already be scrolled and played.
        val early = !scanned
        if (early) {
            val quick = AlbumNames.clean(app, listed, open = false)
            show(app, quick, quick)
            main.post { done(true) }
        }
        val raw = AlbumNames.clean(app, listed)
        val stamp = MetaEngine.stamp(app)
        val changedOnPhone = raw != rawTracks
        // Reading titles and artists is the slow part with many songs. It is only done again when the phone's list,
        // or what is known about its songs, has changed.
        val stale = changedOnPhone || stamp != shownStamp
        rawTracks = raw
        val result = if (stale) MetaEngine.apply(app, raw) else data.all
        shownStamp = stamp
        val visible = LibraryFilter(app).apply(result)
        val changed = visible != data.tracks || result != data.all
        if (changed) data = LibraryData(result, visible)
        scanned = true
        scannedAt = SystemClock.elapsedRealtime()
        // The engine must know the songs before any cover view asks it for one. Only that is needed now:
        // working out which songs to look up online waits until the screens have been told.
        MetaEngine.know(app, raw)
        // The screens are told now. The lyrics line-up below walks every song, and nothing drawn needs it:
        // a song that starts playing before it has finished is remembered by LyricsEngine.request and
        // picked up by onLibrary.
        if (!early || changed) main.post { done(changed) }
        if (stale) LibraryCache.save(app, raw, result, stamp)
        warmSearch()
        MetaEngine.onLibrary(app, raw)
        LyricsEngine.onLibrary(app, visible)
    }

    /** Makes [all] the library the screens read. */
    private fun show(app: Context, raw: List<MusicTrack>, all: List<MusicTrack>) {
        data = LibraryData(all, LibraryFilter(app).apply(all))
        MetaEngine.know(app, raw)
        // Home needs these as it draws; sorted here they do not hold up the screen.
        data.albums.size
        data.artists.size
        scanned = true
    }

    /**
     * The list saved last time is shown first, just as it was, so opening does not depend on how many songs there
     * are beyond reading one file. The scan that follows then adds new songs and drops deleted ones.
     */
    private fun showSaved(app: Context, done: (Boolean) -> Unit) {
        runCatching {
            val saved = LibraryCache.load(app) ?: return
            if (saved.raw.isEmpty()) return
            val all = saved.shown ?: MetaEngine.apply(app, saved.raw)
            rawTracks = saved.raw
            shownStamp = if (saved.shown != null) saved.stamp else ""
            show(app, saved.raw, all)
            main.post { done(true) }
            // Read here, so the first cover asked for does not read it on the main thread.
            MetaEngine.warm(app)
        }
    }

    /** Shows the library again with what has been found out since the scan (an artist read from a title, say). */
    fun reapply(context: Context, done: () -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val raw = rawTracks
            if (raw.isNotEmpty()) {
                val stamp = MetaEngine.stamp(app)
                val result = MetaEngine.apply(app, raw)
                shownStamp = stamp
                val visible = LibraryFilter(app).apply(result)
                if (visible != data.tracks || result != data.all) data = LibraryData(result, visible)
                LibraryCache.save(app, raw, result, stamp)
                LyricsEngine.onLibrary(app, visible)
            }
            main.post { done() }
            warmSearch()
        }
    }
}

internal object MediaLibraryRepository {
    fun load(context: Context): List<MusicTrack> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= 30) projection.add("genre")
        val genres = if (Build.VERSION.SDK_INT >= 30) emptyMap() else legacyGenres(context)
        val result = ArrayList<MusicTrack>()
        context.contentResolver.query(
            collection, projection.toTypedArray(), "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        )?.use { c ->
            fun col(name: String) = c.getColumnIndex(name)
            val id = col(MediaStore.Audio.Media._ID)
            val title = col(MediaStore.Audio.Media.TITLE)
            val artist = col(MediaStore.Audio.Media.ARTIST)
            val album = col(MediaStore.Audio.Media.ALBUM)
            val albumId = col(MediaStore.Audio.Media.ALBUM_ID)
            val duration = col(MediaStore.Audio.Media.DURATION)
            val added = col(MediaStore.Audio.Media.DATE_ADDED)
            val data = col(MediaStore.Audio.Media.DATA)
            val number = col(MediaStore.Audio.Media.TRACK)
            val year = col(MediaStore.Audio.Media.YEAR)
            val size = col(MediaStore.Audio.Media.SIZE)
            val mime = col(MediaStore.Audio.Media.MIME_TYPE)
            val genre = col("genre")
            fun text(i: Int): String = if (i < 0) "" else c.getString(i)?.takeIf { it != "<unknown>" } ?: ""
            while (c.moveToNext()) {
                val key = c.getLong(id)
                result.add(MusicTrack(
                    id = key,
                    uri = ContentUris.withAppendedId(collection, key),
                    title = text(title).ifBlank { text(data).substringAfterLast('/').ifBlank { "Unknown title" } },
                    artist = text(artist).ifBlank { "Unknown artist" },
                    album = text(album).ifBlank { UNKNOWN_ALBUM },
                    albumId = c.getLong(albumId),
                    durationMs = c.getLong(duration).coerceAtLeast(0L),
                    dateAddedSeconds = c.getLong(added).coerceAtLeast(0L),
                    path = text(data),
                    genre = if (Build.VERSION.SDK_INT >= 30) text(genre) else genres[key].orEmpty(),
                    trackNumber = if (number < 0) 0 else c.getInt(number),
                    year = if (year < 0) 0 else c.getInt(year),
                    sizeBytes = if (size < 0) 0L else c.getLong(size),
                    mime = text(mime)
                ))
            }
        } ?: throw IllegalStateException("The media library is unavailable")
        return result
    }

    private fun legacyGenres(context: Context): Map<Long, String> = runCatching {
        val map = HashMap<Long, String>()
        context.contentResolver.query(MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME), null, null, null)?.use { genres ->
            while (genres.moveToNext()) {
                val name = genres.getString(1) ?: continue
                val members = MediaStore.Audio.Genres.Members.getContentUri("external", genres.getLong(0))
                context.contentResolver.query(members, arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID), null, null, null)
                    ?.use { while (it.moveToNext()) map[it.getLong(0)] = name }
            }
        }
        map
    }.getOrDefault(HashMap())
}

/** Local favourites and user playlists; all metadata stays on the device. */
internal class PlaylistStore(context: Context) {
    private val prefs = context.getSharedPreferences("auralis.library", Context.MODE_PRIVATE)

    fun favourites(): Set<Long> = prefs.getStringSet(KEY_FAVOURITES, emptySet())
        .orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    fun isFavourite(id: Long): Boolean = id in favourites()

    fun toggleFavourite(id: Long): Boolean {
        val values = favourites().toMutableSet()
        val nowFavourite = if (values.remove(id)) false else { values.add(id); true }
        setFavourites(values)
        return nowFavourite
    }

    fun addFavourites(ids: Collection<Long>) = setFavourites(favourites() + ids)

    private fun setFavourites(values: Set<Long>) {
        prefs.edit().putStringSet(KEY_FAVOURITES, values.map { it.toString() }.toSet()).apply()
    }

    fun playlists(): List<String> = playlistObject().keys().asSequence().toList()
        .sortedWith(String.CASE_INSENSITIVE_ORDER)

    fun createPlaylist(name: String): Boolean {
        val clean = name.trim().take(48)
        if (clean.isBlank()) return false
        val o = playlistObject()
        if (o.has(clean)) return false
        o.put(clean, JSONArray())
        savePlaylists(o)
        return true
    }

    fun renamePlaylist(from: String, to: String): Boolean {
        val clean = to.trim().take(48)
        val o = playlistObject()
        val array = o.optJSONArray(from) ?: return false
        if (clean.isBlank() || o.has(clean)) return false
        o.remove(from)
        o.put(clean, array)
        savePlaylists(o)
        // The picture belongs to the playlist, not its name.
        cover(from)?.let { setCover(clean, it) }
        setCover(from, null)
        return true
    }

    /** Adds the songs that are not already in the playlist; returns how many were added. */
    fun addToPlaylist(name: String, ids: List<Long>): Int {
        val current = trackIds(name)
        val fresh = ids.distinct().filter { it !in current }
        if (!playlistObject().has(name)) return 0
        setTracks(name, current + fresh)
        return fresh.size
    }

    fun setTracks(name: String, ids: List<Long>) {
        val o = playlistObject()
        o.put(name, JSONArray().also { a -> ids.forEach { a.put(it) } })
        savePlaylists(o)
    }

    fun trackIds(name: String): List<Long> {
        val array = playlistObject().optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).map { array.optLong(it, -1L) }.filter { it >= 0L }
    }

    fun removeFromPlaylist(name: String, trackId: Long) = setTracks(name, trackIds(name).filter { it != trackId })

    fun deletePlaylist(name: String) {
        val o = playlistObject()
        o.remove(name)
        savePlaylists(o)
        setCover(name, null)
    }

    /** The song (its uri) whose picture the playlist keeps as its own, once one has been found. */
    fun cover(name: String): String? = prefs.getString(COVER_PREFIX + name, null)

    fun setCover(name: String, uri: String?) {
        val edit = prefs.edit()
        if (uri == null) edit.remove(COVER_PREFIX + name) else edit.putString(COVER_PREFIX + name, uri)
        edit.apply()
    }

    private fun playlistObject(): JSONObject = runCatching {
        JSONObject(prefs.getString(KEY_PLAYLISTS, "{}") ?: "{}")
    }.getOrDefault(JSONObject())

    private fun savePlaylists(value: JSONObject) = prefs.edit().putString(KEY_PLAYLISTS, value.toString()).apply()

    private companion object {
        const val KEY_FAVOURITES = "favourites"
        const val KEY_PLAYLISTS = "playlists"
        const val COVER_PREFIX = "playlist_cover:"
    }
}

/** What has been listened to: most-recent first, plus play counts. */
internal object PlayHistory {
    private const val PREFS = "auralis.history"
    private const val KEY = "recent"
    private const val COUNTS = "counts"
    private const val LIMIT = 100

    fun record(context: Context, uri: Uri) {
        val value = uri.toString()
        val list = recent(context).toMutableList()
        list.remove(value)
        list.add(0, value)
        val counts = counts(context)
        counts.put(value, counts.optInt(value, 0) + 1)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, JSONArray(list.take(LIMIT)).toString()).putString(COUNTS, counts.toString()).apply()
    }

    fun recent(context: Context): List<String> = runCatching {
        val array = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]")
        List(array.length()) { array.getString(it) }
    }.getOrDefault(emptyList())

    private fun counts(context: Context): JSONObject = runCatching {
        JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(COUNTS, "{}") ?: "{}")
    }.getOrDefault(JSONObject())

    fun recentTracks(context: Context, data: LibraryData): List<MusicTrack> =
        recent(context).mapNotNull { data.byUri[Uri.parse(it)] }

    fun mostPlayed(context: Context, data: LibraryData): List<MusicTrack> {
        val counts = counts(context)
        return data.tracks.map { it to counts.optInt(it.uri.toString(), 0) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(LIMIT).map { it.first }
    }

    fun playCount(context: Context, uri: Uri): Int = counts(context).optInt(uri.toString(), 0)

    fun clear(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
}

internal fun fileSizeLabel(bytes: Long): String = "%.1f MB".format(bytes / 1048576.0)

internal fun shortFolder(path: String): String =
    path.removePrefix("/storage/emulated/0/").ifBlank { File(path).name }
