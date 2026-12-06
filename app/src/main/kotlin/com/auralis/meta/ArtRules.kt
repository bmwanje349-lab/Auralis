package com.auralis

/** Decides when a picture the phone's media library offers for a song really is that song's picture. */
internal object ArtRules {
    // Names a folder or a tagging program gives to music that has no album of its own.
    private val generic = setOf(
        "download", "downloads", "music", "audio", "audios", "sounds", "media", "0", "sdcard", "storage", "root",
        "songs", "recordings", "voice", "whatsapp audio", "bluetooth", "telegram", "telegram audio", "documents",
        "new folder", "unknown", "internal storage", "emulated"
    )

    /**
     * Android gives a song with no album tag the name of its folder as its album, so every untagged song in
     * "Download" belongs to one album, and the cover of one of them is then offered for all of them. A cover the
     * library offers for an album is therefore only trusted when the song's tags name a real album.
     */
    fun isRealAlbum(album: String?, folderName: String): Boolean {
        val shown = LyricsMatch.fold(album.orEmpty())
        if (shown.isEmpty() || Names.isUnknownAlbum(shown) || shown in generic) return false
        return shown != LyricsMatch.fold(folderName)
    }
}
