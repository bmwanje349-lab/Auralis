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

/** [unreachable] means the main lyrics service did not answer, so the song should be asked about again. */
internal class LyricsOutcome(val found: ResolvedLyrics?, val online: OnlineStatus, val unreachable: Boolean = false)

/** Each source is a function so nothing is read until an earlier source has failed to answer. */
internal class LyricsSources(
    val own: () -> String?,
    val sidecars: () -> Sequence<Pair<String, String>>,
    val embedded: () -> String?,
    /** The words saved for this song file earlier, whatever its title was then. */
    val kept: () -> KeptLyrics? = { null }
)

/**
 * Timed lyrics win, because only they can follow the song. The order is: lyrics the listener added,
 * timed lyric files and tags, timed lyrics saved earlier, then the online services. Plain words from
 * any of these places are kept as the answer for when nothing timed turns up. A source that fails or
 * holds nothing readable just passes to the next one.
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

        val kept = attempt { sources.kept() }?.let { saved ->
            LyricsText.parse(saved.text)?.let { words ->
                val online = saved.source == LyricsSource.LRCLIB || saved.source == LyricsSource.LYRICS_OVH ||
                    saved.source == LyricsSource.CACHED
                if (online) ResolvedLyrics(words, LyricsSource.CACHED, saved.detail.ifBlank { saved.source.label })
                else ResolvedLyrics(words, saved.source, saved.detail)
            }
        }
        // Words the listener added stay theirs even after the song's title is worked out differently.
        if (kept != null && kept.source == LyricsSource.YOURS) return LyricsOutcome(kept, OnlineStatus.NOT_USED)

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
        if (local != null && local.lyrics.synced) return LyricsOutcome(local, OnlineStatus.NOT_USED)

        val saved = if (cache != null) attempt { cache.get(track) } else null
        var cached: ResolvedLyrics? = null
        if (saved is CacheEntry.Hit) {
            val parsed = LyricsText.parse(saved.lyrics.text)
            if (parsed != null) {
                cached = ResolvedLyrics(parsed, LyricsSource.CACHED, saved.lyrics.source.label)
                if (parsed.synced) return LyricsOutcome(cached, OnlineStatus.FOUND)
            }
        }
        if (kept != null && kept.lyrics.synced) return LyricsOutcome(kept, OnlineStatus.NOT_USED)

        val fallback = local ?: cached ?: kept
        fun settle(status: OnlineStatus, unreachable: Boolean = false) = LyricsOutcome(
            fallback, if (fallback != null && fallback === cached) OnlineStatus.FOUND else status, unreachable
        )

        if (mode == OnlineMode.OFF) return settle(if (fallback == null) OnlineStatus.OFF else OnlineStatus.NOT_USED)
        if (mode != OnlineMode.REFRESH) {
            if (saved is CacheEntry.Miss) return settle(if (fallback == null) OnlineStatus.NO_MATCH else OnlineStatus.NOT_USED)
            // Saved plain words are looked at again now and then, in case timed ones have appeared.
            if (saved is CacheEntry.Hit && cached != null && !saved.lyrics.dueForTimed(cache!!.now())) {
                return settle(OnlineStatus.NOT_USED)
            }
        }
        if (providers.isEmpty()) return settle(if (fallback == null) OnlineStatus.NO_MATCH else OnlineStatus.NOT_USED)

        val asked = LyricsMatch.forSearch(track)
        var anyFailed = false
        var primaryFailed = false
        for ((index, provider) in providers.withIndex()) {
            if (!stillWanted()) return settle(OnlineStatus.NOT_USED)
            val answer = attempt { provider.find(asked) }
            if (answer == null || answer.failed) {
                anyFailed = true
                if (index == 0) primaryFailed = true
                continue
            }
            val hit = answer.hit ?: continue
            val parsed = LyricsText.parse(hit.text) ?: continue
            attempt { cache?.putHit(track, hit) }
            // The listener's own plain file is not replaced by other plain words.
            if (!parsed.synced && local != null) return LyricsOutcome(local, OnlineStatus.NOT_USED)
            return LyricsOutcome(ResolvedLyrics(parsed, hit.source), OnlineStatus.FOUND)
        }
        // "Nothing found" is only remembered when every service really answered.
        if (anyFailed) return settle(OnlineStatus.UNAVAILABLE, primaryFailed)
        attempt { cache?.putMiss(track) }
        return settle(if (fallback == null) OnlineStatus.NO_MATCH else OnlineStatus.NOT_USED)
    }
}
