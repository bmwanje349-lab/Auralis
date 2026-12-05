package com.auralis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Keeps the last few seconds of output so the visualizer can draw what is being heard. */
internal class SpectrumTap {
    private val ring = FloatArray(SIZE)
    @Volatile private var written = 0L
    @Volatile var watching = false

    fun reset() {
        written = 0L
        ring.fill(0f)
    }

    /** Called on the output thread with interleaved stereo float frames. */
    fun push(block: ByteBuffer, frames: Int, startFrame: Long) {
        if (!watching) return
        val base = block.position()
        for (i in 0 until frames) {
            val at = base + i * 8
            ring[((startFrame + i) and MASK).toInt()] = (block.getFloat(at) + block.getFloat(at + 4)) * 0.5f
        }
        written = startFrame + frames
    }

    /** Copies the samples that end at [frame] into [out]; false when they are not available. */
    fun read(frame: Long, out: FloatArray): Boolean {
        val end = frame.coerceAtMost(written)
        val start = end - out.size
        if (start < 0L || written - start > SIZE) return false
        for (i in out.indices) out[i] = ring[((start + i) and MASK).toInt()]
        return true
    }

    private companion object {
        const val SIZE = 1 shl 17
        const val MASK = (SIZE - 1).toLong()
    }
}

/** A row of bars that move with the music. */
internal class SpectrumView(context: Context, private val source: () -> PlaybackService?) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val samples = FloatArray(FFT)
    private val re = FloatArray(FFT)
    private val im = FloatArray(FFT)
    private val window = FloatArray(FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / (FFT - 1))).toFloat() }
    private val levels = FloatArray(BARS)
    private var running = false
    var color = Theme.c.accent
        set(v) { field = v; invalidate() }

    fun start() {
        running = true
        source()?.spectrum?.watching = true
        invalidate()
    }

    fun stop() {
        running = false
        source()?.spectrum?.watching = false
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val service = source()
        val live = running && service != null && service.isPlaying() && service.spectrum.read(service.audibleFrame(), samples)
        if (live) analyse()
        var moving = live
        val slot = width / BARS.toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = slot * 0.46f
        val half = paint.strokeWidth / 2f
        for (i in 0 until BARS) {
            if (!live) {
                levels[i] *= 0.82f
                if (levels[i] > 0.01f) moving = true
            }
            val h = (height - half * 2) * levels[i]
            val x = slot * (i + 0.5f)
            paint.color = alpha(color, 90 + (levels[i] * 165).toInt().coerceIn(0, 165))
            canvas.drawLine(x, height - half, x, height - half - h, paint)
        }
        if (running && (moving || service?.isPlaying() == true) && isShown) postInvalidateOnAnimation()
        else if (running) postInvalidateDelayed(250L)
    }

    private fun analyse() {
        for (i in 0 until FFT) {
            re[i] = samples[i] * window[i]
            im[i] = 0f
        }
        fft()
        val first = 2.0
        val last = FFT / 2.0 * 0.72
        var low = first
        for (b in 0 until BARS) {
            val high = first * (last / first).pow((b + 1.0) / BARS)
            var peak = 0f
            var i = low.toInt()
            val stop = max(high.toInt(), i + 1)
            while (i < stop) {
                peak = max(peak, re[i] * re[i] + im[i] * im[i])
                i++
            }
            low = high
            // Decibels, tilted so quiet high notes still show.
            val db = (10.0 * ln(peak / (FFT * FFT / 16.0) + 1e-12) / ln(10.0)).toFloat() + b * 0.55f
            val target = ((db + 52f) / 46f).coerceIn(0f, 1f)
            levels[b] = if (target > levels[b]) levels[b] + (target - levels[b]) * 0.65f else levels[b] + (target - levels[b]) * 0.18f
        }
    }

    private fun fft() {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
                val u = im[i]; im[i] = im[j]; im[j] = u
            }
        }
        var size = 2
        while (size <= FFT) {
            val angle = -2.0 * PI / size
            val stepRe = cos(angle).toFloat()
            val stepIm = sin(angle).toFloat()
            var start = 0
            while (start < FFT) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until size / 2) {
                    val a = start + k
                    val b = a + size / 2
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    val next = wr * stepRe - wi * stepIm
                    wi = wr * stepIm + wi * stepRe
                    wr = next
                }
                start += size
            }
            size = size shl 1
        }
    }

    private companion object {
        const val FFT = 2048
        const val BARS = 36
    }
}

