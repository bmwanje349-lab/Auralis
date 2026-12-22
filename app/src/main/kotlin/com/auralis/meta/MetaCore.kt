package com.auralis

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** What is asked of the catalogues for one song. */
internal class ResolveRequest(
    /** The title as the tags or file give it, before anything was read out of it. */
    val rawTitle: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val fileName: String,
    val needArt: Boolean
)

/**
 * [identity] is set when the artist was unknown and a catalogue entry confirmed which song it is.
 * [art] is a picture for this song. [failed] means a service could not answer, so nothing should be
 * remembered as "not found" yet.
 */
internal class Resolution(
    val identity: Identity?,
    val art: ByteArray?,
    val failed: Boolean,
    /** True when not one service answered, as when offline. */
    val unreachable: Boolean = false
)

/** Finds out which song a file is, and its cover, using only the artist and the title. */
internal class MetaResolver(private val providers: List<CatalogProvider>, private val images: ImageFetcher) {

    private class Found(val pair: SplitGuess, val hit: CatalogHit, val art: ByteArray?)

    fun resolve(r: ResolveRequest): Resolution {
        val unknown = Names.isUnknownArtist(r.artist)
        val pairs = if (unknown) TitleSplitter.guesses(r.rawTitle, r.fileName) else listOf(SplitGuess(r.artist, r.rawTitle))
        if (pairs.isEmpty()) return if (unknown) whole(r) else Resolution(null, null, false)
        var failed = false
        var answered = false
        // The lead artist alone is a second try, for songs credited to several people.
        val tries = pairs + pairs.mapNotNull {
            val lead = LyricsMatch.leadArtist(it.artist)
            if (lead != it.artist) SplitGuess(lead, it.title) else null
        }
        for (pair in tries) {
            val found = look(pair, r, { answered = true }) { failed = true }
            if (found != null) {
                val identity = if (unknown) identityOf(pair, found.hit) else null
                // A song that matched but whose picture could not be fetched is retried later, not marked as having none.
                return Resolution(identity, found.art, failed)
            }
        }
        return Resolution(null, null, failed, failed && !answered)
    }

    /**
     * No dash says where the artist ends, so the words are searched as they are. A result counts only if
     * the name holds both its artist and its title and the length agrees.
     */
    private fun whole(r: ResolveRequest): Resolution {
        val text = TitleSplitter.whole(r.rawTitle, r.fileName)
        val words = text.split(' ').filter { it.isNotEmpty() }
        val seconds = (r.durationMs + 500L) / 1000L
        if (words.size < 2 || r.durationMs <= 0L) return Resolution(null, null, false)
        var failed = false
        var answered = false
        for (query in listOf(text, words.take(3).joinToString(" "), words.take(2).joinToString(" ")).distinct()) {
            for (provider in providers) {
                if (provider.name == "MusicBrainz") continue
                val answer = provider.search("", query)
                if (answer.failed) {
                    failed = true
                    continue
                }
                answered = true
                val hit = answer.hits
                    .filter { kotlin.math.abs(it.durationSec - seconds) <= 4 && TitleSplitter.names(text, it.title, it.artist) }
                    .minByOrNull { kotlin.math.abs(it.durationSec - seconds) } ?: continue
                val art = if (r.needArt) hit.artUrls.firstNotNullOfOrNull { url -> images.get(url)?.takeIf { Images.looksLikeImage(it) } } else null
                return Resolution(Identity(hit.title, hit.artist), art, failed)
            }
        }
        return Resolution(null, null, failed, failed && !answered)
    }

    private fun look(pair: SplitGuess, r: ResolveRequest, onAnswer: () -> Unit, onFail: () -> Unit): Found? {
        val seconds = if (r.durationMs > 0L) ((r.durationMs + 500L) / 1000L).toInt() else 0
        // What is asked and what is compared are the same cleaned text: no extension, no "official_video_mp3".
        val cleanArtist = QueryClean.artist(pair.artist)
        val cleanTitle = QueryClean.withoutArtist(QueryClean.title(pair.title), cleanArtist)
        val track = TrackInfo(cleanTitle, cleanArtist, if (Names.isUnknownAlbum(r.album)) "" else r.album, seconds)
        val artist = LyricsMatch.searchArtist(cleanArtist)
        val title = LyricsMatch.cleanTitle(cleanTitle).search
        if (artist.isBlank() || title.isBlank()) return null
        var identified: CatalogHit? = null
        for (provider in providers) {
            val answer = provider.search(artist, title)
            if (answer.failed) {
                onFail()
                continue
            }
            onAnswer()
            var hit = CatalogMatch.best(track, answer.hits) ?: continue
            if (r.needArt && hit.artUrls.isEmpty()) {
                hit = CatalogMatch.best(track, answer.hits.filter { it.artUrls.isNotEmpty() }) ?: hit
            }
            if (!r.needArt) return Found(pair, hit, null)
            if (identified == null) identified = hit
            var art: ByteArray? = null
            for (url in hit.artUrls) {
                art = images.get(url)?.takeIf { Images.looksLikeImage(it) }
                if (art != null) break
            }
            if (art != null) return Found(pair, hit, art)
            if (hit.artUrls.isNotEmpty()) onFail()
        }
        return identified?.let { Found(pair, it, null) }
    }

