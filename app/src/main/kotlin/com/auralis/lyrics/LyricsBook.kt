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

    /**
     * Which songs have words. It has a lock of its own, apart from the book's: the lists ask "does this song have
     * lyrics?" for every row they draw, on the main thread, while the lyrics worker reads song after song from the
     * disk under the book's lock. Asking must never wait for a file to be read.
     */
    private val nameLock = Any()
    private var names: HashSet<String>? = null

    /** Only called with [nameLock] held. */
    private fun known(): HashSet<String> =
        names ?: HashSet<String>().also { set ->
            dir.list()?.forEach { if (it.endsWith(".json")) set.add(it.removeSuffix(".json")) }
            names = set
        }

    private fun hasName(name: String): Boolean = synchronized(nameLock) { name in known() }
    private fun addName(name: String) { synchronized(nameLock) { known().add(name) } }
    private fun dropName(name: String) { synchronized(nameLock) { known().remove(name) } }
    private fun allNames(): List<String> = synchronized(nameLock) { known().toList() }

    private fun file(name: String) = File(dir, "$name.json")

    fun has(key: String): Boolean = hasName(SongKey.hash(key))

    @Synchronized fun get(key: String): KeptLyrics? = read(SongKey.hash(key))

    private fun read(name: String): KeptLyrics? {
        if (!hasName(name)) return null
        return try {
            val o = JSONObject(file(name).readText())
            KeptLyrics(
                LyricsSource.valueOf(o.getString("source")), o.optString("detail", ""),
                o.optBoolean("synced", false), o.getString("text")
            )
        } catch (_: Exception) {
            file(name).delete()
            dropName(name)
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
            addName(name)
            old == null
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized fun remove(key: String) {
        val name = SongKey.hash(key)
        file(name).delete()
        dropName(name)
    }

    /** Drops every song whose words came from an online service and returns how many there were. */
    @Synchronized fun removeOnline(): Int {
        var removed = 0
        for (name in allNames()) {
            val source = read(name)?.source ?: continue
            if (source == LyricsSource.CACHED || source == LyricsSource.LRCLIB || source == LyricsSource.LYRICS_OVH) {
                file(name).delete()
                dropName(name)
                removed++
            }
        }
        return removed
    }
}
