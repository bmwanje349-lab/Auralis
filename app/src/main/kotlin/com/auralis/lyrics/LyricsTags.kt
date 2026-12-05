package com.auralis

/** Random access to a song file, so only the parts that hold tags are read. */
internal interface ByteSource {
    val size: Long
    /** Up to [length] bytes from [position]; shorter at the end of the file. */
    fun read(position: Long, length: Int): ByteArray
}

internal class ArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()
    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position >= bytes.size || length <= 0) return ByteArray(0)
        val from = position.toInt()
        return bytes.copyOfRange(from, minOf(bytes.size.toLong(), from.toLong() + length).toInt())
    }
}

/**
 * Lyrics stored inside a song: ID3 (MP3, and WAV or AIFF that carry it), FLAC and Ogg comments,
 * MP4/M4A, APE tags and WMA. Every size read from the file is checked before it is used.
 */
internal object LyricsTags {
    private const val BLOCK_LIMIT = 16 * 1024 * 1024
    private const val MOOV_LIMIT = 24 * 1024 * 1024
    private const val TEXT_BYTES = LyricsText.TEXT_LIMIT * 2
    private const val STEPS = 4096

    fun read(source: ByteSource): String? {
        val head = source.read(0L, 16)
        if (head.size < 12) return null
        val found = safely {
            when {
                matches(head, 0, "ID3") -> id3(source, 0L) ?: afterId3(source, head)
                matches(head, 0, "fLaC") -> flac(source, 0L)
                matches(head, 0, "OggS") -> ogg(source)
                matches(head, 4, "ftyp") -> mp4(source)
                matches(head, 0, "RIFF") -> chunks(source, littleEndian = true)
                matches(head, 0, "FORM") -> chunks(source, littleEndian = false)
                matches(head, 0, ASF_HEADER) -> asf(source)
                else -> null
            }
        }
        // APE tags sit at the end and can be on MP3, APE, WavPack and Musepack files.
        return (found ?: safely { ape(source) })?.trim('\u0000', ' ', '\n', '\r')?.takeIf { it.isNotBlank() }
            ?.take(LyricsText.TEXT_LIMIT)
    }

    private inline fun safely(block: () -> String?): String? = try {
        block()
    } catch (_: RuntimeException) {
        null
    }

    // Bytes ---------------------------------------------------------------------

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be32(b: ByteArray, i: Int) =
        (u(b, i).toLong() shl 24) or (u(b, i + 1).toLong() shl 16) or (u(b, i + 2).toLong() shl 8) or u(b, i + 3).toLong()
    private fun le16(b: ByteArray, i: Int) = u(b, i) or (u(b, i + 1) shl 8)
    private fun le32(b: ByteArray, i: Int) = le16(b, i).toLong() or (le16(b, i + 2).toLong() shl 16)
    private fun le64(b: ByteArray, i: Int) = le32(b, i) or (le32(b, i + 4) shl 32)

