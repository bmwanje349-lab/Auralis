package com.auralis

import org.json.JSONObject
import java.io.File

/** One song's saved words. */
internal class KeptLyrics(val source: LyricsSource, val detail: String, val synced: Boolean, val text: String)

/**
 * The words found for each song, one small file per song file on the phone. Unlike the online cache,
 * which is named after artist and title, this stays with the song when its title or artist is later
 * worked out differently, so lyrics found once are still there offline. It also tells the lists
 * which songs have lyrics.
 */
internal class LyricsBook(private val dir: File) {
    private var names: HashSet<String>? = null

    private fun known(): HashSet<String> =
        names ?: HashSet<String>().also { set ->
            dir.list()?.forEach { if (it.endsWith(".json")) set.add(it.removeSuffix(".json")) }
            names = set
        }

    private fun file(name: String) = File(dir, "$name.json")

    @Synchronized fun has(key: String): Boolean = SongKey.hash(key) in known()

    @Synchronized fun get(key: String): KeptLyrics? = read(SongKey.hash(key))

    private fun read(name: String): KeptLyrics? {
        if (name !in known()) return null
        return try {
            val o = JSONObject(file(name).readText())
            KeptLyrics(
                LyricsSource.valueOf(o.getString("source")), o.optString("detail", ""),
                o.optBoolean("synced", false), o.getString("text")
            )
        } catch (_: Exception) {
            file(name).delete()
            known().remove(name)
            null
        }
    }

    /** Saves the words; true when this song had none before. */
    @Synchronized fun put(key: String, words: KeptLyrics): Boolean {
        val name = SongKey.hash(key)
        val old = read(name)
        if (old != null && old.text == words.text && old.source == words.source) return false
        return try {
            dir.mkdirs()
            file(name).writeText(
                JSONObject().put("source", words.source.name).put("detail", words.detail)
                    .put("synced", words.synced).put("text", words.text).toString()
            )
            known().add(name)
            old == null
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized fun remove(key: String) {
        val name = SongKey.hash(key)
        file(name).delete()
        known().remove(name)
    }

    /** Drops every song whose words came from an online service and returns how many there were. */
    @Synchronized fun removeOnline(): Int {
        var removed = 0
        for (name in known().toList()) {
            val source = read(name)?.source ?: continue
            if (source == LyricsSource.CACHED || source == LyricsSource.LRCLIB || source == LyricsSource.LYRICS_OVH) {
                file(name).delete()
                known().remove(name)
                removed++
            }
        }
        return removed
    }
}
