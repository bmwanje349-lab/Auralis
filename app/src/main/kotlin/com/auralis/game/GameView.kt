package com.auralis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** What a round came to, for the result page and the saved best. */
internal class GameStats(
    val score: Int, val maxCombo: Int, val perfect: Int, val great: Int, val good: Int,
    val tiles: Int, val judged: Int, val progress: Float, val stars: Int
) {
    /** Share of the tiles played so far that were hit cleanly, with credit for near misses. */
    val accuracy: Float
        get() = if (judged == 0) 0f else (perfect + great * 0.75f + good * 0.5f) / judged
}

/**
 * The game itself: falling tiles, taps, scoring and every light and spark. It draws everything with the canvas and
 * allocates nothing while a round is running, so a long round never stutters on garbage collection.
 */
internal class GameView(context: Context) : View(context) {
    companion object {
        const val IDLE = 0
        const val COUNTDOWN = 1
        const val PLAY = 2
        const val PAUSED = 3
        const val FAILED = 4
        const val DONE = 5

        private const val PARTICLES = 380
        private const val RINGS = 14
        private const val POPUPS = 8
        private const val BOKEH = 26
        private val PERFECT_MS = intArrayOf(60, 50, 42)
        private val GREAT_MS = intArrayOf(110, 95, 80)
        private val GOOD_MS = intArrayOf(170, 150, 125)
        private val TRAVEL_MS = intArrayOf(1800, 1550, 1320)
        private val MULT_TEXT = arrayOf("×1", "×2", "×3", "×4")
        private val FEVER_TEXT = arrayOf("FEVER  ×1", "FEVER  ×2", "FEVER  ×3", "FEVER  ×4")
        private val COUNT_TEXT = arrayOf("0", "1", "2", "3", "4", "5")
    }

    /** The song position in milliseconds, from the audio itself. Set by the page that owns the player. */
    var clock: () -> Double = { 0.0 }
    var onFail: (() -> Unit)? = null
    var onComplete: (() -> Unit)? = null
    /** Runs once per frame before anything is drawn, so the page can move the count in and the clock along. */
    var onFrame: (() -> Unit)? = null
    var topInset = 0
        set(v) { field = v; layoutMetrics() }
    var bottomInset = 0
        set(v) { field = v; layoutMetrics() }

    var phase = IDLE
        set(v) {
            field = v
            if (v == COUNTDOWN || v == IDLE) countdownStart = 0f
        }
    /** Seconds left of the count in, shown as 3, 2, 1. */
    var countdown = 0f
    private var countdownStart = 0f

    // Level ---------------------------------------------------------------------
    private var level: Level? = null
    private var times = IntArray(0)
    private var lanes = ByteArray(0)
    private var state = ByteArray(0)       // 0 waiting, 1 hit, 2 missed
    private var count = 0
    private var head = 0
    private var difficulty = LEVEL_NORMAL
    private var perfectWindow = 50
    private var greatWindow = 95
    private var goodWindow = 150
    private var travelMs = 1550
    private var lastTile = 0
    private var envelope = ByteArray(0)
    private var cover: Bitmap? = null
    private var nowMs = 0.0

    // Score ---------------------------------------------------------------------
    private var score = 0
    private var combo = 0
    private var maxCombo = 0
    private var perfect = 0
    private var great = 0
    private var good = 0
    private var judged = 0
    private var failIndex = -1

    // Look ----------------------------------------------------------------------
    private val density = resources.displayMetrics.density
    private val laneColor = IntArray(4)
    private val laneBright = IntArray(4)
    private var accent = 0xFFF5356E.toInt()
    private var baseColor = 0xFF120C1C.toInt()
    private val laneFlash = FloatArray(4)
    private var energy = 0f
    private var kick = 0f
    private var fever = 0f
    private var comboBump = 0f
    private var shake = 0f
    private var missFlash = 0f
    private var clockTime = 0f
    private var lastFrame = 0L
    private var attached = false

