package com.auralis

/**
 * Turns the text a song carries (a file name, or a title tag copied from one) into what a catalogue search
 * should be sent. Songs saved from the web are named like "Artist_-_Song_official_video_mp3.mp3"; sent as
 * they are, such words match nothing at Deezer, so the extension, the "official video" leftovers, quality
 * tags and site names are taken out here. Words that belong to the title are never removed.
 */
internal object QueryClean {
    private val extensions = LyricsMatch.audioExtensions + setOf("m4v", "webm", "mkv", "3gp", "mov", "avi", "part", "crdownload")

    private val spaces = Regex("\\s+")
    private val emptyBrackets = Regex("[(\\[{]\\s*[)\\]}]")
    // Emoji, flags, joiners and variation marks: a catalogue knows none of them.
    private val symbols = Regex("[\\p{So}\\p{Cf}\\uFE0F\\u20E3]+")
    private val channelTail = Regex("\\s*[|\\u2502\\u29F8\\uFF5C]\\s*.*$")

    // "www.site.com", "site.com.ng", "site.co.ug": a web address is never part of a song's name.
    private val site = Regex(
        "(?i)(?<![a-z0-9])(?:www\\.)?[a-z0-9][a-z0-9-]*(?:\\.[a-z0-9-]+)*\\." +
            "(?:com|net|org|info|biz|ng|ug|ke|za|co\\.[a-z]{2})(?:\\.[a-z]{2})?(?![a-z0-9])"
    )

    // Phrases that say where a file came from or how good it is. Removed wherever they stand.
    private val phrases = listOf(
        "(?:(?:video|audio|clip|v[i\\u00ED]deo)\\s+)?(?:official|offical|oficial|officail)(?:\\s+(?:4music|music|lyrics?|lyrical|full|hd|hq|4k|uhd|new|dance|visual|audio|video|" +
            "visuali[sz]er|visualiser|mv|clip|song|version|performance|channel|youtube|page))*",
        "(?:music|lyrics?|lyrical|hd|full)\\s+(?:video|clip)",
        "(?:video|audio|clip|v[i\\u00ED]deo)\\s+(?:oficial|officiel|ufficiale)",
        "(?:oficial|officiel)\\s+(?:video|audio|clip)",
        "full\\s+(?:song|video|album|version|hd)",
        "(?:free\\s+)?(?:mp3\\s+)?download(?:\\s+(?:now|link|mp3))?(?=\\s*$)",
        "free\\s+download",
        "new\\s+(?:song|music|video|audio|release)(?:\\s+20\\d\\d)?",
        "(?:world\\s+)?premiere",
        "out\\s+now",
        "\\d{2,3}\\s*kbps",
        "(?:64|96|112|128|160|192|224|256|320)\\s*k",
        "(?:east\\s+african|south\\s+african|ugandan|nigerian|kenyan|ghanaian|tanzanian|african|afro|naija)\\s+music(?:\\s+20\\d\\d)?(?=\\s*(?:[(\\[{]\\s*[)\\]}]\\s*)*$)",
        // "Song Lyrics ft. Someone" and "(Lyrics)": the word is a label, not part of the title.
        "lyrics?(?=\\s+(?:ft|feat|featuring|x)\\b)",
        "(?<=[(\\[{])\\s*(?:lyrics?|audio|video|hd|hq|4k)\\s*(?=[)\\]}])",
        "\\b(?:1080|720|480|360|240)p\\b",
        "(?:copyright\\s+free|no\\s+copyright|ncs\\s+release)"
    ).map { Regex("(?i)(?<![\\p{L}\\p{N}])(?:$it)(?![\\p{L}\\p{N}])") }

    // Single words that mean nothing as the last word of a title. "song" and "video" are left alone:
    // "Love Song" and "Radio Video" are real titles.
    private val trailing = setOf(
        "official", "mp3", "mp4", "m4a", "wav", "flac", "aac", "ogg", "hd", "hq", "mv", "4k", "8k",
        "lyrics", "lyric", "lyrical", "visualizer", "visualiser", "audio"
    )

