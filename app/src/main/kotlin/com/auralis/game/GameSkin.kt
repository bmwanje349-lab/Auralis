package com.auralis

import android.content.Context
import android.content.res.Resources
import android.graphics.*
import android.graphics.Paint.Style
import android.view.View
import kotlin.math.*

/** The looks of the game. [lanes] is empty for Classic, which takes its colours from the song's cover. */
internal enum class GameSkin(val title: String, val price: Int, val base: Int, val lanes: IntArray) {
    CLASSIC("Classic", 0, 0, intArrayOf()),
    KITENGE("Kitenge", 600, 0xFF14163A.toInt(), intArrayOf(0xFFE8462B.toInt(), 0xFFF2A81D.toInt(), 0xFF139A74.toInt(), 0xFF2F6BD8.toInt())),
    MIXTAPE("Mixtape", 1200, 0xFF241318.toInt(), intArrayOf(0xFFFF6B4A.toInt(), 0xFFFFB347.toInt(), 0xFFF2E3C6.toInt(), 0xFF5BC0B4.toInt())),
    REEF("Night Reef", 2000, 0xFF031A24.toInt(), intArrayOf(0xFF3CF2D0.toInt(), 0xFF58B8FF.toInt(), 0xFFB48CFF.toInt(), 0xFFFF7EC1.toInt())),
    GILDED("Gilded", 3000, 0xFF0B0A08.toInt(), intArrayOf(0xFFD9AE55.toInt(), 0xFFF1D48A.toInt(), 0xFFE8C16A.toInt(), 0xFFC7953B.toInt())),
    // A price below zero means the skin comes only with premium.
    BARKCLOTH("Barkcloth", -1, 0xFF3A1C10.toInt(), intArrayOf(0xFFD9774A.toInt(), 0xFFF0C081.toInt(), 0xFFE39A52.toInt(), 0xFFC9653F.toInt())),
    KINTSUGI("Kintsugi", -1, 0xFF0E1A2B.toInt(), intArrayOf(0xFF8FC9BC.toInt(), 0xFFE9E4D8.toInt(), 0xFFE08466.toInt(), 0xFF7397DE.toInt())),
    GLASS("Stained Glass", -1, 0xFF0A0710.toInt(), intArrayOf(0xFFE23B4E.toInt(), 0xFFF2B134.toInt(), 0xFF1FA97A.toInt(), 0xFF3B6FE0.toInt())),
    VINYL("Vinyl", -1, 0xFF101012.toInt(), intArrayOf(0xFFF25C54.toInt(), 0xFFF7B538.toInt(), 0xFF4ECDC4.toInt(), 0xFFD6D3E0.toInt())),
    // Painted scenes with their own tile art, meant for premium.
    AURORA("Aurora Peaks", -1, 0xFF07182E.toInt(), intArrayOf(0xFF3DFFB0.toInt(), 0xFF41D9FF.toInt(), 0xFF8E7CFF.toInt(), 0xFFFF6FD8.toInt())),
    NEON("Neon Rain", -1, 0xFF150A2E.toInt(), intArrayOf(0xFFFF2E97.toInt(), 0xFF00F0FF.toInt(), 0xFFFFD23F.toInt(), 0xFF9D4DFF.toInt())),
    LAVA("Volcano", -1, 0xFF2A0705.toInt(), intArrayOf(0xFFFF4A1C.toInt(), 0xFFFFB020.toInt(), 0xFFFF7A18.toInt(), 0xFFFF2D55.toInt())),
    CRYSTAL("Crystal Cavern", -1, 0xFF0C0A24.toInt(), intArrayOf(0xFF2FC8E8.toInt(), 0xFFB455F0.toInt(), 0xFF2FD89A.toInt(), 0xFFF0508C.toInt())),
    // Moving scenes drawn in code by LivePainter.
    CRANES("Paper Cranes", -1, 0xFF241B3F.toInt(), intArrayOf(0xFFFF6F61.toInt(), 0xFFFFC15E.toInt(), 0xFF6FD6B8.toInt(), 0xFF8C9BFF.toInt())),
    FLAP("Departures", -1, 0xFF101216.toInt(), intArrayOf(0xFFFFB300.toInt(), 0xFFFF5A36.toInt(), 0xFF35C2A1.toInt(), 0xFF4C8DFF.toInt())),
    STORM("Long Rains", -1, 0xFF0B1324.toInt(), intArrayOf(0xFF7DF9FF.toInt(), 0xFFB69CFF.toInt(), 0xFFFFE66D.toInt(), 0xFF5CFFA8.toInt())),
    ORRERY("Orrery", -1, 0xFF070A18.toInt(), intArrayOf(0xFFE8A65D.toInt(), 0xFF5FC6C9.toInt(), 0xFFD86A8B.toInt(), 0xFF8F8CF2.toInt()))
}

/**
 * Draws a skin. Still art (the backdrop base, one tile per lane, medallions, glows) is painted into bitmaps once,
 * so frames only move those pictures and add light, and a round allocates nothing.
 */
