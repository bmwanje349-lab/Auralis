package com.auralis

import android.content.Context
import android.media.MediaMetadataRetriever

internal const val UNKNOWN_ALBUM = "Unknown album"

/** "Artist · Album", or the artist alone for a song that has no album. */
internal fun artistAndAlbum(artist: String, album: String): String =
    if (Names.isUnknownAlbum(album)) artist else "$artist · $album"

/**
 * Android gives a song with no album tag the name of its folder as its album, which listed ordinary folders
 * of songs as albums. Such a name is only kept when a song's own tags really carry it.
 */
internal object AlbumNames {
    /** This many songs of a folder are opened to see whether the folder name is a real album tag. */
    private const val LOOK_AT = 3

    fun clean(context: Context, tracks: List<MusicTrack>, open: Boolean = true): List<MusicTrack> {
        val seen = context.getSharedPreferences("auralis.albums", Context.MODE_PRIVATE)
        val edit = seen.edit()
        val tagged = HashMap<Pair<String, String>, Boolean>()

        fun carries(track: MusicTrack): Boolean {
            val key = "${track.path}|${track.sizeBytes}|${track.dateAddedSeconds}"
            if (seen.contains(key)) return seen.getBoolean(key, false)
            // Without [open] only answers already kept are used: no song file is read.
            if (!open) return false
            val reader = MediaMetadataRetriever()
            val found = try {
                reader.setDataSource(context, track.uri)
                LyricsMatch.fold(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()) ==
                    LyricsMatch.fold(track.album)
            } catch (_: Exception) {
                false
            } finally {
                runCatching { reader.release() }
            }
            edit.putBoolean(key, found)
            return found
        }

        // Songs whose album is just the name of their folder, by folder.
        val doubtful = tracks.filter { LyricsMatch.fold(it.album) == LyricsMatch.fold(it.folderName) }
            .groupBy { it.folderPath to it.album }
        for ((key, songs) in doubtful) {
            // Names such as "Download" or "WhatsApp Audio" are never albums, whatever a tag says.
            tagged[key] = ArtRules.mayBeAlbum(key.second) && songs.take(LOOK_AT).any { carries(it) }
        }
        edit.apply()

        return tracks.map { t ->
            val real = tagged[t.folderPath to t.album] ?: ArtRules.mayBeAlbum(t.album)
            if (real) t else t.copy(album = UNKNOWN_ALBUM)
        }
    }
}
