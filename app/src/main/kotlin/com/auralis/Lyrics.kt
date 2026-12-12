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

    fun hasOwn(context: Context, title: String, artist: String) = file(context, title, artist).exists()

    fun save(context: Context, title: String, artist: String, text: String): Boolean = runCatching {
        val clean = text.take(LyricsText.TEXT_LIMIT).trim()
        if (LyricsText.parse(clean) == null) false else { file(context, title, artist).writeText(clean); true }
    }.getOrDefault(false)

    fun remove(context: Context, title: String, artist: String) {
        file(context, title, artist).delete()
    }

    /** The song whose online lyrics are on screen, if they came from online. */
    @Volatile private var shownOnline: Pair<Uri, TrackInfo>? = null

    fun showsOnline(uri: Uri) = shownOnline?.first == uri

    fun reject(context: Context, uri: Uri) {
        val shown = shownOnline?.takeIf { it.first == uri } ?: return
        onlineCache(context.applicationContext).reject(shown.second)
        shownOnline = null
    }

    /** Forgets every lyric fetched online and returns how many files went. */
    fun clearOnline(context: Context): Int = runCatching { onlineCache(context.applicationContext).clear() }.getOrDefault(0)

    /** Looks on a background thread and answers on the main thread. Starting a new look makes older ones stand down. */
    fun load(
        context: Context, uri: Uri, title: String, artist: String, album: String, durationMs: Long,
        mode: OnlineMode, done: (LyricsOutcome) -> Unit
    ) {
        val app = context.applicationContext
        val ticket = latest.incrementAndGet()
        executor.execute {
            val outcome = try {
                resolve(app, uri, title, artist, album, durationMs, mode) { latest.get() == ticket }
            } catch (_: Exception) {
                LyricsOutcome(null, OnlineStatus.NOT_USED)
            }
            main.post { if (latest.get() == ticket) done(outcome) }
        }
    }

    private fun resolve(
        app: Context, uri: Uri, title: String, artist: String, album: String, durationMs: Long,
        mode: OnlineMode, stillWanted: () -> Boolean
    ): LyricsOutcome {
        val path = LyricsFiles.pathOf(app, uri)
        val name = path.substringAfterLast('/', "").ifBlank { LyricsFiles.displayName(app, uri) }
        val track = LyricsMatch.info(title, artist, album, durationMs, name)
        val folders = Prefs(app).lyricsFolders
        val sources = LyricsSources(
            own = {
                val own = file(app, title, artist)
                if (own.isFile) own.readText() else null
            },
            sidecars = { LyricsFiles.sidecars(app, path, name, track, folders) },
            embedded = { LyricsFiles.embedded(app, uri) }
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
        if (stillWanted()) {
            val online = outcome.found?.source
            shownOnline = if (online == LyricsSource.CACHED || online == LyricsSource.LRCLIB || online == LyricsSource.LYRICS_OVH)
                Pair(uri, used) else null
        }
        return outcome
    }
}