internal class SkinPainter(private val res: Resources) {
    private val scenes = ScenePainter(res)
    private val moving = LivePainter()
    private val flight = FlightPainter(res)
    private val voyage = VoyagePainter(res)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val path = Path()
    private val box = RectF()
    private var skin = GameSkin.CLASSIC
    private var w = 0f
    private var h = 0f
    private var tw = 0f
    private var th = 0f
    private var base: Bitmap? = null
    private var wheel: Bitmap? = null
    private val sprites = arrayOfNulls<Bitmap>(4)
    private val glows = arrayOfNulls<Bitmap>(5)
    private var beam: Shader? = null
    private var glint: Shader? = null
    private val gold = 0xFFE9C46A.toInt()

    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)

    private fun paint(color: Int): Paint {
        p.shader = null; p.xfermode = null; p.style = Style.FILL; p.color = color
        return p
    }

    private fun line(color: Int, width: Float): Paint = paint(color).apply { style = Style.STROKE; strokeWidth = width }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float, color: Int) = c.drawCircle(x, y, r, paint(color))

    private fun glow(c: Canvas, i: Int, x: Float, y: Float, r: Float, a: Int) {
        val g = glows[i] ?: return
        paint(-1).alpha = a.coerceIn(0, 255)
        p.xfermode = add
        box.set(x - r, y - r, x + r, y + r)
        c.drawBitmap(g, null, box, p)
        p.xfermode = null
    }

    private fun poly(x: Float, y: Float, r: Float, n: Int, inner: Float, turn: Float = 0f) {
        path.reset()
        for (k in 0 until n * 2) {
            val a = k * PI.toFloat() / n + turn
            val q = if (k % 2 == 0) r else r * inner
            if (k == 0) path.moveTo(x + cos(a) * q, y + sin(a) * q) else path.lineTo(x + cos(a) * q, y + sin(a) * q)
        }
        path.close()
    }

    private fun prepare(s: GameSkin) {
        if (s == skin && glows[0] != null) return
        skin = s
        base = null; wheel = null; w = 0f; tw = 0f
        for (i in 0..4) {
            val color = if (i == 4 || s.lanes.isEmpty()) Color.WHITE else s.lanes[i]
            glows[i] = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawCircle(48f, 48f, 48f, Paint().apply {
                    shader = RadialGradient(48f, 48f, 48f, intArrayOf(tint(color, 255), tint(color, 90), tint(color, 0)),
                        floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
                })
            }
        }
        val light = when (s) {
            GameSkin.GILDED, GameSkin.BARKCLOTH -> 0xFFFFC870.toInt()
            GameSkin.REEF -> 0xFF6EEBFF.toInt()
            else -> Color.WHITE
        }
        beam = LinearGradient(0f, 0f, 0f, 1f, tint(light, 110), tint(light, 0), Shader.TileMode.CLAMP)
        glint = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0, 0x88FFFFFF.toInt(), 0), null, Shader.TileMode.CLAMP)
    }

    // Still art ------------------------------------------------------------------

    private fun makeBase() {
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val top = when (skin) {
            GameSkin.KITENGE -> 0xFF2A1B63.toInt()
            GameSkin.MIXTAPE -> 0xFF14062E.toInt()
            GameSkin.REEF -> 0xFF0B6A86.toInt()
            GameSkin.GILDED -> 0xFF1D1810.toInt()
            GameSkin.BARKCLOTH -> 0xFF5A2A14.toInt()
            GameSkin.KINTSUGI -> 0xFF1B3152.toInt()
            GameSkin.GLASS -> 0xFF1A1030.toInt()
            else -> 0xFF23181F.toInt()
        }
        paint(-1).shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(top, skin.base, mix(skin.base, Color.BLACK, 0.7f)),
            null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        // Grain, veins or cracks, according to the material.
        val veins = when (skin) {
            GameSkin.GILDED -> 18
            GameSkin.KINTSUGI -> 9
            GameSkin.BARKCLOTH -> 70
            GameSkin.KITENGE -> 24
            else -> 0
        }
        for (v in 0 until veins) {
            val bark = skin == GameSkin.BARKCLOTH
            var x = hash(v) * w
            var y = if (bark) 0f else hash(v + 40) * h
            var a = if (bark) PI.toFloat() / 2f else hash(v + 80) * 6.28f
            path.reset(); path.moveTo(x, y)
            for (s in 1..36) {
                a += (hash(v * 50 + s) - 0.5f) * if (bark) 0.3f else 1.2f
                if (bark) a = a.coerceIn(1.3f, 1.85f)
                x += cos(a) * w * if (bark) 0.05f else 0.025f
                y += sin(a) * w * if (bark) 0.06f else 0.025f
                path.lineTo(x, y)
            }
            val color = when {
                bark -> if (v % 2 == 0) 0x55200800 else 0x40F0A060
                skin == GameSkin.KITENGE -> 0x2EFFF4DC
                else -> tint(gold, 60 + (hash(v + 7) * 120).toInt())
            }
            line(color, w * (0.002f + hash(v + 3) * 0.005f))
            if (skin == GameSkin.KINTSUGI || skin == GameSkin.GILDED) p.setShadowLayer(w * 0.02f, 0f, 0f, gold)
            c.drawPath(path, p)
            p.clearShadowLayer()
        }
        paint(-1).shader = RadialGradient(w / 2f, h * 0.4f, h * 0.75f, intArrayOf(0, 0, 0xB0000000.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        base = bmp
    }

    /** The big ornament that turns behind the tiles: record, rose window, medallion or filigree. */
    private fun makeWheel() {
        val d = (min(w, h) * 1.1f).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val m = d / 2f
        when (skin) {
            GameSkin.VINYL -> {
                dot(c, m, m, m * 0.98f, 0xFF060607.toInt())
                for (i in 0..44) c.drawCircle(m, m, m * (0.36f + i * 0.0135f), line(tint(Color.WHITE, if (i % 8 == 0) 50 else 18), d * 0.0018f))
                dot(c, m, m, m * 0.32f, skin.lanes[0])
                dot(c, m, m, m * 0.22f, skin.lanes[1])
                poly(m, m, m * 0.2f, 12, 0.6f); c.drawPath(path, paint(skin.base))
                dot(c, m, m, m * 0.04f, Color.WHITE)
            }
            GameSkin.GLASS -> {
                for (band in 3 downTo 1) {
                    val r = m * 0.32f * band
                    val n = 6 + band * 4
                    box.set(m - r, m - r, m + r, m + r)
                    for (i in 0 until n) {
                        val color = skin.lanes[(i + band) % 4]
                        paint(-1).shader = RadialGradient(m, m, r, mix(color, Color.WHITE, 0.45f), color, Shader.TileMode.CLAMP)
                        c.drawArc(box, i * 360f / n, 360f / n, true, p)
                        c.drawArc(box, i * 360f / n, 360f / n, true, line(0xFF0B0710.toInt(), d * 0.012f))
                        val a = (i + 0.5f) * 6.2832f / n
                        dot(c, m + cos(a) * r * 0.83f, m + sin(a) * r * 0.83f, r * 0.09f, mix(color, Color.WHITE, 0.6f))
                        c.drawCircle(m + cos(a) * r * 0.83f, m + sin(a) * r * 0.83f, r * 0.09f, line(0xFF0B0710.toInt(), d * 0.007f))
                    }
                }
                dot(c, m, m, m * 0.12f, skin.lanes[1])
            }
            else -> {
                for (ring in 3 downTo 1) {
                    val r = m * 0.29f * ring
                    val n = 8 + ring * 6
                    val color = if (skin == GameSkin.GILDED || skin == GameSkin.KINTSUGI) gold else skin.lanes[ring % 4]
                    c.drawCircle(m, m, r, line(tint(color, 230), d * 0.008f))
                    for (i in 0 until n) {
                        val a = i * 6.2832f / n
                        val x = m + cos(a) * r
                        val y = m + sin(a) * r
                        poly(x, y, d * 0.035f, if (skin == GameSkin.BARKCLOTH) 2 else 6, 0.4f, a)
                        c.drawPath(path, paint(tint(color, 200)))
                        dot(c, x, y, d * 0.007f, 0xFFFFF4DC.toInt())
                        c.drawCircle(m + cos(a) * r * 0.88f, m + sin(a) * r * 0.88f, d * 0.03f, line(tint(color, 130), d * 0.003f))
                    }
                }
            }
        }
        wheel = bmp
    }

    private fun spinWheel(c: Canvas, x: Float, y: Float, scale: Float, degrees: Float, a: Int) {
        val b = wheel ?: return
        c.save()
        c.translate(x, y); c.rotate(degrees); c.scale(scale, scale)
        paint(-1).alpha = a.coerceIn(0, 255)
        c.drawBitmap(b, -b.width / 2f, -b.height / 2f, p)
        c.restore()
    }

    // Moving backdrop -------------------------------------------------------------

    private fun shaft(c: Canvas, x: Float, y: Float, width: Float, angle: Float, length: Float, a: Int) {
        c.save()
        c.translate(x, y); c.rotate(angle); c.scale(width, length)
        paint(-1).alpha = a.coerceIn(0, 255)
        p.shader = beam; p.xfermode = add
        path.reset()
        path.moveTo(-0.3f, 0f); path.lineTo(0.3f, 0f); path.lineTo(1.3f, 1f); path.lineTo(-1.3f, 1f); path.close()
        c.drawPath(path, p)
        c.restore()
    }

    /** Drifting points of light in three depths; [rise] above zero goes up, below zero falls. */
    private fun dust(c: Canvas, time: Float, n: Int, rise: Float, size: Float, color: Int) {
        for (i in 0 until n) {
            val z = 0.3f + hash(i) * 0.7f
            val y = frac(hash(i + 100) - time * rise * z) * h
            val x = hash(i + 200) * w + sin(time * z + i) * w * 0.04f
            val tw = 0.55f + 0.45f * sin(time * 3f * z + i * 2f)
            dot(c, x, y, w * size * z, tint(color, (220 * z * tw).toInt()))
            if (i % 5 == 0) glowOf(c, color, x, y, w * size * z * 6f, (120 * tw).toInt())
        }
    }

    private fun glowOf(c: Canvas, color: Int, x: Float, y: Float, r: Float, a: Int) =
        glow(c, skin.lanes.indexOf(color).let { if (it < 0) 4 else it }, x, y, r, a)

    private fun jelly(c: Canvas, x: Float, y: Float, r: Float, lane: Int, time: Float) {
        val color = skin.lanes[lane]
        val pulse = 1f + sin(time * 2f + lane) * 0.1f
        glow(c, lane, x, y, r * 2.4f, 90)
        box.set(x - r * pulse, y - r / pulse, x + r * pulse, y + r / pulse)
        c.drawArc(box, 180f, 180f, true, paint(tint(color, 110)))
        c.drawArc(box, 180f, 180f, false, line(tint(Color.WHITE, 120), r * 0.05f))
        for (k in 0..8) {
            var px = x + (k - 4) * r * 0.21f * pulse
            var py = y
            for (s in 1..8) {
                val nx = x + (k - 4) * r * 0.21f + sin(time * 2f - s * 0.7f + k) * r * 0.035f * s
                val ny = y + s * r * 0.28f
                c.drawLine(px, py, nx, ny, line(tint(color, 130 - s * 12), r * 0.04f))
                px = nx; py = ny
            }
        }
    }

    /** The Orrery's card on the theme page: its live space cannot be relied on for a single still frame. */
    fun cover(c: Canvas, width: Float, height: Float) = voyage.cover(c, width, height)

    /** [song] and [length] are seconds into the round and its full length; only the Departures flight and the Orrery voyage follow them. */
    fun backdrop(c: Canvas, s: GameSkin, width: Float, height: Float, time: Float, beat: Float, song: Float = 0f, length: Float = 0f) {
        if (s == GameSkin.CLASSIC || width < 1f || height < 1f) return
        if (s == GameSkin.FLAP) { flight.backdrop(c, width, height, time, beat, song, length); return }
        if (s == GameSkin.ORRERY) { voyage.backdrop(c, width, height, time, beat, song, length); return }
        if (s.live) { moving.backdrop(c, s, width, height, time, beat); return }
        if (s.painted) { scenes.backdrop(c, s, width, height, time, beat); return }
        prepare(s)
        if (width != w || height != h) { w = width; h = height; base = null; wheel = null }
        if (base == null) makeBase()
        if (wheel == null) makeWheel()
        c.save()
        c.clipRect(0f, 0f, w, h)
        base?.let { c.drawBitmap(it, 0f, 0f, paint(-1)) }
        val cx = w / 2f
        val cy = h * 0.34f
        val kick = 1f + beat * 0.08f
        when (skin) {
            GameSkin.KITENGE -> {
                for (i in 0..5) shaft(c, cx, cy, w * 0.07f, i * 60f + time * 14f, h, 90 + (beat * 100).toInt())
                spinWheel(c, cx, cy, kick, time * 9f, 210)
                spinWheel(c, 0f, h * 0.75f, 0.6f * kick, -time * 16f, 150)
                spinWheel(c, w, h * 0.08f, 0.5f * kick, time * 20f, 150)
                for (row in 0..1) {
                    val y = h * (0.6f + row * 0.3f)
                    val step = w / 8f
                    val shift = frac(time * if (row == 0) 0.6f else -0.6f) * step * 2f
                    for (i in -2..10) {
                        val x = i * step + shift
                        path.reset(); path.moveTo(x, y); path.lineTo(x + step / 2f, y - step * 0.6f); path.lineTo(x + step, y); path.close()
                        c.drawPath(path, paint(tint(skin.lanes[(i + 8) % 4], 110)))
                    }
                }
                dust(c, time, 40, 0.05f, 0.006f, skin.lanes[1])
            }
            GameSkin.MIXTAPE -> {
                dust(c, time, 50, 0.008f, 0.004f, Color.WHITE)
                val horizon = h * 0.52f
                val r = w * 0.34f * kick
                glow(c, 0, cx, horizon - r * 0.55f, r * 2.2f, 150)
                paint(-1).shader = LinearGradient(0f, horizon - r * 1.5f, 0f, horizon, 0xFFFFE27A.toInt(), 0xFFFF2E88.toInt(), Shader.TileMode.CLAMP)
                c.drawCircle(cx, horizon - r * 0.55f, r, p)
                for (i in 0..6) {
                    val f = frac(i / 7f + time * 0.12f)
                    val y = horizon - r * (1f - f)
                    c.drawRect(cx - r, y, cx + r, y + r * 0.08f * f, paint(0xFF14062E.toInt()))
                }
                for (i in 0..23) {
                    val tall = h * (0.02f + 0.07f * abs(sin(time * (2f + i % 5) + i * 1.7f)) * (0.5f + beat))
                    c.drawRect(w * i / 24f, horizon - tall, w * (i + 0.75f) / 24f, horizon, paint(mix(0xFF2A0A55.toInt(), skin.lanes[i % 4], 0.3f)))
                }
                c.drawRect(0f, horizon, w, h, paint(0xFF0B0320.toInt()))
                for (i in 0..13) {
                    val f = frac(i / 14f + time * 0.45f)
                    val y = horizon + (h - horizon) * f * f
                    c.drawLine(0f, y, w, y, line(tint(0xFFFF3DAE.toInt(), (40 + 215 * f).toInt()), w * (0.002f + f * 0.006f)))
                }
                for (i in -8..8) c.drawLine(cx + i * w * 0.04f, horizon, cx + i * w * 0.3f, h, line(0x99FF3DAE.toInt(), w * 0.004f))
            }
            GameSkin.REEF -> {
                for (i in 0..6) shaft(c, w * i / 6f + sin(time * 0.4f + i * 2f) * w * 0.12f, 0f, w * 0.08f, -14f + sin(time * 0.3f + i) * 6f, h * 0.9f, 130 + (beat * 90).toInt())
                jelly(c, w * (0.26f + 0.1f * sin(time * 0.2f)), h * (0.3f + 0.06f * sin(time * 0.5f)), w * 0.17f, 2, time)
                jelly(c, w * (0.78f + 0.07f * cos(time * 0.25f)), h * (0.52f + 0.07f * sin(time * 0.4f)), w * 0.11f, 0, time + 2f)
                jelly(c, w * 0.6f, h * (1.1f - frac(time * 0.025f) * 1.3f), w * 0.07f, 3, time + 4f)
                for (i in 0..13) {
                    val x = (frac(time * 0.05f + hash(i) * 0.25f) * 1.6f - 0.3f) * w
                    val y = h * (0.14f + hash(i + 9) * 0.14f) + sin(time * 2f + i) * h * 0.008f
                    path.reset(); path.moveTo(x, y); path.quadTo(x - w * 0.02f, y - w * 0.012f, x - w * 0.045f, y)
                    path.lineTo(x - w * 0.06f, y - w * 0.012f); path.lineTo(x - w * 0.06f, y + w * 0.012f); path.lineTo(x - w * 0.045f, y)
                    path.quadTo(x - w * 0.02f, y + w * 0.012f, x, y); path.close()
                    c.drawPath(path, paint(0x996FD8E8.toInt()))
                }
                for (i in 0..15) {
                    var px = w * i / 15f
                    var py = h
                    for (k in 1..8) {
                        val nx = w * i / 15f + sin(time * 1.3f + i + k * 0.5f) * w * 0.008f * k
                        val ny = h - k * h * 0.024f * (1f + (i % 3) * 0.35f)
                        c.drawLine(px, py, nx, ny, line(tint(skin.lanes[i % 4], 80), w * 0.02f * (1f - k / 10f)))
                        px = nx; py = ny
                    }
                }
                dust(c, time, 70, 0.04f, 0.006f, 0xFFAAF0FF.toInt())
            }
            GameSkin.GILDED -> {
                for (i in 0..11) shaft(c, cx, cy, w * 0.045f, i * 30f - time * 8f, h, 55 + (beat * 90).toInt())
                spinWheel(c, cx, cy, kick, time * 7f, 220)
                spinWheel(c, cx, cy, 0.55f * kick, -time * 18f, 255)
                glow(c, 1, cx, cy, w * 0.4f, 90 + (beat * 120).toInt())
                shaft(c, (frac(time * 0.14f) * 2.6f - 0.8f) * w, 0f, w * 0.12f, -30f, h * 1.3f, 150)
                dust(c, time, 80, -0.03f, 0.005f, 0xFFFFE7A8.toInt())
            }
            GameSkin.BARKCLOTH -> {
                spinWheel(c, cx, cy, kick, time * 6f, 190)
                for (i in 0..2) {
                    val f = frac(time * 0.5f + i / 3f)
                    c.drawCircle(cx, cy, w * (0.1f + f * 0.7f), line(tint(0xFFF0C081.toInt(), ((1f - f) * 120).toInt()), w * 0.012f * (1f - f)))
                }
                for (i in 0..6) {
                    val x = w * i / 6f
                    val flick = 0.75f + 0.25f * sin(time * 7f + i * 2.3f) * sin(time * 3f + i)
                    glow(c, 2, x, h, w * 0.35f * flick * kick, 210)
                    glow(c, 0, x + sin(time * 2f + i) * w * 0.04f, h - w * 0.06f, w * 0.2f * flick, 200)
                }
                dust(c, time, 70, 0.09f, 0.007f, 0xFFFFB35C.toInt())
            }
            GameSkin.KINTSUGI -> {
                glow(c, 1, w * 0.72f, h * 0.17f, w * 0.45f, 120 + (beat * 80).toInt())
                dot(c, w * 0.72f, h * 0.17f, w * 0.13f, 0xFFF3EEDF.toInt())
                spinWheel(c, cx, h * 0.55f, kick, time * 4f, 80)
                for (i in 0..8) {
                    val f = frac(time * 0.18f + hash(i + 3))
                    glow(c, 4, hash(i) * w + sin(f * 8f + i) * w * 0.08f, f * h, w * 0.05f * sin(f * PI.toFloat()), 230)
                }
                for (i in 0..34) {
                    val z = 0.4f + hash(i) * 0.6f
                    val x = frac(hash(i + 50) + time * 0.03f * z) * w * 1.2f - w * 0.1f + sin(time + i) * w * 0.05f
                    val y = frac(hash(i + 60) + time * 0.07f * z) * h
                    c.save(); c.translate(x, y); c.rotate(time * 90f * z + i * 30f); c.scale(1f, 0.4f + 0.6f * abs(sin(time * 2f + i)))
                    box.set(-w * 0.022f * z, -w * 0.013f * z, w * 0.022f * z, w * 0.013f * z)
                    c.drawOval(box, paint(tint(0xFFFFB7C9.toInt(), (230 * z).toInt())))
                    c.restore()
                }
            }
            GameSkin.GLASS -> {
                for (i in 0..7) shaft(c, cx, cy, w * 0.08f, i * 45f + time * 11f, h, 70 + (beat * 90).toInt())
                spinWheel(c, cx, cy, kick, time * 5f, 200)
                for (i in 0..3) glow(c, i, cx + cos(time * 0.7f + i * 1.57f) * w * 0.33f, cy + sin(time * 0.7f + i * 1.57f) * w * 0.33f, w * 0.32f, 130)
                dust(c, time, 45, 0.02f, 0.004f, Color.WHITE)
            }
            GameSkin.VINYL -> {
                for (i in 0..47) {
                    val a = i * 6.2832f / 48f + time * 0.2f
                    val r = w * 0.56f
                    val len = w * (0.03f + 0.17f * abs(sin(time * (3f + i % 4) + i * 0.9f)) * (0.5f + beat * 0.8f))
                    c.drawLine(cx + cos(a) * r, cy + sin(a) * r, cx + cos(a) * (r + len), cy + sin(a) * (r + len), line(tint(skin.lanes[i % 4], 220), w * 0.022f))
                }
                spinWheel(c, cx, cy, kick, time * 200f, 255)
                shaft(c, cx, cy, w * 0.14f, -40f + sin(time) * 8f, w * 0.6f, 120)
                shaft(c, cx, cy, w * 0.14f, 140f + sin(time) * 8f, w * 0.6f, 120)
                dust(c, time, 35, 0.04f, 0.005f, skin.lanes[1])
            }
            else -> Unit
        }
        c.restore()
    }

    // Tiles -----------------------------------------------------------------------

    private fun makeTile(lane: Int): Bitmap {
        val pad = tw * 0.3f
        val bmp = Bitmap.createBitmap((tw + pad * 2).toInt(), (th + pad * 2).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val color = skin.lanes[lane]
        val r = RectF(pad, pad, pad + tw, pad + th)
        val x = r.centerX()
        val y = r.centerY()
        val u = min(tw, th)
        fun body(corner: Float, a: Int, b: Int, halo: Int = color) {
            paint(-1).shader = LinearGradient(r.left, r.top, r.right, r.bottom, intArrayOf(mix(a, Color.WHITE, 0.4f), a, b),
                null, Shader.TileMode.CLAMP)
            p.setShadowLayer(u * 0.22f, 0f, 0f, halo)
            c.drawRoundRect(r, corner, corner, p)
            p.clearShadowLayer()
        }
        fun gem(cy: Float, s: Float) {
            for (k in 0..7) {
                val a0 = k * 0.7854f
                val a1 = a0 + 0.7854f
                path.reset()
                path.moveTo(x + cos(a0) * s, cy + sin(a0) * s); path.lineTo(x + cos(a1) * s, cy + sin(a1) * s)
                path.lineTo(x + cos(a1) * s * 0.5f, cy + sin(a1) * s * 0.5f); path.lineTo(x + cos(a0) * s * 0.5f, cy + sin(a0) * s * 0.5f); path.close()
                c.drawPath(path, paint(if (k > 3) mix(color, Color.WHITE, (k - 3) * 0.18f) else mix(color, Color.BLACK, k * 0.14f)))
            }
            paint(-1).shader = LinearGradient(x - s / 2f, cy - s / 2f, x + s / 2f, cy + s / 2f, Color.WHITE, color, Shader.TileMode.CLAMP)
            c.drawCircle(x, cy, s * 0.5f, p)
        }
        val deep = mix(color, Color.BLACK, 0.55f)
        when (skin) {
            GameSkin.KITENGE -> {
                body(u * 0.16f, color, deep)
                for (i in 0..5) for (edge in 0..1) {
                    val y0 = if (edge == 0) r.top + u * 0.06f else r.bottom - u * 0.06f
                    val s = tw * 0.9f / 6f
                    val x0 = r.left + tw * 0.05f + i * s
                    path.reset(); path.moveTo(x0, y0); path.lineTo(x0 + s / 2f, y0 + if (edge == 0) u * 0.16f else -u * 0.16f); path.lineTo(x0 + s, y0); path.close()
                    c.drawPath(path, paint(0xFF14163A.toInt()))
                }
                for (k in 0..3) {
                    poly(x, y, u * (0.42f - k * 0.09f), 14 - k * 2, 0.72f, k * 0.2f)
                    c.drawPath(path, paint(intArrayOf(0xFF14163A.toInt(), 0xFFFFF4DC.toInt(), deep, gold)[k]))
                }
                gem(y, u * 0.1f)
                for (i in 0..11) {
                    dot(c, r.left + u * 0.08f, r.top + th * (0.2f + i * 0.055f), u * 0.022f, 0xFFFFF4DC.toInt())
                    dot(c, r.right - u * 0.08f, r.top + th * (0.2f + i * 0.055f), u * 0.022f, 0xFFFFF4DC.toInt())
                }
            }
            GameSkin.MIXTAPE -> {
                body(u * 0.1f, color, deep)
                box.set(r.left + u * 0.09f, r.top + u * 0.09f, r.right - u * 0.09f, r.bottom - th * 0.2f)
                c.drawRoundRect(box, u * 0.07f, u * 0.07f, paint(0xFFF7ECD2.toInt()))
                for (i in 0..2) c.drawRect(box.left, box.top + th * (0.05f + i * 0.045f), box.right, box.top + th * (0.075f + i * 0.045f),
                    paint(intArrayOf(0xFFFF2E88.toInt(), 0xFFFFB347.toInt(), 0xFF2BB7A9.toInt())[i]))
                c.drawRoundRect(r.left + tw * 0.16f, y - u * 0.13f, r.right - tw * 0.16f, y + u * 0.17f, u * 0.15f, u * 0.15f, paint(0xFF1A0B14.toInt()))
                path.reset(); path.moveTo(x - tw * 0.3f, r.bottom); path.lineTo(x - tw * 0.22f, r.bottom - th * 0.14f)
                path.lineTo(x + tw * 0.22f, r.bottom - th * 0.14f); path.lineTo(x + tw * 0.3f, r.bottom); path.close()
                c.drawPath(path, paint(0xAA1A0B14.toInt()))
                for (i in -1..1) dot(c, x + i * tw * 0.14f, r.bottom - th * 0.06f, u * 0.03f, 0xFFF7ECD2.toInt())
            }
            GameSkin.REEF -> {
                val mid = r.top + th * 0.58f
                path.reset(); path.moveTo(r.left, mid)
                path.cubicTo(r.left, r.top - th * 0.17f, r.right, r.top - th * 0.17f, r.right, mid)
                for (k in 0..4) {
                    val a = r.right - k * tw / 5f
                    path.quadTo(a - tw / 10f, mid - th * 0.1f, a - tw / 5f, mid)
                }
                path.close()
                paint(-1).shader = RadialGradient(x, r.top + th * 0.2f, tw * 0.75f, intArrayOf(Color.WHITE, color, tint(color, 90)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                p.setShadowLayer(u * 0.25f, 0f, 0f, color)
                c.drawPath(path, p)
                p.clearShadowLayer()
                c.drawPath(path, line(tint(Color.WHITE, 200), u * 0.022f))
                for (k in -3..3) {
                    path.reset(); path.moveTo(x, r.top + th * 0.07f)
                    path.quadTo(x + k * tw * 0.14f, r.top + th * 0.2f, x + k * tw * 0.15f, mid - th * 0.08f)
                    c.drawPath(path, line(tint(Color.WHITE, 90), u * 0.012f))
                }
                for (k in 0..3) dot(c, x + cos(k * 1.57f + 0.8f) * tw * 0.13f, r.top + th * 0.28f + sin(k * 1.57f + 0.8f) * tw * 0.1f, tw * 0.065f, 0xAAFFFFFF.toInt())
            }
            GameSkin.GILDED -> {
                fun plate(d: Float) {
                    val s = tw * 0.17f
                    path.reset(); path.moveTo(r.left + s, r.top + d); path.lineTo(r.right - s, r.top + d)
                    path.lineTo(r.right - d, r.top + s); path.lineTo(r.right - d, r.bottom - s); path.lineTo(r.right - s, r.bottom - d)
                    path.lineTo(r.left + s, r.bottom - d); path.lineTo(r.left + d, r.bottom - s); path.lineTo(r.left + d, r.top + s); path.close()
                }
                val metal = LinearGradient(r.left, r.top, r.right, r.bottom, intArrayOf(0xFFFFF6C9.toInt(), 0xFFC8912F.toInt(), 0xFFFFE69A.toInt(),
                    0xFF8A5A12.toInt(), 0xFFE9BD58.toInt(), 0xFF6B430A.toInt()), null, Shader.TileMode.CLAMP)
                paint(-1).shader = metal; p.setShadowLayer(u * 0.2f, 0f, 0f, gold); plate(0f); c.drawPath(path, p); p.clearShadowLayer()
                plate(tw * 0.07f); c.drawPath(path, paint(0xFF6B470D.toInt()))
                paint(-1).shader = RadialGradient(x, y, th * 0.6f, 0xFF2B2010.toInt(), 0xFF050403.toInt(), Shader.TileMode.CLAMP)
                plate(tw * 0.11f); c.drawPath(path, p)
                for (k in 0 until 28) {
                    val a = k * 0.2244f
                    val q = if (k % 2 == 0) 0.36f else 0.3f
                    c.drawLine(x + cos(a) * tw * 0.22f, y + sin(a) * th * 0.21f, x + cos(a) * tw * q, y + sin(a) * th * q, line(gold, u * 0.014f))
                }
                c.drawCircle(x, y, tw * 0.23f, line(gold, u * 0.03f))
                gem(y, tw * 0.19f)
            }
            GameSkin.BARKCLOTH -> {
                body(u * 0.06f, mix(color, 0xFF7A3A18.toInt(), 0.35f), deep)
                for (i in 1..14) {
                    val gx = r.left + tw * i / 15f
                    c.drawLine(gx, r.top, gx + (hash(i) - 0.5f) * u * 0.1f, r.bottom, line(0x33200800, u * 0.012f))
                }
                for (k in -1..1) {
                    val dy = y + k * th * 0.28f
                    val s = u * if (k == 0) 0.3f else 0.17f
                    poly(x, dy, s, 2, 1f); c.drawPath(path, paint(0xFF1B0B05.toInt()))
                    poly(x, dy, s * 0.72f, 2, 1f); c.drawPath(path, line(gold, u * 0.022f))
                    if (k == 0) gem(dy, s * 0.4f) else dot(c, x, dy, s * 0.26f, color)
                }
                for (i in 0..10) for (side in 0..1) {
                    val sx = if (side == 0) r.left + u * 0.09f else r.right - u * 0.09f
                    c.drawLine(sx, r.top + th * (0.06f + i * 0.083f), sx, r.top + th * (0.1f + i * 0.083f), line(0xFFFFF4DC.toInt(), u * 0.025f))
                }
            }
            GameSkin.KINTSUGI -> {
                body(u * 0.22f, color, mix(color, 0xFF0E1A2B.toInt(), 0.65f))
                c.drawRoundRect(r.left + tw * 0.1f, r.top + th * 0.07f, r.left + tw * 0.24f, r.top + th * 0.45f, u * 0.08f, u * 0.08f, paint(0x55FFFFFF))
                path.reset()
                path.moveTo(r.left, y + th * 0.14f); path.lineTo(x - tw * 0.18f, y); path.lineTo(x - tw * 0.02f, y + th * 0.09f)
                path.lineTo(x + tw * 0.16f, y - th * 0.13f); path.lineTo(r.right, y - th * 0.2f)
                path.moveTo(x - tw * 0.02f, y + th * 0.09f); path.lineTo(x + tw * 0.12f, y + th * 0.3f); path.lineTo(x, r.bottom)
                path.moveTo(x + tw * 0.16f, y - th * 0.13f); path.lineTo(x - tw * 0.04f, y - th * 0.33f); path.lineTo(x + tw * 0.08f, r.top)
                line(gold, u * 0.06f).setShadowLayer(u * 0.1f, 0f, 0f, gold); c.drawPath(path, p); p.clearShadowLayer()
                c.drawPath(path, line(0xFFFFF3C4.toInt(), u * 0.018f))
            }
            GameSkin.GLASS -> {
                val shoulder = r.top + th * 0.34f
                val lead = 0xFF120D16.toInt()
                path.reset(); path.moveTo(r.left, r.bottom); path.lineTo(r.left, shoulder)
                path.quadTo(r.left, r.top + th * 0.08f, x, r.top); path.quadTo(r.right, r.top + th * 0.08f, r.right, shoulder)
                path.lineTo(r.right, r.bottom); path.close()
                paint(-1).shader = RadialGradient(x, shoulder, th * 0.7f, mix(color, Color.WHITE, 0.55f), mix(color, Color.BLACK, 0.3f), Shader.TileMode.CLAMP)
                p.setShadowLayer(u * 0.25f, 0f, 0f, color); c.drawPath(path, p); p.clearShadowLayer()
                c.drawPath(path, line(lead, u * 0.07f))
                for (k in 0..7) {
                    val a = k * 0.7854f
                    c.drawLine(x, shoulder, x + cos(a) * tw * 0.47f, shoulder + sin(a) * tw * 0.47f, line(lead, u * 0.03f))
                }
                for (f in floatArrayOf(0.66f, 0.83f)) c.drawLine(r.left, r.top + th * f, r.right, r.top + th * f, line(lead, u * 0.03f))
                c.drawLine(x, shoulder + tw * 0.4f, x, r.bottom, line(lead, u * 0.03f))
                gem(shoulder, tw * 0.22f)
                c.drawCircle(x, shoulder, tw * 0.22f, line(lead, u * 0.045f))
            }
            GameSkin.VINYL -> {
                val disc = tw * 0.44f
                val dy = r.top + disc + u * 0.02f
                p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true
                dot(c, x, dy, disc, 0xFF0A0A0C.toInt())
                for (i in 0..5) c.drawCircle(x, dy, disc * (0.45f + i * 0.095f), line(0x44FFFFFF, u * 0.008f))
                dot(c, x, dy, disc * 0.34f, color)
                dot(c, x, dy, u * 0.025f, Color.WHITE)
                val sleeve = r.top + th * 0.44f
                paint(-1).shader = LinearGradient(r.left, sleeve, r.right, r.bottom, mix(color, Color.WHITE, 0.3f), deep, Shader.TileMode.CLAMP)
                p.setShadowLayer(u * 0.18f, 0f, -u * 0.04f, 0xCC000000.toInt())
                c.drawRoundRect(r.left, sleeve, r.right, r.bottom, u * 0.05f, u * 0.05f, p)
                p.clearShadowLayer()
                for (i in 1..4) c.drawCircle(x, r.bottom, tw * 0.13f * i, line(tint(0xFFFFF4DC.toInt(), 190 - i * 30), u * 0.035f))
            }
            else -> Unit
        }
        return bmp
    }

    /** One tile filling [r]; [near] rises to 1 as it reaches the line, and a missed tile is washed red. */
    fun tile(c: Canvas, s: GameSkin, r: RectF, lane: Int, near: Float, time: Float, failing: Boolean = false) {
        if (s == GameSkin.CLASSIC || r.width() < 1f || r.height() < 1f) return
        if (s.live) { moving.tile(c, s, r, lane, near, time, failing); return }
        if (s.painted) { scenes.tile(c, s, r, lane, near, time, failing); return }
        prepare(s)
        if (r.width() != tw || abs(r.height() - th) > 1f) { tw = r.width(); th = r.height(); sprites.fill(null) }
        val sprite = sprites[lane] ?: makeTile(lane).also { sprites[lane] = it }
        val x = r.centerX()
        val pad = tw * 0.3f
        glow(c, lane, x, r.centerY(), th * (0.62f + near * 0.2f), 70 + (near * 120).toInt())
        // A comet trail above the tile.
        shaft(c, x, r.top + th * 0.2f, tw * 0.3f, 180f, th * 0.8f, 110)
        if (skin == GameSkin.REEF) for (k in -3..3) {
            var px = x + k * tw * 0.12f
            var py = r.top + th * 0.55f
            for (j in 1..7) {
                val nx = x + k * tw * 0.12f + sin(time * 6f - j * 0.8f + k) * tw * 0.016f * j
                val ny = r.top + th * (0.55f + j * 0.075f)
                c.drawLine(px, py, nx, ny, line(tint(skin.lanes[lane], 230 - j * 22), tw * 0.025f))
                px = nx; py = ny
            }
        }
        c.drawBitmap(sprite, r.left - pad, r.top - pad, paint(-1))
        when (skin) {
            GameSkin.MIXTAPE -> for (side in -1..1 step 2) {
                val rx = x + side * tw * 0.18f
                val ry = r.centerY() + tw * 0.02f
                dot(c, rx, ry, tw * 0.09f, 0xFFF7ECD2.toInt())
                for (d in 0..2) {
                    val a = d * 2.094f + time * 6f
                    c.drawLine(rx, ry, rx + cos(a) * tw * 0.09f, ry + sin(a) * tw * 0.09f, line(0xFF1A0B14.toInt(), tw * 0.03f))
                }
            }
            GameSkin.VINYL -> {
                val d = tw * 0.33f
                val dy = r.top + tw * 0.46f
                box.set(x - d, dy - d, x + d, dy + d)
                for (half in 0..1) c.drawArc(box, time * 220f + half * 180f, 45f, false, line(0x88FFFFFF.toInt(), tw * 0.04f))
            }
            else -> Unit
        }
        // A glint that passes over the face.
        val f = frac(time * 0.8f + lane * 0.27f) * 2.2f - 0.6f
        c.save()
        c.clipRect(r.left + tw * 0.06f, r.top + th * 0.06f, r.right - tw * 0.06f, r.bottom - th * 0.06f)
        c.translate(r.left + tw * f, r.top); c.skew(-0.35f, 0f); c.scale(tw * 0.35f, th * 1.2f)
        paint(-1).shader = glint; p.xfermode = add; p.alpha = if (skin == GameSkin.REEF) 70 else 150
        c.drawRect(0f, 0f, 1f, 1f, p)
        c.restore()
        for (k in 0..2) {
            val spark = sin(time * 5f + k * 2.1f + lane)
            if (spark > 0.6f) {
                poly(r.left + tw * (0.15f + hash(k + lane) * 0.7f), r.top + th * (0.1f + hash(k + lane + 5) * 0.8f), tw * 0.11f * (spark - 0.6f) * 2.5f, 4, 0.18f)
                c.drawPath(path, paint(Color.WHITE))
            }
        }
        if (failing) c.drawRoundRect(r, tw * 0.15f, tw * 0.15f, paint(if ((time * 8f).toInt() % 2 == 0) 0xCCFF3B5C.toInt() else 0x99B3122E.toInt()))
    }
}

/**
 * A still picture of a skin, drawn by the same painter as the game. It is drawn once, away from the main
 * thread, so the theme page opens at once and scrolls smoothly.
 */
internal class SkinPreview(context: Context, private val skin: GameSkin, private val selected: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** The border's own paint: its see-through white must never fade the picture on a later redraw. */
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clip = Path()
    private var picture: Bitmap? = null

    override fun onSizeChanged(newW: Int, newH: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(newW, newH, oldW, oldH)
        clip.reset()
        clip.addRoundRect(0f, 0f, newW.toFloat(), newH.toFloat(), newW * 0.11f, newW * 0.11f, Path.Direction.CW)
        picture = null
        if (newW < 1 || newH < 1) return
        val accent = Theme.c.accent
        val key = "${skin.name}/$newW/$newH/$accent"
        picture = cache.get(key)
        if (picture != null) return
        val res = context.applicationContext.resources
        worker.execute {
            val made = cache.get(key) ?: try {
                render(res, skin, newW, newH, accent).also { cache.put(key, it) }
            } catch (t: Throwable) {
                android.util.Log.w("SkinPreview", "Could not draw " + skin.name, t)
                return@execute
            }
            post {
                if (width == newW && height == newH) {
                    picture = made
                    invalidate()
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        canvas.save()
        canvas.clipPath(clip)
        val ready = picture
        if (ready != null) canvas.drawBitmap(ready, 0f, 0f, paint) else canvas.drawColor(if (skin == GameSkin.CLASSIC) 0xFF1C1230.toInt() else skin.base)
        canvas.restore()
        border.strokeWidth = if (selected) w * 0.045f else w * 0.01f
        border.color = if (selected) Color.WHITE else 0x55FFFFFF
        canvas.drawPath(clip, border)
    }

    private companion object {
        /** The moment of the scene that the picture shows. */
        const val TIME = 4f
        const val BEAT = 0.3f
        val worker: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
        val cache = object : android.util.LruCache<String, Bitmap>(40 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }

        fun render(res: android.content.res.Resources, skin: GameSkin, width: Int, height: Int, accent: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val w = width.toFloat()
            val h = height.toFloat()
            val painter = SkinPainter(res)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val orrery = skin == GameSkin.ORRERY
            if (skin == GameSkin.CLASSIC) canvas.drawColor(0xFF1C1230.toInt())
            else if (orrery) painter.cover(canvas, w, h)
            else painter.backdrop(canvas, skin, w, h, TIME, BEAT)
            // The Orrery's two tiles are small and to the sides, so its rocket shows between them.
            val tw = if (orrery) minOf(w, h / 1.5f) * 0.2f else w * 0.34f
            val th = tw * if (orrery) 1.4f else 1.55f
            val r = RectF()
            for (i in 0..1) {
                val left = w * if (i == 0) { if (orrery) 0.07f else 0.11f } else { if (orrery) 0.73f else 0.55f }
                val top = h * if (i == 0) { if (orrery) 0.3f else 0.18f } else { if (orrery) 0.58f else 0.52f }
                r.set(left, top, left + tw, top + th)
                if (skin == GameSkin.CLASSIC) {
                    fill.color = accent
                    canvas.drawRoundRect(r, tw * 0.16f, tw * 0.16f, fill)
                } else painter.tile(canvas, skin, r, i + 1, 0.3f + BEAT * 0.5f, TIME)
            }
            return bitmap
        }
    }
}