    // YouTube's automatic channels are named "Artist - Topic"; an artist called "Hot Topic" has no dash.
    private val topic = Regex("(?i)\\s+[-\\u2013\\u2014]\\s+topic$")
    private val vevo = Regex("(?i)(?<=[\\p{L}\\p{N}])\\s?vevo$")
    private val officialTail = Regex("(?i)\\s+official(?:\\s+(?:channel|page|music|youtube|artist))?$")

    /** "Song.mp3", "Song.mp3.part": the file extensions at the end are removed. */
    fun stripExtension(text: String): String {
        var out = text.trim()
        while (true) {
            val dot = out.lastIndexOf('.')
            if (dot <= 0 || dot == out.length - 1) return out
            if (out.substring(dot + 1).lowercase() !in extensions) return out
            out = out.substring(0, dot).trim()
        }
    }

    private fun separate(text: String): String {
        var out = symbols.replace(text, " ").replace('_', ' ')
        // "Mr.Eazi.Leg.Over" is words joined by dots; "A.R. Rahman" has spaces and is left alone.
        if (!out.contains(' ') && out.count { it == '.' } >= 2) out = out.replace('.', ' ')
        return out
    }

    private fun tidy(text: String): String {
        val trimmed = spaces.replace(emptyBrackets.replace(text, " "), " ").replace(" ,", ",").trim()
        return trimmed.trim('-', '\u2013', '\u2014', '|', ':', ',', ' ', '.').trim()
    }

    /** What is left of [raw] once the clutter is taken out; empty when it was nothing but clutter. */
    private fun remove(raw: String): String {
        var text = separate(stripExtension(raw))
        val cut = channelTail.replace(text, "")
        if (cut.any { it.isLetterOrDigit() }) text = cut
        text = site.replace(text, " ")
        for (phrase in phrases) text = phrase.replace(text, " ")
        text = tidy(text)
        // Words such as "mp3" or "lyrics" left at the end go one by one.
        while (text.isNotEmpty()) {
            val words = text.split(' ')
            val last = words.last().trim('(', ')', '[', ']', '.', ',', '-').lowercase()
            if (last !in trailing) break
            text = tidy(words.dropLast(1).joinToString(" "))
        }
        return text
    }

    /** The title to search for, with the clutter taken out. Never empty when [raw] had any letters. */
    fun title(raw: String): String {
        val cleaned = remove(raw)
        if (cleaned.any { it.isLetterOrDigit() }) return cleaned
        return tidy(separate(stripExtension(raw))).ifBlank { raw.trim() }
    }

    /** True for text that is nothing but clutter, such as "Official Video" or "mp3". */
    fun isJunk(raw: String): Boolean = remove(raw).none { it.isLetterOrDigit() }

    private val dash = Regex("\\s+[-\\u2010-\\u2015\\u2212]\\s+")

    /**
     * Title tags copied from a video's name often repeat the artist: "Burna Boy - Last Last" with the artist
     * tag "Burna Boy". Searching for that title under that artist finds nothing, so the repeat is taken off.
     */
    fun withoutArtist(title: String, artist: String): String {
        val wanted = LyricsMatch.fold(artist)
        if (wanted.isEmpty()) return title
        val m = dash.find(title) ?: return title
        val left = LyricsMatch.fold(title.substring(0, m.range.first))
        val right = title.substring(m.range.last + 1).trim()
        if (left.isEmpty() || right.isBlank()) return title
        val repeats = left == wanted || left.contains(wanted) || (left.length >= 3 && wanted.contains(left))
        return if (repeats) right else title
    }

    /** The artist to search for: no extension, no web address, no "- Topic" or "VEVO" channel suffix. */
    fun artist(raw: String): String {
        val original = stripExtension(raw)
        if (original.isBlank()) return raw.trim()
        var text = separate(original)
        text = site.replace(text, " ")
        text = tidy(text)
        for (tail in listOf(topic, vevo, officialTail)) {
            val cut = tidy(tail.replace(text, ""))
            if (cut.any { it.isLetterOrDigit() }) text = cut
        }
        return text.ifBlank { raw.trim() }
    }
}
