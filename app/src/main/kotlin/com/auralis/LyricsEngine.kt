package com.auralis

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds lyrics without being asked, the way covers are found: the song being played first, then the
 * rest of the library, one at a time. What is found is saved on the phone for offline use.
 */
internal object LyricsEngine {
    private const val RETRY_MS = 7L * 24L * 3600L * 1000L
    private const val PAUSE_MS = 10L * 60L * 1000L
    private const val GAP_MS = 500L
    /** Songs are read one by one in the background only once the library has been on screen this long. */
    private const val SETTLE_MS = 20_000L

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "Auralis-lyrics-fill").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val lock = Any()
    private val urgent = java.util.ArrayDeque<MusicTrack>()
    private val background = java.util.ArrayDeque<MusicTrack>()
    private val queued = HashSet<Long>()
    /** Songs already dealt with since the app started (or since the network last came back). */
    private val done = HashSet<String>()

    @Volatile private var songs: List<MusicTrack> = emptyList()
    @Volatile private var pausedUntil = 0L
    @Volatile private var app: Context? = null
    @Volatile private var wanted: Uri? = null
    @Volatile private var backgroundNotBefore = 0L
    private var watching = false

    private fun checked(context: Context) = context.getSharedPreferences("lyrics_checked_v2", Context.MODE_PRIVATE)

    /** Changes when a song's title or artist is worked out, so it is then asked about again. */
    private fun signature(t: MusicTrack) = SongKey.hash(t.artist + "\n" + t.title)

    private fun sessionMark(t: MusicTrack) = MetaEngine.keyOf(t) + "\n" + signature(t)

    /** Called with the songs as the library shows them, after every scan and whenever names change. */
    fun onLibrary(context: Context, tracks: List<MusicTrack>) {
        val application = context.applicationContext
        app = application
        songs = tracks
        if (backgroundNotBefore == 0L) backgroundNotBefore = android.os.SystemClock.elapsedRealtime() + SETTLE_MS
        watch(application)
        synchronized(lock) {
            // A song that was playing before the library had been read.
            wanted?.let { uri -> tracks.firstOrNull { it.uri == uri }?.let { urgent.addFirst(it); wanted = null } }
            for (t in tracks) {
                if (t.id in queued || sessionMark(t) in done) continue
                background.addLast(t)
                queued.add(t.id)
            }
        }
        start(application)
    }

    /** The song now playing goes to the front of the line. */
    fun request(context: Context, uri: Uri) {
        val application = context.applicationContext
        app = application
        var track = songs.firstOrNull { it.uri == uri }
        if (track == null) {
            wanted = uri
            // onLibrary may have stored the songs just before the line above: look once more, so the song is not lost.
            track = songs.firstOrNull { it.uri == uri } ?: return
            wanted = null
        }
        synchronized(lock) {
            urgent.clear()
            urgent.addFirst(track)
        }
        start(application)
    }

    /** Called when the network or a lyric setting changes; [again] also retries songs that had nothing. */
    fun kick(context: Context, again: Boolean = false) {
        val application = context.applicationContext
        if (again) checked(application).edit().clear().apply()
        synchronized(lock) { done.clear() }
        pausedUntil = 0L
        onLibrary(application, songs)
    }

    private fun next(): Pair<MusicTrack, Boolean>? = synchronized(lock) {
        urgent.pollFirst()?.let { return@synchronized Pair(it, true) }
        if (System.currentTimeMillis() < pausedUntil) return@synchronized null
        background.pollFirst()?.let {
            queued.remove(it.id)
            Pair(it, false)
        }
    }

    private fun hasWork() = synchronized(lock) {
        urgent.isNotEmpty() || (background.isNotEmpty() && System.currentTimeMillis() >= pausedUntil)
    }

    private fun start(application: Context) {
        if (!running.compareAndSet(false, true)) return
        worker.execute {
            try {
                drain(application)
            } finally {
                running.set(false)
                if (hasWork()) start(application)
            }
        }
    }

    /**
     * Going through every song's lyrics reads each file, which competes with drawing the library and with
     * search right after launch. The song now playing still goes first, straight away.
     */
    private fun settle() {
        while (true) {
            val wait = backgroundNotBefore - android.os.SystemClock.elapsedRealtime()
            if (wait <= 0L) return
            if (synchronized(lock) { urgent.isNotEmpty() }) return
            try { Thread.sleep(minOf(wait, 250L)) } catch (_: InterruptedException) { return }
        }
    }

    private fun drain(application: Context) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        var failures = 0
        while (true) {
            settle()
            val (track, now) = next() ?: return
            runCatching {
                if (LyricsStore.hasTimed(application, track)) return@runCatching
                val prefs = Prefs(application)
                val online = prefs.onlineLyrics && connected(application, !now && prefs.onlineWifiOnly)
                val hash = SongKey.hash(MetaEngine.keyOf(track))
                val stamp = checked(application).getString(hash, null)?.split('|')
                val fresh = stamp != null && stamp.size == 2 && stamp[0] == signature(track) &&
                    System.currentTimeMillis() - (stamp[1].toLongOrNull() ?: 0L) < RETRY_MS
                if (fresh && !now) return@runCatching
                val outcome = LyricsStore.fetch(application, track, if (online) OnlineMode.AUTO else OnlineMode.OFF)
                if (!online) return@runCatching
                if (outcome.unreachable) {
                    failures++
                } else {
                    failures = 0
                    checked(application).edit().putString(hash, signature(track) + "|" + System.currentTimeMillis()).apply()
                }
                Thread.sleep(GAP_MS)
            }
            synchronized(lock) { done.add(sessionMark(track)) }
            if (failures >= 4) {
                // The service is not answering: leave it alone for a while.
                failures = 0
                pausedUntil = System.currentTimeMillis() + PAUSE_MS
                main.postDelayed({ kick(application) }, PAUSE_MS)
            }
        }
    }

    private fun connected(application: Context, unmeteredOnly: Boolean): Boolean = runCatching {
        val manager = application.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val caps = if (manager != null && network != null) manager.getNetworkCapabilities(network) else null
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!unmeteredOnly || !manager!!.isActiveNetworkMetered)
    }.getOrDefault(true)

    @Synchronized
    private fun watch(application: Context) {
        if (watching) return
        watching = true
        runCatching {
            application.getSystemService(ConnectivityManager::class.java)
                ?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { app?.let { kick(it) } }
                })
        }
    }
}