/** The seek bar: the song's loudness shape, filled up to the playing position. */
internal class WaveSeekBar(
    context: Context,
    private val onScrub: (Float) -> Unit,
    private val onSeek: (Float) -> Unit
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    var scrubbing = false
        private set
    var progress = 0f
        set(v) { if (!scrubbing) { field = v.coerceIn(0f, 1f); invalidate() } }
    var wave: FloatArray? = null
        set(v) { field = v; invalidate() }
    var color = Theme.c.accent
        set(v) { field = v; invalidate() }
    private var shown = 0f

    init { contentDescription = "Seek bar" }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(52))

    override fun onDraw(canvas: Canvas) {
        val p = if (scrubbing) shown else progress
        val mid = height / 2f
        val data = wave
        paint.strokeCap = Paint.Cap.ROUND
        val rest = alpha(Theme.c.text, 55)
        if (data == null) {
            paint.strokeWidth = dpf(5f)
            val left = dpf(8f)
            val right = width - dpf(8f)
            paint.color = rest
            canvas.drawLine(left, mid, right, mid, paint)
            paint.color = color
            val x = left + (right - left) * p
            canvas.drawLine(left, mid, x, mid, paint)
            canvas.drawCircle(x, mid, dpf(if (scrubbing) 10f else 7f), paint)
        } else {
            val slot = width / data.size.toFloat()
            paint.strokeWidth = slot * 0.55f
            for (i in data.indices) {
                val h = max(dpf(2f), data[i] * (height - dpf(14f))) / 2f
                val x = slot * (i + 0.5f)
                paint.color = if ((i + 0.5f) / data.size <= p) color else rest
                canvas.drawLine(x, mid - h, x, mid + h, paint)
            }
            if (scrubbing) {
                paint.color = Theme.c.text
                paint.strokeWidth = dpf(2f)
                canvas.drawLine(width * p, dpf(2f), width * p, height - dpf(2f), paint)
            }
        }
    }

    private fun fraction(x: Float) = (x / width).coerceIn(0f, 1f)

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = e.x
            MotionEvent.ACTION_MOVE -> {
                if (!scrubbing && abs(e.x - downX) > slop / 2) {
                    scrubbing = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (scrubbing) { shown = fraction(e.x); onScrub(shown); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                val target = fraction(e.x)
                scrubbing = false
                progress = target
                onSeek(target)
            }
            MotionEvent.ACTION_CANCEL -> { scrubbing = false; invalidate() }
        }
        return true
    }
}

/** Works out a song's loudness shape by sampling points along it, and remembers the result. */
internal object Waveforms {
    private const val BARS = 88
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "Auralis-wave").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var wanted: Uri? = null

    fun load(context: Context, uri: Uri, durationMs: Long, done: (FloatArray?) -> Unit) {
        wanted = uri
        val app = context.applicationContext
        executor.execute {
            if (wanted != uri) return@execute
            val file = File(File(app.cacheDir, "waves").apply { mkdirs() }, "${uri.toString().hashCode()}-$durationMs")
            var data = runCatching {
                file.readBytes().takeIf { it.size == BARS }?.let { b -> FloatArray(BARS) { (b[it].toInt() and 0xFF) / 255f } }
            }.getOrNull()
            if (data == null) {
                data = runCatching { measure(app, uri) }.getOrNull()
                data?.let { d -> runCatching { file.writeBytes(ByteArray(BARS) { (d[it] * 255).toInt().toByte() }) } }
            }
            main.post { if (wanted == uri) done(data) }
        }
    }

    private fun measure(context: Context, uri: Uri): FloatArray? {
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
            if (!source.containsKey(MediaFormat.KEY_DURATION)) return null
            val duration = source.getLong(MediaFormat.KEY_DURATION)
            if (duration <= 0L) return null
            val decoder = MediaCodec.createDecoderByType(source.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(source, null, null, 0)
            decoder.start()
            val result = FloatArray(BARS)
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 8_000L
            for (bar in 0 until BARS) {
                if (wanted != uri || SystemClock.elapsedRealtime() > deadline) return null
                extractor.seekTo(duration * (bar * 2 + 1) / (BARS * 2), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                decoder.flush()
                var outputs = 0
                var tries = 0
                var sum = 0.0
                var count = 0
                while (outputs < 4 && tries++ < 60) {
                    val input = decoder.dequeueInputBuffer(2_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0) decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                    val output = decoder.dequeueOutputBuffer(info, 2_000)
                    if (output >= 0) {
                        if (info.size > 0) {
                            val pcm = decoder.getOutputBuffer(output)!!.order(ByteOrder.nativeOrder())
                            pcm.position(info.offset)
                            pcm.limit(info.offset + info.size)
                            val isFloat = decoder.outputFormat.let {
                                it.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                    it.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            }
                            // The first block after a seek is often silent while the decoder settles.
                            if (outputs > 0) {
                                while (pcm.remaining() >= if (isFloat) 4 else 2) {
                                    val s = if (isFloat) pcm.float else pcm.short / 32768f
                                    sum += (s * s).toDouble()
                                    count++
                                }
                            }
                            outputs++
                        }
                        decoder.releaseOutputBuffer(output, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
                result[bar] = if (count > 0) sqrt(sum / count).toFloat() else 0f
            }
            val peak = result.maxOrNull() ?: 0f
            if (peak <= 0.0001f) return null
            for (i in result.indices) result[i] = (result[i] / peak).pow(1.35f).coerceIn(0.05f, 1f)
            return result
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}
