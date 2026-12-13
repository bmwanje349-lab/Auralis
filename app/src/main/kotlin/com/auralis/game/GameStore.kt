package com.auralis

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.TreeSet
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

internal const val LEVEL_EASY = 0
internal const val LEVEL_NORMAL = 1
internal const val LEVEL_HARD = 2
internal val LEVEL_NAMES = arrayOf("Easy", "Normal", "Hard")

/** The tiles of one song at one difficulty, in the order they arrive. */
internal class Level(
    val level: Int,
    val timeMs: IntArray,
    val lane: ByteArray,
    val durationMs: Long,
    val bpm: Float,
    val envelope: ByteArray
) {
    val size: Int get() = timeMs.size
}

private const val GRID_MS = 10
/** How far a hit may be from the pulse and still count as on the beat. */
private const val ON_BEAT_MS = 55
/** How strongly the pulse holds its tempo against hits that do not fit it. */
private const val TIGHTNESS = 80f

/**
 * The song's beats in ms: the steady pulse, at about [BeatResult.bpm], that passes through the most and strongest hits
 * (D. Ellis, "Beat tracking by dynamic programming"). It can bend a little, so it stays with a band whose tempo
 * drifts, and it carries on through bars with no hit.
 */
internal fun beatTimes(r: BeatResult): IntArray {
    if (r.onsetMs.isEmpty()) return IntArray(0)
    val n = r.onsetMs.last() / GRID_MS + 4
    val usual = r.strength.map { it.toInt() and 0xFF }.sorted()[r.strength.size / 2].coerceAtLeast(1).toFloat()
    val hits = FloatArray(n)
    for (i in r.onsetMs.indices) {
        val at = (r.onsetMs[i] + GRID_MS / 2) / GRID_MS
        val power = ((r.strength[i].toInt() and 0xFF) / usual).coerceAtMost(3f)
        // Spread each hit a little, so a beat a few ms to either side still finds it.
        for (k in -2..2) if (at + k in 0 until n) hits[at + k] = maxOf(hits[at + k], power * (1f - 0.3f * abs(k)))
    }
    val period = 60_000f / r.bpm.coerceIn(60f, 200f) / GRID_MS
    val near = (period / 2f).toInt()
    val far = (period * 2f).toInt()
    val penalty = FloatArray(far + 1) {
        if (it < near) 0f else ln(it / period).let { off -> TIGHTNESS * off * off }
    }
    val score = FloatArray(n)
    val from = IntArray(n) { -1 }
    for (i in 0 until n) {
        var best = 0f
        for (gap in near..minOf(far, i)) {
            val value = score[i - gap] - penalty[gap]
            if (value > best) { best = value; from[i] = i - gap }
        }
        score[i] = hits[i] + best
    }
    var at = n - 1
    for (i in maxOf(0, n - far) until n) if (score[i] > score[at]) at = i
    val beats = ArrayList<Int>()
    while (at >= 0) {
        beats.add(at * GRID_MS)
        at = from[at]
    }
    beats.reverse()
    return beats.toIntArray()
}

/**
 * How well a hit at [t] sits on the pulse: 2 on a beat, 1.4 half way between two, 1 on a quarter (only when
 * [quarters] are wanted), and 0 when it is off the beat.
 */
internal fun beatWeight(beats: IntArray, t: Int, quarters: Boolean): Float {
    if (beats.size < 2) return 1f
    var i = beats.binarySearch(t)
    if (i < 0) i = -i - 2
    i = i.coerceIn(0, beats.size - 2)
    val start = beats[i]
    val length = (beats[i + 1] - start).toFloat()
    fun off(parts: Int): Pair<Int, Float> {
        val step = Math.round((t - start) * parts / length)
        return step to abs(t - start - step * length / parts)
    }
    val (half, fromHalf) = off(2)
    if (fromHalf <= ON_BEAT_MS) return if (half % 2 == 0) 2f else 1.4f
    return if (quarters && off(4).second <= ON_BEAT_MS) 1f else 0f
}

/** A finished analysis kept on the phone, and the way it is turned into tiles. */
internal class GameChart(val key: String, val result: BeatResult) {
    private val beats by lazy { beatTimes(result) }