    private fun matches(b: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > b.size) return false
        for (i in text.indices) if (b[at + i] != text[i].code.toByte()) return false
        return true
    }

    private fun exactly(source: ByteSource, at: Long, length: Int): ByteArray? {
        if (at < 0 || length < 0 || at + length > source.size) return null
        return source.read(at, length).takeIf { it.size == length }
    }

    // ID3v2 ----------------------------------------------------------------------

    private fun syncsafe(b: ByteArray, i: Int) =
        ((u(b, i) and 0x7F) shl 21) or ((u(b, i + 1) and 0x7F) shl 14) or ((u(b, i + 2) and 0x7F) shl 7) or (u(b, i + 3) and 0x7F)

    private fun resynchronise(b: ByteArray): ByteArray {
        val out = ByteArray(b.size)
        var n = 0
        var i = 0
        while (i < b.size) {
            out[n++] = b[i]
            if (u(b, i) == 0xFF && i + 1 < b.size && b[i + 1] == 0.toByte()) i++
            i++
        }
        return out.copyOf(n)
    }

    private fun id3(source: ByteSource, base: Long): String? {
        val header = exactly(source, base, 10) ?: return null
        if (!matches(header, 0, "ID3")) return null
        val version = u(header, 3)
        if (version !in 2..4) return null
        val flags = u(header, 5)
        var length = syncsafe(header, 6).toLong()
        length = minOf(length, source.size - base - 10)
        // Before 2.4, unsynchronisation covers the whole tag, so it has to be undone first.
        if (version < 4 && flags and 0x80 != 0) {
            val body = source.read(base + 10, minOf(length, BLOCK_LIMIT.toLong()).toInt())
            return frames(ArraySource(resynchronise(body)), version, flags, 0L)
        }
        return frames(source, version, flags, base + 10, base + 10 + length)
    }

    private fun frames(source: ByteSource, version: Int, flags: Int, from: Long, to: Long = source.size): String? {
        var at = from
        if (version >= 3 && flags and 0x40 != 0) {
            val extended = exactly(source, at, 4) ?: return null
            at += if (version == 4) syncsafe(extended, 0).toLong() else be32(extended, 0) + 4
        }
        val idLength = if (version == 2) 3 else 4
        val headerLength = if (version == 2) 6 else 10
        var plain: String? = null
        var timed: String? = null
        var custom: String? = null
        var steps = 0
        while (at + headerLength <= to && steps++ < STEPS) {
            val h = exactly(source, at, headerLength) ?: break
            if (h[0] == 0.toByte()) break
            val id = String(h, 0, idLength, Charsets.ISO_8859_1)
            val size: Long = when (version) {
                2 -> ((u(h, 3) shl 16) or (u(h, 4) shl 8) or u(h, 5)).toLong()
                // Some taggers write plain sizes into 2.4 tags.
                4 -> if ((4..7).all { u(h, it) < 0x80 }) syncsafe(h, 4).toLong() else be32(h, 4)
                else -> be32(h, 4)
            }
            val start = at + headerLength
            if (size <= 0 || start + size > to) break
            at = start + size
            if (id !in WANTED || size > TEXT_BYTES) continue
            var body = exactly(source, start, size.toInt()) ?: continue
            if (version == 4) {
                val format = u(h, 9)
                if (format and 0x0C != 0) continue // compressed or encrypted
                if (format and 0x01 != 0 && body.size > 4) body = body.copyOfRange(4, body.size)
                if (format and 0x02 != 0 || flags and 0x80 != 0) body = resynchronise(body)
            } else if (version == 3 && u(h, 9) and 0xC0 != 0) continue
            when (id) {
                "USLT", "ULT" -> if (plain == null) plain = unsynced(body)
                "SYLT", "SLT" -> if (timed == null) timed = synchronised(body)
                else -> if (custom == null) custom = userText(body)
            }
        }
        // Timed words are worth more than plain ones.
        val isTimed = { s: String? -> s != null && LyricsText.parse(s)?.synced == true }
        return when {
            isTimed(plain) -> plain
            timed != null -> timed
            isTimed(custom) -> custom
            else -> plain?.takeIf { it.isNotBlank() } ?: custom
        }
    }

    private val WANTED = setOf("USLT", "ULT", "SYLT", "SLT", "TXXX", "TXX")

    private fun charset(encoding: Int) = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun wide(encoding: Int) = encoding == 1 || encoding == 2

    /** The index of the zero that ends a string starting at [from], or the end of the data. */
    private fun terminator(b: ByteArray, from: Int, encoding: Int): Int {
        var i = from
        if (wide(encoding)) {
            while (i + 1 < b.size) {
                if (b[i] == 0.toByte() && b[i + 1] == 0.toByte()) return i
                i += 2
            }
        } else {
            while (i < b.size) {
                if (b[i] == 0.toByte()) return i
                i++
            }
        }
        return b.size
    }

    private fun after(end: Int, encoding: Int) = end + if (wide(encoding)) 2 else 1

    private fun text(b: ByteArray, from: Int, to: Int, encoding: Int): String =
        if (to <= from || from >= b.size) "" else String(b, from, minOf(to, b.size) - from, charset(encoding)).removePrefix("\uFEFF")

    private fun unsynced(b: ByteArray): String? {
        if (b.size < 5) return null
        val encoding = u(b, 0)
        val body = after(terminator(b, 4, encoding), encoding)
        return text(b, body, b.size, encoding).trimEnd('\u0000').takeIf { it.isNotBlank() }
    }

    private fun userText(b: ByteArray): String? {
        if (b.size < 3) return null
        val encoding = u(b, 0)
        val end = terminator(b, 1, encoding)
        val name = text(b, 1, end, encoding).uppercase().replace(" ", "")
        if (name !in LYRIC_NAMES) return null
        return text(b, after(end, encoding), b.size, encoding).trimEnd('\u0000').takeIf { it.isNotBlank() }
    }

    private val LYRIC_NAMES = setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "USLT", "WM/LYRICS", "LYRIC")

    /** SYLT with times in milliseconds, turned into ordinary LRC lines. */
    private fun synchronised(b: ByteArray): String? {
        if (b.size < 8) return null
        val encoding = u(b, 0)
        if (u(b, 4) != 2) return null // MPEG frame times cannot be converted reliably
        var at = after(terminator(b, 6, encoding), encoding)
        val parts = ArrayList<Pair<Long, String>>()
        while (at < b.size && parts.size < STEPS) {
            val end = terminator(b, at, encoding)
            val words = text(b, at, end, encoding)
            val stampAt = after(end, encoding)
            if (stampAt + 4 > b.size) break
            parts.add(be32(b, stampAt) to words)
            at = stampAt + 4
        }
        if (parts.isEmpty()) return null
        // Word-by-word frames mark each new line with a newline in front of its first word.
        val lineMarked = parts.drop(1).count { it.second.startsWith("\n") } > 0
        val lines = ArrayList<Pair<Long, StringBuilder>>()
        for ((time, words) in parts) {
            if (lines.isEmpty() || !lineMarked || words.startsWith("\n")) lines.add(time to StringBuilder(words.trimStart('\n')))
            else lines.last().second.append(words)
        }
        return lines.joinToString("\n") { (time, words) ->
            "[%02d:%02d.%03d]%s".format(java.util.Locale.US, time / 60_000, time / 1000 % 60, time % 1000,
                words.toString().replace('\n', ' ').trim())
        }
    }

    /** A FLAC stream can hide behind an ID3 tag. */
    private fun afterId3(source: ByteSource, head: ByteArray): String? {
        val next = 10L + syncsafe(head, 6) + if (u(head, 5) and 0x10 != 0) 10 else 0
        val magic = exactly(source, next, 4) ?: return null
        return if (matches(magic, 0, "fLaC")) flac(source, next) else null
    }

    /** WAV ("id3 " chunk, little-endian sizes) and AIFF ("ID3 " chunk, big-endian sizes). */
    private fun chunks(source: ByteSource, littleEndian: Boolean): String? {
        var at = 12L
        var steps = 0
        while (at + 8 <= source.size && steps++ < STEPS) {
            val h = exactly(source, at, 8) ?: return null
            val size = if (littleEndian) le32(h, 4) else be32(h, 4)
            if (size < 0) return null
            if (String(h, 0, 4, Charsets.ISO_8859_1).equals("id3 ", ignoreCase = true)) return id3(source, at + 8)
            at += 8 + size + (size and 1)
        }
        return null
    }

    // Vorbis comments -------------------------------------------------------------

    private fun flac(source: ByteSource, base: Long): String? {
        var at = base + 4
        var steps = 0
        while (steps++ < STEPS) {
            val h = exactly(source, at, 4) ?: return null
            val length = (u(h, 1) shl 16) or (u(h, 2) shl 8) or u(h, 3)
            if (u(h, 0) and 0x7F == 4) return comments(source.read(at + 4, length), 0)
            if (u(h, 0) and 0x80 != 0) return null
            at += 4 + length
        }
        return null
    }

    /** Puts the pages of the first stream back together until the comment packet is complete. */
    private fun ogg(source: ByteSource): String? {
        var at = 0L
        var serial = -1L
        var packet = java.io.ByteArrayOutputStream()
        var packets = 0
        var steps = 0
        while (steps++ < STEPS * 4) {
            val h = exactly(source, at, 27) ?: return null
            if (!matches(h, 0, "OggS")) return null
            val count = u(h, 26)
            val table = exactly(source, at + 27, count) ?: return null
            val total = table.sumOf { it.toInt() and 0xFF }
            val mine = le32(h, 14)
            if (serial < 0) serial = mine
            if (mine == serial) {
                val data = source.read(at + 27 + count, total)
                var p = 0
                for (entry in table) {
                    val n = entry.toInt() and 0xFF
                    if (p + n > data.size) return null
                    packet.write(data, p, n)
                    p += n
                    if (packet.size() > BLOCK_LIMIT) return null
                    if (n < 255) {
                        val bytes = packet.toByteArray()
                        if (matches(bytes, 0, "\u0003vorbis")) return comments(bytes, 7)
                        if (matches(bytes, 0, "OpusTags")) return comments(bytes, 8)
                        if (++packets > 8) return null
                        packet = java.io.ByteArrayOutputStream()
                    }
                }
            }
            at += 27L + count + total
        }
        return null
    }

    private fun comments(b: ByteArray, from: Int): String? {
        var at = from
        if (at + 4 > b.size) return null
        val vendor = le32(b, at)
        if (vendor > b.size - at - 8) return null
        at += 4 + vendor.toInt()
        val count = le32(b, at)
        at += 4
        val found = HashMap<String, String>()
        var i = 0L
        while (i++ < count && i < STEPS && at + 4 <= b.size) {
            val length = le32(b, at)
            at += 4
            if (length > b.size - at) break
            if (length in 1..TEXT_BYTES.toLong()) {
                val entry = String(b, at, length.toInt(), Charsets.UTF_8)
                val name = entry.substringBefore('=', "").uppercase().replace(" ", "")
                if (name in LYRIC_NAMES) found[name] = entry.substringAfter('=')
            }
            at += length.toInt()
        }
        return best(found.values)
    }

    private fun best(values: Collection<String>): String? {
        val usable = values.filter { it.isNotBlank() }
        return usable.firstOrNull { LyricsText.parse(it)?.synced == true } ?: usable.firstOrNull()
    }

    // MP4 -------------------------------------------------------------------------

    private fun mp4(source: ByteSource): String? {
        var at = 0L
        var steps = 0
        while (at + 8 <= source.size && steps++ < STEPS) {
            val h = source.read(at, 16)
            if (h.size < 8) return null
            var box = be32(h, 0)
            if (box == 1L && h.size >= 16) box = (be32(h, 8) shl 32) or be32(h, 12) else if (box == 0L) box = source.size - at
            if (box < 8 || box > source.size - at) return null
            if (matches(h, 4, "moov")) return if (box > MOOV_LIMIT) null else words(source.read(at, box.toInt()))
            at += box
        }
        return null
    }

    private fun words(b: ByteArray): String? {
        fun data(at: Int): String? {
            if (at < 4 || !matches(b, at, "data")) return null
            val length = be32(b, at - 4) - 16
            if (length <= 0 || length > TEXT_BYTES || at + 12 + length > b.size) return null
            return String(b, at + 12, length.toInt(), Charsets.UTF_8)
        }
        var i = 0
        while (i + 24 < b.size) {
            if (u(b, i) == 0xA9 && matches(b, i + 1, "lyr")) data(i + 8)?.let { return it }
            // Free-form "----" items: a "name" box holding LYRICS, then the data box.
            if (matches(b, i, "name")) {
                val length = be32(b, i - 4.coerceAtMost(i)) - 12
                if (i >= 4 && length in 1..32 && i + 8 + length <= b.size) {
                    val name = String(b, i + 8, length.toInt(), Charsets.UTF_8).uppercase().replace(" ", "")
                    if (name in LYRIC_NAMES) data(i + 8 + length.toInt() + 4)?.let { return it }
                }
            }
            i++
        }
        return null
    }

    // APE -------------------------------------------------------------------------

    private fun ape(source: ByteSource): String? {
        for (trailer in longArrayOf(0L, 128L)) { // an ID3v1 tag may follow the APE tag
            val at = source.size - 32 - trailer
            val footer = exactly(source, at, 32) ?: continue
            if (!matches(footer, 0, "APETAGEX")) continue
            val length = le32(footer, 12)
            val count = le32(footer, 16)
            if (length < 32 || length > BLOCK_LIMIT || length - 32 > at) return null
            val b = exactly(source, at - (length - 32), (length - 32).toInt()) ?: return null
            var p = 0
            var i = 0L
            val found = ArrayList<String>()
            while (i++ < count && i < STEPS && p + 9 <= b.size) {
                val size = le32(b, p)
                val flags = le32(b, p + 4)
                var end = p + 8
                while (end < b.size && b[end] != 0.toByte()) end++
                if (end >= b.size || size > b.size - end - 1) break
                val name = String(b, p + 8, end - p - 8, Charsets.ISO_8859_1).uppercase().replace(" ", "")
                if (name in LYRIC_NAMES && flags and 0x6 == 0L && size <= TEXT_BYTES) {
                    found.add(String(b, end + 1, size.toInt(), Charsets.UTF_8))
                }
                p = end + 1 + size.toInt()
            }
            return best(found)
        }
        return null
    }

    // WMA / ASF ---------------------------------------------------------------------

    private fun guid(hex: String) = String(CharArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toChar() })

    private val ASF_HEADER = guid("3026b2758e66cf11a6d900aa0062ce6c")
    private val ASF_EXTENDED = guid("40a4d0d207e3d21197f000a0c95ea850")
    private val ASF_EXTENSION = guid("b503bf5f2ea9cf118ee300c00c205365")
    private val ASF_LIBRARY = guid("941c23449894d149a1411d134e457054")

    private fun utf16(b: ByteArray, at: Int, length: Int) = String(b, at, length, Charsets.UTF_16LE).trimEnd('\u0000')

    private fun asf(source: ByteSource): String? {
        val h = exactly(source, 0L, 30) ?: return null
        val length = le64(h, 16)
        if (length < 30) return null
        val b = source.read(0L, minOf(length, BLOCK_LIMIT.toLong(), source.size).toInt())
        return asfObjects(b, 30, b.size, 0)
    }

    private fun asfObjects(b: ByteArray, from: Int, to: Int, depth: Int): String? {
        var at = from
        var steps = 0
        while (at + 24 <= to && steps++ < STEPS) {
            val size = le64(b, at + 16)
            if (size < 24 || size > to - at) return null
            val end = at + size.toInt()
            val found = when {
                matches(b, at, ASF_EXTENDED) -> asfExtended(b, at + 24, end)
                matches(b, at, ASF_LIBRARY) -> asfLibrary(b, at + 24, end)
                matches(b, at, ASF_EXTENSION) && depth == 0 && at + 46 <= end -> asfObjects(b, at + 46, end, 1)
                else -> null
            }
            if (found != null) return found
            at = end
        }
        return null
    }

    private fun asfExtended(b: ByteArray, from: Int, to: Int): String? {
        if (from + 2 > to) return null
        var at = from + 2
        repeat(le16(b, from)) {
            if (at + 2 > to) return null
            val nameLength = le16(b, at)
            if (at + 2 + nameLength + 4 > to) return null
            val name = utf16(b, at + 2, nameLength)
            val type = le16(b, at + 2 + nameLength)
            val length = le16(b, at + 4 + nameLength)
            val value = at + 6 + nameLength
            if (value + length > to) return null
            if (type == 0 && name.uppercase() == "WM/LYRICS") return utf16(b, value, length).takeIf { it.isNotBlank() }
            at = value + length
        }
        return null
    }

    private fun asfLibrary(b: ByteArray, from: Int, to: Int): String? {
        if (from + 2 > to) return null
        var at = from + 2
        repeat(le16(b, from)) {
            if (at + 12 > to) return null
            val nameLength = le16(b, at + 4)
            val type = le16(b, at + 6)
            val length = le32(b, at + 8)
            val value = at + 12 + nameLength
            if (value > to || length > to - value) return null
            if (type == 0 && utf16(b, at + 12, nameLength).uppercase() == "WM/LYRICS") {
                return utf16(b, value, length.toInt()).takeIf { it.isNotBlank() }
            }
            at = value + length.toInt()
        }
        return null
    }
}
