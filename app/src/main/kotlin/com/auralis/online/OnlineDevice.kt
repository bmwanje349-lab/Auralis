package com.auralis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

// The phone side of the online Music page: where it saves things, which country it is in,
// online pictures and the 30 second previews.

private fun fileName(key: String): String =
    MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

/** Removes the oldest files until the folder fits [limit] bytes. */
private fun trim(folder: File, limit: Long) {
    val files = folder.listFiles() ?: return
    var total = files.sumOf { it.length() }
    for (file in files.sortedBy { it.lastModified() }) {
        if (total <= limit) return
        total -= file.length()
        file.delete()
    }
}

private class FileCache(private val folder: File) : PageCache {
    @Synchronized
    override fun read(key: String): Pair<String, Long>? = runCatching {
        val file = File(folder, fileName(key))
        if (!file.isFile) null else file.readText() to file.lastModified()
    }.getOrNull()

    @Synchronized
    override fun write(key: String, body: String) {
        runCatching {
            folder.mkdirs()
            File(folder, fileName(key)).writeText(body)
            trim(folder, 8_000_000L)
        }
    }
}

/**
 * Threads for work that goes on while the listener looks at a spinner. They run behind the screen: a new thread
 * starts with the priority of the one that made it, which here is the screen's own, and a dozen of them reading
 * charts at that priority leave the screen no time to answer a tap on a tab.
 */
internal fun backgroundThreads(name: String): ThreadFactory = ThreadFactory { task ->
    Thread({
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        task.run()
    }, name).apply { isDaemon = true }
}

internal object Online {
    private val executor = Executors.newFixedThreadPool(3, backgroundThreads("Auralis-online"))
    private val main = Handler(Looper.getMainLooper())
    private var music: OnlineMusic? = null

    @Synchronized
    private fun music(context: Context): OnlineMusic = music ?: OnlineMusic(
        UrlFetcher("Auralis/2.1 (Android music player)"),
        FileCache(File(context.applicationContext.cacheDir, "online-pages"))
    ).also { music = it }

    const val OFFLINE_MESSAGE = "You're offline. Check your connection and try again."

    fun problemMessage(problem: OnlineProblem): String = when (problem) {
        OnlineProblem.OFFLINE -> OFFLINE_MESSAGE
        OnlineProblem.BUSY -> "The music service is busy. Try again in a minute."
        OnlineProblem.UNAVAILABLE -> "Couldn't refresh. Try again in a moment."
    }

    /** True when the phone has no network at all, known at once without asking anyone. */
    fun isOffline(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
    }.getOrDefault(false)

    /** Runs [work] away from the screen and hands the answer back on the screen's thread. */
    fun <T> load(app: MainActivity, work: (OnlineMusic) -> T, failed: () -> Unit = {}, done: (T) -> Unit) {
        val repository = music(app)
        executor.execute {
            val result = runCatching { work(repository) }.getOrNull()
            main.post {
                if (!app.isDestroyed) {
                    if (result == null) failed() else done(result)
                }
            }
        }
    }

    /** The country the phone is in, worked out on the phone. No permission or account is needed. */
    fun detectedCountry(context: Context): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        val zone = runCatching {
            android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().id)
        }.getOrNull()
        return ChartCountry.pick(phone?.networkCountryIso, phone?.simCountryIso, zone,
            context.resources.configuration.locales[0]?.country)
    }

    fun countryName(code: String): String = Countries.name(code)
}

