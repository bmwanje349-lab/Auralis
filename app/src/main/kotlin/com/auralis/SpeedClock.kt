package com.auralis

/**
 * Which part of the music each frame of the output holds. At normal speed one frame is one frame; at other speeds the
 * output has fewer or more, so the position of the song is read from here rather than from the output's own count.
 */
internal class SpeedClock {
    private val points = ArrayDeque<LongArray>().apply { add(longArrayOf(0L, 0L)) }

    /** After [output] frames have been handed out, the music has reached frame [source]. */
    @Synchronized fun add(output: Long, source: Long) {
        val last = points.last()
        if (output <= last[0]) return
        points.addLast(longArrayOf(output, maxOf(source, last[1])))
        // Far more than the output buffer ever holds.
        while (points.size > 512) points.removeFirst()
    }

    @Synchronized fun sourceAt(head: Long): Long {
        var after = points.last()
        if (head >= after[0]) return after[1] + (head - after[0])
        for (i in points.size - 2 downTo 0) {
            val before = points[i]
            if (head >= before[0]) return before[1] + (head - before[0]) * (after[1] - before[1]) / (after[0] - before[0])
            after = before
        }
        return after[1]
    }
}