    private var w = 0
    private var h = 0
    private var laneW = 0f
    private var hitY = 0f
    private var tileH = 0f
    private var pxPerMs = 0f
    private val pad = 5f * density
    private val corner = 15f * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Theme.font(780)
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val src = Rect()
    private val dst = Rect()
    private var overlayShader: Shader? = null
    private var glowShader: Shader? = null
    private val beamShader = arrayOfNulls<Shader>(4)
    private val digits = CharArray(24)
    private val star = android.graphics.Path()
    private var verdict = ""
    private var verdictColor = Color.WHITE
    private var verdictLife = 0f

    // Bokeh, sparks, rings, words ------------------------------------------------
    private val random = Random(7)
    private val bokehX = FloatArray(BOKEH) { random.nextFloat() }
    private val bokehY = FloatArray(BOKEH) { random.nextFloat() }
    private val bokehR = FloatArray(BOKEH) { 0.012f + random.nextFloat() * 0.045f }
    private val bokehV = FloatArray(BOKEH) { 0.012f + random.nextFloat() * 0.04f }
    private val bokehP = FloatArray(BOKEH) { random.nextFloat() * 6.28f }

    private val px = FloatArray(PARTICLES)
    private val py = FloatArray(PARTICLES)
    private val pvx = FloatArray(PARTICLES)
    private val pvy = FloatArray(PARTICLES)
    private val plife = FloatArray(PARTICLES)
    private val pmax = FloatArray(PARTICLES)
    private val psize = FloatArray(PARTICLES)
    private val pcolor = IntArray(PARTICLES)
    private var pnext = 0

    private val rx = FloatArray(RINGS)
    private val ry = FloatArray(RINGS)
    private val rlife = FloatArray(RINGS)
    private val rcolor = IntArray(RINGS)
    private var rnext = 0

    private val wordText = arrayOfNulls<String>(POPUPS)
    private val wordX = FloatArray(POPUPS)
    private val wordY = FloatArray(POPUPS)
    private val wordLife = FloatArray(POPUPS)
    private val wordColor = IntArray(POPUPS)
    private var wnext = 0

    // Declared above init: setColors reads these, and Kotlin sets properties and init blocks up in file order.
    private val painter = SkinPainter(context.resources)
    private var coverColor = 0
    var skin = GameSkin.CLASSIC
        set(v) { field = v; setColors(coverColor); invalidate() }

    init {
        setLayerType(LAYER_TYPE_NONE, null)
        setColors(0)
    }

    // Setup ---------------------------------------------------------------------

    /** Colours of the four lanes, taken from the song's cover (0 uses the app's accent). */
    fun setColors(cover: Int) {
        coverColor = cover
        accent = if (cover != 0) cover else Theme.c.accent
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        val shifts = floatArrayOf(-34f, 0f, 34f, 68f)
        for (i in 0..3) {
            val c = floatArrayOf((hsv[0] + shifts[i] + 360f) % 360f, 0.72f.coerceAtMost(max(hsv[1], 0.62f)), 1f)
            laneColor[i] = if (skin == GameSkin.CLASSIC) Color.HSVToColor(c) else skin.lanes[i]
            laneBright[i] = blend(laneColor[i], Color.WHITE, 0.55f)
        }
        if (skin != GameSkin.CLASSIC) accent = skin.lanes[1]
        baseColor = if (skin == GameSkin.CLASSIC) blend(accent, Color.BLACK, 0.86f) else skin.base
        rebuildShaders()
    }

    fun setCover(bitmap: Bitmap?) {
        cover = bitmap?.let {
            val readable = if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it
            if (readable == null) null else Bitmap.createScaledBitmap(readable, 22, 22, true)
        }
    }

    /** Gets a level ready; nothing moves until [phase] changes. */
    fun load(next: Level) {
        level = next
        difficulty = next.level
        times = next.timeMs
        lanes = next.lane
        count = next.size
        state = ByteArray(count)
        envelope = next.envelope
        perfectWindow = PERFECT_MS[difficulty]
        greatWindow = GREAT_MS[difficulty]
        goodWindow = GOOD_MS[difficulty]
        travelMs = TRAVEL_MS[difficulty]
        lastTile = if (count > 0) times[count - 1] else 0
        layoutMetrics()
        reset()
    }