    /**
     * Picks the strongest hits on the beat that fit the difficulty and gives each one a lane. Low sounds go to the left
     * lanes and high sounds to the right ones, so the tiles move up and down with the melody. A tile keeps the time of
     * its own hit, so it lands on the sound; hits off the beat make no tile.
     */
    fun level(level: Int): Level {
        val gap = intArrayOf(340, 215, 150)[level]
        val perSecond = intArrayOf(2, 3, 4)[level]
        val chordShare = floatArrayOf(0f, 0.05f, 0.11f)[level]
        val r = result
        val first = 1500
        val last = (r.durationMs - 900).toInt()
        // Hit strength is measured against its neighbours, so a soft intro looks as busy as a chorus. How loud the
        // passage is decides how many tiles it gets: about one every two beats when calm, the full rate when loud.
        val energy = energyOf(r)
        val calmGap = maxOf(gap * 2, (120_000f / r.bpm.coerceAtLeast(60f)).toInt())
        fun energyAt(t: Int) = energy[(t / BeatResult.ENV_STEP_MS).coerceIn(0, energy.lastIndex)]
        fun gapAt(t: Int) = (calmGap + (gap - calmGap) * energyAt(t)).toInt()
        val onBeat = FloatArray(r.onsetMs.size) { beatWeight(beats, r.onsetMs[it], level == LEVEL_HARD) }
        val order = r.onsetMs.indices.filter { r.onsetMs[it] in first..last && onBeat[it] > 0f }
            .sortedByDescending { (r.strength[it].toInt() and 0xFF) * (0.3f + energyAt(r.onsetMs[it])) * onBeat[it] }
        val chosen = TreeSet<Int>()
        val indexAt = HashMap<Int, Int>()
        for (i in order) {
            val t = r.onsetMs[i]
            val before = chosen.floor(t)
            val after = chosen.ceiling(t)
            if (before != null && t - before < maxOf(gapAt(t), gapAt(before))) continue
            if (after != null && after - t < maxOf(gapAt(t), gapAt(after))) continue
            // About [perSecond] tiles in any second, counting the surroundings.
            if (chosen.subSet(t - 1000, true, t + 1000, true).size >= perSecond * 2) continue
            chosen.add(t)
            indexAt[t] = i
        }
        val times = ArrayList<Int>()
        val lanes = ArrayList<Byte>()
        val random = Random(key.hashCode() * 31 + level)
        val strongCut = if (chordShare > 0f) {
            val strengths = indexAt.values.map { r.strength[it].toInt() and 0xFF }.sorted()
            if (strengths.isEmpty()) 256 else strengths[((strengths.size - 1) * (1f - chordShare)).toInt()]
        } else 256
        var previous = -1
        var repeats = 0
        var lastTime = -10_000
        for (t in chosen) {
            val i = indexAt.getValue(t)
            var lane = ((r.pitch[i].toInt() and 0xFF) * 4 / 256).coerceIn(0, 3)
            // Never the same lane three times running, and a hop sideways when hits come quickly.
            if (lane == previous) {
                repeats++
                if (repeats >= 2 || t - lastTime < 280) {
                    lane = (lane + if (random.nextBoolean()) 1 else 3) % 4
                    repeats = 0
                }
            } else repeats = 0
            times.add(t)
            lanes.add(lane.toByte())
            if ((r.strength[i].toInt() and 0xFF) >= strongCut && t - lastTime > 420 && energyAt(t) > 0.6f) {
                val partner = (lane + intArrayOf(1, 2, 3)[random.nextInt(3)]) % 4
                times.add(t)
                lanes.add(partner.toByte())
            }
            previous = lane
            lastTime = t
        }
        return Level(level, times.toIntArray(), lanes.toByteArray(), r.durationMs, r.bpm, r.envelope)
    }

