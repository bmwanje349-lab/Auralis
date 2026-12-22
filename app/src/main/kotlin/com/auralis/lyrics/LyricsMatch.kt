package com.auralis

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** What Auralis knows about a song when it looks for lyrics. A [durationSec] of 0 means unknown. */
internal class TrackInfo(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Int = 0,
    val fileName: String = ""
)

/** A title with the clutter taken out: "Song (Official Video) [HD]" becomes "Song". */
internal class CleanTitle(
    /** Readable title; marks such as "(Live)" or "(Remix)" are kept because they change the lyrics. */
    val shown: String,
    /** Readable title without those marks, for searching. */
    val search: String,
    /** Lower case, no accents or punctuation, for comparing. */
    val base: String,
    val versions: Set<String>,
    val featured: List<String>
)

internal class Candidate(val title: String, val artist: String, val album: String = "", val durationSec: Int = 0)
internal class Rating(val score: Double, val accepted: Boolean)

/**
 * Decides whether a lyric found online belongs to the song that is playing. A wrong song's words
 * are worse than none, so every rule here leans towards saying no.
 */
internal object LyricsMatch {
    private val unknown = setOf("unknown", "unknown artist", "unknown album", "various artists", "none", "untitled")
    val audioExtensions = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "wma", "aiff", "aif", "ape", "alac", "wv", "mp4", "mka", "mpc")

    private val bracket = Regex("[\\(\\[]([^\\)\\]]*)[\\)\\]]")
    private val featureStart = Regex("^(?:feat\\.?|ft\\.?|featuring|with)\\s+", RegexOption.IGNORE_CASE)
    private val bareFeature = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val artistSplit = Regex(
        "\\s*(?:,|;|/|&|\\+|\\bx\\b|\\band\\b|\\bfeat\\.?|\\bft\\.?|\\bfeaturing\\b|\\bwith\\b|\\bvs\\.?)\\s*",
        RegexOption.IGNORE_CASE
    )
    private val featureCut = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")

    // Clutter that says nothing about which recording it is. Compared after folding, so "(HD)" is "hd".
    private val noisePatterns = listOf(
        "official( music)?( video| audio| lyric video| visuali[sz]er| mv)?",
        "(official )?(music )?(video|mv)",
        "(with )?lyrics?( video)?",
        "lyric video|audio|visuali[sz]er|hd|hq|4k|explicit|clean|uncensored",
        "full (song|album|version)",
        "free download|out now|download|mp3|320 ?kbps",
        "(\\d{4} )?(digital )?remaster(ed)?( version)?( \\d{4})?",
        "(single|album|radio|original|mono|stereo|explicit|clean|main|video) (version|edit|mix)",
        "extended( mix| version| edit)?|club mix|short version|long version|edit",
        "bonus track|deluxe( edition)?",
        "(prod|produced)( by)? .*",
        "www .*|.* com"
    ).map { Regex("^(?:$it)$") }

    // A different recording or arrangement, so a different set of words may be sung.
    private val versionWords = Regex(
        "\\b(remix|live|acoustic|instrumental|karaoke|demo|cover|unplugged|acapella|a cappella|sped up|slowed|reverb|nightcore|stripped)\\b"
    )

    private fun isNoise(folded: String) = folded.isNotEmpty() && noisePatterns.any { it.matches(folded) }

    private fun versionsIn(folded: String): Set<String> =
        versionWords.findAll(folded).map { it.value.replace("a cappella", "acapella") }.toSet()

    // Text ----------------------------------------------------------------------

    /** Lower case, accents and punctuation removed, "&" as "and": "Beyonc\u00E9 - Halo!" becomes "beyonce halo". */
    fun fold(text: String): String {
        val out = StringBuilder()
        for (c in Normalizer.normalize(text, Normalizer.Form.NFD).lowercase(Locale.ROOT)) {
            when {
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                c == '\'' || c == '\u2019' || c == '\u2018' || c == '`' || c == '\u00B4' -> Unit
                c == '&' -> out.append(" and ")
                c.isLetterOrDigit() -> out.append(c)
                else -> out.append(' ')
            }
        }
        return spaces.replace(out.toString(), " ").trim()
    }

    fun isUnknown(text: String): Boolean {
        val f = fold(text)
        return f.isEmpty() || f in unknown
    }

    private val trackPrefixes = listOf(
        Regex("^\\s*\\d{1,2}-\\d{2}(?=\\s)\\s*[-._)]?\\s*"),
        Regex("^\\s*\\d{1,3}\\s*[-._)]\\s*"),
        Regex("^\\s*0\\d\\s+")
    )
    private val looseTrackPrefix = Regex("^\\s*\\d{2}\\s+")

    /**
     * Removes a leading track number: "01 - Song", "01. Song", "01_Song", "1-05 Song". "7 Rings" and
     * "99 Problems" are left alone. [loose] also strips a bare two-digit number ("12 Song"), which is only
     * safe when both sides of a comparison are treated the same way.
     */
    fun stripTrackNumber(name: String, loose: Boolean = false): String {
        for (p in trackPrefixes) {
            val r = p.replaceFirst(name, "")
            if (r != name) return r.trim()
        }
        if (loose) {
            val r = looseTrackPrefix.replaceFirst(name, "")
            if (r != name) return r.trim()
        }
        return name.trim()
    }

    /** "Artist - Title.mp3" gives the artist and the title; a file with no artist in its name gives null. */
    fun fromFileName(fileName: String): Pair<String?, String> {
        var base = fileName.trim()
        if (base.substringAfterLast('.', "").lowercase() in audioExtensions) base = base.substringBeforeLast('.')
        base = stripTrackNumber(base)
        val cut = base.indexOf(" - ")
        return if (cut > 0 && cut + 3 < base.length) Pair(base.substring(0, cut).trim(), base.substring(cut + 3).trim())
        else Pair(null, base)
    }

    /** Fills gaps in the tags from the file name, and drops placeholders such as "<unknown>". */
    fun info(title: String, artist: String, album: String, durationMs: Long, fileName: String): TrackInfo {
        val named = fromFileName(fileName)
        val namedArtist = named.first
        val base = if (fileName.substringAfterLast('.', "").lowercase() in audioExtensions) fileName.substringBeforeLast('.') else fileName
        // An untagged song is usually titled after its file: "01 - Artist - Title".
        val fileTitled = isUnknown(artist) && namedArtist != null &&
            fold(stripTrackNumber(title)) == fold(stripTrackNumber(base))
        val usableTitle = if (isUnknown(title) || fileTitled) named.second else title.trim()
        val usableArtist = when {
            !isUnknown(artist) -> artist.trim()
            namedArtist != null && !isUnknown(namedArtist) -> namedArtist
            else -> ""
        }
        val seconds = if (durationMs > 0L) ((durationMs + 500L) / 1000L).toInt() else 0
        return TrackInfo(usableTitle, usableArtist, if (isUnknown(album)) "" else album.trim(), seconds, fileName)
    }

    // Titles and artists ------------------------------------------------------------

    fun cleanTitle(raw: String): CleanTitle {
        val versions = LinkedHashSet<String>()
        val featured = ArrayList<String>()
        val shown = strip(raw, true, versions, featured)
        val search = strip(raw, false, LinkedHashSet(), ArrayList())
        val fallback = raw.trim()
        return CleanTitle(shown.ifBlank { fallback }, search.ifBlank { fallback }, fold(search.ifBlank { fallback }), versions, featured)
    }

    /**
     * A title as it should be shown: clutter such as "(Official Video)" or "[HD]" removed, while "(Live)",
     * "(Remix)" and credited guests such as "(feat. Someone)" stay.
     */
    fun displayTitle(raw: String): String =
        strip(raw, true, LinkedHashSet(), ArrayList(), true).ifBlank { raw.trim() }

    private fun strip(
        raw: String, keepVersions: Boolean, versions: MutableSet<String>, featured: MutableList<String>,
        keepFeatures: Boolean = false
    ): String {
        var text = bracket.replace(raw) { m ->
            val inner = m.groupValues[1].trim()
            val f = fold(inner)
            val v = versionsIn(f)
            when {
                isNoise(f) -> ""
                featureStart.containsMatchIn(inner) -> {
                    if (keepFeatures) {
                        m.value
                    } else {
                        featured.addAll(artistNames(featureStart.replaceFirst(inner, "")))
                        ""
                    }
                }
                v.isNotEmpty() -> {
                    versions.addAll(v)
                    if (keepVersions) m.value else ""
                }
                else -> m.value
            }
        }
        val parts = text.split(" - ")
        if (parts.size > 1) {
            val kept = ArrayList<String>()
            kept.add(parts[0])
            for (part in parts.drop(1)) {
                val f = fold(part)
                val v = versionsIn(f)
                when {
                    isNoise(f) -> Unit
                    v.isNotEmpty() -> {
                        versions.addAll(v)
                        if (keepVersions) kept.add(part)
                    }
                    else -> kept.add(part)
                }
            }
            text = kept.joinToString(" - ")
        }
        if (!keepFeatures) {
            text = bareFeature.replace(text) { m ->
                featured.addAll(artistNames(m.groupValues[1]))
                ""
            }
        }
        return spaces.replace(text, " ").trim().trimEnd('-').trim()
    }

    /** Folded names of everyone credited: "A & B feat. C" gives a, b, c. */
    fun artistNames(raw: String): List<String> =
        artistSplit.split(raw).map { fold(it).removePrefix("the ").trim() }
            .filter { it.isNotEmpty() && it !in unknown }.distinct()

    /** The artist as it should be sent in a search: credited guests are left out, "&" stays. */
    fun searchArtist(raw: String): String = if (isUnknown(raw)) "" else featureCut.replace(raw.trim(), "").trim()

    /** The first credited artist, for a second search when "A, B" or "A x B" finds nothing. */
    fun leadArtist(artist: String): String = artistSplit.split(artist).firstOrNull { it.isNotBlank() }?.trim() ?: artist

    /** The same song with file-name clutter taken out, which is what the services should be asked about. */
    fun forSearch(track: TrackInfo): TrackInfo {
        val artist = if (isUnknown(track.artist)) track.artist else QueryClean.artist(track.artist)
        val title = QueryClean.withoutArtist(QueryClean.title(track.title), artist)
        return TrackInfo(title, artist, track.album, track.durationSec, track.fileName)
    }

    // Scoring -----------------------------------------------------------------------

    private fun distance(a: String, b: String): Int {
        val x = a.take(160)
        val y = b.take(160)
        var prev = IntArray(y.length + 1) { it }
        var cur = IntArray(y.length + 1)
        for (i in 1..x.length) {
            cur[0] = i
            for (j in 1..y.length) {
                val cost = if (x[i - 1] == y[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val swap = prev
            prev = cur
            cur = swap
        }
        return prev[y.length]
    }

    /** 1.0 for identical folded text, falling towards 0 as they differ. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        return 1.0 - distance(a, b).toDouble() / max(a.length, b.length).coerceAtMost(160)
    }

    fun rate(track: TrackInfo, c: Candidate): Rating {
        val wanted = cleanTitle(track.title)
        val found = cleanTitle(c.title)
        val titleSim = similarity(wanted.base, found.base)
        val wantedArtists = artistNames(track.artist)
        val foundArtists = artistNames(c.artist)
        val artistKnown = wantedArtists.isNotEmpty() && foundArtists.isNotEmpty()
        val artistSim = if (artistKnown) wantedArtists.maxOf { x -> foundArtists.maxOf { y -> similarity(x, y) } } else 0.0
        var durationScore = 0.5
        var durationKnown = false
        var tooFar = false
        if (track.durationSec > 0 && c.durationSec > 0) {
            durationKnown = true
            val d = abs(track.durationSec - c.durationSec)
            durationScore = when {
                d <= 2 -> 1.0
                d <= 4 -> 0.85
                d <= 8 -> 0.5
                d <= 15 -> 0.15
                else -> 0.0
            }
            tooFar = d > 30
        }
        val sameVersion = wanted.versions == found.versions
        var score = if (artistKnown) 0.55 * titleSim + 0.30 * artistSim + 0.15 * durationScore
        else 0.75 * titleSim + 0.25 * durationScore
        if (!sameVersion) score -= 0.35
        if (track.album.isNotBlank() && fold(track.album) == fold(c.album)) score += 0.03
        // With no artist to compare, only a close length can vouch for the match.
        val vouched = artistKnown || (durationKnown && durationScore >= 0.85)
        // "Part 1" and "Part 2" are nearly the same text but different songs.
        val sameNumbers = wanted.base.filter { it.isDigit() } == found.base.filter { it.isDigit() }
        val accepted = !tooFar && sameVersion && sameNumbers && vouched && titleSim >= 0.82 &&
            (!artistKnown || artistSim >= 0.6) && score >= 0.72
        return Rating(score, accepted)
    }

    /** The best accepted item. On a near tie, timed lyrics win. */
    fun <T> pick(track: TrackInfo, items: List<T>, candidate: (T) -> Candidate, synced: (T) -> Boolean): T? {
        var best: T? = null
        var bestScore = 0.0
        var bestSynced = false
        for (item in items) {
            val rating = rate(track, candidate(item))
            if (!rating.accepted) continue
            val timed = synced(item)
            val better = best == null || rating.score > bestScore + 0.02 ||
                (abs(rating.score - bestScore) <= 0.02 && timed && !bestSynced)
            if (better) {
                best = item
                bestScore = rating.score
                bestSynced = timed
            }
        }
        return best
    }
}