    /** Forgives the tile that ended the round, so it can go on from there. */
    fun revive() {
        if (failIndex in 0 until count) state[failIndex] = 1
        failIndex = -1
        shake = 0f
        missFlash = 0f
    }

    /** Back to the first tile with a clean score. */
    fun reset() {
        state.fill(0)
        head = 0
        score = 0
        combo = 0
        maxCombo = 0
        perfect = 0
        great = 0
        good = 0
        judged = 0
        failIndex = -1
        clearedFor = 0f
        afterDone = 0f
        nowMs = 0.0
        fever = 0f
        kick = 0f
        shake = 0f
        missFlash = 0f
        comboBump = 0f
        laneFlash.fill(0f)
        plife.fill(0f)
        rlife.fill(0f)
        wordLife.fill(0f)
        verdictLife = 0f
        invalidate()
    }

    /** Moves the board to [ms] while nothing is playing (used to rewind a little after a pause). */
    fun seekTo(ms: Double) { nowMs = ms }

    fun laneColorOf(lane: Int): Int = laneColor[lane.coerceIn(0, 3)]

    fun stats(): GameStats {
        val progress = if (phase == DONE) 1f else if (lastTile > 0) (nowMs / lastTile).toFloat().coerceIn(0f, 0.998f) else 0f
        return GameStats(score, maxCombo, perfect, great, good, count, judged, progress, starsReached())
    }

    /** How far along the bar at the top the round is. */
    private fun barProgress(): Float = when {
        phase == DONE -> 1f
        lastTile > 0 -> (nowMs / (lastTile + 1400)).toFloat().coerceIn(0f, 1f)
        else -> 0f
    }

    private fun starsReached(): Int = (1..3).count { barProgress() >= it / 3f - 0.001f }

    /** Every tile has been hit, so the round is won even if the song stops before the bar fills. */
    val cleared: Boolean get() = count > 0 && head >= count
    private var clearedFor = 0f
    /** Seconds since the round was won, so scenery can finish what it was doing. */
    private var afterDone = 0f

    private fun layoutMetrics() {
        if (w == 0 || h == 0) return
        laneW = w / 4f
        hitY = (h - bottomInset) * 0.79f
        tileH = min(laneW * 1.55f, h * 0.2f)
        pxPerMs = (hitY + tileH / 2f) / travelMs
        rebuildShaders()
    }

