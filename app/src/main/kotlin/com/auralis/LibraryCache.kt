package com.auralis

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The library as it was last on screen, kept in the app so the next opening only has to read one file: each song as
 * the phone lists it, plus the title and artist shown where those differ, so none of them is worked out again.
 */
internal object LibraryCache {
    private const val FILE = "library.bin"
    private const val VERSION = 2

    /**
     * [raw] is the phone's own list and [shown] the same songs as the screens had them; [shown] is null in a file from
     * an older version of the app, which kept only the first. [stamp] is the [MetaEngine.stamp] [shown] was made under.
     */
    class Saved(val raw: List<MusicTrack>, val shown: List<MusicTrack>?, val stamp: String)

    /** Null when nothing has been saved yet or the file cannot be read; the scan then fills the library as before. */
    fun load(context: Context): Saved? {
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val version = input.readInt()
                check(version == 1 || version == VERSION)
                val stamp = if (version == 1) "" else input.readUTF()
                val count = input.readInt()
                check(count in 0..200_000)
                val raw = ArrayList<MusicTrack>(count)
                val shown = if (version == 1) null else ArrayList<MusicTrack>(count)
                repeat(count) {
                    val id = input.readLong()
                    val track = MusicTrack(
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
                    raw.add(track)
                    shown?.add(if (input.readBoolean()) track.copy(title = input.readUTF(), artist = input.readUTF()) else track)
                }
                Saved(raw, shown, stamp)
            }
        }.getOrNull()
    }

    /** [shown] holds the songs of [raw] in the same order, as [MetaEngine.apply] returns them. */
    fun save(context: Context, raw: List<MusicTrack>, shown: List<MusicTrack>, stamp: String) {
        runCatching {
            check(shown.size == raw.size)
            val temp = File(context.filesDir, "$FILE.tmp")
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeInt(VERSION)
                out.writeUTF(stamp)
                out.writeInt(raw.size)
                for ((i, t) in raw.withIndex()) {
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
                    val seen = shown[i]
                    val patched = seen.title != t.title || seen.artist != t.artist
                    out.writeBoolean(patched)
                    if (patched) {
                        out.writeUTF(seen.title)
                        out.writeUTF(seen.artist)
                    }
                }
            }
            temp.renameTo(File(context.filesDir, FILE))
        }
    }
}
