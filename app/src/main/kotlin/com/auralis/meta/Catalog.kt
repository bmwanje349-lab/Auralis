package com.auralis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One song a music catalogue knows about. [artUrls] are covers to try in order; empty when there is none. */
internal class CatalogHit(
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int,
    val artUrls: List<String>
)

/** [failed] means the service could not answer, which is different from answering "no such song". */
internal class CatalogAnswer(val hits: List<CatalogHit>, val failed: Boolean)

internal interface CatalogProvider {
    val name: String
    fun search(artist: String, title: String): CatalogAnswer
}

/** Fetches a picture; null when it is not there, too large, or not a picture. */
internal fun interface ImageFetcher {
    fun get(url: String): ByteArray?
}

/** Keeps requests to one service apart, because MusicBrainz asks for no more than one a second. */
internal object Pace {
    private val last = HashMap<String, Long>()

    @Synchronized
    fun wait(host: String, gapMs: Long) {
        val ready = (last[host] ?: 0L) + gapMs
        val now = System.currentTimeMillis()
        if (ready > now) Thread.sleep(ready - now)
        last[host] = System.currentTimeMillis()
    }
}

internal object Images {
    /** JPEG, PNG or WebP by the first bytes, so an error page is never kept as a cover. */
    fun looksLikeImage(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        val jpeg = at(0) == 0xFF && at(1) == 0xD8
        val png = at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
        val webp = at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
            at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50
        return jpeg || png || webp
    }
}

private fun plain(text: String): String = text.replace("\"", " ").replace("\\", " ").trim()

/** https://developers.deezer.com/api/search: no key needed. */
internal class DeezerCatalog(private val http: HttpFetcher, private val base: String = "https://api.deezer.com") : CatalogProvider {
    override val name = "Deezer"

    override fun search(artist: String, title: String): CatalogAnswer {
        if (artist.isBlank()) {
            val answer = http.get("$base/search?" + Urls.query("q" to plain(title), "limit" to "10"))
            return if (answer.code == 200) parse(answer.body) else CatalogAnswer(emptyList(), true)
        }
        val exact = http.get("$base/search?" + Urls.query("q" to "artist:\"${plain(artist)}\" track:\"${plain(title)}\"", "limit" to "10"))
        if (exact.code != 200) return CatalogAnswer(emptyList(), true)
        val first = parse(exact.body)
        if (first.failed || first.hits.isNotEmpty()) return first
        val loose = http.get("$base/search?" + Urls.query("q" to "${plain(artist)} ${plain(title)}", "limit" to "10"))
        return if (loose.code == 200) parse(loose.body) else CatalogAnswer(emptyList(), true)
    }

    // A real cover has a 32 character hash in its address. Without one Deezer serves a grey default picture.
    private val realCover = Regex("/cover/[0-9a-f]{32}/")

    fun parse(body: String): CatalogAnswer = try {
        val root = JSONObject(body)
        if (root.has("error")) {
            CatalogAnswer(emptyList(), true)
        } else {
            val array = root.optJSONArray("data") ?: JSONArray()
            val hits = ArrayList<CatalogHit>()
            for (i in 0 until minOf(array.length(), 10)) {
                val o = array.optJSONObject(i) ?: continue
                val album = o.optJSONObject("album")
                val cover = album?.optString("cover_xl", "").orEmpty()
                val art = if (cover.startsWith("https://") && realCover.containsMatchIn(cover)) listOf(cover) else emptyList()
                hits.add(CatalogHit(
                    o.optString("title", ""), o.optJSONObject("artist")?.optString("name", "").orEmpty(),
                    album?.optString("title", "").orEmpty(), o.optInt("duration", 0), art
                ))
            }
            CatalogAnswer(hits, false)
        }
    } catch (_: Exception) {
        CatalogAnswer(emptyList(), true)
    }
}

/** Apple's iTunes Search API at itunes.apple.com: no key needed. */
internal class ITunesCatalog(private val http: HttpFetcher, private val base: String = "https://itunes.apple.com") : CatalogProvider {
    override val name = "iTunes"

    override fun search(artist: String, title: String): CatalogAnswer {
        val term = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
        val answer = http.get("$base/search?" + Urls.query("term" to term, "media" to "music", "entity" to "song", "limit" to "10"))
        return if (answer.code == 200) parse(answer.body) else CatalogAnswer(emptyList(), true)
    }

