package com.auralis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** [code] is -1 when the request never got an answer (offline, timeout, blocked). */
internal class HttpResult(val code: Int, val body: String)

internal fun interface HttpFetcher {
    fun get(url: String): HttpResult
}

internal class OnlineHit(
    val source: LyricsSource,
    val text: String,
    val synced: Boolean,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int
)

/** [failed] means the service could not answer, which is different from answering "no such song". */
internal class ProviderAnswer(val hit: OnlineHit?, val failed: Boolean)

internal interface LyricsProvider {
    val source: LyricsSource
    fun find(track: TrackInfo): ProviderAnswer
}

internal object Urls {
    fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    /** Path segments need %20 for a space, not the + that query strings use. */
    fun segment(text: String): String = encode(text).replace("+", "%20")

    fun query(vararg pairs: Pair<String, String>): String =
        pairs.filter { it.second.isNotBlank() }.joinToString("&") { encode(it.first) + "=" + encode(it.second) }
}

/** https://lrclib.net: timed lyrics first, plain lyrics when nothing is timed. */
internal class LrclibProvider(private val http: HttpFetcher, private val base: String = "https://lrclib.net") : LyricsProvider {
    override val source = LyricsSource.LRCLIB

    override fun find(track: TrackInfo): ProviderAnswer {
        val title = LyricsMatch.cleanTitle(track.title)
        val artist = LyricsMatch.searchArtist(track.artist)
        if (title.search.isBlank()) return ProviderAnswer(null, false)
        // Plain words are held on to while the searches look for timed ones.
        var plain: OnlineHit? = null
        // The exact lookup comes first. It needs the artist, and the length makes it precise.
        if (artist.isNotBlank()) {
            val duration = if (track.durationSec > 0) track.durationSec.toString() else ""
            val answer = http.get(
                "$base/api/get?" + Urls.query(
                    "track_name" to title.shown, "artist_name" to artist, "album_name" to track.album, "duration" to duration
                )
            )
            if (answer.code == 200) {
                val found = single(answer.body, track)?.let { fitted(it, track) }
                if (found != null) {
                    if (found.synced) return ProviderAnswer(found, false)
                    plain = found
                }
            }
            // A slow or failed exact lookup is not the end: the searches below may still answer.
        }
        val searches = ArrayList<String>()
        if (artist.isNotBlank()) searches.add(Urls.query("track_name" to title.search, "artist_name" to artist))
        searches.add(Urls.query("q" to listOf(artist, title.search).filter { it.isNotBlank() }.joinToString(" ")))
        val usual = searches.size
        if (artist.isNotBlank()) {
            val lead = LyricsMatch.leadArtist(artist)
            if (lead != artist) searches.add(Urls.query("track_name" to title.search, "artist_name" to lead))
            // The artist may be spelt differently there; the match rules still check every result.
            searches.add(Urls.query("track_name" to title.search))
        }
        for ((index, search) in searches.withIndex()) {
            if (index >= usual && plain != null) break
            val answer = http.get("$base/api/search?$search")
            if (answer.code != 200) return ProviderAnswer(plain, plain == null)
            val hits = parseAll(answer.body)
            val timed = best(track, hits.filter { it.synced && fits(it, track) })
            if (timed != null) return ProviderAnswer(timed, false)
            if (plain == null) plain = best(track, hits)?.let { fitted(it, track) }
        }
        return ProviderAnswer(plain, false)
    }

    private fun best(track: TrackInfo, hits: List<OnlineHit>): OnlineHit? =
        LyricsMatch.pick(track, hits, { Candidate(it.title, it.artist, it.album, it.durationSec) }, { it.synced })

    private fun fits(hit: OnlineHit, track: TrackInfo): Boolean =
        track.durationSec <= 0 || hit.durationSec <= 0 || abs(track.durationSec - hit.durationSec) <= 4

    /** Times from a recording of a different length would drift, so only its words are used. */
    private fun fitted(hit: OnlineHit, track: TrackInfo): OnlineHit {
        if (!hit.synced || fits(hit, track)) return hit
        return OnlineHit(hit.source, LyricsText.withoutTimes(hit.text), false, hit.title, hit.artist, hit.album, hit.durationSec)
    }

    private fun single(body: String, track: TrackInfo): OnlineHit? {
        val found = try {
            one(JSONObject(body))
        } catch (_: Exception) {
            null
        } ?: return null
        // Even the exact lookup is checked: a wrong song's words are worse than none.
        return found.takeIf { LyricsMatch.rate(track, Candidate(it.title, it.artist, it.album, it.durationSec)).accepted }
    }

