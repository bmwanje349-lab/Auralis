package com.auralis

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal class LyricLine(val timeMs: Long, val text: String)
internal class Lyrics(val lines: List<LyricLine>, val synced: Boolean)

/** Reading lyric text: LRC or plain words, whatever encoding the file was saved in. */
internal object LyricsText {
    const val TEXT_LIMIT = 200_000

    private val stamp = Regex("\\[(\\d{1,3}):([0-5]?\\d)(?:[.:](\\d{1,3}))?]")
    private val wordStamp = Regex("<\\d{1,3}:\\d{1,2}(?:\\.\\d{1,3})?>")
    private val infoTag = Regex("^\\[(ar|ti|al|au|by|re|ve|length|offset|tool|la|id|#)\\s*:.*]$", RegexOption.IGNORE_CASE)
    private val offsetTag = Regex("^\\s*\\[offset\\s*:\\s*([+-]?\\d{1,7})\\s*]", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    fun parse(raw: String): Lyrics? {
        val clean = raw.take(TEXT_LIMIT).replace("\uFEFF", "").replace("\u0000", "")
            .replace("\r\n", "\n").replace('\r', '\n')
        // The offset applies to the whole file, wherever the tag sits.
        val offset = offsetTag.find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val timed = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        for (row in clean.split('\n')) {
            val line = row.trim()
            if (infoTag.matches(line)) continue
            // Only stamps at the start of a line are times; "[3:00]" inside a sentence is just words.
            val times = ArrayList<Long>()
            var at = 0
            while (true) {
                val m = stamp.find(line, at) ?: break
                if (line.substring(at, m.range.first).isNotBlank()) break
                times.add(millis(m))
                at = m.range.last + 1
            }
            if (times.isEmpty()) {
                plain.add(LyricLine(-1L, line))
                continue
            }
            val words = wordStamp.replace(line.substring(at), "").replace(Regex("\\s{2,}"), " ").trim()
            for (time in times) timed.add(LyricLine((time - offset).coerceAtLeast(0L), words))
        }
        if (timed.size >= 2 && timed.any { it.text.isNotBlank() } && timed.map { it.timeMs }.distinct().size >= 2) {
            return Lyrics(timed.sortedBy { it.timeMs }, true)
        }
        val text = (plain + timed).dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }
        return if (text.any { it.text.isNotBlank() }) Lyrics(text.map { LyricLine(-1L, it.text) }, false) else null
    }

    private fun millis(m: MatchResult): Long {
        val fraction = m.groupValues[3]
        val ms = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').take(3).toLong()
        return m.groupValues[1].toLong() * 60_000L + m.groupValues[2].toLong() * 1000L + ms
    }

    /** Parsed lyrics written back as text that [parse] reads the same way. */
    fun format(lyrics: Lyrics): String = lyrics.lines.joinToString("\n") {
        if (!lyrics.synced) it.text
        else "[%02d:%02d.%03d]%s".format(java.util.Locale.US, it.timeMs / 60_000L, it.timeMs / 1000L % 60L, it.timeMs % 1000L, it.text)
    }

    /** The words of timed lyrics without their times. */
    fun withoutTimes(raw: String): String = parse(raw)?.lines?.joinToString("\n") { it.text }.orEmpty()

    /** UTF-8 or UTF-16 when the bytes say so, otherwise the Western Windows code page. */
    fun decode(bytes: ByteArray): String {
        fun starts(a: Int, b: Int) = bytes.size >= 2 && bytes[0] == a.toByte() && bytes[1] == b.toByte()
        if (starts(0xFF, 0xFE)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (starts(0xFE, 0xFF)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        val strict = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            strict.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }
}