/** Online covers, kept in memory and in a small folder so they are not downloaded again. */
internal object RemoteArt {
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 12).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024 + 1
    }
    private val executor = Executors.newFixedThreadPool(4, backgroundThreads("Auralis-online-art"))
    private val main = Handler(Looper.getMainLooper())
    private val fetcher = UrlImageFetcher("Auralis/2.1 (Android music player)", 2_000_000)
    private var written = 0

    /**
     * Shows the picture at [url] in [view]. When it cannot be had, [fallback] is tried, and until then, or when
     * neither can be had, the coloured placeholder stays.
     */
    fun bind(view: ImageView, url: String, seed: String, px: Int, fallback: String = "") {
        val size = if (px <= 200) 200 else if (px <= 420) 400 else 800
        val addresses = listOf(url, fallback).filter { it.isNotEmpty() }.map { ArtUrls.sized(it, size) }.distinct()
        val address = addresses.firstOrNull().orEmpty()
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        if (view.tag == address && view.drawable is android.graphics.drawable.BitmapDrawable) return
        view.tag = address
        val ready = memory.get(address)
        if (ready != null) {
            view.setImageBitmap(ready)
            return
        }
        view.setImageDrawable(PlaceholderCover(seed))
        if (address.isEmpty()) return
        val folder = File(view.context.applicationContext.cacheDir, "online-art")
        executor.execute {
            if (view.tag != address) return@execute
            val bitmap = addresses.firstNotNullOfOrNull { load(folder, it) } ?: return@execute
            memory.put(address, bitmap)
            main.post { if (view.tag == address) view.setImageBitmap(bitmap) }
        }
    }

    /** One picture from the saved copy or the internet; a damaged saved copy is thrown away, and one more try is made. */
    private fun load(folder: File, address: String): Bitmap? {
        val file = File(folder, fileName(address))
        if (file.isFile) {
            val saved = runCatching { decode(file.readBytes()) }.getOrNull()
            if (saved != null) return saved
            runCatching { file.delete() }
        }
        for (attempt in 0..1) {
            val bytes = runCatching { fetcher.get(address) }.getOrNull()
            val bitmap = bytes?.let { decode(it) }
            if (bytes != null && bitmap != null) {
                runCatching {
                    folder.mkdirs()
                    file.writeBytes(bytes)
                    if (++written % 40 == 0) trim(folder, 25_000_000L)
                }
                return bitmap
            }
            if (attempt == 0) runCatching { Thread.sleep(400L) }
        }
        return null
    }

    private fun decode(bytes: ByteArray): Bitmap? =
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
}

/**
 * Streams one 30 second preview at a time; nothing is saved. It borrows the speaker, so the listener's
 * own song pauses and carries on when the preview ends.
 */
internal class PreviewPlayer(context: Context, private val onChange: () -> Unit, private val onFail: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var player: MediaPlayer? = null
    private var ready = false

    var song: OnlineSong? = null
        private set

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> stop()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.setVolume(0.2f, 0.2f)
                AudioManager.AUDIOFOCUS_GAIN -> player?.setVolume(1f, 1f)
            }
        }, Handler(Looper.getMainLooper()))
        .build()

    fun isPlaying(other: OnlineSong): Boolean =
        song?.previewUrl == other.previewUrl && other.previewUrl.isNotEmpty()

    fun toggle(next: OnlineSong) {
        if (isPlaying(next)) stop() else start(next)
    }

    private fun start(next: OnlineSong) {
        release()
        if (next.previewUrl.isEmpty() || manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            stop()
            onFail()
            return
        }
        song = next
        val created = MediaPlayer()
        player = created
        runCatching {
            created.setAudioAttributes(attributes)
            created.setDataSource(next.previewUrl)
            created.setOnPreparedListener {
                if (player === it) {
                    ready = true
                    it.start()
                    onChange()
                }
            }
            created.setOnCompletionListener { if (player === it) stop() }
            created.setOnErrorListener { it, _, _ ->
                if (player === it) {
                    stop()
                    onFail()
                }
                true
            }
            created.prepareAsync()
        }.onFailure {
            stop()
            onFail()
        }
        onChange()
    }

    val loading: Boolean get() = song != null && !ready

    fun progress(): Float {
        val active = player ?: return 0f
        if (!ready) return 0f
        return runCatching {
            val length = active.duration
            if (length <= 0) 0f else (active.currentPosition.toFloat() / length).coerceIn(0f, 1f)
        }.getOrDefault(0f)
    }

    private fun release() {
        ready = false
        player?.let { runCatching { it.release() } }
        player = null
    }

    fun stop() {
        val had = song != null
        release()
        song = null
        manager.abandonAudioFocusRequest(request)
        if (had) onChange()
    }
}
