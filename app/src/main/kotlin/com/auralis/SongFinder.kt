package com.auralis

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds songs that are on the phone but not yet in its media library (some downloaders, Bluetooth and file
 * managers never tell Android about them) and has Android add them. The library's own observer then shows
 * them. All of it runs on a background-priority thread, so opening and using the app do not wait for it.
 * From Android 11 apps cannot see unindexed files, so the system is asked to scan the folders instead. It walks
 * them itself, in its own process, and only reads files that are new or changed. No extra permission is needed.
 */
internal object SongFinder {
    private val audio = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav")
    private val skipped = setOf("android", "ringtones", "notifications", "alarms")

    private class Folder(val modified: Long, val children: List<File>)

    // Both maps are touched on the finder thread only.
    private val folders = HashMap<String, Folder>()
    private val asked = HashMap<String, Long>()
    private var walkedAllAt = 0L
    private var scannedAllAt = 0L
    private var scannedMusicAt = 0L

    private val queued = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "Auralis-find").apply { isDaemon = true }
    }

    /** [fresh] is for coming back to the app, when folders are more likely to have changed. */
    fun look(context: Context, fresh: Boolean, byHand: Boolean = false, done: () -> Unit = {}) {
        val app = context.applicationContext
        // A scan the listener asked for always runs, after any that is already going.
        if (!byHand && !queued.compareAndSet(false, true)) return
        executor.execute {
            try {
                val scanning = runCatching {
                    if (Build.VERSION.SDK_INT >= 30) askSystem(app, fresh, byHand, done)
                    else search(app, fresh, byHand, done)
                }.getOrDefault(false)
                if (!scanning) done()
            } finally {
                if (!byHand) queued.set(false)
            }
        }
    }

    /** Has Android index [paths]; [done] runs when it has been through all of them. */
    private fun scan(app: Context, paths: List<String>, done: () -> Unit): Boolean {
        if (paths.isEmpty()) return false
        val left = AtomicInteger(paths.size)
        MediaScannerConnection.scanFile(app, paths.toTypedArray(), null) { _, _ ->
            if (left.decrementAndGet() == 0) done()
        }
        return true
    }

    /**
     * All of shared storage on opening or coming back (at most once a minute), and in between only Music and
     * Download, where new songs usually land. [now] is the "Scan for new music" button.
     */
    private fun askSystem(app: Context, fresh: Boolean, now: Boolean, done: () -> Unit): Boolean {
        val time = SystemClock.elapsedRealtime()
        val folders = when {
            now || (fresh && (scannedAllAt == 0L || time - scannedAllAt > 60_000L)) -> {
                scannedAllAt = time
                scannedMusicAt = time
                roots(app)
            }
            time - scannedMusicAt > 60_000L -> {
                scannedMusicAt = time
                listOf(Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_DOWNLOADS)
                    .map { Environment.getExternalStoragePublicDirectory(it) }
            }
            else -> return false
        }
        return scan(app, folders.map { it.path }, done)
    }

    /** The phone's own storage and any SD card. */
    private fun roots(app: Context): List<File> {
        val cards = app.getExternalFilesDirs(null).mapNotNull { dir ->
            dir?.let { File(it.path.substringBefore("/Android/")) }
        }
        return (listOf(Environment.getExternalStorageDirectory()) + cards).distinct()
    }

    private fun search(app: Context, fresh: Boolean, byHand: Boolean, done: () -> Unit): Boolean {
        // Some SD cards do not change a folder's date when a file is added, so now and then list everything.
        val now = SystemClock.elapsedRealtime()
        if (byHand || walkedAllAt == 0L || now - walkedAllAt > if (fresh) 30_000L else 120_000L) {
            folders.clear()
            walkedAllAt = now
        }
        val known by lazy { indexed(app) }
        val found = ArrayList<String>()
        val waiting = ArrayDeque<File>()
        waiting.addAll(roots(app))
        val visited = HashSet<String>()
        while (waiting.isNotEmpty()) {
            val dir = waiting.removeLast()
            if (!visited.add(dir.path)) continue
            val modified = dir.lastModified()
            val seen = folders[dir.path]
            if (seen != null && seen.modified == modified) {
                waiting.addAll(seen.children)
                continue
            }
            val entries = dir.listFiles() ?: continue
            if (entries.any { it.name == ".nomedia" }) {
                folders[dir.path] = Folder(modified, emptyList())
                continue
            }
            val children = ArrayList<File>()
            var settled = true
            for (file in entries) {
                if (file.name.startsWith(".")) continue
                if (file.isDirectory) {
                    if (file.name.lowercase() !in skipped) children.add(file)
                    continue
                }
                if (file.extension.lowercase() !in audio) continue
                val size = file.length()
                if (known[file.path] == size) continue
                // Still being written: look at this folder again next time.
                if (size == 0L || System.currentTimeMillis() - file.lastModified() in 0L..5_000L) {
                    settled = false
                    continue
                }
                if (asked.put(file.path, size) != size) found.add(file.path)
            }
            if (settled) folders[dir.path] = Folder(modified, children) else folders.remove(dir.path)
            waiting.addAll(children)
        }
        return scan(app, found, done)
    }

    /** Path and size of every audio file Android already lists. */
    private fun indexed(app: Context): Map<String, Long> {
        val map = HashMap<String, Long>()
        val columns = arrayOf(MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.SIZE)
        val cursor = app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)
            ?: throw IllegalStateException("The media library is unavailable")
        cursor.use { c ->
            while (c.moveToNext()) map[c.getString(0) ?: continue] = c.getLong(1)
        }
        return map
    }
}
