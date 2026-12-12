package com.auralis

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lyrics for a song, from every place they can live: the listener's own copy, lyric files next to the
 * song, tags inside the song, lyrics saved from an earlier online search, then the online services.
 * [LyricsResolver] holds the order; this object connects it to the phone.
 */
internal object LyricsStore {
    private const val AGENT = "Auralis/2.0.0 (https://github.com/bmwanje349-lab/Auralis)"
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "Auralis-lyrics").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val latest = AtomicInteger()

    private fun file(context: Context, title: String, artist: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest("$artist\n$title".lowercase().toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, "lyrics").apply { mkdirs() }, "$name.lrc")
    }

    private fun onlineCache(context: Context) = LyricsCache(File(context.filesDir, "lyrics-online"))

    @Volatile private var shelf: LyricsBook? = null

    private fun book(context: Context): LyricsBook = shelf ?: synchronized(this) {
        shelf ?: LyricsBook(File(context.applicationContext.filesDir, "lyrics-songs")).also { shelf = it }
    }

    /** Whether words have been found or added for this song. */
    fun has(context: Context, track: MusicTrack) = book(context).has(MetaEngine.keyOf(track))

    fun hasTimed(context: Context, track: MusicTrack) = book(context).get(MetaEngine.keyOf(track))?.synced == true

    private fun songKey(context: Context, uri: Uri): String =
        MetaEngine.keyFor(uri) ?: LyricsFiles.pathOf(context, uri).ifBlank { uri.toString() }

    /** Told on the main thread, at most every couple of seconds, that the set of songs with lyrics changed. */
    @Volatile var onChanged: (() -> Unit)? = null
    private var telling = false
    private val tell = Runnable {
        telling = false
        onChanged?.invoke()
    }

    private fun changed() {
        main.post {
            if (!telling) {
                telling = true
                main.postDelayed(tell, 2_500L)
            }
        }
    }

    fun hasOwn(context: Context, title: String, artist: String) = file(context, title, artist).exists()

    fun save(context: Context, uri: Uri, title: String, artist: String, text: String): Boolean = runCatching {
        val clean = text.take(LyricsText.TEXT_LIMIT).trim()
        val words = LyricsText.parse(clean)
        if (words == null) false else {
            file(context, title, artist).writeText(clean)
            book(context).put(songKey(context, uri), KeptLyrics(LyricsSource.YOURS, "", words.synced, clean))
            changed()
            true
        }
    }.getOrDefault(false)

    fun remove(context: Context, uri: Uri, title: String, artist: String) {
        file(context, title, artist).delete()
        book(context).remove(songKey(context, uri))
        changed()
    }

    /** The song whose online lyrics are on screen, if they came from online. */
    @Volatile private var shownOnline: Pair<Uri, TrackInfo>? = null

    fun showsOnline(uri: Uri) = shownOnline?.first == uri

    fun reject(context: Context, uri: Uri) {
        val shown = shownOnline?.takeIf { it.first == uri } ?: return
        onlineCache(context.applicationContext).reject(shown.second)
        book(context).remove(songKey(context.applicationContext, uri))
        shownOnline = null
        changed()
    }

    /** Forgets every lyric fetched online and returns how many songs or files went. */
    fun clearOnline(context: Context): Int = runCatching {
        val songs = book(context).removeOnline()
        val files = onlineCache(context.applicationContext).clear()
        changed()
        maxOf(songs, files)
    }.getOrDefault(0)

    /** Looks on a background thread and answers on the main thread. Starting a new look makes older ones stand down. */
    fun load(
        context: Context, uri: Uri, title: String, artist: String, album: String, durationMs: Long,
        mode: OnlineMode, done: (LyricsOutcome) -> Unit
    ) {
        val app = context.applicationContext
        val ticket = latest.incrementAndGet()
        executor.execute {
            val outcome = try {
                val (result, used) = resolve(app, uri, title, artist, album, durationMs, mode) { latest.get() == ticket }
                if (latest.get() == ticket) {
                    val source = result.found?.source
                    shownOnline = if (source == LyricsSource.CACHED || source == LyricsSource.LRCLIB || source == LyricsSource.LYRICS_OVH)
                        Pair(uri, used) else null
                }
                result
            } catch (_: Exception) {
                LyricsOutcome(null, OnlineStatus.NOT_USED)
            }
            main.post { if (latest.get() == ticket) done(outcome) }
        }
    }

    /** Finds and saves a song's words without showing them. Call off the main thread. */
    fun fetch(context: Context, track: MusicTrack, mode: OnlineMode): LyricsOutcome =
        resolve(context.applicationContext, track.uri, track.title, track.artist, track.album, track.durationMs, mode) { true }.first

    private fun resolve(
        app: Context, uri: Uri, title: String, artist: String, album: String, durationMs: Long,
        mode: OnlineMode, stillWanted: () -> Boolean
    ): Pair<LyricsOutcome, TrackInfo> {
        val path = LyricsFiles.pathOf(app, uri)
        val name = path.substringAfterLast('/', "").ifBlank { LyricsFiles.displayName(app, uri) }
        val track = LyricsMatch.info(title, artist, album, durationMs, name)
        val folders = Prefs(app).lyricsFolders
        val key = MetaEngine.keyFor(uri) ?: path.ifBlank { uri.toString() }
        val sources = LyricsSources(
            own = {
                val own = file(app, title, artist)
                if (own.isFile) own.readText() else null
            },
            sidecars = { LyricsFiles.sidecars(app, path, name, track, folders) },
            embedded = { LyricsFiles.embedded(app, uri) },
            kept = { book(app).get(key) }
        )
        val providers = if (mode == OnlineMode.OFF) emptyList() else {
            val http = UrlFetcher(AGENT)
            listOf(LrclibProvider(http), LyricsOvhProvider(http))
        }
        var used = track
        var outcome = LyricsResolver.resolve(track, sources, onlineCache(app), providers, mode, stillWanted)
        // A file named "Title - Artist" is first read as "Artist - Title"; when that finds nothing, read it the other way.
        if (outcome.found == null && outcome.online == OnlineStatus.NO_MATCH && stillWanted()) {
            MetaEngine.alternateFor(uri)?.let { other ->
                val second = LyricsMatch.info(other.title, other.artist, album, durationMs, "")
                val again = LyricsResolver.resolve(second, sources, onlineCache(app), providers, mode, stillWanted)
                if (again.found != null) {
                    outcome = again
                    used = second
                }
            }
        }
        outcome.found?.let { found ->
            val words = KeptLyrics(found.source, found.detail, found.lyrics.synced, LyricsText.format(found.lyrics))
            if (book(app).put(key, words)) changed()
        }
        return Pair(outcome, used)
    }
}
