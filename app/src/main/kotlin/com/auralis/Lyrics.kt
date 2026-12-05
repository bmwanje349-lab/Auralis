package com.auralis

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.Executors

internal class LyricLine(val timeMs: Long, val text: String)
internal class Lyrics(val lines: List<LyricLine>, val synced: Boolean)

/** Lyrics the listener added, or the ones stored inside the song file. */
internal object LyricsStore {
    private const val HEAD_BYTES = 4 * 1024 * 1024
    private const val MOOV_LIMIT = 24 * 1024 * 1024L
    private const val TEXT_LIMIT = 200_000
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "Auralis-lyrics").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private fun file(context: Context, title: String, artist: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest("$artist\n$title".lowercase().toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, "lyrics").apply { mkdirs() }, "$name.lrc")
    }

    fun hasOwn(context: Context, title: String, artist: String) = file(context, title, artist).exists()

    fun save(context: Context, title: String, artist: String, text: String): Boolean = runCatching {
        val clean = text.take(TEXT_LIMIT).trim()
        if (parse(clean) == null) false else { file(context, title, artist).writeText(clean); true }
    }.getOrDefault(false)

    fun remove(context: Context, title: String, artist: String) {
        file(context, title, artist).delete()
    }

    fun load(context: Context, uri: Uri, title: String, artist: String, done: (Lyrics?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val result = runCatching {
                val own = file(app, title, artist)
                val text = if (own.exists()) own.readText() else embedded(app, uri)
                text?.let { parse(it) }
            }.getOrNull()
            main.post { done(result) }
        }
    }

    private val stamp = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val tag = Regex("^\\[[a-zA-Z#]+:.*]$")

    fun parse(raw: String): Lyrics? {
        val rows = raw.replace("﻿", "").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var offset = 0L
        val timed = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        for (row in rows) {
            val line = row.trim()
            if (line.startsWith("[offset:", true)) {
                offset = line.substringAfter(':').substringBefore(']').trim().toLongOrNull() ?: 0L
                continue
            }
            if (tag.matches(line)) continue
            val marks = stamp.findAll(line).toList()
            if (marks.isEmpty()) {
                plain.add(LyricLine(-1L, line))
                continue
            }
            val words = stamp.replace(line, "").replace(Regex("<\\d{1,3}:\\d{1,2}(?:\\.\\d{1,3})?>"), "").trim()
            for (m in marks) {
                val fraction = m.groupValues[3]
                val ms = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').take(3).toLong()
                val time = m.groupValues[1].toLong() * 60_000L + m.groupValues[2].toLong() * 1000L + ms
                timed.add(LyricLine((time - offset).coerceAtLeast(0L), words))
            }
        }
        if (timed.size >= 2) return Lyrics(timed.sortedBy { it.timeMs }, true)
        val text = (plain + timed).dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }
        return if (text.any { it.text.isNotBlank() }) Lyrics(text, false) else null
    }

    // Embedded tags -------------------------------------------------------

    private fun embedded(context: Context, uri: Uri): String? =
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { stream ->
                val channel = stream.channel
                val size = channel.size()
                val head = read(channel, 0L, minOf(size, HEAD_BYTES.toLong()).toInt())
                when {
                    matches(head, 0, "ID3") -> id3(head)
                    matches(head, 4, "ftyp") -> moov(channel, size)?.let { mp4(it) }
                    else -> vorbis(head)
                }
            }
        }

    private fun matches(bytes: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > bytes.size) return false
        for (i in text.indices) if (bytes[at + i] != text[i].code.toByte()) return false
        return true
    }

    private fun read(channel: FileChannel, position: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val buffer = ByteBuffer.allocate(length)
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n <= 0) break
            at += n
        }
        return buffer.array().copyOf(buffer.position())
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be(b: ByteArray, i: Int) =
        (u(b, i).toLong() shl 24) or (u(b, i + 1).toLong() shl 16) or (u(b, i + 2).toLong() shl 8) or u(b, i + 3).toLong()

    private fun id3(b: ByteArray): String? {
        if (b.size < 20) return null
        val version = u(b, 3)
        fun syncsafe(i: Int) = (u(b, i) shl 21) or (u(b, i + 1) shl 14) or (u(b, i + 2) shl 7) or u(b, i + 3)
        val end = minOf(b.size, 10 + syncsafe(6))
        var at = 10
        if (version >= 3 && u(b, 5) and 0x40 != 0) at += if (version == 4) syncsafe(10) else be(b, 10).toInt() + 4
        val idLength = if (version == 2) 3 else 4
        val headerLength = if (version == 2) 6 else 10
        while (at >= 10 && at + headerLength <= end) {
            if (u(b, at) == 0) break
            val size = when (version) {
                2 -> (u(b, at + 3) shl 16) or (u(b, at + 4) shl 8) or u(b, at + 5)
                4 -> syncsafe(at + 4)
                else -> be(b, at + 4).toInt()
            }
            val start = at + headerLength
            if (size <= 0 || start + size > end) break
            if (matches(b, at, if (idLength == 3) "ULT" else "USLT")) {
                val encoding = u(b, start)
                var p = start + 4
                val wide = encoding == 1 || encoding == 2
                // Skip the description, which ends with one or two zero bytes.
                if (wide) {
                    while (p + 1 < start + size && !(u(b, p) == 0 && u(b, p + 1) == 0)) p += 2
                    p += 2
                } else {
                    while (p < start + size && u(b, p) != 0) p++
                    p += 1
                }
                if (p >= start + size) return null
                val charset = when (encoding) {
                    1 -> Charsets.UTF_16
                    2 -> Charsets.UTF_16BE
                    3 -> Charsets.UTF_8
                    else -> Charsets.ISO_8859_1
                }
                return String(b, p, minOf(start + size - p, TEXT_LIMIT), charset).trimEnd('\u0000')
            }
            at = start + size
        }
        return null
    }

    /** FLAC and Ogg comments are "NAME=value" strings with a little-endian length in front. */
    private fun vorbis(b: ByteArray): String? {
        for (name in arrayOf("SYNCEDLYRICS=", "LYRICS=", "UNSYNCEDLYRICS=", "UNSYNCED LYRICS=")) {
            var i = 4
            while (i + name.length < b.size) {
                var j = 0
                while (j < name.length && (b[i + j].toInt() and 0xFF).toChar().uppercaseChar() == name[j]) j++
                if (j == name.length) {
                    val length = u(b, i - 4) or (u(b, i - 3) shl 8) or (u(b, i - 2) shl 16) or (u(b, i - 1) shl 24)
                    if (length > name.length && length <= TEXT_LIMIT && i + length <= b.size) {
                        return String(b, i + name.length, length - name.length, Charsets.UTF_8)
                    }
                }
                i++
            }
        }
        return null
    }

    private fun moov(channel: FileChannel, size: Long): ByteArray? {
        var at = 0L
        while (at + 8 <= size) {
            val h = read(channel, at, 16)
            if (h.size < 8) return null
            var box = be(h, 0)
            if (box == 1L && h.size >= 16) box = (be(h, 8) shl 32) or be(h, 12) else if (box == 0L) box = size - at
            if (box < 8 || at + box > size) return null
            if (matches(h, 4, "moov")) return if (box > MOOV_LIMIT) null else read(channel, at, box.toInt())
            at += box
        }
        return null
    }

    private fun mp4(b: ByteArray): String? {
        var i = 0
        while (i + 24 < b.size) {
            if (u(b, i) == 0xA9 && matches(b, i + 1, "lyr") && matches(b, i + 8, "data")) {
                val length = be(b, i + 4).toInt() - 16
                if (length > 0 && length <= TEXT_LIMIT && i + 20 + length <= b.size) return String(b, i + 20, length, Charsets.UTF_8)
            }
            i++
        }
        return null
    }
}