    private fun identityOf(pair: SplitGuess, hit: CatalogHit): Identity {
        // The catalogue only decides capital letters and accents; the words stay as the listener's file has them.
        val artist = if (LyricsMatch.fold(pair.artist) == LyricsMatch.fold(hit.artist)) hit.artist else pair.artist
        val title = if (LyricsMatch.fold(pair.title) == LyricsMatch.fold(hit.title)) hit.title else pair.title
        return Identity(title, artist)
    }
}

/** What is remembered about one song. */
internal data class SongRecord(
    /** Set only when a catalogue confirmed the artist and title of a song that had no artist. */
    val title: String = "",
    val artist: String = "",
    /** When the catalogues were last asked who this is, and when they last had no cover for it (millis; 0 = never). */
    val idChecked: Long = 0L,
    val artMiss: Long = 0L
)

internal object MetaRules {
    /**
     * The title and artist to show for a song whose tags have no artist: what a catalogue confirmed,
     * otherwise the artist and title read from the title or file name. Null when there is nothing to show.
     */
    fun patch(title: String, artist: String, fileName: String, record: SongRecord?): Identity? {
        if (!Names.isUnknownArtist(artist)) return null
        if (record != null && record.artist.isNotBlank()) return Identity(record.title.ifBlank { title }, record.artist)
        val guess = TitleSplitter.guesses(title, fileName).firstOrNull() ?: return null
        return Identity(guess.title, guess.artist)
    }

    /** Whether the catalogues should be asked about this song again. */
    fun needsIdentity(artist: String, record: SongRecord?, now: Long, retryMs: Long): Boolean {
        if (!Names.isUnknownArtist(artist)) return false
        if (record == null) return true
        if (record.artist.isNotBlank()) return false
        return now - record.idChecked > retryMs
    }

    fun needsArt(record: SongRecord?, now: Long, retryMs: Long): Boolean =
        record == null || record.artMiss == 0L || now - record.artMiss > retryMs
}

internal object SongKey {
    private val HEX = "0123456789abcdef".toCharArray()

    /**
     * A short, file-safe name for a song's key (40 lower-case hex digits of its SHA-1).
     * It is asked for once per song on every library scan and for every song row that is drawn, so the digits
     * are written straight into a char array: `"%02x".format` twenty times per call was most of the cost.
     * The text is exactly what it always was, because saved lyrics, covers and "checked" marks are named by it.
     */
    fun hash(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            out[i * 2] = HEX[b ushr 4]
            out[i * 2 + 1] = HEX[b and 0x0F]
        }
        return String(out)
    }
}

/** Songs the catalogues were asked about, kept in one small file that is rewritten as a whole. */
internal class MetaStore(private val file: File) {
    private val records = HashMap<String, SongRecord>()
    private var loaded = false
    private var dirty = false

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        try {
            val root = JSONObject(file.readText())
            val songs = root.optJSONObject("songs") ?: return
            // "Nothing found" from the older search is forgotten once, so those songs are tried again.
            val old = root.optInt("v", 1) < 2
            val keys = songs.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val o = songs.optJSONObject(key) ?: continue
                val artist = o.optString("a", "")
                val checked = if (old && artist.isBlank()) 0L else o.optLong("i", 0L)
                records[key] = SongRecord(o.optString("t", ""), artist, checked, if (old) 0L else o.optLong("m", 0L))
                if (old) dirty = true
            }
        } catch (_: Exception) {
            // A damaged file is kept aside and the store starts empty; everything in it can be looked up again.
            records.clear()
            runCatching { file.renameTo(File(file.path + ".bad")) }
        }
    }

    @Synchronized
    fun get(key: String): SongRecord? {
        load()
        return records[key]
    }

    @Synchronized
    fun put(key: String, record: SongRecord) {
        load()
        if (records[key] == record) return
        records[key] = record
        dirty = true
    }

    /** Forgets every "nothing found", so the next look is a fresh one. Confirmed songs stay. */
    @Synchronized
    fun forgetMisses() {
        load()
        for ((key, record) in records.toMap()) {
            if (record.artMiss != 0L || record.idChecked != 0L) {
                records[key] = record.copy(artMiss = 0L, idChecked = if (record.artist.isBlank()) 0L else record.idChecked)
                dirty = true
            }
        }
    }

    @Synchronized
    fun size(): Int {
        load()
        return records.size
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        try {
            val songs = JSONObject()
            for ((key, r) in records) {
                songs.put(key, JSONObject().put("t", r.title).put("a", r.artist).put("i", r.idChecked).put("m", r.artMiss))
            }
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeText(JSONObject().put("v", 2).put("songs", songs).toString())
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            dirty = false
        } catch (_: Exception) {
            // Kept in memory; the next flush tries again.
        }
    }
}
