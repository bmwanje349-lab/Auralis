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
