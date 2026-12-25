package com.auralis

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal const val UNKNOWN_ARTIST = "Unknown artist"

/** Covers that were found online are kept here; covers read out of a song's own file are not copied. */
internal object ArtFiles {
    private fun originals(context: Context): File = File(context.filesDir, "art").apply { mkdirs() }
    fun thumbs(context: Context): File = File(context.cacheDir, "thumbs").apply { mkdirs() }

    fun original(context: Context, key: String): File = File(originals(context), SongKey.hash(key) + ".img")

    /** Keeps [bytes] as the cover of the song with [key], if they are a real picture. */
    fun save(context: Context, key: String, bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 200 || bounds.outHeight < 200) return false
        return try {
            val target = original(context, key)
            val temp = File(target.path + ".tmp")
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            purgeThumbs(context, key)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Small copies made from this song's cover are stale once its cover changes. */
    fun purgeThumbs(context: Context, key: String) {
        val prefix = SongKey.hash(key)
        thumbs(context).listFiles()?.forEach { if (it.name.startsWith(prefix)) it.delete() }
    }

    fun clearDownloaded(context: Context) {
        originals(context).listFiles()?.forEach { it.delete() }
        thumbs(context).listFiles()?.forEach { it.delete() }
    }

    /** Keeps the small-copy cache from growing without end: the least recently written go first. */
    fun trimThumbs(context: Context, maxBytes: Long = 160L * 1024L * 1024L) {
        val files = thumbs(context).listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }
}

internal interface MetaListener {
    /** Titles or artists shown in the library changed. Called on the main thread. */
    fun onMetadataChanged() {}

    /** A cover was found for [uri]. Called on the main thread. */
    fun onArtworkReady(uri: Uri) {}
}

/**
 * Fills in what a song's own tags leave out: an artist read from the title, and a cover found from the
 * artist and title. Everything shown comes from the song itself or from a catalogue entry that matched
 * its artist, title and length; nothing is borrowed from another song.
 */
internal object MetaEngine {
    private const val AGENT = "Auralis/2.0.0 (https://github.com/bmwanje349-lab/Auralis)"
    private const val ID_RETRY_MS = 14L * 24L * 3600L * 1000L
    private const val ART_RETRY_MS = 7L * 24L * 3600L * 1000L
    private const val PAUSE_MS = 10L * 60L * 1000L
    private const val MAX_URGENT = 400
    /** Covers are fetched this many at a time. */
    private const val WORKERS = 3

