package com.auralis

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** A song file read through a seekable channel, so only the parts that hold tags are touched. */
internal class ChannelSource(private val channel: FileChannel) : ByteSource {
    override val size: Long = channel.size()

    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || length <= 0 || position >= size) return ByteArray(0)
        val buffer = ByteBuffer.allocate(minOf(length.toLong(), size - position).toInt())
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n <= 0) break
            at += n
        }
        return buffer.array().copyOf(buffer.position())
    }
}

/**
 * Reaches the lyric files and tags that belong to a song. Android limits what an app may see, so the
 * lyric files are looked for in three ways, each tried only when the one before found nothing:
 * the song's own folder, the media index, and folders the listener allowed in Settings.
 */
internal object LyricsFiles {
    private const val FILE_LIMIT = 400_000
    private const val PER_SOURCE = 3

    private class Found(val name: String, val read: () -> String?)

    fun embedded(context: Context, uri: Uri): String? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { stream -> LyricsTags.read(ChannelSource(stream.channel)) }
        }
    } catch (_: Exception) {
        null
    }

    /** The file path of a song, or "" when it has none (a document opened from another app). */
    fun pathOf(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.path.orEmpty()
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                val column = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (column >= 0 && c.moveToFirst()) c.getString(column).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment.orEmpty()
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && c.moveToFirst()) c.getString(column).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    /** Lyric file texts in order of preference. Files are only read as far as the caller keeps asking. */
    fun sidecars(context: Context, path: String, audioName: String, track: TrackInfo, trees: List<String>): Sequence<Pair<String, String>> =
        sequence {
            if (path.isBlank() || audioName.isBlank()) return@sequence
            var any = false
            for (found in folderFiles(path, audioName, track)) {
                val text = found.read() ?: continue
                any = true
                yield(Pair(found.name, text))
            }
            if (!any) for (found in indexedFiles(context, path, audioName, track)) {
                val text = found.read() ?: continue
                any = true
                yield(Pair(found.name, text))
            }
            if (!any) for (found in grantedFiles(context, path, audioName, track, trees)) {
                val text = found.read() ?: continue
                yield(Pair(found.name, text))
            }
        }

    private fun folderFiles(path: String, audioName: String, track: TrackInfo): List<Found> {
        val folder = File(path).parentFile ?: return emptyList()
        val names = try {
            folder.list()?.toList()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return SidecarNames.rank(audioName, track.title, track.artist, names).take(PER_SOURCE).map { name ->
            Found(name) {
                try {
                    File(folder, name).inputStream().use { read(it) }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private fun likeEscape(text: String) = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** The media index lists lyric files where Android allows it (older versions, or with full file access). */
    private fun indexedFiles(context: Context, path: String, audioName: String, track: TrackInfo): List<Found> = try {
        val folder = path.substringBeforeLast('/', "")
        if (folder.isEmpty()) emptyList() else {
            val collection = MediaStore.Files.getContentUri("external")
            val data = MediaStore.Files.FileColumns.DATA
            val display = MediaStore.Files.FileColumns.DISPLAY_NAME
            val endings = SidecarNames.extensions.joinToString(" OR ") { "$display LIKE '%.$it'" }
            val ids = HashMap<String, Long>()
            context.contentResolver.query(
                collection, arrayOf(MediaStore.Files.FileColumns._ID, display, data),
                "$data LIKE ? ESCAPE '\\' AND ($endings)", arrayOf(likeEscape(folder) + "/%"), null
            )?.use { c ->
                while (c.moveToNext() && ids.size < 500) {
                    val name = c.getString(1) ?: continue
                    val full = c.getString(2) ?: continue
                    if (full.substringBeforeLast('/') == folder) ids[name] = c.getLong(0)
                }
            }
            SidecarNames.rank(audioName, track.title, track.artist, ids.keys.toList()).take(PER_SOURCE).map { name ->
                val uri = ContentUris.withAppendedId(collection, ids.getValue(name))
                Found(name) { openText(context, uri) }
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** Folders the listener allowed in Settings, read through Android's document provider. */
    private fun grantedFiles(context: Context, path: String, audioName: String, track: TrackInfo, trees: List<String>): List<Found> {
        val place = StoragePath.locate(path) ?: return emptyList()
        for (tree in trees) {
            try {
                val treeUri = Uri.parse(tree)
                if (!StoragePath.treeContains(DocumentsContract.getTreeDocumentId(treeUri), place.documentId)) continue
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, place.documentId)
                val ids = HashMap<String, String>()
                context.contentResolver.query(
                    children,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext() && ids.size < 1000) {
                        val name = c.getString(1) ?: continue
                        ids[name] = c.getString(0)
                    }
                }
                val ranked = SidecarNames.rank(audioName, track.title, track.artist, ids.keys.toList()).take(PER_SOURCE)
                if (ranked.isEmpty()) continue
                return ranked.map { name ->
                    val document = DocumentsContract.buildDocumentUriUsingTree(treeUri, ids.getValue(name))
                    Found(name) { openText(context, document) }
                }
            } catch (_: Exception) {
                // A folder whose permission was taken back, or that no longer exists, is simply skipped.
            }
        }
        return emptyList()
    }

    private fun openText(context: Context, uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { read(it) }
    } catch (_: Exception) {
        null
    }

    /** A file bigger than any real lyric is not read at all. */
    private fun read(stream: InputStream): String? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() <= FILE_LIMIT) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        if (out.size() > FILE_LIMIT) return null
        return LyricsText.decode(out.toByteArray())
    }
}
