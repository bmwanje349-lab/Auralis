package com.auralis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class GameTest {
    /** A song of evenly spaced hits of mixed strength and pitch. */
    private fun evenly(count: Int, spacingMs: Int): BeatResult {
        val times = IntArray(count) { 1000 + it * spacingMs }
        val strength = ByteArray(count) { (40 + (it * 37) % 215).toByte() }
        val pitch = ByteArray(count) { ((it * 53) % 256).toByte() }
        return BeatResult(1000L + count * spacingMs + 5000L, 128f, times, strength, pitch, ByteArray(1200) { 200.toByte() })  // loud throughout
    }

    private fun minGap(level: Level): Int {
        var gap = Int.MAX_VALUE
        for (i in 1 until level.size) {
            val d = level.timeMs[i] - level.timeMs[i - 1]
            if (d > 0) gap = minOf(gap, d)
        }
        return gap
    }

    @Test
    fun harderLevelsHaveMoreTilesButStayPlayable() {
        val chart = GameChart("test", evenly(400, 120))
        val levels = (0..2).map { chart.level(it) }
        val minimum = intArrayOf(340, 215, 150)
        for ((i, level) in levels.withIndex()) {
            assertTrue("level $i has tiles", level.size > 20)
            assertTrue("level $i starts after the lead in", level.timeMs.first() >= 1500)
            for (k in 1 until level.size) assertTrue("level $i is in time order", level.timeMs[k] >= level.timeMs[k - 1])
            for (lane in level.lane) assertTrue("lane in range", lane in 0..3)
            assertTrue("level $i keeps ${minimum[i]} ms between tiles, got ${minGap(level)}", minGap(level) >= minimum[i])
        }
        assertTrue(levels[0].size < levels[1].size)
        assertTrue(levels[1].size < levels[2].size)
    }

    @Test
    fun levelsAreTheSameEveryTime() {
        val chart = GameChart("test", evenly(300, 130))
        val a = chart.level(LEVEL_HARD)
        val b = chart.level(LEVEL_HARD)
        assertArrayEquals(a.timeMs, b.timeMs)
        assertArrayEquals(a.lane, b.lane)
    }

    @Test
    fun noLaneIsRepeatedThreeTimesInARow() {
        val level = GameChart("test", evenly(300, 300)).level(LEVEL_NORMAL)
        var run = 1
        for (i in 1 until level.size) {
            if (level.timeMs[i] == level.timeMs[i - 1]) continue
            run = if (level.lane[i] == level.lane[i - 1]) run + 1 else 1
            assertTrue("three in a row at tile $i", run < 3)
        }
    }

    @Test
    fun onlyHarderLevelsGetTwoTileBeats() {
        val chart = GameChart("test", evenly(200, 500))
        fun pairs(level: Level) = (1 until level.size).count { level.timeMs[it] == level.timeMs[it - 1] }
        assertEquals(0, pairs(chart.level(LEVEL_EASY)))
        assertTrue(pairs(chart.level(LEVEL_HARD)) > 0)
        val hard = chart.level(LEVEL_HARD)
        for (i in 1 until hard.size) {
            if (hard.timeMs[i] == hard.timeMs[i - 1]) assertTrue("a pair sits in two lanes", hard.lane[i] != hard.lane[i - 1])
        }
    }

    /** A kick drum on every beat over a steady pad, with the real beat times alongside. */
    private fun kickTrack(bpm: Int, seconds: Int, rate: Int = 44100): Pair<FloatArray, List<Int>> {
        val out = FloatArray(seconds * rate)
        val truth = ArrayList<Int>()
        var t = 0.0
        while (t < seconds - 0.5) {
            val start = (t * rate).toInt()
            for (j in 0 until (0.18 * rate).toInt()) {
                if (start + j >= out.size) break
                val s = j.toDouble() / rate
                out[start + j] += (0.9 * sin(2 * PI * (140 * exp(-s * 18) + 45) * s) * exp(-s * 16)).toFloat()
            }
            truth.add((t * 1000).toInt())
            t += 60.0 / bpm
        }
        for (j in out.indices) {
            val s = j.toDouble() / rate
            out[j] += (0.12 * sin(2 * PI * 220 * s) + 0.08 * sin(2 * PI * 330 * s)).toFloat()
        }
        return out to truth
    }

    @Test
    fun analyzerFindsTheBeatsAndTheTempo() {
        val (audio, truth) = kickTrack(120, 40)
        val result = BeatAnalyzer.analyzeSamples(audio, 44100)
        assertNotNull(result)
        result!!
        assertTrue("tempo ${result.bpm}", abs(result.bpm - 120f) < 3f)
        val offsets = truth.mapNotNull { t -> result.onsetMs.minByOrNull { abs(it - t) }?.let { it - t } }
            .filter { abs(it) <= 40 }
        assertTrue("found ${offsets.size} of ${truth.size} beats", offsets.size >= truth.size * 9 / 10)
        val mean = offsets.average()
        assertTrue("tiles land on the sound, mean offset $mean ms", abs(mean) < 15.0)
    }

    @Test
    fun analyzerCoversTheWholeSongWithLoudness() {
        val (audio, _) = kickTrack(100, 30)
        val result = BeatAnalyzer.analyzeSamples(audio, 44100)!!
        assertTrue(abs(result.durationMs - 30_000L) < 200L)
        assertEquals(result.durationMs / BeatResult.ENV_STEP_MS + 1, result.envelope.size.toLong())
        assertTrue(result.envelope.any { (it.toInt() and 0xFF) > 200 })
    }

    @Test
    fun silenceMakesNoLevel() {
        val result = BeatAnalyzer.analyzeSamples(FloatArray(44100 * 30), 44100)
        assertTrue(result == null || result.onsetMs.size < 12)
    }

    @Test fun calmPassagesGetFewerTilesThanLoudOnes() {
        val onsets = IntArray(160) { 2000 + it * 250 }
        val envelope = ByteArray(860) { (if (it < 440) 50 else 220).toByte() }
        val result = BeatResult(43_000L, 120f, onsets, ByteArray(160) { 200.toByte() }, ByteArray(160) { (it * 37).toByte() }, envelope)
        val times = GameChart("calm", result).level(LEVEL_NORMAL).timeMs
        val calm = times.count { it in 3000 until 19000 }
        val loud = times.count { it in 25000 until 41000 }
        org.junit.Assert.assertTrue("calm=$calm loud=$loud", calm <= 18 && loud >= calm * 2)
    }

    @Test fun tilesStayOnTheBeatEvenWhenStrayHitsAreLouder() {
        // A beat every 490 ms (the tempo guess says 500), with a louder stray hit off the beat after every third.
        val hits = ArrayList<Pair<Int, Int>>()
        for (i in 0 until 160) {
            hits.add(1000 + i * 490 to 150)
            if (i % 3 == 0) hits.add(1185 + i * 490 to 220)
        }
        val result = BeatResult(85_000L, 120f, IntArray(hits.size) { hits[it].first },
            ByteArray(hits.size) { hits[it].second.toByte() }, ByteArray(hits.size) { (it * 37).toByte() },
            ByteArray(1700) { 200.toByte() })
        for (i in 0..2) {
            val times = GameChart("pulse", result).level(i).timeMs
            assertTrue("level $i has tiles", times.size > 20)
            for (t in times) assertEquals("level $i tile at $t is off the beat", 0, (t - 1000) % 490)
        }
    }

    @Test fun earlyTapsAnywhereOnScreenStillScore() {
        // Easy-level windows: perfect 60 ms, great 110 ms.
        assertEquals(0, tapGrade(0.0, 60, 110))
        assertEquals(0, tapGrade(60.0, 60, 110))
        assertEquals(0, tapGrade(-60.0, 60, 110))
        assertEquals(1, tapGrade(100.0, 60, 110))
        assertEquals(2, tapGrade(111.0, 60, 110))
        assertEquals(1, tapGrade(-900.0, 60, 110))
    }

    @Test fun coinsGrowWithStarsCleanHitsAndDifficulty() {
        assertEquals(50, coinReward(3, LEVEL_EASY, 100, 100))
        assertEquals(150, coinReward(3, LEVEL_HARD, 100, 100))
        assertEquals(60, coinReward(3, LEVEL_NORMAL, 0, 100))
        assertEquals(0, coinReward(0, LEVEL_NORMAL, 0, 0))
    }
}
