package com.auralis

import android.graphics.*
import android.graphics.Paint.Style
import kotlin.math.*

internal val GameSkin.live: Boolean get() = this > GameSkin.CRYSTAL

/** Four moving skins drawn entirely in code: folded paper, a split-flap wall, a storm and an orrery. */
internal class LivePainter {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private var sky: Shader? = null
    private var skyFor = GameSkin.CLASSIC
    private var w = 0f
    private var h = 0f

    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)
    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

    private fun fill(color: Int): Paint {
        p.shader = null; p.xfermode = null; p.style = Style.FILL; p.color = color; return p
    }
    private fun line(color: Int, width: Float) = fill(color).apply { style = Style.STROKE; strokeWidth = width }
    private fun dot(c: Canvas, x: Float, y: Float, r: Float, color: Int) = c.drawCircle(x, y, r, fill(color))
    private fun halo(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Int) {
        for (k in 1..3) { fill(tint(color, a / 3)).xfermode = add; c.drawCircle(x, y, r * k / 3f, p) }
        p.xfermode = null
    }
    private fun tri(c: Canvas, ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, color: Int) {
        path.rewind(); path.moveTo(ax, ay); path.lineTo(bx, by); path.lineTo(cx, cy); path.close()
        c.drawPath(path, fill(color))
    }

    /** A folded paper bird; [flap] runs -1..1 and lifts both wings. */
    private fun crane(c: Canvas, x: Float, y: Float, s: Float, flap: Float, color: Int) {
        val lit = mix(color, Color.WHITE, 0.45f)
        val dark = mix(color, Color.BLACK, 0.3f)
        tri(c, x - s * 0.1f, y, x + s * 0.2f, y, x - s * 0.35f, y - s * flap, dark)
        tri(c, x - s * 0.5f, y, x + s * 0.5f, y, x, y + s * 0.28f, color)
        tri(c, x - s * 0.5f, y, x - s * 0.95f, y - s * 0.35f, x - s * 0.25f, y + s * 0.1f, lit)
        tri(c, x + s * 0.5f, y, x + s * 0.8f, y - s * 0.5f, x + s * 0.2f, y + s * 0.12f, dark)
        tri(c, x + s * 0.8f, y - s * 0.5f, x + s * 1.05f, y - s * 0.38f, x + s * 0.72f, y - s * 0.36f, color)
        tri(c, x - s * 0.2f, y, x + s * 0.3f, y, x + s * 0.05f, y - s * 1.1f * flap, lit)
    }

    private fun bolt(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, seed: Int, jag: Float, color: Int, width: Float) {
        path.rewind(); path.moveTo(x0, y0)
        for (i in 1..11) {
            val f = i / 12f
            path.lineTo(x0 + (x1 - x0) * f + (hash(seed + i) - 0.5f) * jag, y0 + (y1 - y0) * f + (hash(seed + i + 31) - 0.5f) * jag * 0.4f)
        }
        path.lineTo(x1, y1)
        c.drawPath(path, line(tint(color, 70), width * 5f))
        c.drawPath(path, line(color, width * 1.8f))
        c.drawPath(path, line(Color.WHITE, width * 0.7f))
    }

    fun backdrop(c: Canvas, s: GameSkin, width: Float, height: Float, time: Float, beat: Float) {
        if (width != w || height != h || s != skyFor) {
            w = width; h = height; skyFor = s
            val colors = when (s) {
                GameSkin.CRANES -> intArrayOf(0xFF241B3F.toInt(), 0xFF8A3F6B.toInt(), 0xFFFF9A6B.toInt())
                GameSkin.FLAP -> intArrayOf(0xFF17191F.toInt(), 0xFF101216.toInt(), 0xFF090A0D.toInt())
                GameSkin.STORM -> intArrayOf(0xFF050A18.toInt(), 0xFF1B2950.toInt(), 0xFF2D4560.toInt())
                else -> intArrayOf(0xFF03040C.toInt(), 0xFF141236.toInt(), 0xFF070A18.toInt())
            }
            sky = LinearGradient(0f, 0f, 0f, h, colors, null, Shader.TileMode.CLAMP)
        }
        c.save(); c.clipRect(0f, 0f, w, h)
        fill(-1).shader = sky; c.drawRect(0f, 0f, w, h, p)
        when (s) {
            GameSkin.CRANES -> paper(c, time, beat)
            GameSkin.FLAP -> board(c, time, beat)
            GameSkin.STORM -> storm(c, time, beat)
            else -> orrery(c, time, beat)
        }
        // Keeps the falling tiles readable over the scene.
        c.drawColor(0x26000000)
        c.restore()
    }

    private fun paper(c: Canvas, time: Float, beat: Float) {
        val sx = w * 0.68f; val sy = h * 0.4f
        for (i in 0..15) {
            val a = i * PI.toFloat() / 8f + time * 0.12f
            tri(c, sx, sy, sx + cos(a) * h, sy + sin(a) * h, sx + cos(a + 0.17f) * h, sy + sin(a + 0.17f) * h, tint(0xFFFFE3B0.toInt(), 18 + (beat * 30).toInt()))
        }
        val sun = w * 0.19f * (1f + beat * 0.07f)
        halo(c, sx, sy, sun * 2f, 0xFFFFB27A.toInt(), 120)
        dot(c, sx, sy, sun, 0xFFFFE3B0.toInt())
        val hills = intArrayOf(0xFFB9527A.toInt(), 0xFF7C3B6E.toInt(), 0xFF4A2A5E.toInt(), 0xFF241B3F.toInt())
        for (layer in 0..3) {
            val step = w * (0.34f + layer * 0.07f)
            val scroll = time * w * (0.015f + layer * 0.025f)
            val first = floor(scroll / step).toInt()
            val base = h * (0.62f + layer * 0.11f)
            for (i in -1..5) {
                val n = first + i
                val x = n * step - scroll
                val top = base - h * (0.05f + hash(n + layer * 71) * 0.11f)
                tri(c, x - step * 0.3f, h, x + step * 0.5f, top, x + step * 0.5f, h, mix(hills[layer], Color.WHITE, 0.1f))
                tri(c, x + step * 0.5f, top, x + step * 1.3f, h, x + step * 0.5f, h, hills[layer])
            }
        }
        for (i in 0..8) {
            val z = 0.45f + hash(i) * 0.55f
            val x = frac(hash(i + 20) + time * 0.045f * z) * (w * 1.4f) - w * 0.2f
            val y = h * (0.1f + hash(i + 40) * 0.5f) + sin(time * 1.3f + i) * h * 0.025f - beat * h * 0.012f * z
            crane(c, x, y, w * 0.075f * z, sin(time * 5f * z + i * 1.7f) * 0.55f, GameSkin.CRANES.lanes[i % 4])
        }
    }

    private fun board(c: Canvas, time: Float, beat: Float) {
        val cols = 7
        val cw = w / cols
        val ch = cw * 1.35f
        val rows = (h / ch).toInt() + 1
        for (row in 0 until rows) for (col in 0 until cols) {
            val i = row * cols + col
            // A wave of turning cards runs diagonally across the wall.
            val wave = time * 0.55f - (row + col) * 0.055f
            val cycle = floor(wave).toInt()
            val f = (frac(wave) * 4f).coerceAtMost(1f)
            val shown = cycle + if (f < 0.5f) -1 else 0
            val pick = hash(i + shown * 97)
            val color = if (pick > 0.72f) GameSkin.FLAP.lanes[(pick * 997).toInt() % 4] else 0xFF22252D.toInt()
            val x = col * cw + cw * 0.05f
            val mid = row * ch + ch * 0.5f
            val half = ch * 0.45f * abs(cos(f * PI.toFloat())).coerceAtLeast(0.08f)
            fill(tint(color, 110 + (beat * 50).toInt())); c.drawRect(x, mid - half, x + cw * 0.9f, mid, p)
            fill(tint(mix(color, Color.BLACK, 0.25f), 130)); c.drawRect(x, mid, x + cw * 0.9f, mid + half, p)
            c.drawLine(x, mid, x + cw * 0.9f, mid, line(0xFF050608.toInt(), cw * 0.03f))
        }
        val sweep = frac(time * 0.18f) * 1.8f - 0.4f
        for (k in 0..5) {
            fill(tint(0xFFFFD98A.toInt(), 10)).xfermode = add
            c.drawRect(0f, h * sweep - k * w * 0.03f, w, h * sweep + k * w * 0.03f, p)
        }
        p.xfermode = null
    }

    private fun storm(c: Canvas, time: Float, beat: Float) {
        val strike = floor(time * 1.9f).toInt()
        val flash = if (hash(strike) > 0.45f) beat else 0f
        for (i in 0..17) {
            val x = frac(hash(i) + time * (0.008f + i % 3 * 0.006f)) * w * 1.5f - w * 0.25f
            val y = h * (0.02f + hash(i + 5) * 0.2f)
            dot(c, x, y, w * (0.12f + hash(i + 9) * 0.14f), tint(mix(0xFF18213F.toInt(), 0xFF9DB4FF.toInt(), flash * 0.6f), 150))
        }
        if (flash > 0.05f) {
            c.drawColor(tint(0xFFBFD0FF.toInt(), (flash * 55).toInt()))
            val x = w * (0.15f + hash(strike + 7) * 0.7f)
            bolt(c, x, h * 0.16f, x + (hash(strike + 3) - 0.5f) * w * 0.5f, h * 0.73f, strike * 53, w * 0.16f, 0xFFB69CFF.toInt(), w * 0.006f)
        }
        val ground = h * 0.74f
        fill(0xFF070D14.toInt()); c.drawRect(0f, ground, w, h, p)
        for (t in 0..2) {
            val x = w * floatArrayOf(0.14f, 0.83f, 0.6f)[t]
            val s = w * floatArrayOf(0.2f, 0.26f, 0.09f)[t]
            val sway = sin(time * 1.4f + t) * s * 0.04f
            c.drawLine(x, ground, x + sway, ground - s * 0.8f, line(0xFF03060B.toInt(), s * 0.09f))
            for (k in -2..2) {
                box.set(x + sway + k * s * 0.35f - s * 0.4f, ground - s * (1.05f - abs(k) * 0.07f), x + sway + k * s * 0.35f + s * 0.4f, ground - s * (0.78f - abs(k) * 0.07f))
                c.drawOval(box, fill(0xFF03060B.toInt()))
            }
        }
        for (i in 0..15) {
            val f = frac(time * 0.9f + hash(i))
            val x = hash(i + 60) * w
            val y = ground + hash(i + 90) * (h - ground)
            box.set(x - w * 0.08f * f, y - w * 0.018f * f, x + w * 0.08f * f, y + w * 0.018f * f)
            c.drawOval(box, line(tint(0xFF9FD8FF.toInt(), ((1f - f) * 130).toInt()), w * 0.004f))
        }
        for (i in 0..89) {
            val z = 0.4f + hash(i) * 0.6f
            val y = frac(hash(i + 100) + time * 1.3f * z) * h
            val x = hash(i + 200) * w * 1.2f - y * 0.14f
            c.drawLine(x, y, x - w * 0.012f * z, y + h * 0.035f * z, line(tint(0xFFC4DCFF.toInt(), (110 * z).toInt()), w * 0.003f * z))
        }
    }

    private fun orrery(c: Canvas, time: Float, beat: Float) {
        for (i in 0..69) {
            val a = (110 + 120 * sin(time * 2f + i)).toInt()
            dot(c, hash(i) * w, hash(i + 70) * h, w * 0.002f + hash(i + 140) * w * 0.003f, tint(Color.WHITE, a))
        }
        val cx = w / 2f
        val cy = h * 0.4f
        val brass = 0xFFD9B36A.toInt()
        for (half in 0..1) {
            // Far halves and planets first, then the sun, then the near ones.
            for (i in 0..3) {
                val rx = w * (0.19f + i * 0.11f)
                val ry = rx * 0.42f
                box.set(cx - rx, cy - ry, cx + rx, cy + ry)
                c.drawArc(box, 180f + half * 180f, 180f, false, line(tint(brass, 90 + half * 80), w * 0.005f))
                val a = time * (0.9f - i * 0.17f) + i * 2.2f
                if ((sin(a) >= 0f) != (half == 1)) continue
                val color = GameSkin.ORRERY.lanes[i]
                for (k in 14 downTo 1) dot(c, cx + cos(a - k * 0.06f) * rx, cy + sin(a - k * 0.06f) * ry, w * 0.012f * (1f - k / 16f), tint(color, 170 - k * 11))
                val x = cx + cos(a) * rx
                val y = cy + sin(a) * ry
                val r = w * (0.032f + i * 0.006f) * (1f + sin(a) * 0.25f + beat * 0.12f)
                c.drawLine(cx, cy, x, y, line(tint(brass, 70), w * 0.004f))
                halo(c, x, y, r * 2.2f, color, 90)
                dot(c, x, y, r, mix(color, Color.BLACK, 0.45f))
                val lx = (cx - x) / rx * r * 0.3f
                val ly = (cy - y) / rx * r * 0.3f
                dot(c, x + lx, y + ly, r * 0.7f, color)
                dot(c, x + lx * 1.6f, y + ly * 1.6f, r * 0.3f, mix(color, Color.WHITE, 0.55f))
            }
            if (half == 0) {
                halo(c, cx, cy, w * (0.2f + beat * 0.08f), 0xFFFFB347.toInt(), 170)
                dot(c, cx, cy, w * 0.06f * (1f + beat * 0.12f), 0xFFFFE7B0.toInt())
            }
        }
        for (i in 0..59) {
            val a = i * PI.toFloat() / 30f - time * 0.05f
            val r = w * 0.6f
            val len = if (i % 5 == 0) w * 0.035f else w * 0.015f
            c.drawLine(cx + cos(a) * r, cy + sin(a) * r, cx + cos(a) * (r + len), cy + sin(a) * (r + len), line(tint(brass, 110), w * 0.004f))
        }
        val f = frac(time * 0.16f)
        for (k in 0..18) dot(c, w * (1.2f - f * 1.6f) + k * w * 0.018f, h * (0.05f + f * 0.5f) - k * w * 0.01f, w * 0.008f * (1f - k / 20f), tint(0xFFBFE9FF.toInt(), 220 - k * 11))
    }

    fun tile(c: Canvas, s: GameSkin, r: RectF, lane: Int, near: Float, time: Float, failing: Boolean) {
        val color = s.lanes[lane]
        val x = r.centerX()
        val y = r.centerY()
        val tw = r.width()
        val th = r.height()
        val u = min(tw, th)
        halo(c, x, y, th * (0.6f + near * 0.2f), color, 45 + (near * 80).toInt())
        when (s) {
            GameSkin.CRANES -> {
                // Six folded facets meeting off-centre, each catching the light differently.
                val fx = x + sin(time * 2f + lane) * tw * 0.08f
                val fy = y - th * 0.08f
                tri(c, r.left, r.top, x, r.top, fx, fy, mix(color, Color.WHITE, 0.4f))
                tri(c, x, r.top, r.right, r.top, fx, fy, mix(color, Color.WHITE, 0.2f))
                tri(c, r.right, r.top, r.right, r.bottom, fx, fy, mix(color, Color.BLACK, 0.18f))
                tri(c, r.right, r.bottom, x, r.bottom, fx, fy, mix(color, Color.BLACK, 0.32f))
                tri(c, x, r.bottom, r.left, r.bottom, fx, fy, mix(color, Color.BLACK, 0.12f))
                tri(c, r.left, r.bottom, r.left, r.top, fx, fy, color)
                crane(c, x, y + th * 0.12f, tw * 0.33f, 0.2f + sin(time * 7f + lane) * 0.5f, 0xFFFFF3E0.toInt())
            }
            GameSkin.FLAP -> {
                val f = frac(time * 1.1f + lane * 0.23f)
                val half = th / 2f
                box.set(r); c.drawRoundRect(box, u * 0.1f, u * 0.1f, fill(0xFF0D0E12.toInt()))
                fill(mix(color, Color.WHITE, 0.12f)); c.drawRect(r.left + tw * 0.07f, r.top + th * 0.05f, r.right - tw * 0.07f, y, p)
                fill(mix(color, Color.BLACK, 0.18f)); c.drawRect(r.left + tw * 0.07f, y, r.right - tw * 0.07f, r.bottom - th * 0.05f, p)
                for (k in 0..1) tri(c, x - tw * 0.22f, y - half * 0.45f + k * half * 0.5f, x, y - half * 0.05f + k * half * 0.5f, x + tw * 0.22f, y - half * 0.45f + k * half * 0.5f, 0xFF14151A.toInt())
                if (f < 0.35f) {
                    val drop = cos(f / 0.35f * PI.toFloat())
                    fill(if (drop > 0f) mix(color, Color.WHITE, 0.35f) else mix(color, Color.BLACK, 0.35f))
                    c.drawRect(r.left + tw * 0.07f, min(y, y - half * 0.9f * drop), r.right - tw * 0.07f, max(y, y - half * 0.9f * drop), p)
                }
                c.drawLine(r.left, y, r.right, y, line(0xFF050608.toInt(), u * 0.045f))
                dot(c, r.left + tw * 0.07f, y, u * 0.05f, 0xFFC9CCD6.toInt())
                dot(c, r.right - tw * 0.07f, y, u * 0.05f, 0xFFC9CCD6.toInt())
            }
            GameSkin.STORM -> {
                box.set(r)
                c.drawRoundRect(box, tw * 0.32f, tw * 0.32f, fill(tint(mix(color, 0xFF0B1324.toInt(), 0.7f), 235)))
                c.drawRoundRect(box, tw * 0.32f, tw * 0.32f, line(color, u * 0.05f))
                val seed = (time * 14f).toInt() + lane * 19
                bolt(c, x, r.top + th * 0.08f, x, r.bottom - th * 0.08f, seed, tw * 0.55f, color, u * 0.022f)
                bolt(c, r.left + tw * 0.08f, y, r.right - tw * 0.08f, y, seed + 5, tw * 0.25f, color, u * 0.012f)
                halo(c, x, y, tw * 0.28f, color, 200)
                dot(c, x, y, tw * 0.09f, Color.WHITE)
            }
            else -> {
                box.set(r)
                c.drawRoundRect(box, tw * 0.5f, tw * 0.5f, fill(0xE60E1026.toInt()))
                c.drawRoundRect(box, tw * 0.5f, tw * 0.5f, line(0xFFD9B36A.toInt(), u * 0.045f))
                val pr = tw * 0.27f
                box.set(x - tw * 0.45f, y - tw * 0.16f, x + tw * 0.45f, y + tw * 0.16f)
                c.drawArc(box, 180f, 180f, false, line(mix(color, Color.WHITE, 0.3f), u * 0.035f))
                dot(c, x, y, pr, mix(color, Color.BLACK, 0.4f))
                dot(c, x - pr * 0.16f, y - pr * 0.16f, pr * 0.76f, color)
                dot(c, x - pr * 0.35f, y - pr * 0.35f, pr * 0.3f, mix(color, Color.WHITE, 0.6f))
                c.drawArc(box, 0f, 180f, false, line(mix(color, Color.WHITE, 0.3f), u * 0.05f))
                for (k in 0..1) {
                    val a = time * 4f + k * PI.toFloat() + lane
                    dot(c, x + cos(a) * tw * 0.3f, y + sin(a) * th * 0.38f, u * 0.05f, Color.WHITE)
                }
            }
        }
        if (failing) {
            box.set(r); c.drawRoundRect(box, tw * 0.15f, tw * 0.15f, fill(if ((time * 8f).toInt() % 2 == 0) 0xCCFF3B5C.toInt() else 0x99B3122E.toInt()))
        }
    }
}