    /** 0 (calm) to 1 (full) every 50 ms: loudness over about two seconds, against the loud parts of this song. */
    private fun energyOf(r: BeatResult): FloatArray {
        val n = r.envelope.size
        if (n == 0) return floatArrayOf(1f)
        val sum = FloatArray(n + 1)
        for (i in 0 until n) sum[i + 1] = sum[i] + (r.envelope[i].toInt() and 0xFF)
        val half = 1000 / BeatResult.ENV_STEP_MS
        val smooth = FloatArray(n) {
            val a = maxOf(0, it - half)
            val b = minOf(n, it + half + 1)
            (sum[b] - sum[a]) / (b - a)
        }
        val loud = smooth.copyOf().also { it.sort() }[((n - 1) * 0.85f).toInt()].coerceAtLeast(1f)
        return FloatArray(n) { ((smooth[it] / loud - 0.35f) / 0.55f).coerceIn(0f, 1f) }
    }
}

/** Analysed songs, kept as small files in the app's own storage. */
internal object GameStore {
    private const val MAGIC = 0x41424331 // "ABC1"
    private val keys = HashMap<Long, String>()
    @Volatile private var ready: Set<String> = emptySet()
    @Volatile private var scanned = false

    private fun dir(context: Context) = File(context.applicationContext.filesDir, "game").apply { mkdirs() }

    /** The same song keeps the same key as long as its file, size and length do not change. */
    fun keyOf(track: MusicTrack): String = synchronized(keys) {
        keys.getOrPut(track.id) {
            val digest = MessageDigest.getInstance("SHA-1")
                .digest("${track.path.ifBlank { track.uri.toString() }}|${track.sizeBytes}|${track.durationMs}".toByteArray())
            digest.take(10).joinToString("") { "%02x".format(it) }
        }
    }

    private fun load(context: Context) {
        if (scanned) return
        ready = dir(context).list()?.filter { it.endsWith(".abc") }?.map { it.removeSuffix(".abc") }?.toSet() ?: emptySet()
        scanned = true
    }

    fun isReady(context: Context, track: MusicTrack): Boolean {
        load(context)
        return keyOf(track) in ready
    }

    fun readyTracks(context: Context, all: List<MusicTrack>): List<MusicTrack> {
        load(context)
        val have = ready
        return all.filter { keyOf(it) in have }.sortedBy { it.title.lowercase() }
    }

    fun read(context: Context, track: MusicTrack): GameChart? {
        val key = keyOf(track)
        return runCatching {
            DataInputStream(File(dir(context), "$key.abc").inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) return null
                val duration = input.readLong()
                val bpm = input.readFloat()
                val count = input.readInt()
                val onset = IntArray(count) { input.readInt() }
                val strength = ByteArray(count).also { input.readFully(it) }
                val pitch = ByteArray(count).also { input.readFully(it) }
                val env = ByteArray(input.readInt()).also { input.readFully(it) }
                GameChart(key, BeatResult(duration, bpm, onset, strength, pitch, env))
            }
        }.getOrNull()
    }

    fun write(context: Context, track: MusicTrack, result: BeatResult) {
        val key = keyOf(track)
        val folder = dir(context)
        val temp = File(folder, "$key.tmp")
        DataOutputStream(temp.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeLong(result.durationMs)
            out.writeFloat(result.bpm)
            out.writeInt(result.onsetMs.size)
            for (t in result.onsetMs) out.writeInt(t)
            out.write(result.strength)
            out.write(result.pitch)
            out.writeInt(result.envelope.size)
            out.write(result.envelope)
        }
        // A level only counts once it is complete, so a song is never listed half made.
        temp.renameTo(File(folder, "$key.abc"))
        load(context)
        ready = ready + key
    }
}

/** Best scores, per song and difficulty. */
/** Coins for finishing a round: more for stars and clean hits, doubled on Normal and tripled on Hard. */
internal fun coinReward(stars: Int, level: Int, perfect: Int, tiles: Int): Int =
    (stars * 10 + if (tiles > 0) perfect * 20 / tiles else 0) * (level + 1)

