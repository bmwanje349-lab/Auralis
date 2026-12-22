package com.auralis

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal class CachedLyrics(
    val source: LyricsSource,
    val text: String,
    val synced: Boolean,
    val title: String,
    val artist: String,
    val savedAt: Long,
    private val version: Int = LyricsCache.VERSION
) {
    /** Plain words saved long ago, or by the older search that could miss timed ones. */
    fun dueForTimed(now: Long): Boolean = !synced && (version < LyricsCache.VERSION || now - savedAt > LyricsCache.MISS_TTL_MS)
}

internal sealed class CacheEntry {
    class Hit(val lyrics: CachedLyrics) : CacheEntry()

    /** The services were asked and had nothing; remembered for a while so they are not asked again and again. */
    class Miss(val checkedAt: Long) : CacheEntry()
}

/**
 * Lyrics fetched online, kept on the phone so the same song works offline and is never fetched twice.
 * One small file per song. A timed lyric is never replaced by a plain one.
 */
internal class LyricsCache(private val dir: File, private val clock: () -> Long = { System.currentTimeMillis() }) {

    fun key(track: TrackInfo): String {
        val title = LyricsMatch.cleanTitle(track.title)
        val artist = LyricsMatch.artistNames(track.artist).firstOrNull().orEmpty()
        val raw = artist + "\n" + title.base + "\n" + title.versions.sorted().joinToString(",")
        return MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun file(track: TrackInfo) = File(dir, key(track) + ".json")

    fun get(track: TrackInfo): CacheEntry? {
        val f = file(track)
        if (!f.isFile) return null
        return try {
            val o = JSONObject(f.readText())
            when (o.optString("kind")) {
                "hit" -> CacheEntry.Hit(
                    CachedLyrics(
                        LyricsSource.valueOf(o.getString("source")), o.getString("text"), o.optBoolean("synced", false),
                        o.optString("title", ""), o.optString("artist", ""), o.optLong("savedAt", 0L), o.optInt("v", 1)
                    )
                )
                "miss" -> {
                    val at = o.optLong("checkedAt", 0L)
                    // Misses saved by the older, weaker search are asked about again.
                    if (o.optInt("v", 1) < MISS_VERSION || clock() - at > MISS_TTL_MS) {
                        f.delete()
                        null
                    } else CacheEntry.Miss(at)
                }
                else -> {
                    f.delete()
                    null
                }
            }
        } catch (_: Exception) {
            f.delete()
            null
        }
    }

    fun putHit(track: TrackInfo, hit: OnlineHit) {
        val existing = get(track)
        if (existing is CacheEntry.Hit && existing.lyrics.synced && !hit.synced) return
        write(
            file(track),
            JSONObject().put("v", VERSION).put("kind", "hit").put("source", hit.source.name).put("text", hit.text)
                .put("synced", hit.synced).put("title", hit.title).put("artist", hit.artist).put("savedAt", clock())
        )
    }

    fun now(): Long = clock()

    fun putMiss(track: TrackInfo) {
        if (get(track) is CacheEntry.Hit) return
        write(file(track), JSONObject().put("v", MISS_VERSION).put("kind", "miss").put("checkedAt", clock()))
    }

    /** The saved words were wrong: they are dropped and the song is not looked up again for a while. */
    fun reject(track: TrackInfo) {
        file(track).delete()
        putMiss(track)
    }

    /** Removes everything and returns how many files went. */
    fun clear(): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (f in files) if (f.delete()) removed++
        return removed
    }

    private fun write(target: File, json: JSONObject) {
        try {
            dir.mkdirs()
            val temp = File(dir, target.name + ".tmp")
            temp.writeText(json.toString())
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) temp.delete()
            }
            prune()
        } catch (_: Exception) {
            // The cache is a convenience; failing to write it must never break lyrics.
        }
    }

    private fun prune() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES + 200).forEach { it.delete() }
    }

    companion object {
        const val VERSION = 2
        const val MISS_VERSION = 3
        const val MISS_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        const val MAX_FILES = 3000
    }
}
