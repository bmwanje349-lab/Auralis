package com.auralis

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What the analyzer found in one song: where the beats and hits are, how strong each one is, how high or low it
 * sounds, and how loud the song is every 50 ms. The game turns this into falling tiles.
 */
internal class BeatResult(
    val durationMs: Long,
    val bpm: Float,
    /** Every hit worth considering, in milliseconds from the start of the song. */
    val onsetMs: IntArray,
    /** How strong each hit is, 0..255. */
    val strength: ByteArray,
    /** How high each hit sounds compared with the rest of this song, 0..255 (0 lowest). */
    val pitch: ByteArray,
    /** Loudness every [ENV_STEP_MS], 0..255. */
    val envelope: ByteArray
) {
    companion object { const val ENV_STEP_MS = 50 }
}

/**
 * Listens to a song once and works out its rhythm.
 *
 * The song is decoded in a stream and thrown away as it goes (nothing but a few numbers per frame is kept), mixed down
 * to one channel and shrunk to about 11 kHz first, so a whole song takes a few seconds on a background thread and
 * never touches the player.
 */
internal object BeatAnalyzer {
    private const val FFT = 512
    private const val HOP = 128
    private const val BANDS = 20
    private const val TARGET_RATE = 11025
    private const val MAX_MINUTES = 15