    private class Job(val key: String, val track: MusicTrack, val needArt: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newFixedThreadPool(WORKERS) { r -> Thread(r, "Auralis-meta").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArrayList<MetaListener>()
    private val running = AtomicInteger(0)
    private val failures = AtomicInteger(0)
    /** Songs being looked up right now, so two workers never take the same one. */
    private val busy = HashSet<String>()
    private val lock = Any()
    private val urgent = java.util.ArrayDeque<Job>()
    private val background = java.util.ArrayDeque<Job>()
    private val queued = HashSet<String>()
    private val finished = HashSet<String>()

    @Volatile private var store: MetaStore? = null
    @Volatile private var raw: Map<Uri, MusicTrack> = emptyMap()
    @Volatile private var pausedUntil = 0L
    @Volatile private var started = false
    @Volatile private var app: Context? = null

    fun addListener(l: MetaListener) { listeners.addIfAbsent(l) }
    fun removeListener(l: MetaListener) { listeners.remove(l) }

    private fun storeOf(context: Context): MetaStore =
        store ?: synchronized(lock) {
            store ?: MetaStore(File(context.filesDir, "meta/songs.json")).also { store = it }
        }

    internal fun keyOf(t: MusicTrack): String = t.path.ifBlank { t.uri.toString() }

    /** The key a song's online cover is kept under; null for a song the library has not listed. */
    fun keyFor(uri: Uri): String? = raw[uri]?.let { keyOf(it) }
    private fun fileNameOf(t: MusicTrack): String = t.path.substringAfterLast('/', "")

    /** Changes whenever [apply] could read the same songs differently: a new install of the app, or new facts saved. */
    fun stamp(context: Context): String {
        val application = context.applicationContext
        val installed = runCatching {
            application.packageManager.getPackageInfo(application.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val facts = File(application.filesDir, "meta/songs.json")
        return "$installed:${facts.lastModified()}:${facts.length()}"
    }

    /** Reads the saved facts ahead of the first time they are asked for. */
    fun warm(context: Context) {
        storeOf(context.applicationContext).size()
    }

    /** The tracks as the listener should see them: an artist read from the title where the tags have none. */
    fun apply(context: Context, tracks: List<MusicTrack>): List<MusicTrack> {
        val s = storeOf(context.applicationContext)
        val known = tracks.filterNot { Names.isUnknownArtist(it.artist) }.map { it.artist }.distinct()
        val index = TitleSplitter.Known(known)
        return tracks.map { t ->
            if (!Names.isUnknownArtist(t.artist)) {
                t
            } else {
                val patch = MetaRules.patch(t.title, t.artist, fileNameOf(t), s.get(keyOf(t)))
                    ?: index.split(t.title, fileNameOf(t))
                if (patch != null) {
                    t.copy(title = patch.title, artist = patch.artist)
                } else {
                    // Artist not known yet: the title is still shown as clean, spaced words.
                    val clean = TitleSplitter.whole(t.title, fileNameOf(t))
                    if (clean.isBlank()) t else t.copy(title = clean)
                }
            }
        }
    }

    /**
     * The other way a name such as "Title - Artist" can be read, for a song whose artist no catalogue has
     * confirmed yet. Null when the artist is known or confirmed, or the name has no second reading.
     */
    fun alternateFor(uri: Uri): Identity? {
        val track = raw[uri] ?: return null
        if (!Names.isUnknownArtist(track.artist)) return null
        val saved = app?.let { storeOf(it).get(keyOf(track)) }
        if (saved != null && saved.artist.isNotBlank()) return null
        return TitleSplitter.guesses(track.title, fileNameOf(track)).getOrNull(1)?.let { Identity(it.title, it.artist) }
    }

    /** Makes the songs known by address, so a cover view can ask for one; the rest of [onLibrary] can follow. */
    fun know(context: Context, tracks: List<MusicTrack>) {
        app = context.applicationContext
        raw = tracks.associateBy { it.uri }
    }

    /** Called after every library scan. Queues the songs whose artist is still unknown. */
    fun onLibrary(context: Context, tracks: List<MusicTrack>) {
        val application = context.applicationContext
        app = application
        raw = tracks.associateBy { it.uri }
        startWatching(application)
        val s = storeOf(application)
        val now = System.currentTimeMillis()
        var added = false
        synchronized(lock) {
            for (t in tracks) {
                val key = keyOf(t)
                if (key in queued) continue
                if (!MetaRules.needsIdentity(t.artist, s.get(key), now, ID_RETRY_MS)) continue
                background.addLast(Job(key, t, false))
                queued.add(key)
                added = true
            }
        }
        if (added) ensureRunning(application)
        worker.execute { runCatching { ArtFiles.trimThumbs(application) } }
    }

    /** A cover view found nothing in the song's own file: look for one online, once. */
    fun requestArt(context: Context, uri: Uri) {
        val application = context.applicationContext
        if (!Prefs(application).onlineArtwork) return
        val track = raw[uri] ?: return
        val key = keyOf(track)
        val s = storeOf(application)
        if (!MetaRules.needsArt(s.get(key), System.currentTimeMillis(), ART_RETRY_MS)) return
        synchronized(lock) {
            if (key in finished || key in busy) return
            // A song asked for again is moved to the front: what is on screen now matters most.
            val queuedAlready = urgent.firstOrNull { it.key == key }
            if (queuedAlready != null) {
                urgent.remove(queuedAlready)
                urgent.addFirst(queuedAlready)
            } else {
                urgent.addFirst(Job(key, track, true))
                queued.add(key)
                while (urgent.size > MAX_URGENT) queued.remove(urgent.removeLast().key)
            }
        }
        ensureRunning(application)
    }

    /** Called when the network comes back or a setting changes. */
    fun kick(context: Context) {
        val application = context.applicationContext
        synchronized(lock) { finished.clear() }
        pausedUntil = 0L
        worker.execute { onLibrary(application, raw.values.toList()) }
    }

    /** Forgets every "nothing found" so songs are looked up again. */
    fun lookAgain(context: Context) {
        val application = context.applicationContext
        storeOf(application).forgetMisses()
        storeOf(application).flush()
        Artwork.forget()
        kick(application)
        main.post { listeners.forEach { it.onMetadataChanged() } }
    }

    fun clearDownloaded(context: Context) {
        val application = context.applicationContext
        ArtFiles.clearDownloaded(application)
        storeOf(application).forgetMisses()
        storeOf(application).flush()
        Artwork.forget()
    }

    private fun hasWork(): Boolean = synchronized(lock) { urgent.isNotEmpty() || background.isNotEmpty() }

    private fun next(): Job? = synchronized(lock) {
        while (true) {
            val job = urgent.pollFirst() ?: background.pollFirst() ?: break
            if (busy.add(job.key)) return@synchronized job
        }
        null
    }

    private fun finish(job: Job, done: Boolean) {
        synchronized(lock) {
            queued.remove(job.key)
            busy.remove(job.key)
            if (done && job.needArt) finished.add(job.key)
        }
    }

    private fun dropAll() {
        synchronized(lock) {
            urgent.clear()
            background.clear()
            queued.clear()
        }
    }

    private fun ensureRunning(application: Context) {
        while (true) {
            val active = running.get()
            if (active >= WORKERS) return
            if (!running.compareAndSet(active, active + 1)) continue
            worker.execute {
                try {
                    drain(application)
                } finally {
                    if (running.decrementAndGet() == 0 && hasWork() && System.currentTimeMillis() >= pausedUntil) {
                        ensureRunning(application)
                    }
                }
            }
        }
    }

    private fun drain(application: Context) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        val http = UrlFetcher(AGENT)
        val resolver = MetaResolver(listOf(DeezerCatalog(http), ITunesCatalog(http), MusicBrainzCatalog(http)), UrlImageFetcher(AGENT))
        val s = storeOf(application)
        try {
            while (true) {
                if (System.currentTimeMillis() < pausedUntil) return
                val prefs = Prefs(application)
                if (!prefs.onlineArtwork || !networkAllowed(application, prefs.onlineWifiOnly)) {
                    dropAll()
                    return
                }
                val job = next() ?: return
                val record = s.get(job.key)
                val confirmed = record != null && record.artist.isNotBlank()
                val request = ResolveRequest(
                    rawTitle = if (record != null && confirmed) record.title.ifBlank { job.track.title } else job.track.title,
                    artist = if (record != null && confirmed) record.artist else job.track.artist,
                    album = job.track.album,
                    durationMs = job.track.durationMs,
                    fileName = fileNameOf(job.track),
                    needArt = job.needArt
                )
                val resolution = runCatching { resolver.resolve(request) }.getOrNull()
                if (resolution == null) {
                    failures.incrementAndGet()
                    finish(job, false)
                } else {
                    handle(application, s, job, record ?: SongRecord(), resolution)
                    finish(job, !resolution.failed)
                    // Only silence from every service counts; one busy service must not stall the rest.
                    if (resolution.unreachable) failures.incrementAndGet() else failures.set(0)
                }
                if (failures.get() >= 6) {
                    failures.set(0)
                    pausedUntil = System.currentTimeMillis() + PAUSE_MS
                    dropAll()
                    return
                }
                Thread.sleep(300L)
            }
        } finally {
            s.flush()
        }
    }

    @Synchronized
    private fun handle(application: Context, s: MetaStore, job: Job, old: SongRecord, result: Resolution) {
        val now = System.currentTimeMillis()
        // Read again: another worker may have saved something for this song meanwhile.
        var record = s.get(job.key) ?: old
        val identity = result.identity
        var metaChanged = false
        if (identity != null) {
            metaChanged = old.artist != identity.artist || old.title != identity.title
            record = record.copy(title = identity.title, artist = identity.artist, idChecked = now)
        } else if (!result.failed && Names.isUnknownArtist(job.track.artist) && old.artist.isBlank()) {
            record = record.copy(idChecked = now)
        }
        var artReady = false
        if (job.needArt) {
            val art = result.art
            if (art != null && ArtFiles.save(application, job.key, art)) {
                artReady = true
                record = record.copy(artMiss = 0L)
            } else if (!result.failed) {
                record = record.copy(artMiss = now)
            }
        }
        s.put(job.key, record)
        if (metaChanged) {
            s.flush()
            announceMetadata(application)
        }
        if (artReady) {
            val uri = job.track.uri
            main.post {
                Artwork.arrived(uri)
                listeners.forEach { it.onArtworkReady(uri) }
            }
        }
    }

    private val metaNotice = Runnable {
        val application = app
        if (application != null) {
            Library.reapply(application) { listeners.forEach { it.onMetadataChanged() } }
        }
    }

    private fun announceMetadata(application: Context) {
        app = application
        main.removeCallbacks(metaNotice)
        main.postDelayed(metaNotice, 400L)
    }

    private fun networkAllowed(application: Context, wifiOnly: Boolean): Boolean = runCatching {
        val manager = application.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val caps = if (manager != null && network != null) manager.getNetworkCapabilities(network) else null
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!wifiOnly || !manager!!.isActiveNetworkMetered)
    }.getOrDefault(true)

    private fun startWatching(application: Context) {
        if (started) return
        started = true
        runCatching {
            val manager = application.getSystemService(ConnectivityManager::class.java)
            manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { kick(application) }
            })
        }
    }
}
