package com.auralis

/** One reading of "A - B" as an artist and a song title. */
internal class SplitGuess(val artist: String, val title: String)

/** What the song turned out to be. */
internal class Identity(val title: String, val artist: String)

internal object Names {
    fun isUnknownArtist(artist: String): Boolean {
        val f = LyricsMatch.fold(artist)
        return f.isEmpty() || f == "unknown" || f == "unknown artist"
    }

    fun isUnknownAlbum(album: String): Boolean {
        val f = LyricsMatch.fold(album)
        return f.isEmpty() || f == "unknown" || f == "unknown album"
    }
}

/**
 * Reads the artist and the title out of text such as "Artist - Title (Official Video)", which is what a
 * song carries when it was saved from the web without proper tags.
 */
internal object TitleSplitter {
    // A dash with a space on each side. "Jay-Z" and "Anti-Hero" have none, so they are never cut.
    private val separator = Regex("\\s+[-\\u2010-\\u2015\\u2212]\\s*|\\s*[-\\u2010-\\u2015\\u2212]\\s+")
    private val channelTail = Regex("\\s+[|\\u2502\\u29F8\\uFF5C]\\s+.*$")
    private val site = Regex("(?i)\\bwww\\.[a-z0-9.-]+\\.[a-z]{2,}\\b|\\b[a-z0-9-]+\\.(?:com|net|org|info)\\b")
    private val emptyBrackets = Regex("[(\\[]\\s*[)\\]]")
    private val spaces = Regex("\\s+")

    private fun prepare(raw: String): String {
        var text = raw.trim()
        text = QueryClean.stripExtension(text)
        // "Artist_-_Title" and "Title_official_video" are names written without spaces.
        text = text.replace('_', ' ')
        text = LyricsMatch.stripTrackNumber(text)
        // "Ceaserous_-Dangerous" has a space on one side only once its underscores are spaces.
        text = channelTail.replace(text, "")
        text = site.replace(text, " ")
        text = emptyBrackets.replace(text, " ")
        return spaces.replace(text, " ").trim().trim('-', ' ', '_')
    }

    private fun split(source: String): Pair<String, String>? {
        val text = prepare(source)
        val m = separator.find(text) ?: return null
        val left = text.substring(0, m.range.first).trim()
        val right = text.substring(m.range.last + 1).trim()
        return if (left.isEmpty() || right.isEmpty()) null else Pair(left, right)
    }

    private fun tidy(text: String): String = LyricsMatch.displayTitle(QueryClean.title(text)).trim().trim('-', ' ')

    // Either side may be read as the artist, and either side may carry "official video mp3" leftovers.
    private fun tidyArtist(text: String): String = QueryClean.artist(QueryClean.title(text)).trim().trim('-', ' ')

    private fun usable(text: String): Boolean = text.any { it.isLetterOrDigit() } && !LyricsMatch.isUnknown(text)

    /** A name with no dash, such as "Artist_Title_official_video", as clean words. */
    fun whole(title: String, fileName: String): String = tidy(prepare(title.ifBlank { fileName }))

    /** "Musik" and "Music" are the same word; short words must be exact. */
    private fun same(a: String, b: String) = a == b || LyricsMatch.similarity(a, b) >= 0.8

    private fun holds(words: List<String>, part: List<String>): Int =
        if (part.isEmpty()) -1
        else (0..words.size - part.size).firstOrNull { at -> part.indices.all { same(words[at + it], part[it]) } } ?: -1

    /** What to search for: all the words, the first two, then the longest words one at a time. */
    fun queries(text: String): List<String> {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val single = words.filter { it.length >= 4 }.sortedByDescending { it.length }.take(4)
        return (listOf(text, words.take(2).joinToString(" ")) + single).distinct()
    }

    /** True when the name has both the hit's title and one of its artists, in separate words. */
    fun names(text: String, hitTitle: String, hitArtist: String): Boolean {
        val words = LyricsMatch.fold(text).split(' ')
        val title = LyricsMatch.cleanTitle(hitTitle).base.split(' ').filter { it.isNotEmpty() }
        val at = holds(words, title)
        if (at < 0) return false
        val rest = words.subList(0, at) + "|" + words.subList(at + title.size, words.size)
        return LyricsMatch.artistNames(hitArtist).any { holds(rest, it.split(' ')) >= 0 }
    }

    /** Splits a dashless name where it starts or ends with an artist the library already has. */
    fun byKnownArtist(title: String, fileName: String, artists: Collection<String>): Identity? =
        Known(artists).split(title, fileName)

    /**
     * The library's artists, folded once. Each song then needs only a few lookups, instead of a pass over every
     * artist, which made large libraries slow to appear. The longest artist name still wins.
     */
    class Known(artists: Collection<String>) {
        private val byFold = HashMap<String, Pair<Int, String>>()

        init {
            artists.sortedByDescending { it.length }.forEachIndexed { rank, artist ->
                val folded = LyricsMatch.fold(artist)
                if (folded.length >= 4 && folded !in byFold) byFold[folded] = rank to artist
            }
        }

        fun split(title: String, fileName: String): Identity? {
            if (byFold.isEmpty()) return null
            val words = whole(title, fileName).split(' ').filter { it.isNotEmpty() }
            var best: Identity? = null
            var bestRank = Int.MAX_VALUE
            fun take(part: List<String>, rest: List<String>) {
                val (rank, artist) = byFold[LyricsMatch.fold(part.joinToString(" "))] ?: return
                if (rank < bestRank) {
                    bestRank = rank
                    best = Identity(rest.joinToString(" "), artist)
                }
            }
            for (n in 1 until words.size) {
                take(words.take(n), words.drop(n))
                take(words.takeLast(n), words.dropLast(n))
            }
            return best
        }
    }

    /**
     * Readings of [title], or of [fileName] when the title has no dash, as "Artist - Title". The usual order
     * comes first; the reversed one ("Title - Artist") is second, so a lookup can tell which is right.
     * Empty when neither holds a dash-separated pair.
     */
    fun guesses(title: String, fileName: String): List<SplitGuess> {
        for (source in listOf(title, fileName)) {
            val parts = split(source) ?: continue
            // "Song - Official Video" has no artist in it: the right side is only clutter.
            if (QueryClean.isJunk(parts.first) || QueryClean.isJunk(parts.second)) continue
            // The usual order reads the left side as the artist; the reversed reading is the second guess.
            val left = tidy(parts.first)
            val right = tidy(parts.second)
            val leftArtist = tidyArtist(parts.first)
            val rightArtist = tidyArtist(parts.second)
            if (!usable(left) || !usable(right) || !usable(leftArtist) || !usable(rightArtist)) continue
            return listOf(SplitGuess(leftArtist, right), SplitGuess(rightArtist, left))
        }
        return emptyList()
    }
}
