package com.auralis

internal enum class LyricsSource(val label: String) {
    YOURS("Added by you"),
    SIDECAR("Lyrics file"),
    EMBEDDED("Song file"),
    CACHED("Saved online lyrics"),
    LRCLIB("LRCLIB"),
    LYRICS_OVH("lyrics.ovh")
}

/** Lyrics together with where they came from, so the player can say so. */
internal class ResolvedLyrics(val lyrics: Lyrics, val source: LyricsSource, val detail: String = "") {
    /** "Synced · LRCLIB", "Plain text · Added by you". */
    fun caption(): String {
        val kind = if (lyrics.synced) "Synced" else "Plain text"
        val place = when (source) {
            LyricsSource.YOURS -> "Added by you"
            LyricsSource.SIDECAR -> detail.ifBlank { "Lyrics file next to the song" }
            LyricsSource.EMBEDDED -> "Stored in the song"
            LyricsSource.CACHED -> "Saved from " + detail.ifBlank { "online" }
            else -> "From " + source.label
        }
        return "$kind \u00B7 $place"
    }
}

/** What happened online, so the player can explain an empty result honestly. */
internal enum class OnlineStatus { NOT_USED, FOUND, NO_MATCH, UNAVAILABLE, OFF }

/** OFF never touches the network; AUTO uses what is saved; REFRESH asks again even where "no match" was saved. */
internal enum class OnlineMode { OFF, AUTO, REFRESH }

internal class LyricsOutcome(val found: ResolvedLyrics?, val online: OnlineStatus)

/** Each source is a function so nothing is read until an earlier source has failed to answer. */
internal class LyricsSources(
    val own: () -> String?,
    val sidecars: () -> Sequence<Pair<String, String>>,
    val embedded: () -> String?
)

/**
 * The order is: lyrics the listener added, then lyric files and tags that belong to the song, then
 * lyrics saved from an earlier online search, then the online services. A source that fails or holds
 * nothing readable just passes to the next one.
 */
internal object LyricsResolver {

    private inline fun <T> attempt(block: () -> T?): T? = try {
        block()
    } catch (_: Exception) {
        null
    }

    fun resolve(
        track: TrackInfo,
        sources: LyricsSources,
        cache: LyricsCache?,
        providers: List<LyricsProvider>,
        mode: OnlineMode,
        stillWanted: () -> Boolean = { true }
    ): LyricsOutcome {
        val own = attempt { sources.own() }?.let { LyricsText.parse(it) }
        if (own != null) return LyricsOutcome(ResolvedLyrics(own, LyricsSource.YOURS), OnlineStatus.NOT_USED)

        val file = attempt {
            var found: Pair<String, Lyrics>? = null
            for ((name, text) in sources.sidecars()) {
                val parsed = LyricsText.parse(text)
                if (parsed != null) {
                    found = Pair(name, parsed)
                    break
                }
            }
            found
        }
        val tag = attempt { sources.embedded() }?.let { LyricsText.parse(it) }
        // A timed lyric inside the song beats a plain lyric file; otherwise the file wins.
        val local = when {
            file != null && tag != null && !file.second.synced && tag.synced -> ResolvedLyrics(tag, LyricsSource.EMBEDDED)
            file != null -> ResolvedLyrics(file.second, LyricsSource.SIDECAR, file.first)
            tag != null -> ResolvedLyrics(tag, LyricsSource.EMBEDDED)
            else -> null
        }
        if (local != null) return LyricsOutcome(local, OnlineStatus.NOT_USED)

        val saved = if (cache != null) attempt { cache.get(track) } else null
        if (saved is CacheEntry.Hit) {
            val parsed = LyricsText.parse(saved.lyrics.text)
            if (parsed != null) {
                return LyricsOutcome(ResolvedLyrics(parsed, LyricsSource.CACHED, saved.lyrics.source.label), OnlineStatus.FOUND)
            }
        }
        if (mode == OnlineMode.OFF) return LyricsOutcome(null, OnlineStatus.OFF)
        if (saved is CacheEntry.Miss && mode != OnlineMode.REFRESH) return LyricsOutcome(null, OnlineStatus.NO_MATCH)
        if (providers.isEmpty()) return LyricsOutcome(null, OnlineStatus.NO_MATCH)

        var anyFailed = false
        for (provider in providers) {
            if (!stillWanted()) return LyricsOutcome(null, OnlineStatus.NOT_USED)
            val answer = attempt { provider.find(track) }
            if (answer == null || answer.failed) {
                anyFailed = true
                continue
            }
            val hit = answer.hit ?: continue
            val parsed = LyricsText.parse(hit.text) ?: continue
            attempt { cache?.putHit(track, hit) }
            return LyricsOutcome(ResolvedLyrics(parsed, hit.source), OnlineStatus.FOUND)
        }
        // "Nothing found" is only remembered when every service really answered.
        if (anyFailed) return LyricsOutcome(null, OnlineStatus.UNAVAILABLE)
        attempt { cache?.putMiss(track) }
        return LyricsOutcome(null, OnlineStatus.NO_MATCH)
    }
}
