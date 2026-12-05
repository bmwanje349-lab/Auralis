package com.auralis

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal data class LyricsResult(
    val lyrics: String,
    val source: String,
    val isSynced: Boolean
)

/** In-app lyrics lookup: LRCLIB first, lyrics.ovh as fallback. */
internal object LyricsRepository {
    private const val PREFS = "auralis.lyrics.cache"
    private const val USER_AGENT = "Auralis/1.4.0 (Android music player)"
    private val io = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<String, MutableList<(LyricsResult?) -> Unit>>()

    fun lookup(
        context: Context,
        artist: String,
        title: String,
        album: String,
        durationMs: Long,
        onResult: (LyricsResult?) -> Unit
    ) {
        val cleanArtist = artist.trim()
        val cleanTitle = cleanTitle(title)
        if (cleanArtist.isBlank() || cleanTitle.isBlank()) {
            main.post { onResult(null) }
            return
        }
        val appContext = context.applicationContext
        val key = cacheKey(cleanArtist, cleanTitle)
        readCache(appContext, key)?.let { cached ->
            main.post { onResult(cached) }
            return
        }

        val startLookup = synchronized(pending) {
            val listeners = pending[key]
            if (listeners != null) {
                listeners.add(onResult)
                false
            } else {
                pending[key] = mutableListOf(onResult)
                true
            }
        }
        if (!startLookup) return

        io.execute {
            val result = runCatching {
                findWithLrclib(cleanArtist, cleanTitle, album, durationMs)
                    ?: findWithLyricsOvh(cleanArtist, cleanTitle)
            }.getOrNull()
            if (result != null) writeCache(appContext, key, result)
            val listeners = synchronized(pending) { pending.remove(key).orEmpty() }
            main.post { listeners.forEach { listener -> runCatching { listener(result) } } }
        }
    }

    private fun findWithLrclib(artist: String, title: String, album: String, durationMs: Long): LyricsResult? {
        val params = mutableListOf("artist_name" to artist, "track_name" to title)
        if (album.isNotBlank()) params += "album_name" to album
        if (durationMs > 0L) params += "duration" to ((durationMs + 500L) / 1000L).toString()
        val exactUrl = "https://lrclib.net/api/get?${query(params)}"
        resultFromLrclib(getObject(exactUrl))?.let { return it }

        val searchUrl = "https://lrclib.net/api/search?${query(listOf("q" to "$artist $title"))}"
        val rows = getBody(searchUrl)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return null
        val wantedArtist = normalize(artist)
        val wantedTitle = normalize(title)
        val ranked = mutableListOf<Pair<Int, JSONObject>>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val foundArtist = normalize(row.optString("artistName"))
            val foundTitle = normalize(row.optString("trackName"))
            val artistScore = when {
                foundArtist == wantedArtist -> 5
                foundArtist.isNotBlank() && wantedArtist.isNotBlank() &&
                    (foundArtist.contains(wantedArtist) || wantedArtist.contains(foundArtist) ||
                        foundArtist.split(" ").intersect(wantedArtist.split(" ")).size >= 2) -> 3
                else -> 0
            }
            val titleScore = when {
                foundTitle == wantedTitle -> 5
                foundTitle.isNotBlank() && wantedTitle.isNotBlank() &&
                    (foundTitle.startsWith(wantedTitle) || wantedTitle.startsWith(foundTitle)) -> 3
                else -> 0
            }
            val foundDuration = row.optInt("duration", 0)
            val durationBonus = if (durationMs > 0L && foundDuration > 0 &&
                abs(foundDuration - durationMs / 1000.0) <= 12.0) 1 else 0
            val score = artistScore + titleScore + durationBonus
            if (score >= 8) ranked += score to row
        }
        for ((_, row) in ranked.sortedByDescending { it.first }) {
            resultFromLrclib(row)?.let { return it }
        }
        return null
    }

    private fun resultFromLrclib(data: JSONObject?): LyricsResult? {
        data ?: return null
        val synced = data.optString("syncedLyrics", "").trim()
        val plain = data.optString("plainLyrics", "").trim()
        val text = synced.ifBlank { plain }
        return text.takeIf { it.isNotBlank() }?.let {
            LyricsResult(it, "LRCLIB", synced.isNotBlank())
        }
    }

    private fun findWithLyricsOvh(artist: String, title: String): LyricsResult? {
        val url = "https://api.lyrics.ovh/v1/${pathSegment(artist)}/${pathSegment(title)}"
        val body = getObject(url)?.optString("lyrics", "")?.trim().orEmpty()
        return body.takeIf { it.isNotBlank() }?.let { LyricsResult(it, "lyrics.ovh", false) }
    }

    private fun getObject(url: String): JSONObject? = getBody(url)?.let {
        runCatching { JSONObject(it) }.getOrNull()
    }

    private fun getBody(address: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun query(params: List<Pair<String, String>>): String = params.joinToString("&") {
        "${pathSegment(it.first)}=${pathSegment(it.second)}"
    }

    private fun pathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun cleanTitle(value: String): String {
        var cleaned = value.trim()
        repeat(2) {
            cleaned = cleaned
                .replace(Regex("(?i)\\s*[\\[(]?\\s*(?:official\\s+(?:music\\s+)?video|music\\s+video|lyrics?\\s+video|official\\s+audio)\\s*[\\])]?\\s*$"), "")
                .replace(Regex("(?i)\\s*[\\[(]?\\s*(?:4k|1080p|720p|320kbps|256kbps)\\s*[\\])]?\\s*$"), "")
                .trim()
        }
        return cleaned
    }

    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()

    private fun cacheKey(artist: String, title: String): String {
        val input = "${normalize(artist)}|${normalize(title)}".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
        return "track_" + digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun readCache(context: Context, key: String): LyricsResult? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            LyricsResult(
                lyrics = json.getString("lyrics"),
                source = json.getString("source"),
                isSynced = json.optBoolean("synced", false)
            )
        }.getOrNull()
    }

    private fun writeCache(context: Context, key: String, result: LyricsResult) {
        val json = JSONObject()
            .put("lyrics", result.lyrics)
            .put("source", result.source)
            .put("synced", result.isSynced)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, json.toString())
            .apply()
    }
}
