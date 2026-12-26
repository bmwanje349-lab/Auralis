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
    GILDED("Gilded", 3000, 0xFF0B0A08.toInt(), intArrayOf(0xFFD9AE55.toInt(), 0xFFF1D48A.toInt(), 0xFFE8C16A.toInt(), 0xFFC7953B.toInt()))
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