    fun parse(body: String): CatalogAnswer = try {
        val array = JSONObject(body).optJSONArray("results") ?: JSONArray()
        val hits = ArrayList<CatalogHit>()
        for (i in 0 until minOf(array.length(), 10)) {
            val o = array.optJSONObject(i) ?: continue
            val small = o.optString("artworkUrl100", "")
            val art = if (small.startsWith("https://") && small.contains("100x100")) listOf(small.replace("100x100", "1000x1000")) else emptyList()
            hits.add(CatalogHit(
                o.optString("trackName", ""), o.optString("artistName", ""), o.optString("collectionName", ""),
                (o.optLong("trackTimeMillis", 0L) / 1000L).toInt(), art
            ))
        }
        CatalogAnswer(hits, false)
    } catch (_: Exception) {
        CatalogAnswer(emptyList(), true)
    }
}

/** https://musicbrainz.org and the Cover Art Archive: slower, but they know many songs the others do not. */
internal class MusicBrainzCatalog(
    private val http: HttpFetcher,
    private val pace: () -> Unit = { Pace.wait("musicbrainz.org", 1100L) },
    private val base: String = "https://musicbrainz.org",
    private val covers: String = "https://coverartarchive.org"
) : CatalogProvider {
    override val name = "MusicBrainz"

    override fun search(artist: String, title: String): CatalogAnswer {
        pace()
        val query = "recording:\"${plain(title)}\" AND artist:\"${plain(artist)}\""
        val answer = http.get("$base/ws/2/recording?" + Urls.query("query" to query, "fmt" to "json", "limit" to "8"))
        return if (answer.code == 200) parse(answer.body) else CatalogAnswer(emptyList(), true)
    }

    fun parse(body: String): CatalogAnswer = try {
        val array = JSONObject(body).optJSONArray("recordings") ?: JSONArray()
        val hits = ArrayList<CatalogHit>()
        for (i in 0 until minOf(array.length(), 8)) {
            val o = array.optJSONObject(i) ?: continue
            val credit = o.optJSONArray("artist-credit") ?: JSONArray()
            val artist = StringBuilder()
            for (c in 0 until credit.length()) {
                val part = credit.optJSONObject(c) ?: continue
                artist.append(part.optString("name", "")).append(part.optString("joinphrase", ""))
            }
            val releases = o.optJSONArray("releases") ?: JSONArray()
            val art = ArrayList<String>()
            for (r in 0 until minOf(releases.length(), 3)) {
                val id = releases.optJSONObject(r)?.optString("id", "").orEmpty()
                if (id.isNotBlank()) art.add("$covers/release/$id/front-500")
            }
            hits.add(CatalogHit(
                o.optString("title", ""), artist.toString().trim(),
                releases.optJSONObject(0)?.optString("title", "").orEmpty(), (o.optLong("length", 0L) / 1000L).toInt(), art
            ))
        }
        CatalogAnswer(hits, false)
    } catch (_: Exception) {
        CatalogAnswer(emptyList(), true)
    }
}

internal object CatalogMatch {
    /** The hit that is this song, or null. The same strict rules as for lyrics: a wrong song is worse than none. */
    fun best(track: TrackInfo, hits: List<CatalogHit>): CatalogHit? =
        LyricsMatch.pick(track, hits, { Candidate(it.title, it.artist, it.album, it.durationSec) }, { false })
}

/** Plain HTTPS for pictures, with short timeouts and a size cap. */
internal class UrlImageFetcher(private val agent: String, private val limit: Int = 6_000_000) : ImageFetcher {
    override fun get(url: String): ByteArray? {
        if (!url.startsWith("https://")) return null
        var opened: HttpURLConnection? = null
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            opened = connection
            connection.connectTimeout = 6000
            connection.readTimeout = 12000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Accept", "image/*")
            if (connection.responseCode !in 200..299) return null
            if (!connection.contentType.orEmpty().startsWith("image/")) return null
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            connection.inputStream.use { stream ->
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > limit) return null
                }
            }
            val bytes = out.toByteArray()
            return if (Images.looksLikeImage(bytes)) bytes else null
        } catch (_: Exception) {
            return null
        } finally {
            opened?.disconnect()
        }
    }
}