internal class GameScores(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("auralis.game", Context.MODE_PRIVATE)

    var level: Int
        get() = p.getInt("level", LEVEL_NORMAL).coerceIn(0, 2)
        set(v) = p.edit().putInt("level", v).apply()
    /** Milliseconds the tiles are shifted to match what the listener hears (Bluetooth speakers are late). */
    var syncMs: Int
        get() = p.getInt("sync_ms", 0).coerceIn(-300, 300)
        set(v) = p.edit().putInt("sync_ms", v.coerceIn(-300, 300)).apply()

    fun best(key: String, level: Int): Int = p.getInt("best_${key}_$level", 0)
    fun stars(key: String, level: Int): Int = p.getInt("stars_${key}_$level", 0)

    /** Coins collected from every finished round. */
    val coins: Int get() = p.getInt("coins", 0)
    fun addCoins(n: Int) = p.edit().putInt("coins", coins + n.coerceAtLeast(0)).apply()

    /** Keeps the result when it beats the old one. */
    fun record(key: String, level: Int, score: Int, stars: Int) {
        val edit = p.edit()
        if (score > best(key, level)) edit.putInt("best_${key}_$level", score)
        if (stars > stars(key, level)) edit.putInt("stars_${key}_$level", stars)
        edit.apply()
    }
}

/**
 * Makes game levels one song at a time, in the background, at low priority, so playing music never stutters while a
 * level is being made. Anything asked for while it works waits in line.
 */
internal object GameQueue {
    interface Listener { fun onGameQueueChanged() }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_LESS_FAVORABLE)
            r.run()
        }, "Auralis-beat").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<Listener>()
    private val waiting = LinkedHashMap<Long, MusicTrack>()
    private val failed = HashSet<Long>()
    private var stopped = 0
    private var lastNotify = 0L

    /** Called on the main thread when a batch has finished, with how many levels were made. */
    var onFinished: ((made: Int, failed: Int) -> Unit)? = null
    var current: MusicTrack? = null
        private set
    @Volatile var progress = 0f
        private set
    private var made = 0
    private var failedNow = 0
    private var running = false

    val waitingCount: Int get() = waiting.size
    val busy: Boolean get() = running || waiting.isNotEmpty()

    fun add(listener: Listener) { if (listener !in listeners) listeners.add(listener) }
    fun remove(listener: Listener) { listeners.remove(listener) }
    fun hasFailed(track: MusicTrack) = track.id in failed
    fun isQueued(track: MusicTrack) = track.id in waiting || track.id == current?.id

    /** The song being made now, then the ones waiting, in the order they will be made. Main thread. */
    fun pendingTracks(): List<MusicTrack> = listOfNotNull(current) + waiting.values

    private fun changed(force: Boolean = true) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && now - lastNotify < 250) return
        lastNotify = now
        listeners.toList().forEach { it.onGameQueueChanged() }
    }

    val failedCount: Int get() = failed.size

    /** Main thread. Songs that already have a level (unless [redo]), or are already waiting, are left out. */
    fun enqueue(context: Context, tracks: List<MusicTrack>, redo: Boolean = false) {
        val app = context.applicationContext
        var added = 0
        for (t in tracks) {
            if ((!redo && GameStore.isReady(app, t)) || t.id in waiting || t.id == current?.id) continue
            failed.remove(t.id)
            waiting[t.id] = t
            added++
        }
        if (added == 0) return
        if (!running) startNext(app)
        changed()
    }

    /** Main thread. Stops the song being analysed and forgets the rest. */
    fun clear() {
        stopped++
        waiting.clear()
        changed()
    }

    private fun startNext(app: Context) {
        val next = waiting.entries.firstOrNull()?.value
        if (next == null) {
            running = false
            current = null
            progress = 0f
            val m = made
            val f = failedNow
            made = 0
            failedNow = 0
            changed()
            if (m + f > 0) onFinished?.invoke(m, f)
            return
        }
        waiting.remove(next.id)
        running = true
        current = next
        progress = 0f
        val epoch = stopped
        executor.execute {
            val result = runCatching {
                BeatAnalyzer.analyze(app, next.uri, { epoch != stopped }) { p ->
                    progress = p
                    main.post { changed(false) }
                }
            }.getOrNull()
            val saved = result != null && result.onsetMs.size >= 12 && runCatching { GameStore.write(app, next, result) }.isSuccess
            main.post {
                // A song stopped on purpose is neither made nor failed.
                if (epoch == stopped) {
                    if (saved) made++ else { failed.add(next.id); failedNow++ }
                }
                startNext(app)
            }
        }
    }
}
