package com.auralis

import android.content.Context
import android.graphics.*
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
    VINYL("Vinyl", -1, 0xFF101012.toInt(), intArrayOf(0xFFF25C54.toInt(), 0xFFF7B538.toInt(), 0xFF4ECDC4.toInt(), 0xFFD6D3E0.toInt()))
}

/** Draws a skin's background and tiles. Its paints and path are made once, so a round allocates nothing. */
internal class SkinPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val box = RectF()
    private val ink = 0xFF14163A.toInt()
    private val cream = 0xFFFFF4DC.toInt()

    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        fill.color = color
        c.drawCircle(x, y, r, fill)
    }

    private fun ring(c: Canvas, x: Float, y: Float, r: Float, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        c.drawCircle(x, y, r, line)
    }

    private fun stroke(c: Canvas, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        c.drawPath(path, line)
    }

    fun backdrop(c: Canvas, skin: GameSkin, w: Float, h: Float, time: Float, beat: Float) {
        c.save()
        c.clipRect(0f, 0f, w, h)
        fill.color = skin.base
        c.drawRect(0f, 0f, w, h, fill)
        when (skin) {
            // Wax print: rows of ringed medallions drifting down, breathing with the beat.
            GameSkin.KITENGE -> {
                val step = w / 3f
                val drift = (time * step * 0.12f) % (step * 2f)
                var row = -2
                while (row * step + drift < h + step) {
                    for (col in 0..3) {
                        val x = col * step - if (row and 1 == 0) 0f else step / 2f
                        val y = row * step + drift
                        val color = skin.lanes[(col + row + 8) % 4]
                        for (k in 0..2) ring(c, x, y, step * (0.42f - k * 0.11f) * (1f + beat * 0.05f), tint(color, 46 + k * 10), step * 0.035f)
                        for (d in 0..11) {
                            val a = d * PI.toFloat() / 6f + time * 0.15f
                            circle(c, x + cos(a) * step * 0.49f, y + sin(a) * step * 0.49f, step * 0.016f, tint(cream, 60))
                        }
                    }
                    row++
                }
            }
            // A tape-deck sunset: a striped sun over rolling signal lines.
            GameSkin.MIXTAPE -> {
                val r = w * 0.34f * (1f + beat * 0.04f)
                circle(c, w / 2f, h * 0.3f, r, tint(skin.lanes[0], 110))
                fill.color = skin.base
                for (i in 0..5) {
                    val y = h * 0.3f + i * r / 6f
                    c.drawRect(0f, y, w, y + r * 0.012f * (i + 2), fill)
                }
                for (i in 0..6) {
                    path.reset()
                    val y = h * (0.46f + i * 0.085f)
                    for (s in 0..24) {
                        val x = w * s / 24f
                        val dy = sin(s * 0.7f + time * 2f + i) * h * 0.008f * (1f + beat * 2f)
                        if (s == 0) path.moveTo(x, y + dy) else path.lineTo(x, y + dy)
                    }
                    stroke(c, tint(skin.lanes[1 + i % 3], 56), w * 0.005f)
                }
            }
            // Deep water: light shafts from above and bubbles rising.
            GameSkin.REEF -> {
                for (i in 0..4) {
                    val x = w * (i * 0.24f) + sin(time * 0.3f + i) * w * 0.08f
                    path.reset()
                    path.moveTo(x, 0f); path.lineTo(x + w * 0.07f, 0f)
                    path.lineTo(x + w * 0.3f, h); path.lineTo(x + w * 0.08f, h); path.close()
                    fill.color = tint(skin.lanes[0], 13 + (beat * 14).toInt())
                    c.drawPath(path, fill)
                }
                for (i in 0..27) {
                    val y = h - ((time * (18f + i % 7 * 9f) * h / 900f + i * h / 11f) % h)
                    val x = w * ((i * 0.381f) % 1f) + sin(time + i) * w * 0.02f
                    ring(c, x, y, w * (0.006f + (i % 5) * 0.004f), tint(skin.lanes[i % 4], 90), w * 0.003f)
                }
            }
            // Lacquer and gold leaf: a slow art-deco sunburst.
            GameSkin.GILDED -> {
                val cx = w / 2f
                val cy = h * 0.86f
                for (i in 0..24) {
                    val a = PI.toFloat() + i * PI.toFloat() / 24f + sin(time * 0.2f) * 0.04f
                    line.color = tint(skin.lanes[0], if (i % 2 == 0) 46 else 22)
                    line.strokeWidth = w * if (i % 2 == 0) 0.006f else 0.003f
                    c.drawLine(cx, cy, cx + cos(a) * h, cy + sin(a) * h, line)
                }
                for (i in 1..5) ring(c, cx, cy, w * 0.17f * i * (1f + beat * 0.02f), tint(skin.lanes[1], 52), w * 0.004f)
            }
            // Ugandan lubugo: beaten bark grain, stitched seams and stamped black diamonds.
            GameSkin.BARKCLOTH -> {
                for (i in 0..44) {
                    val x0 = w * i / 44f
                    path.reset()
                    path.moveTo(x0, 0f)
                    for (s in 1..12) path.lineTo(x0 + sin(s * 1.7f + i * 2.3f) * w * 0.009f, h * s / 12f)
                    stroke(c, tint(if (i % 3 == 0) 0xFF000000.toInt() else skin.lanes[0], 34 + i * 7 % 23), w * (0.003f + i % 4 * 0.0016f))
                }
                val d = w * 0.055f
                val drift = (time * d * 0.5f) % (d * 2.4f)
                for (side in 0..1) {
                    var y = drift - d * 2.4f
                    while (y < h + d) {
                        val x = if (side == 0) d * 0.9f else w - d * 0.9f
                        path.reset()
                        path.moveTo(x, y - d); path.lineTo(x + d * 0.6f, y); path.lineTo(x, y + d); path.lineTo(x - d * 0.6f, y); path.close()
                        fill.color = tint(0xFF120703.toInt(), 190)
                        c.drawPath(path, fill)
                        circle(c, x, y, d * 0.12f, tint(skin.lanes[1], 120))
                        y += d * 2.4f
                    }
                }
                for (row in 1..3) for (s in 0..22) {
                    val x = w * s / 22f
                    line.color = tint(cream, 46 + (beat * 30).toInt())
                    line.strokeWidth = w * 0.004f
                    c.drawLine(x, h * row / 4f - w * 0.006f, x + w * 0.025f, h * row / 4f + w * 0.006f, line)
                }
            }
            // Indigo glaze mended with gold: branching seams that catch the light on the beat.
            GameSkin.KINTSUGI -> {
                val gold = 0xFFD9AE55.toInt()
                ring(c, w * 0.5f, h * 0.34f, w * 0.34f, tint(skin.lanes[1], 16), w * 0.055f)
                for (k in 0..3) {
                    val glow = (80 + sin(time * 0.8f + k * 1.6f) * 40 + beat * 70).toInt()
                    var x = w * (0.08f + k * 0.29f)
                    var y = 0f
                    for (s in 1..10) {
                        val nx = x + sin(k * 3.1f + s * 2.2f) * w * 0.09f
                        val ny = h * s / 10f
                        line.color = tint(gold, glow / 4); line.strokeWidth = w * 0.018f
                        c.drawLine(x, y, nx, ny, line)
                        line.color = tint(gold, glow); line.strokeWidth = w * 0.004f
                        c.drawLine(x, y, nx, ny, line)
                        if ((s + k) % 3 == 0) c.drawLine(nx, ny, nx + w * if (k % 2 == 0) 0.13f else -0.13f, ny + h * 0.035f, line)
                        x = nx; y = ny
                    }
                }
            }
            // A rose window: leaded petals of coloured light, turning very slowly.
            GameSkin.GLASS -> {
                val cx = w / 2f
                val cy = h * 0.32f
                for (band in 3 downTo 1) {
                    val rad = w * 0.21f * band
                    box.set(cx - rad, cy - rad, cx + rad, cy + rad)
                    val n = 6 + band * 4
                    for (i in 0 until n) {
                        val start = i * 360f / n + time * (if (band == 2) -2f else 2f)
                        fill.color = skin.base
                        c.drawArc(box, start, 360f / n, true, fill)
                        val shine = 34 + (sin(time * 0.9f + i * 1.9f + band) * 18).toInt() + (beat * 30).toInt()
                        fill.color = tint(skin.lanes[(i + band) % 4], shine)
                        c.drawArc(box, start, 360f / n, true, fill)
                        line.color = tint(0xFF000000.toInt(), 230); line.strokeWidth = w * 0.011f
                        c.drawArc(box, start, 360f / n, true, line)
                    }
                }
                circle(c, cx, cy, w * 0.07f, skin.base)
                ring(c, cx, cy, w * 0.07f, tint(skin.lanes[1], 110), w * 0.008f)
            }
            // One great record: fine grooves, two sheets of reflected light, a paper label.
            GameSkin.VINYL -> {
                val cx = w / 2f
                val cy = h * 0.36f
                val rad = w * 0.78f
                circle(c, cx, cy, rad, 0xFF070708.toInt())
                for (i in 0..30) ring(c, cx, cy, rad * (0.3f + i * 0.023f), tint(Color.WHITE, if (i % 7 == 0) 34 else 14), w * 0.0022f)
                box.set(cx - rad, cy - rad, cx + rad, cy + rad)
                for (half in 0..1) for (k in 0..3) {
                    val sweep = 34f - k * 8f
                    fill.color = tint(Color.WHITE, 7 + (beat * 5).toInt())
                    c.drawArc(box, -50f + half * 180f + sin(time * 0.4f) * 8f - sweep / 2f, sweep, true, fill)
                }
                circle(c, cx, cy, rad * 0.26f, tint(skin.lanes[0], 150))
                ring(c, cx, cy, rad * 0.22f, tint(cream, 90), w * 0.003f)
                val a = time * 3.49f
                circle(c, cx + cos(a) * rad * 0.16f, cy + sin(a) * rad * 0.16f, w * 0.014f, tint(cream, 200))
                circle(c, cx, cy, w * 0.016f, skin.base)
            }
            GameSkin.CLASSIC -> Unit
        }
        c.restore()
    }

    /** One tile filling [r], in [color]; [near] rises to 1 as it reaches the line. */
    fun tile(c: Canvas, skin: GameSkin, r: RectF, color: Int, near: Float, time: Float) {
        val u = min(r.width(), r.height())
        val x = r.centerX()
        val y = r.centerY()
        fill.color = tint(color, 50 + (near * 70).toInt())
        box.set(r); box.inset(-u * 0.07f, -u * 0.07f)
        c.drawRoundRect(box, u * 0.2f, u * 0.2f, fill)
        fill.color = color
        when (skin) {
            GameSkin.KITENGE -> {
                c.drawRoundRect(r, u * 0.16f, u * 0.16f, fill)
                // Sawtooth borders top and bottom, a ringed medallion in the middle.
                for (edge in 0..1) {
                    val y0 = if (edge == 0) r.top + u * 0.05f else r.bottom - u * 0.05f
                    val tip = if (edge == 0) u * 0.14f else -u * 0.14f
                    path.reset()
                    path.moveTo(r.left + u * 0.1f, y0)
                    val s = (r.width() - u * 0.2f) / 6f
                    for (i in 0..5) {
                        path.lineTo(r.left + u * 0.1f + s * (i + 0.5f), y0 + tip)
                        path.lineTo(r.left + u * 0.1f + s * (i + 1), y0)
                    }
                    fill.color = ink
                    c.drawPath(path, fill)
                }
                circle(c, x, y, u * 0.25f, cream)
                circle(c, x, y, u * 0.18f, ink)
                circle(c, x, y, u * 0.11f, color)
                for (d in 0..7) {
                    val a = d * PI.toFloat() / 4f + time
                    circle(c, x + cos(a) * u * 0.31f, y + sin(a) * u * 0.31f, u * 0.025f, cream)
                }
            }
            GameSkin.MIXTAPE -> {
                // A cassette with turning reels.
                c.drawRoundRect(r, u * 0.1f, u * 0.1f, fill)
                box.set(r.left + u * 0.09f, r.top + u * 0.09f, r.right - u * 0.09f, r.bottom - u * 0.24f)
                fill.color = cream
                c.drawRoundRect(box, u * 0.06f, u * 0.06f, fill)
                fill.color = color
                c.drawRect(box.left, box.top + u * 0.08f, box.right, box.top + u * 0.14f, fill)
                val reelY = box.centerY() + u * 0.06f
                fill.color = skin.base
                c.drawRoundRect(x - u * 0.34f, reelY - u * 0.14f, x + u * 0.34f, reelY + u * 0.14f, u * 0.14f, u * 0.14f, fill)
                for (side in -1..1 step 2) {
                    val rx = x + side * u * 0.2f
                    circle(c, rx, reelY, u * 0.1f, cream)
                    for (d in 0..2) {
                        val a = d * 2.094f + time * 5f
                        line.color = skin.base
                        line.strokeWidth = u * 0.03f
                        c.drawLine(rx, reelY, rx + cos(a) * u * 0.1f, reelY + sin(a) * u * 0.1f, line)
                    }
                }
                path.reset()
                path.moveTo(x - u * 0.28f, r.bottom); path.lineTo(x - u * 0.2f, r.bottom - u * 0.16f)
                path.lineTo(x + u * 0.2f, r.bottom - u * 0.16f); path.lineTo(x + u * 0.28f, r.bottom); path.close()
                fill.color = tint(skin.base, 120)
                c.drawPath(path, fill)
            }
            GameSkin.REEF -> {
                // A jellyfish: a glowing bell and swaying tendrils.
                val w = r.width()
                val mid = r.top + r.height() * 0.55f
                path.reset()
                path.moveTo(r.left, mid)
                path.cubicTo(r.left, r.top - r.height() * 0.16f, r.right, r.top - r.height() * 0.16f, r.right, mid)
                path.quadTo(x + w * 0.25f, mid - u * 0.12f, x, mid)
                path.quadTo(x - w * 0.25f, mid - u * 0.12f, r.left, mid)
                fill.color = tint(color, 190)
                c.drawPath(path, fill)
                stroke(c, tint(Color.WHITE, 170), u * 0.025f)
                for (i in 0..4) {
                    val tx = r.left + w * (0.14f + i * 0.18f)
                    val sway = sin(time * 4f + i * 1.3f) * u * 0.1f
                    path.reset()
                    path.moveTo(tx, mid - u * 0.04f)
                    path.cubicTo(tx + sway, mid + u * 0.15f, tx - sway, mid + u * 0.3f, tx + sway * 0.6f, r.bottom)
                    stroke(c, tint(color, 200), u * 0.035f)
                }
                circle(c, x - w * 0.16f, r.top + r.height() * 0.22f, u * 0.07f, tint(Color.WHITE, 140))
                circle(c, x, r.top + r.height() * 0.34f, u * (0.09f + near * 0.05f), Color.WHITE)
            }
            GameSkin.GILDED -> {
                // A black lacquer plaque: stepped corners, double gold rule, a cut jewel.
                val s = u * 0.14f
                path.reset()
                path.moveTo(r.left + s, r.top); path.lineTo(r.right - s, r.top)
                path.lineTo(r.right - s, r.top + s); path.lineTo(r.right, r.top + s)
                path.lineTo(r.right, r.bottom - s); path.lineTo(r.right - s, r.bottom - s)
                path.lineTo(r.right - s, r.bottom); path.lineTo(r.left + s, r.bottom)
                path.lineTo(r.left + s, r.bottom - s); path.lineTo(r.left, r.bottom - s)
                path.lineTo(r.left, r.top + s); path.lineTo(r.left + s, r.top + s); path.close()
                fill.color = 0xFF17140F.toInt()
                c.drawPath(path, fill)
                stroke(c, color, u * 0.05f)
                box.set(r); box.inset(u * 0.13f, u * 0.13f)
                line.color = tint(color, 130)
                line.strokeWidth = u * 0.015f
                c.drawRect(box, line)
                for (i in -3..3) c.drawLine(x, y, x + i * u * 0.1f, box.top, line)
                for (i in -3..3) c.drawLine(x, y, x + i * u * 0.1f, box.bottom, line)
                for (half in 0..1) {
                    path.reset()
                    path.moveTo(x - u * 0.2f, y)
                    path.lineTo(x, y + if (half == 0) -u * 0.24f else u * 0.24f)
                    path.lineTo(x + u * 0.2f, y); path.close()
                    fill.color = if (half == 0) 0xFFFFF0C2.toInt() else color
                    c.drawPath(path, fill)
                }
            }
            GameSkin.BARKCLOTH -> {
                // A cut patch of cloth: torn ends, black stamps, hand stitching.
                path.reset()
                path.moveTo(r.left, r.top + u * 0.04f)
                for (i in 1..8) path.lineTo(r.left + r.width() * i / 8f, r.top + if (i % 2 == 0) u * 0.05f else 0f)
                path.lineTo(r.right, r.bottom - u * 0.04f)
                for (i in 7 downTo 0) path.lineTo(r.left + r.width() * i / 8f, r.bottom - if (i % 2 == 0) u * 0.05f else 0f)
                path.close()
                c.drawPath(path, fill)
                for (i in 1..9) {
                    val gx = r.left + r.width() * i / 10f
                    line.color = tint(skin.base, 45); line.strokeWidth = u * 0.014f
                    c.drawLine(gx, r.top + u * 0.08f, gx + sin(i * 2.7f) * u * 0.04f, r.bottom - u * 0.08f, line)
                }
                for (k in -1..1) {
                    val dy = y + k * r.height() * 0.27f
                    val s = u * if (k == 0) 0.2f else 0.11f
                    path.reset()
                    path.moveTo(x, dy - s); path.lineTo(x + s, dy); path.lineTo(x, dy + s); path.lineTo(x - s, dy); path.close()
                    fill.color = 0xFF1B0B05.toInt()
                    c.drawPath(path, fill)
                    circle(c, x, dy, s * 0.3f, color)
                }
                line.color = cream; line.strokeWidth = u * 0.025f
                for (side in 0..1) for (i in 0..8) {
                    val sx = if (side == 0) r.left + u * 0.09f else r.right - u * 0.09f
                    val sy = r.top + u * 0.12f + (r.height() - u * 0.24f) * i / 9f
                    c.drawLine(sx, sy, sx, sy + (r.height() - u * 0.24f) / 17f, line)
                }
            }
            GameSkin.KINTSUGI -> {
                // A glazed shard, repaired with a gold seam.
                c.drawRoundRect(r, u * 0.22f, u * 0.22f, fill)
                fill.color = tint(Color.WHITE, 60)
                box.set(r.left + u * 0.1f, r.top + u * 0.09f, r.left + u * 0.26f, r.top + r.height() * 0.45f)
                c.drawRoundRect(box, u * 0.08f, u * 0.08f, fill)
                path.reset()
                path.moveTo(r.left, y + r.height() * 0.14f)
                path.lineTo(x - u * 0.18f, y + r.height() * 0.02f); path.lineTo(x - u * 0.02f, y + r.height() * 0.09f)
                path.lineTo(x + u * 0.16f, y - r.height() * 0.13f); path.lineTo(r.right, y - r.height() * 0.19f)
                path.moveTo(x - u * 0.02f, y + r.height() * 0.09f)
                path.lineTo(x + u * 0.1f, y + r.height() * 0.3f); path.lineTo(x + u * 0.04f, r.bottom)
                stroke(c, 0xFF7A5718.toInt(), u * 0.075f)
                stroke(c, 0xFFE9C46A.toInt(), u * 0.045f)
                stroke(c, tint(0xFFFFF3C4.toInt(), 140 + (near * 115).toInt()), u * 0.014f)
                line.color = tint(skin.base, 90); line.strokeWidth = u * 0.025f
                c.drawRoundRect(r, u * 0.22f, u * 0.22f, line)
            }
            GameSkin.GLASS -> {
                // A lancet window: pointed arch, leaded panes, light through the middle.
                val shoulder = r.top + r.height() * 0.34f
                path.reset()
                path.moveTo(r.left, r.bottom); path.lineTo(r.left, shoulder)
                path.quadTo(r.left, r.top + r.height() * 0.08f, x, r.top)
                path.quadTo(r.right, r.top + r.height() * 0.08f, r.right, shoulder)
                path.lineTo(r.right, r.bottom); path.close()
                c.drawPath(path, fill)
                c.save()
                c.clipPath(path)
                fill.color = tint(Color.WHITE, 52)
                c.drawRect(x, r.top, r.right, shoulder, fill)
                c.drawRect(r.left, shoulder, x, r.top + r.height() * 0.68f, fill)
                fill.color = tint(Color.BLACK, 55)
                c.drawRect(x, r.top + r.height() * 0.68f, r.right, r.bottom, fill)
                circle(c, x, shoulder, u * (0.3f + near * 0.08f), tint(Color.WHITE, 46))
                line.color = 0xFF120D16.toInt(); line.strokeWidth = u * 0.04f
                c.drawLine(x, r.top, x, r.bottom, line)
                c.drawLine(r.left, shoulder, r.right, shoulder, line)
                c.drawLine(r.left, r.top + r.height() * 0.68f, r.right, r.top + r.height() * 0.68f, line)
                c.restore()
                circle(c, x, shoulder, u * 0.17f, color)
                ring(c, x, shoulder, u * 0.17f, 0xFF120D16.toInt(), u * 0.045f)
                stroke(c, 0xFF120D16.toInt(), u * 0.07f)
            }
            GameSkin.VINYL -> {
                // A record sliding out of its sleeve.
                val disc = u * 0.42f
                val dy = r.top + disc + u * 0.03f
                circle(c, x, dy, disc, 0xFF0A0A0C.toInt())
                for (i in 0..3) ring(c, x, dy, disc * (0.52f + i * 0.12f), tint(Color.WHITE, 50), u * 0.01f)
                circle(c, x, dy, disc * 0.34f, color)
                circle(c, x + cos(time * 4f) * disc * 0.2f, dy + sin(time * 4f) * disc * 0.2f, u * 0.028f, cream)
                circle(c, x, dy, u * 0.025f, skin.base)
                fill.color = color
                box.set(r.left, r.top + r.height() * 0.42f, r.right, r.bottom)
                c.drawRoundRect(box, u * 0.05f, u * 0.05f, fill)
                fill.color = tint(Color.BLACK, 70)
                c.drawRect(box.left, box.top, box.right, box.top + u * 0.035f, fill)
                for (i in 0..2) {
                    fill.color = tint(if (i == 1) cream else skin.base, 215)
                    val by = box.top + box.height() * (0.48f + i * 0.14f)
                    c.drawRect(box.left, by, box.right, by + box.height() * 0.07f, fill)
                }
            }
            GameSkin.CLASSIC -> c.drawRoundRect(r, u * 0.16f, u * 0.16f, fill)
        }
    }
}

/** A small moving picture of a skin, for choosing one. */
internal class SkinPreview(context: Context, private val skin: GameSkin, private val selected: Boolean) : View(context) {
    private val painter = SkinPainter()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val time = (System.currentTimeMillis() % 100_000L) / 1000f
        clip.reset()
        clip.addRoundRect(0f, 0f, w, h, w * 0.18f, w * 0.18f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        if (skin == GameSkin.CLASSIC) canvas.drawColor(0xFF1C1230.toInt()) else painter.backdrop(canvas, skin, w, h, time, 0f)
        r.set(w * 0.17f, h * 0.28f, w * 0.83f, h * 0.72f)
        painter.tile(canvas, skin, r, if (skin == GameSkin.CLASSIC) Theme.c.accent else skin.lanes[1], 0.4f, time)
        canvas.restore()
        if (selected) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w * 0.07f
            paint.color = Color.WHITE
            canvas.drawPath(clip, paint)
        }
        postInvalidateDelayed(50L)
    }
}
