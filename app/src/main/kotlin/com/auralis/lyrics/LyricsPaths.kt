package com.auralis

/** Finds the lyric file that sits next to a song, whatever its case, number prefix or extension. */
internal object SidecarNames {
    /** In order of preference. */
    val extensions = listOf("lrc", "txt", "lyrics")
    private val language = Regex("\\.[a-zA-Z]{2,3}(?:-[a-zA-Z]{2})?$")

    private fun key(text: String) = LyricsMatch.fold(LyricsMatch.stripTrackNumber(text, loose = true))

    /**
     * The names in [names] that belong to the song, best first: the same name as the song, then the same
     * name apart from track numbers and punctuation, then "Artist - Title", then the title alone. When two
     * files are equally good, .lrc comes before .txt before .lyrics.
     */
    fun rank(audioName: String, title: String, artist: String, names: List<String>): List<String> {
        val audioBase = if (audioName.substringAfterLast('.', "").lowercase() in LyricsMatch.audioExtensions)
            audioName.substringBeforeLast('.') else audioName
        val audioKey = key(audioBase)
        val cleanTitle = LyricsMatch.cleanTitle(title).shown
        val artistKnown = !LyricsMatch.isUnknown(artist)
        val combined = HashSet<String>()
        if (!LyricsMatch.isUnknown(title) && artistKnown) {
            combined.add(key("$artist - $title"))
            combined.add(key("$title - $artist"))
            combined.add(key("$artist $title"))
            combined.add(key("$artist - $cleanTitle"))
        }
        val titleKey = if (LyricsMatch.isUnknown(title)) "" else key(title)
        val scored = ArrayList<Triple<Int, Int, String>>()
        for (name in names) {
            val ext = name.substringAfterLast('.', "").lowercase()
            val extRank = extensions.indexOf(ext)
            if (extRank < 0) continue
            val base = name.substringBeforeLast('.')
            val bases = ArrayList<String>()
            bases.add(base)
            val withoutLanguage = language.replaceFirst(base, "")
            if (withoutLanguage != base && withoutLanguage.isNotBlank()) bases.add(withoutLanguage)
            var tier = Int.MAX_VALUE
            for (b in bases) {
                val k = key(b)
                val t = when {
                    b.equals(audioBase, ignoreCase = true) || b.equals(audioName, ignoreCase = true) -> 0
                    k.isNotEmpty() && k == audioKey -> 1
                    k.isNotEmpty() && k in combined -> 2
                    k.isNotEmpty() && k == titleKey -> 3
                    else -> Int.MAX_VALUE
                }
                if (t < tier) tier = t
            }
            if (tier != Int.MAX_VALUE) scored.add(Triple(tier, extRank, name))
        }
        return scored.sortedWith(compareBy({ it.first }, { it.second }, { it.third.lowercase() })).map { it.third }
    }
}

/** Where a song file lives, in the terms Android's document provider uses. */
internal class StorageLocation(val volume: String, val folder: String) {
    val documentId: String get() = "$volume:$folder"
}

internal object StoragePath {
    /** "/storage/emulated/0/Music/A/song.mp3" gives volume "primary" and folder "Music/A". */
    fun locate(path: String): StorageLocation? {
        val parts = path.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }
        return when {
            parts.size >= 3 && parts[0] == "storage" && parts[1] == "emulated" ->
                StorageLocation("primary", parts.drop(3).joinToString("/"))
            parts.isNotEmpty() && parts[0] == "sdcard" -> StorageLocation("primary", parts.drop(1).joinToString("/"))
            parts.size >= 2 && parts[0] == "storage" && parts[1] != "emulated" && parts[1] != "self" ->
                StorageLocation(parts[1], parts.drop(2).joinToString("/"))
            else -> null
        }
    }

    /** Whether a folder the listener allowed ("primary:Music") holds the folder "primary:Music/A". */
    fun treeContains(rootDocumentId: String, folderDocumentId: String): Boolean {
        val rootVolume = rootDocumentId.substringBefore(':')
        val rootPath = rootDocumentId.substringAfter(':', "").trim('/')
        val volume = folderDocumentId.substringBefore(':')
        val path = folderDocumentId.substringAfter(':', "").trim('/')
        return rootVolume == volume && (rootPath.isEmpty() || path == rootPath || path.startsWith("$rootPath/"))
    }
}
