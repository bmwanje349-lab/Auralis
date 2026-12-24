package com.auralis

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** The songs of the last scan, kept in the app so they are on screen at once the next time it opens. */
internal object LibraryCache {
    private const val FILE = "library.bin"
    private const val VERSION = 1

    /** Null when nothing has been saved yet or the file cannot be read; the scan then fills the library as before. */
    fun load(context: Context): List<MusicTrack>? {
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                check(input.readInt() == VERSION)
                val count = input.readInt()
                check(count in 0..200_000)
                List(count) {
                    val id = input.readLong()
                    MusicTrack(
                        id = id,
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                        title = input.readUTF(),
                        artist = input.readUTF(),
                        album = input.readUTF(),
                        albumId = input.readLong(),
                        durationMs = input.readLong(),
                        dateAddedSeconds = input.readLong(),
                        path = input.readUTF(),
                        genre = input.readUTF(),
                        trackNumber = input.readInt(),
                        year = input.readInt(),
                        sizeBytes = input.readLong(),
                        mime = input.readUTF()
                    )
                }
            }
        }.getOrNull()
    }

    fun save(context: Context, tracks: List<MusicTrack>) {
        runCatching {
            val temp = File(context.filesDir, "$FILE.tmp")
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeInt(VERSION)
                out.writeInt(tracks.size)
                for (t in tracks) {
                    out.writeLong(t.id)
                    out.writeUTF(t.title)
                    out.writeUTF(t.artist)
                    out.writeUTF(t.album)
                    out.writeLong(t.albumId)
                    out.writeLong(t.durationMs)
                    out.writeLong(t.dateAddedSeconds)
                    out.writeUTF(t.path)
                    out.writeUTF(t.genre)
                    out.writeInt(t.trackNumber)
                    out.writeInt(t.year)
                    out.writeLong(t.sizeBytes)
                    out.writeUTF(t.mime)
                }
            }
            temp.renameTo(File(context.filesDir, FILE))
        }
    }
}