    private fun parseAll(body: String): List<OnlineHit> = try {
        val array = JSONArray(body)
        (0 until minOf(array.length(), 25)).mapNotNull { one(array.optJSONObject(it)) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun text(o: JSONObject, name: String): String? =
        if (o.has(name) && !o.isNull(name)) o.optString(name, "").takeIf { it.isNotBlank() } else null

    private fun one(o: JSONObject?): OnlineHit? {
        if (o == null || o.optBoolean("instrumental", false)) return null
        val synced = text(o, "syncedLyrics")
        val plain = text(o, "plainLyrics")
        val timed = synced != null && LyricsText.parse(synced)?.synced == true
        val words = when {
            timed -> synced
            plain != null -> plain
            synced != null -> LyricsText.withoutTimes(synced)
            else -> null
        }
        if (words.isNullOrBlank()) return null
        val duration = if (o.has("duration") && !o.isNull("duration")) o.optDouble("duration", 0.0).roundToInt() else 0
        return OnlineHit(
            LyricsSource.LRCLIB, words, timed,
            o.optString("trackName", o.optString("name", "")), o.optString("artistName", ""),
            o.optString("albumName", ""), duration
        )
    }
}

/** https://lyrics.ovh: plain lyrics for an exact artist and title, used when LRCLIB has nothing. */
internal class LyricsOvhProvider(private val http: HttpFetcher, private val base: String = "https://api.lyrics.ovh") : LyricsProvider {
    override val source = LyricsSource.LYRICS_OVH

    override fun find(track: TrackInfo): ProviderAnswer {
        val title = LyricsMatch.cleanTitle(track.title)
        val artist = LyricsMatch.searchArtist(track.artist)
        if (artist.isBlank() || title.search.isBlank()) return ProviderAnswer(null, false)
        // This service cannot tell a live or remixed recording from the original, so it is not asked.
        if (title.versions.isNotEmpty()) return ProviderAnswer(null, false)
        var answer = http.get("$base/v1/${Urls.segment(artist)}/${Urls.segment(title.search)}")
        val lead = LyricsMatch.leadArtist(artist)
        if (answer.code == 404 && lead != artist) {
            answer = http.get("$base/v1/${Urls.segment(lead)}/${Urls.segment(title.search)}")
        }
        return when (answer.code) {
            200 -> {
                val words = clean(answer.body)
                if (words == null) ProviderAnswer(null, false)
                else ProviderAnswer(OnlineHit(source, words, false, title.search, artist, "", 0), false)
            }
            404 -> ProviderAnswer(null, false)
            else -> ProviderAnswer(null, true)
        }
    }

    private fun clean(body: String): String? {
        val text = try {
            JSONObject(body).optString("lyrics", "")
        } catch (_: Exception) {
            ""
        }
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
        if (lines.isNotEmpty() && lines[0].trim().startsWith("Paroles de la chanson", ignoreCase = true)) lines.removeAt(0)
        val joined = lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        return joined.takeIf { it.length >= 20 }
    }
}

/** Plain HTTPS with short timeouts and a size cap, so a slow or huge answer cannot hold anything up. */
internal class UrlFetcher(
    private val agent: String,
    private val connectMs: Int = 6000,
    private val readMs: Int = 9000
) : HttpFetcher {
    override fun get(url: String): HttpResult {
        if (!url.startsWith("https://")) return HttpResult(-1, "")
        val host = url.removePrefix("https://").substringBefore('/')
        // A service that asked us to wait is left alone until then.
        if (System.currentTimeMillis() < (waitUntil[host] ?: 0L)) return HttpResult(429, "")
        var opened: HttpURLConnection? = null
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            opened = connection
            connection.connectTimeout = connectMs
            connection.readTimeout = readMs
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val throttled = code == 403 && host == "itunes.apple.com"
            if (code == 429 || code == 503 || throttled) {
                val seconds = (connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 30L).coerceIn(1L, 3600L)
                waitUntil[host] = System.currentTimeMillis() + seconds * 1000L
            }
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            HttpResult(code, stream?.use { read(it) } ?: "")
        } catch (_: Exception) {
            HttpResult(-1, "")
        } finally {
            opened?.disconnect()
        }
    }

    private fun read(stream: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < LIMIT) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    private companion object {
        const val LIMIT = 4_000_000
        val waitUntil = ConcurrentHashMap<String, Long>()
    }
}