    private val window = FloatArray(FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / FFT)).toFloat() }
    private val cosTable = FloatArray(FFT / 2) { cos(2.0 * PI * it / FFT).toFloat() }
    private val sinTable = FloatArray(FFT / 2) { (-sin(2.0 * PI * it / FFT)).toFloat() }
    private val reverse = IntArray(FFT).also { table ->
        val bits = Integer.numberOfTrailingZeros(FFT)
        for (i in 0 until FFT) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** Bin ranges of the analysis bands: narrow at the bottom (where the kick and bass are), wider towards the top. */
    private val bandStart = IntArray(BANDS + 1).also { edges ->
        val low = 2.0
        val high = (FFT / 2 - 1).toDouble()
        for (b in 0..BANDS) edges[b] = (low * Math.pow(high / low, b.toDouble() / BANDS)).toInt()
        for (b in 1..BANDS) if (edges[b] <= edges[b - 1]) edges[b] = edges[b - 1] + 1
    }

    /** Returns null when the song cannot be read, is too short or too long, or [cancelled] said stop. */
    fun analyze(context: Context, uri: Uri, cancelled: () -> Boolean, progress: (Float) -> Unit): BeatResult? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    format = f
                    extractor.selectTrack(i)
                    break
                }
            }
            val source = format ?: return null
            val durationUs = if (source.containsKey(MediaFormat.KEY_DURATION)) source.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs < 20_000_000L || durationUs > MAX_MINUTES * 60_000_000L) return null
            val decoder = MediaCodec.createDecoderByType(source.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(source, null, null, 0)
            decoder.start()

            val estimatedFrames = (durationUs / 1_000_000.0 * TARGET_RATE / HOP).toInt() + 64
            val features = Features(estimatedFrames)
            val state = FrameState()
            val info = MediaCodec.BufferInfo()
            var sampleRate = if (source.containsKey(MediaFormat.KEY_SAMPLE_RATE)) source.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (source.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) source.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var floatPcm = false
            var inputDone = false
            var outputDone = false
            var decodedUs = 0L
            var lastReport = 0L
            var step = 1
            var stepCount = 0
            var stepSum = 0f
            // A decoder that stops answering must not hold up the songs waiting behind this one.
            val deadline = android.os.SystemClock.elapsedRealtime() + 180_000L

            while (!outputDone) {
                if (cancelled() || android.os.SystemClock.elapsedRealtime() > deadline) return null
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }
                val out = decoder.dequeueOutputBuffer(info, 5_000)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = decoder.outputFormat
                        if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        step = (sampleRate / TARGET_RATE.toFloat()).let { Math.round(it) }.coerceAtLeast(1)
                        state.rate = sampleRate / step
                    }
                    out >= 0 -> {
                        if (info.size > 0) {
                            if (state.rate == 0) {
                                step = (sampleRate / TARGET_RATE.toFloat()).let { Math.round(it) }.coerceAtLeast(1)
                                state.rate = sampleRate / step
                            }
                            val pcm = decoder.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder())
                            pcm.position(info.offset)
                            pcm.limit(info.offset + info.size)
                            val frameBytes = channels * if (floatPcm) 4 else 2
                            var frames = info.size / frameBytes
                            while (frames-- > 0) {
                                var mix = 0f
                                for (c in 0 until channels) mix += if (floatPcm) pcm.float else pcm.short / 32768f
                                stepSum += mix / channels
                                if (++stepCount == step) {
                                    state.push(stepSum / step, features)
                                    stepCount = 0
                                    stepSum = 0f
                                }
                            }
                            decodedUs = max(decodedUs, info.presentationTimeUs)
                        }
                        decoder.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (decodedUs - lastReport > 1_000_000L) {
                            lastReport = decodedUs
                            progress((decodedUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            if (state.rate == 0 || features.count < 200) return null
            progress(1f)
            return features.finish(state.rate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /** The same analysis for a song that is already in memory as one channel of samples (used by the tests). */
    fun analyzeSamples(mono: FloatArray, sampleRate: Int): BeatResult? {
        val step = Math.round(sampleRate / TARGET_RATE.toFloat()).coerceAtLeast(1)
        val features = Features(mono.size / step / HOP + 64)
        val state = FrameState()
        state.rate = sampleRate / step
        var sum = 0f
        var taken = 0
        for (sample in mono) {
            sum += sample
            if (++taken == step) {
                state.push(sum / step, features)
                sum = 0f
                taken = 0
            }
        }
        if (features.count < 200) return null
        return features.finish(state.rate)
    }

    // Frames ------------------------------------------------------------------

    /** One number set per analysis frame. */
    private class Features(capacity: Int) {
        var count = 0
        var flux = FloatArray(capacity)
        var centroid = FloatArray(capacity)
        var loud = FloatArray(capacity)

        fun add(f: Float, c: Float, l: Float) {
            if (count == flux.size) {
                val next = count * 2
                flux = flux.copyOf(next)
                centroid = centroid.copyOf(next)
                loud = loud.copyOf(next)
            }
            flux[count] = f
            centroid[count] = c
            loud[count] = l
            count++
        }

        fun finish(rate: Int): BeatResult {
            val frameMs = HOP * 1000.0 / rate
            val n = count
            val durationMs = ((n * HOP + FFT) * 1000L / rate)

            // 1. Make the flux comparable along the whole song: subtract the local average, divide by the local spread.
            val radius = (0.45 * rate / HOP).toInt().coerceAtLeast(4)
            val prefix = DoubleArray(n + 1)
            val prefixSq = DoubleArray(n + 1)
            for (i in 0 until n) {
                prefix[i + 1] = prefix[i] + flux[i]
                prefixSq[i + 1] = prefixSq[i] + flux[i].toDouble() * flux[i]
            }
            val norm = FloatArray(n)
            for (i in 0 until n) {
                val a = max(0, i - radius)
                val b = min(n, i + radius + 1)
                val len = (b - a).toDouble()
                val mean = (prefix[b] - prefix[a]) / len
                val variance = (prefixSq[b] - prefixSq[a]) / len - mean * mean
                val sd = sqrt(max(variance, 0.0))
                norm[i] = ((flux[i] - mean) / (sd + 0.02)).toFloat()
            }

            // 2. Pick peaks: the highest point within about 35 ms either side, and clearly above its surroundings.
            val side = (0.035 * rate / HOP).toInt().coerceAtLeast(2)
            val times = ArrayList<Int>()
            val strengths = ArrayList<Float>()
            val centroids = ArrayList<Float>()
            for (i in side until n - side) {
                val v = norm[i]
                if (v < 0.9f) continue
                var top = true
                for (k in 1..side) if (norm[i - k] > v || norm[i + k] >= v) { top = false; break }
                if (!top) continue
                // The flux peaks when the hit sits about three quarters of the way through the window (measured on
                // songs with known beat times); placing it there makes the tile land on the sound.
                val ms = ((i * HOP + FFT * 3 / 4) * 1000.0 / rate).toInt()
                times.add(ms)
                strengths.add(v)
                centroids.add(centroid[i])
            }

            // 3. Drop weaker hits that crowd a stronger one (nobody can tap faster than about 11 a second).
            val keep = BooleanArray(times.size) { true }
            val order = times.indices.sortedByDescending { strengths[it] }
            val taken = java.util.TreeSet<Int>()
            for (idx in order) {
                val t = times[idx]
                val before = taken.floor(t)
                val after = taken.ceiling(t)
                if ((before != null && t - before < 90) || (after != null && after - t < 90)) keep[idx] = false
                else taken.add(t)
            }
            val kept = times.indices.filter { keep[it] }
            val count = kept.size
            val onset = IntArray(count) { times[kept[it]] }
            val topStrength = (strengths.maxOrNull() ?: 1f).coerceAtLeast(1f)
            val strength = ByteArray(count) { (strengths[kept[it]] / topStrength * 255f).toInt().coerceIn(0, 255).toByte() }

            // 4. How high each hit sounds, ranked against the rest of the song so every song uses all four lanes.
            val rankOrder = kept.indices.sortedBy { centroids[kept[it]] }
            val pitch = ByteArray(count)
            for ((rank, idx) in rankOrder.withIndex()) {
                pitch[idx] = (if (count > 1) rank * 255 / (count - 1) else 128).toByte()
            }

            // 5. Loudness every 50 ms.
            val step = BeatResult.ENV_STEP_MS
            val slots = (durationMs / step).toInt() + 1
            val sums = FloatArray(slots)
            val counts = IntArray(slots)
            for (i in 0 until n) {
                val slot = (i * frameMs / step).toInt().coerceIn(0, slots - 1)
                sums[slot] += loud[i]
                counts[slot]++
            }
            val levels = FloatArray(slots) { if (counts[it] > 0) sums[it] / counts[it] else 0f }
            val sorted = levels.copyOf().also { it.sort() }
            val ceiling = sorted[(sorted.size * 0.95f).toInt().coerceIn(0, sorted.lastIndex)].coerceAtLeast(1e-4f)
            val envelope = ByteArray(slots) { (levels[it] / ceiling * 255f).toInt().coerceIn(0, 255).toByte() }

            return BeatResult(durationMs, tempo(norm, rate), onset, strength, pitch, envelope)
        }

        /** Beats per minute, from how the hits repeat. Only used to pace the tiles and the lights. */
        private fun tempo(norm: FloatArray, rate: Int): Float {
            val n = norm.size
            val framesPerSecond = rate.toDouble() / HOP
            val minLag = (framesPerSecond * 60.0 / 190.0).toInt().coerceAtLeast(2)
            val maxLag = (framesPerSecond * 60.0 / 60.0).toInt().coerceAtMost(n / 3)
            if (maxLag <= minLag) return 120f
            val x = FloatArray(n) { max(norm[it], 0f) }
            var best = minLag
            var bestScore = -1.0
            val scores = DoubleArray(maxLag + 2)
            for (lag in minLag..maxLag) {
                var s = 0.0
                var i = lag
                while (i < n) { s += x[i] * x[i - lag]; i++ }
                // Prefer the tempi people actually tap to: a gentle bump around 120 beats per minute.
                val bpm = framesPerSecond * 60.0 / lag
                val bump = 1.0 + 0.35 * kotlin.math.exp(-((ln(bpm / 120.0)) * (ln(bpm / 120.0))) / 0.18)
                scores[lag] = s * bump / (n - lag)
                if (scores[lag] > bestScore) { bestScore = scores[lag]; best = lag }
            }
            var lag = best.toDouble()
            if (best > minLag && best < maxLag) {
                val a = scores[best - 1]
                val b = scores[best]
                val c = scores[best + 1]
                val denom = a - 2 * b + c
                if (abs(denom) > 1e-9) lag += 0.5 * (a - c) / denom
            }
            var bpm = framesPerSecond * 60.0 / lag
            while (bpm < 78) bpm *= 2
            while (bpm > 165) bpm /= 2
            return bpm.toFloat()
        }
    }

    /** Collects samples and turns every [HOP] of them into one frame of numbers. */
    private class FrameState {
        var rate = 0
        private val buffer = FloatArray(FFT)
        private val hop = FloatArray(HOP)
        private var filled = 0
        private var hopCount = 0
        private val re = FloatArray(FFT)
        private val im = FloatArray(FFT)
        private val previous = FloatArray(BANDS)
        private var havePrevious = false

        fun push(sample: Float, features: Features) {
            if (filled < FFT) {
                buffer[filled++] = sample
                if (filled == FFT) frame(features)
                return
            }
            hop[hopCount++] = sample
            if (hopCount == HOP) {
                // Slide the window on by one hop: one block copy instead of one per sample.
                System.arraycopy(buffer, HOP, buffer, 0, FFT - HOP)
                System.arraycopy(hop, 0, buffer, FFT - HOP, HOP)
                hopCount = 0
                frame(features)
            }
        }

        private fun frame(features: Features) {
            var energy = 0f
            for (i in 0 until FFT) {
                val v = buffer[i]
                energy += v * v
                re[reverse[i]] = v * window[i]
                im[reverse[i]] = 0f
            }
            transform()
            var flux = 0f
            var weighted = 0f
            var total = 0f
            for (b in 0 until BANDS) {
                var sum = 0f
                for (k in bandStart[b] until bandStart[b + 1]) sum += sqrt(re[k] * re[k] + im[k] * im[k])
                val level = ln(1f + 24f * sum / (bandStart[b + 1] - bandStart[b]))
                if (havePrevious) {
                    val rise = level - previous[b]
                    // Low bands carry the beat, so they count a little more.
                    if (rise > 0f) flux += rise * (1.25f - 0.5f * b / BANDS)
                }
                previous[b] = level
                weighted += level * b
                total += level
            }
            val firstFrame = !havePrevious
            havePrevious = true
            features.add(if (firstFrame) 0f else flux, if (total > 0f) weighted / total else BANDS / 2f, sqrt(energy / FFT))
        }

        /** In place radix-2 transform of [re]/[im], whose samples are already in bit-reversed order. */
        private fun transform() {
            var size = 2
            while (size <= FFT) {
                val half = size / 2
                val stride = FFT / size
                var start = 0
                while (start < FFT) {
                    var k = 0
                    for (j in start until start + half) {
                        val wr = cosTable[k]
                        val wi = sinTable[k]
                        val l = j + half
                        val tr = re[l] * wr - im[l] * wi
                        val ti = re[l] * wi + im[l] * wr
                        re[l] = re[j] - tr
                        im[l] = im[j] - ti
                        re[j] += tr
                        im[j] += ti
                        k += stride
                    }
                    start += size
                }
                size *= 2
            }
        }
    }
}