    private fun rebuildShaders() {
        if (w == 0 || h == 0) return
        overlayShader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xC0000000.toInt(), 0x40000000, 0x00000000, 0x00000000, 0x90000000.toInt()),
            floatArrayOf(0f, 0.2f, 0.45f, 0.7f, 1f), Shader.TileMode.CLAMP)
        glowShader = RadialGradient(w / 2f, hitY, w * 0.95f, intArrayOf(alpha(accent, 170), alpha(accent, 0)),
            null, Shader.TileMode.CLAMP)
        for (i in 0..3) beamShader[i] = LinearGradient(0f, 0f, 0f, hitY + tileH * 0.5f,
            alpha(laneColor[i], 0), alpha(laneColor[i], 235), Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(newW: Int, newH: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(newW, newH, oldW, oldH)
        w = newW
        h = newH
        layoutMetrics()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        lastFrame = 0L
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    // Input ---------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (phase != PLAY || w == 0) return true
                val i = event.actionIndex
                val lane = (event.getX(i) / laneW).toInt().coerceIn(0, 3)
                tap(lane, event.getY(i), clock())
            }
        }
        return true
    }

    /** A tile can be taken wherever it is on screen, but only by touching the tile itself. */
    private fun tap(lane: Int, touchY: Float, at: Double) {
        nowMs = at
        var best = -1
        var i = head
        while (i < count) {
            val y = hitY - (times[i] - at).toFloat() * pxPerMs
            if (y < -tileH / 2f) break
            if (state[i].toInt() == 0 && lanes[i].toInt() == lane && times[i] >= at - goodWindow &&
                abs(touchY - y) <= tileH * 0.65f) { best = i; break }
            i++
        }
        laneFlash[lane] = 1f
        val x = laneW * lane + laneW / 2f
        if (best < 0) {
            // A tap with nothing to hit costs the combo and a few points, but not the round.
            combo = 0
            score = max(0, score - 40)
            judge("OOPS", 0xFFB9B2C8.toInt())
            return
        }
        state[best] = 1
        judged++
        val late = at - times[best]
        val bestGap = abs(late)
        val tileY = (hitY - (times[best] - at).toFloat() * pxPerMs).coerceIn(tileH / 2f, hitY)
        val base: Int
        val label: String
        val colour: Int
        when {
            bestGap <= perfectWindow -> { base = 100; label = "PERFECT"; colour = Color.WHITE; perfect++ }
            late <= greatWindow -> { base = 70; label = "GREAT"; colour = laneBright[lane]; great++ }
            else -> { base = 40; label = "GOOD"; colour = laneColor[lane]; good++ }
        }
        combo++
        if (combo > maxCombo) maxCombo = combo
        score += base * multiplier()
        comboBump = 1f
        kick = 1f
        judge(label, colour)
        sideSparks(laneColor[lane], laneBright[lane], if (base == 100) 6 else 4)
        ring(x, tileY, laneColor[lane])
        burst(x, tileY, laneColor[lane], laneBright[lane], if (base == 100) 16 else if (base == 70) 11 else 6)
        if (combo > 0 && combo % 25 == 0) word("$combo COMBO!", w / 2f, hitY - tileH * 2.2f, accent)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        while (head < count && state[head].toInt() != 0) head++
    }

    private fun multiplier() = 1 + min(combo / 10, 3)

    // Frame ---------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val nowNs = System.nanoTime()
        val dt = if (lastFrame == 0L) 0.016f else ((nowNs - lastFrame) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrame = nowNs
        if (w == 0 || h == 0) {
            if (attached) postInvalidateOnAnimation()
            return
        }
        clockTime += dt
        onFrame?.invoke()
        if (phase == PLAY) nowMs = clock()
        advance(dt)

        canvas.save()
        if (shake > 0.01f) {
            val s = shake * 14f * density
            canvas.translate(sin(clockTime * 71f) * s, sin(clockTime * 93f + 1f) * s)
        }
        drawBackdrop(canvas)
        drawLanes(canvas)
        drawTiles(canvas)
        drawHitLine(canvas)
        drawEffects(canvas)
        drawHud(canvas)
        canvas.restore()
        if (missFlash > 0.01f) {
            fill.shader = null
            fill.color = alpha(0xFFFF2D55.toInt(), (missFlash * 110).toInt())
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        }
        if (attached) postInvalidateOnAnimation()
    }

    private fun advance(dt: Float) {
        val slot = (nowMs / BeatResult.ENV_STEP_MS).toInt()
        val loud = if (envelope.isNotEmpty() && phase != IDLE && phase != COUNTDOWN)
            (envelope[slot.coerceIn(0, envelope.size - 1)].toInt() and 0xFF) / 255f else 0.28f + 0.1f * sin(clockTime * 2f)
        val target = if (phase == PAUSED || phase == FAILED) 0.12f else loud
        energy += (target - energy) * min(1f, dt * 12f)
        kick = max(0f, kick - dt * 3.5f)
        verdictLife = max(0f, verdictLife - dt * 1.2f)
        comboBump = max(0f, comboBump - dt * 5f)
        shake = max(0f, shake - dt * 2.4f)
        missFlash = max(0f, missFlash - dt * 1.8f)
        for (i in 0..3) laneFlash[i] = max(0f, laneFlash[i] - dt * 4f)
        val feverTarget = if (phase == PLAY && combo >= 25) 1f else 0f
        fever += (feverTarget - fever) * min(1f, dt * 2.5f)

        for (i in 0 until BOKEH) {
            bokehY[i] -= bokehV[i] * dt * (0.6f + energy + fever)
            bokehX[i] += sin(clockTime * 0.5f + bokehP[i]) * dt * 0.01f
            if (bokehY[i] < -0.08f) { bokehY[i] = 1.08f; bokehX[i] = random.nextFloat() }
        }
        for (i in 0 until PARTICLES) {
            if (plife[i] <= 0f) continue
            plife[i] -= dt
            pvy[i] += 520f * density * dt
            px[i] += pvx[i] * dt
            py[i] += pvy[i] * dt
        }
        for (i in 0 until RINGS) if (rlife[i] > 0f) rlife[i] -= dt * 2.4f
        for (i in 0 until POPUPS) if (wordLife[i] > 0f) {
            wordLife[i] -= dt * 1.9f
            wordY[i] -= 46f * density * dt
        }
        if (fever > 0.4f && random.nextFloat() < fever * 0.5f) {
            val lane = random.nextInt(4)
            spark(laneW * lane + random.nextFloat() * laneW, hitY, laneBright[lane])
            sideSparks(laneColor[lane], laneBright[lane], 1)
        }

        if (phase == DONE) afterDone += dt
        if (phase != PLAY) return
        // A tile that went past its window untouched ends the round.
        while (head < count && state[head].toInt() != 0) head++
        var i = head
        while (i < count && times[i] < nowMs - goodWindow) {
            if (state[i].toInt() == 0) {
                state[i] = 2
                failIndex = i
                phase = FAILED
                combo = 0
                shake = 1f
                missFlash = 1f
                burst(laneW * lanes[i] + laneW / 2f, hitY, 0xFFFF3B5C.toInt(), Color.WHITE, 22)
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                post { onFail?.invoke() }
                return
            }
            i++
        }
        if (cleared) clearedFor += dt
        if (nowMs > lastTile + 1400 || clearedFor > 1.5f) {
            phase = DONE
            post { onComplete?.invoke() }
        }
    }

    // Drawing -------------------------------------------------------------------

    private fun drawBackdrop(canvas: Canvas) {
        if (skin != GameSkin.CLASSIC) {
            val length = if (lastTile > 0) (lastTile + 1400) / 1000f else 0f
            painter.backdrop(canvas, skin, w.toFloat(), h.toFloat(), clockTime, kick, (nowMs / 1000.0).toFloat() + afterDone, length)
            return
        }
        fill.shader = null
        fill.color = baseColor
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        cover?.let {
            src.set(0, 0, it.width, it.height)
            val half = h / 2
            dst.set(w / 2 - half, 0, w / 2 + half, h)
            bitmapPaint.alpha = (60 + energy * 50 + fever * 40).toInt().coerceAtMost(170)
            canvas.drawBitmap(it, src, dst, bitmapPaint)
        }
        fill.shader = glowShader
        fill.alpha = (70 + (energy * 130) + kick * 55 + fever * 40).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        fill.shader = overlayShader
        fill.alpha = 255
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        fill.shader = null
        for (i in 0 until BOKEH) {
            val color = if (i % 3 == 0) laneBright[i % 4] else laneColor[i % 4]
            fill.color = alpha(color, (16 + energy * 38 + fever * 24).toInt())
            canvas.drawCircle(bokehX[i] * w, bokehY[i] * h, bokehR[i] * w * (1f + kick * 0.2f), fill)
        }
    }

    private fun drawLanes(canvas: Canvas) {
        for (i in 0..3) {
            val ambient = if (skin == GameSkin.FLAP || skin == GameSkin.ORRERY) 0.02f + energy * 0.05f else 0.16f + energy * 0.22f
            val strength = (ambient + laneFlash[i] * 0.7f + fever * 0.12f).coerceIn(0f, 1f)
            fill.shader = beamShader[i]
            fill.alpha = (strength * 255).toInt()
            canvas.drawRect(laneW * i + 1f, 0f, laneW * (i + 1) - 1f, hitY + tileH * 0.5f, fill)
        }
        fill.shader = null
        stroke.strokeWidth = density
        stroke.color = alpha(Color.WHITE, 26 + (energy * 30).toInt())
        for (i in 1..3) canvas.drawLine(laneW * i, 0f, laneW * i, h.toFloat(), stroke)
    }

    private fun drawTiles(canvas: Canvas) {
        if (count == 0) return
        var i = head
        while (i < count) {
            val y = hitY - (times[i] - nowMs).toFloat() * pxPerMs
            if (y < -tileH) break
            if (y > h + tileH) { i++; continue }
            val s = state[i].toInt()
            if (s != 1) {
                val lane = lanes[i].toInt()
                val left = laneW * lane + pad
                val right = laneW * (lane + 1) - pad
                // Chords get a bar between their tiles so the pair reads as one beat.
                if (i + 1 < count && times[i + 1] == times[i] && state[i + 1].toInt() != 1) {
                    stroke.strokeWidth = 6f * density
                    stroke.color = alpha(Color.WHITE, 90)
                    stroke.strokeCap = Paint.Cap.ROUND
                    canvas.drawLine(laneW * lane + laneW / 2f, y, laneW * lanes[i + 1] + laneW / 2f, y, stroke)
                    stroke.strokeCap = Paint.Cap.BUTT
                }
                val near = (1f - abs(times[i] - nowMs).toFloat() / 260f).coerceIn(0f, 1f)
                val failing = s.toInt() == 2
                val body = if (failing) {
                    if ((clockTime * 8f).toInt() % 2 == 0) 0xFFFF3B5C.toInt() else 0xFFB3122E.toInt()
                } else blend(laneColor[lane], laneBright[lane], near * 0.55f + fever * 0.2f)
                rect.set(left, y - tileH / 2f, right, y + tileH / 2f)
                if (skin != GameSkin.CLASSIC) {
                    painter.tile(canvas, skin, rect, lane, near, clockTime, failing)
                    i++
                    continue
                }
                // Soft glow: two wider, fainter copies underneath.
                fill.color = alpha(body, 38)
                canvas.drawRoundRect(rect.left - 7f * density, rect.top - 7f * density,
                    rect.right + 7f * density, rect.bottom + 7f * density, corner + 6f * density, corner + 6f * density, fill)
                fill.color = alpha(body, 80)
                canvas.drawRoundRect(rect.left - 3f * density, rect.top - 3f * density,
                    rect.right + 3f * density, rect.bottom + 3f * density, corner + 3f * density, corner + 3f * density, fill)
                fill.color = body
                canvas.drawRoundRect(rect, corner, corner, fill)
                // Shaded lower edge and a bright top, so the tile looks like a glossy key.
                fill.color = alpha(Color.BLACK, 46)
                canvas.drawRoundRect(rect.left, rect.bottom - tileH * 0.2f, rect.right, rect.bottom, corner, corner, fill)
                fill.color = alpha(Color.WHITE, 70 + (near * 70).toInt())
                canvas.drawRoundRect(rect.left + 5f * density, rect.top + 5f * density, rect.right - 5f * density,
                    rect.top + tileH * 0.36f, corner * 0.7f, corner * 0.7f, fill)
                if (near > 0f || failing) {
                    stroke.strokeWidth = 2f * density
                    stroke.color = alpha(Color.WHITE, (80 + near * 150).toInt())
                    canvas.drawRoundRect(rect, corner, corner, stroke)
                }
            }
            i++
        }
    }

    private fun drawHitLine(canvas: Canvas) {
        fill.shader = null
        for (i in 0..3) {
            val left = laneW * i + pad
            val right = laneW * (i + 1) - pad
            val lit = laneFlash[i]
            fill.color = alpha(laneColor[i], (70 + lit * 150).toInt())
            rect.set(left, hitY - 4f * density, right, hitY + 4f * density)
            canvas.drawRoundRect(rect, 4f * density, 4f * density, fill)
            fill.color = alpha(Color.WHITE, (110 + lit * 145).toInt())
            rect.set(left + 6f * density, hitY - 1.5f * density, right - 6f * density, hitY + 1.5f * density)
            canvas.drawRoundRect(rect, 2f * density, 2f * density, fill)
        }
    }

    private fun drawEffects(canvas: Canvas) {
        fill.shader = null
        for (i in 0 until RINGS) {
            val life = rlife[i]
            if (life <= 0f) continue
            val grow = 1f - life
            stroke.strokeWidth = (4f - grow * 3f) * density
            stroke.color = alpha(rcolor[i], (life * 230).toInt())
            canvas.drawCircle(rx[i], ry[i], (laneW * 0.25f + grow * laneW * 0.75f), stroke)
        }
        for (i in 0 until PARTICLES) {
            val life = plife[i]
            if (life <= 0f) continue
            fill.color = alpha(pcolor[i], (min(1f, life / pmax[i] * 1.4f) * 255).toInt())
            canvas.drawCircle(px[i], py[i], psize[i] * (0.4f + 0.6f * life / pmax[i]), fill)
        }
        text.setShadowLayer(8f * density, 0f, 0f, 0xAA000000.toInt())
        for (i in 0 until POPUPS) {
            val life = wordLife[i]
            val word = wordText[i] ?: continue
            if (life <= 0f) continue
            val pop = 1f + (1f - min(1f, (1f - life) * 7f)) * 0.5f
            text.textSize = 21f * density * pop
            text.color = alpha(wordColor[i], (min(1f, life * 2f) * 255).toInt())
            canvas.drawText(word, wordX[i], wordY[i], text)
        }
        text.clearShadowLayer()
    }

    private fun drawHud(canvas: Canvas) {
        val top = topInset.toFloat()
        // Song progress.
        val barY = top + 12f * density
        fill.color = alpha(Color.WHITE, 40)
        rect.set(16f * density, barY, w - 16f * density, barY + 4f * density)
        canvas.drawRoundRect(rect, 2f * density, 2f * density, fill)
        val progress = barProgress()
        if (progress > 0f) {
            fill.color = accent
            rect.set(16f * density, barY, 16f * density + (w - 32f * density) * progress, barY + 4f * density)
            canvas.drawRoundRect(rect, 2f * density, 2f * density, fill)
        }
        for (i in 1..3) {
            val reached = progress >= i / 3f - 0.001f
            fill.color = if (reached) 0xFFFFC53D.toInt() else 0xFF5A5368.toInt()
            drawStar(canvas, 16f * density + (w - 32f * density) * i / 3f, barY + 2f * density,
                (if (reached) 11f else 9f) * density)
        }
        // How the last tap went.
        text.setShadowLayer(10f * density, 0f, 0f, 0x99000000.toInt())
        if (verdictLife > 0f) {
            text.color = alpha(verdictColor, (min(1f, verdictLife * 2.5f) * 255).toInt())
            text.textSize = 34f * density * (1f + comboBump * 0.25f)
            canvas.drawText(verdict, w / 2f, top + 62f * density, text)
        }
        text.textSize = 12f * density
        text.color = alpha(Color.WHITE, 170)
        val tier = multiplier() - 1
        canvas.drawText(if (fever > 0.5f) FEVER_TEXT[tier] else MULT_TEXT[tier], w / 2f, top + 82f * density, text)
        // Combo, large and in the middle where the eyes already are.
        if (combo >= 2 && phase != FAILED) {
            val scale = 1f + comboBump * 0.35f
            text.textSize = 64f * density * scale
            text.color = alpha(Color.WHITE, 46 + (comboBump * 60).toInt())
            val comboLen = writeNumber(combo)
            canvas.drawText(digits, digits.size - comboLen, comboLen, w / 2f, h * 0.36f, text)
            text.textSize = 13f * density
            text.color = alpha(Color.WHITE, 90)
            canvas.drawText("COMBO", w / 2f, h * 0.36f + 24f * density, text)
        }
        // The count in.
        if (phase == COUNTDOWN && countdown > 0f) {
            val whole = kotlin.math.ceil(countdown).toInt()
            val frac = countdown - (whole - 1)
            text.textSize = (110f + (1f - frac) * 40f) * density
            text.color = alpha(Color.WHITE, (frac.coerceIn(0f, 1f) * 255).toInt())
            canvas.drawText(COUNT_TEXT[whole.coerceIn(0, 5)], w / 2f, h * 0.45f, text)
        }
        text.clearShadowLayer()
    }

    /** Writes [value] with thousands separators at the end of [digits] without making any garbage. */
    private fun writeNumber(value: Int): Int {
        var v = max(0, value)
        var pos = digits.size
        var group = 0
        do {
            if (group == 3) { digits[--pos] = ','; group = 0 }
            digits[--pos] = '0' + v % 10
            v /= 10
            group++
        } while (v > 0 && pos > 1)
        return digits.size - pos
    }

    // Effects -------------------------------------------------------------------

    private fun judge(label: String, color: Int) {
        verdict = label
        verdictColor = color
        verdictLife = 1f
    }

    private fun drawStar(canvas: Canvas, x: Float, y: Float, radius: Float) {
        star.rewind()
        for (k in 0 until 10) {
            val angle = (-Math.PI / 2 + k * Math.PI / 5).toFloat()
            val r = if (k % 2 == 0) radius else radius * 0.46f
            val px = x + kotlin.math.cos(angle) * r
            val py = y + sin(angle) * r
            if (k == 0) star.moveTo(px, py) else star.lineTo(px, py)
        }
        star.close()
        canvas.drawPath(star, fill)
    }

    /** Dots thrown inwards from both edges, together with the ones from the hit line. */
    private fun sideSparks(a: Int, b: Int, n: Int) {
        for (k in 0 until n * 2) {
            val left = k % 2 == 0
            val i = pnext
            spark(if (left) 0f else w.toFloat(), hitY - random.nextFloat() * hitY * 0.55f, if (k % 4 < 2) a else b)
            pvx[i] = (if (left) 1f else -1f) * (50f + random.nextFloat() * 170f) * density
        }
    }

    private fun word(label: String, x: Float, y: Float, color: Int) {
        val i = wnext
        wnext = (wnext + 1) % POPUPS
        wordText[i] = label
        wordX[i] = x.coerceIn(laneW, w - laneW)
        wordY[i] = y
        wordLife[i] = 1f
        wordColor[i] = color
    }

    private fun ring(x: Float, y: Float, color: Int) {
        val i = rnext
        rnext = (rnext + 1) % RINGS
        rx[i] = x
        ry[i] = y
        rlife[i] = 1f
        rcolor[i] = color
    }

    private fun burst(x: Float, y: Float, a: Int, b: Int, n: Int) {
        val extra = if (fever > 0.5f) n / 2 else 0
        for (k in 0 until n + extra) {
            val i = pnext
            pnext = (pnext + 1) % PARTICLES
            val angle = -Math.PI.toFloat() * (0.08f + random.nextFloat() * 0.84f)
            val speed = (160f + random.nextFloat() * 520f) * density
            px[i] = x + (random.nextFloat() - 0.5f) * laneW * 0.5f
            py[i] = y
            pvx[i] = kotlin.math.cos(angle) * speed
            pvy[i] = sin(angle) * speed
            pmax[i] = 0.45f + random.nextFloat() * 0.5f
            plife[i] = pmax[i]
            psize[i] = (2f + random.nextFloat() * 4.5f) * density
            pcolor[i] = if (k % 2 == 0) a else b
        }
    }

    private fun spark(x: Float, y: Float, color: Int) {
        val i = pnext
        pnext = (pnext + 1) % PARTICLES
        px[i] = x
        py[i] = y
        pvx[i] = (random.nextFloat() - 0.5f) * 60f * density
        pvy[i] = -(180f + random.nextFloat() * 260f) * density
        pmax[i] = 0.5f + random.nextFloat() * 0.5f
        plife[i] = pmax[i]
        psize[i] = (1.5f + random.nextFloat() * 2.5f) * density
        pcolor[i] = color
    }
}
