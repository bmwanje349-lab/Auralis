package com.auralis

import android.content.res.Resources
import android.graphics.*
import android.graphics.Paint.Style
import com.auralis.VoyagePlan.Stage
import kotlin.math.*

/**
 * The Orrery theme: one rocket voyage per song. The rocket, the worlds and the far places are pictures rendered by
 * tools/theme-art/voyage.py; this flies past them as the song goes (see [VoyagePlan]).
 */
internal class VoyagePainter(private val res: Resources) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val path = Path()
    private val box = RectF()
    private val glows = HashMap<Int, Bitmap>()
    private var plan = VoyagePlan(40f)
    private var w = 0f
    private var h = 0f
    private var sample = 1
    private var fetched: Stage? = null

    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)
    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
    private fun rgb(v: Long) = (0xFF000000 or v).toInt()

    private fun fill(color: Int): Paint {
        p.shader = null; p.xfermode = null; p.colorFilter = null; p.style = Style.FILL; p.color = color
        return p
    }

    private fun line(color: Int, width: Float) = fill(color).apply { style = Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND }

    private fun glow(c: Canvas, color: Int, x: Float, y: Float, r: Float, a: Int) {
        if (a <= 0 || r <= 0f) return
        val g = glows.getOrPut(color) {
            Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawCircle(64f, 64f, 64f, Paint().apply {
                    shader = RadialGradient(64f, 64f, 64f, intArrayOf(tint(color, 255), tint(color, 70), tint(color, 0)),
                        floatArrayOf(0f, 0.32f, 1f), Shader.TileMode.CLAMP)
                })
            }
        }
        fill(-1).alpha = a.coerceAtMost(255)
        p.xfermode = add
        box.set(x - r, y - r, x + r, y + r)
        c.drawBitmap(g, null, box, p)
        p.xfermode = null
    }

    private fun picture(id: Int) = ScenePainter.picture(res, id, sample)

    /** A picture centred on ([x], [y]), [wide] across, turned by [turn] degrees. */
    private fun image(c: Canvas, id: Int, x: Float, y: Float, wide: Float, tall: Float, alpha: Int = 255, turn: Float = 0f, light: Boolean = false) {
        if (alpha <= 0) return
        val reach = if (turn == 0f) 0f else max(wide, tall) * 0.25f
        if (y - tall / 2f - reach >= h || y + tall / 2f + reach <= 0f || x - wide / 2f - reach >= w || x + wide / 2f + reach <= 0f) return
        if (turn != 0f) { c.save(); c.rotate(turn, x, y) }
        fill(-1).alpha = alpha.coerceAtMost(255)
        if (light) p.xfermode = add
        box.set(x - wide / 2f, y - tall / 2f, x + wide / 2f, y + tall / 2f)
        c.drawBitmap(picture(id), null, box, p)
        p.xfermode = null
        if (turn != 0f) c.restore()
    }

    /**
     * Where scenery that is [half] tall sits after passing [q] of its way down the screen. It slows in the middle so
     * there is time to take it in.
     */
    private fun fall(q: Float, half: Float): Float {
        val s = q + 0.75f * sin(q * 6.2832f) / 6.2832f
        return lerp(-half, h + half, s)
    }

    private fun showing(q: Float) = q > 0f && q < 1f
    private fun fade(q: Float) = (255 * ease(min(q, 1f - q) * 7f)).toInt()

    /**
     * [at] is the song position and [end] its length in seconds. With no length (the theme picker) a short voyage
     * plays over and over, driven by [time].
     */
    fun backdrop(c: Canvas, width: Float, height: Float, time: Float, beat: Float, at: Float, end: Float) {
        val demo = end <= 0f
        val length = if (demo) 45f else end
        if (plan.length != length) { plan = VoyagePlan(length); fetched = null }
        w = width; h = height
        sample = if (w <= 540f) 2 else 1
        val t = if (demo) time % 45f else at.coerceIn(0f, length + 60f)
        val lift = plan.lift(t)
        val land = plan.land(t)
        val gone = plan.travel(t)
        fetch(plan.stage(t))

        c.save()
        c.clipRect(0f, 0f, w, h)
        c.drawRect(0f, 0f, w, h, fill(rgb(0x03040C)))
        stars(c, gone, time)
        for (s in Stage.values()) {
            val q = plan.passing(s, t)
            if (showing(q)) scene(c, s, q, time, beat)
        }
        if (t < plan.cruise + 4f) homeward(c, t, lift)
        if (t > plan.descent - 2f) newWorld(c, t, time, land)
        streaks(c, gone, plan.speed(t))
        ship(c, t, time, beat, lift, land)
        if (t < plan.cruise) pad(c, t, time, lift, true)
        for (s in Stage.values()) if (s == Stage.BELT) {
            val q = plan.passing(s, t)
            if (showing(q)) rocks(c, q, time, true)
        }
        wormholeFlash(c, t)
        fill(-1).shader = RadialGradient(w / 2f, h * 0.45f, h * 0.72f, intArrayOf(0, 0, 0x99000008.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        caption(c, t)
        c.restore()
    }

    /** Reads the next place's pictures ahead on another thread, so flying into it does not stutter. */
    private fun fetch(now: Stage) {
        if (fetched == now) return
        fetched = now
        val next = Stage.values().getOrNull(now.ordinal + 1)
        val ids = if (next == null) intArrayOf(R.drawable.voyage_world, R.drawable.voyage_galaxy) else pictures(next)
        val size = sample
        Thread { for (id in ids) ScenePainter.picture(res, id, size) }.start()
    }

    private fun pictures(s: Stage) = when (s) {
        Stage.EARTH -> intArrayOf(R.drawable.voyage_earth, R.drawable.voyage_station)
        Stage.MOON -> intArrayOf(R.drawable.voyage_moon)
        Stage.MARS -> intArrayOf(R.drawable.voyage_mars)
        Stage.BELT -> intArrayOf(R.drawable.voyage_rock_0, R.drawable.voyage_rock_1, R.drawable.voyage_rock_2, R.drawable.voyage_rock_3)
        Stage.JUPITER -> intArrayOf(R.drawable.voyage_jupiter)
        Stage.SATURN -> intArrayOf(R.drawable.voyage_saturn)
        Stage.COMET -> intArrayOf(R.drawable.voyage_comet)
        Stage.NEBULA -> intArrayOf(R.drawable.voyage_nebula)
        Stage.SUPERNOVA -> intArrayOf(R.drawable.voyage_supernova)
        Stage.BLACKHOLE -> intArrayOf(R.drawable.voyage_blackhole)
        Stage.WORMHOLE -> intArrayOf(R.drawable.voyage_wormhole)
    }

    // The sky ------------------------------------------------------------------------

    private fun stars(c: Canvas, gone: Float, time: Float) {
        for (layer in 0..1) {
            val wide = w * (1f + layer * 0.7f)
            val tall = wide * 2f
            var y = frac(gone * (0.012f + layer * 0.022f) * h / tall + layer * 0.37f) * tall - tall
            while (y < h) {
                image(c, R.drawable.voyage_stars, w / 2f, y + tall / 2f, wide, tall + 1f, if (layer == 0) 255 else 170)
                y += tall
            }
        }
        // A few bright ones twinkle.
        for (i in 0 until 26) {
            val y = frac(hash(i + 50) + gone * (0.01f + hash(i) * 0.02f)) * h
            val x = hash(i + 7) * w
            val a = (120 + 110 * sin(time * (1.5f + hash(i + 2) * 3f) + i)).toInt()
            glow(c, if (i % 4 == 0) rgb(0xFFD9A8) else rgb(0xBFD8FF), x, y, w * (0.008f + hash(i + 3) * 0.012f), a)
        }
    }

    private fun streaks(c: Canvas, gone: Float, speed: Float) {
        if (speed <= 0.05f) return
        val fast = (speed - 1f).coerceAtLeast(0f)
        for (i in 0 until 34) {
            val near = hash(i + 900)
            val y = frac(hash(i + 910) + gone * (0.12f + near * 0.3f)) * h * 1.2f - h * 0.1f
            val x = hash(i + 920) * w
            val long = h * (0.006f + near * 0.012f) * speed * (1f + fast)
            c.drawLine(x, y - long, x, y, line(tint(rgb(0xCFE4FF), (speed.coerceAtMost(1f) * (30 + near * 60) + fast * 40).toInt()), w * (0.001f + near * 0.002f)))
        }
    }

    // The wonders ----------------------------------------------------------------------

    private fun scene(c: Canvas, s: Stage, q: Float, time: Float, beat: Float) {
        when (s) {
            Stage.EARTH -> {
                // Home, huge below, falling away; then the station slides by.
                val wide = w * lerp(2.3f, 1.5f, q)
                val top = lerp(h * 0.6f, h * 1.04f, ease(q))
                image(c, R.drawable.voyage_earth, w * lerp(0.5f, 0.2f, q), top + wide * 0.458f, wide, wide, (255 * ease((q - 0.05f) * 7f)).toInt())
                val sx = w * lerp(1.45f, -0.45f, q)
                val sy = h * lerp(0.2f, 0.34f, q)
                image(c, R.drawable.voyage_station, sx, sy, w * 0.56f, w * 0.56f * 420f / 620f, 255, sin(time * 0.3f) * 6f - 8f)
                if (frac(time * 0.8f) < 0.12f) glow(c, rgb(0xFF4A4A), sx, sy - w * 0.1f, w * 0.02f, 255)
            }
            Stage.MOON -> {
                val wide = w * lerp(0.8f, 1.15f, q)
                image(c, R.drawable.voyage_moon, w * 0.14f, fall(q, wide / 2f), wide, wide)
            }
            Stage.MARS -> {
                val wide = w * lerp(0.85f, 1.25f, q)
                val y = fall(q, wide / 2f)
                image(c, R.drawable.voyage_mars, w * 0.87f, y, wide, wide)
                // Its two little moons.
                for (i in 0..1) {
                    val a = time * (0.5f - i * 0.2f) + i * 2.6f
                    image(c, R.drawable.voyage_rock_1, w * 0.87f + cos(a) * wide * 0.66f, y + sin(a) * wide * 0.24f,
                        w * (0.13f - i * 0.04f), w * (0.13f - i * 0.04f), 255, time * 14f)
                }
            }
            Stage.BELT -> rocks(c, q, time, false)
            Stage.JUPITER -> {
                val wide = w * lerp(1.45f, 1.85f, q)
                val y = fall(q, wide / 2f)
                image(c, R.drawable.voyage_jupiter, w * 0.02f, y, wide, wide)
                for (i in 0..2) {
                    val x = w * (0.72f + 0.09f * i) + sin(time * 0.4f + i) * w * 0.03f
                    val my = y - wide * 0.3f + i * wide * 0.27f
                    val size = w * (0.09f - i * 0.018f)
                    image(c, R.drawable.voyage_moon, x, my, size, size)
                }
            }
            Stage.SATURN -> {
                val wide = w * lerp(1.7f, 2.3f, q)
                val tall = wide * 900f / 1400f
                val y = fall(q, tall / 2f)
                val x = w * lerp(0.86f, 0.62f, q)
                image(c, R.drawable.voyage_saturn, x, y, wide, tall)
                // Sunlight catching the ice in the rings.
                val roll = -13f / 57.2958f
                for (i in 0 until 34) {
                    val a = hash(i + 40) * 6.2832f + time * 0.06f
                    if (sin(a) < 0.2f) continue
                    val r = wide * (0.33f + hash(i + 41) * 0.15f)
                    val u = cos(a) * r; val v = sin(a) * r * 0.36f
                    val tw = max(0f, sin(time * 3f + i * 1.7f))
                    glow(c, Color.WHITE, x + u * cos(roll) - v * sin(roll), y + u * sin(roll) + v * cos(roll), w * 0.014f * tw, (230 * tw).toInt())
                }
            }
            Stage.COMET -> {
                val wide = w * 1.2f
                val x = w * lerp(1.35f, -0.25f, q)
                val y = h * lerp(-0.18f, 0.9f, q)
                image(c, R.drawable.voyage_comet, x, y, wide, wide * 2f, fade(q))
                // Grains shed from the head.
                val hx = x - wide * (350f - 180f) / 700f
                val hy = y + wide * (1130f - 700f) / 700f
                for (i in 0 until 40) {
                    val f = frac(hash(i + 70) + time * (0.3f + hash(i) * 0.4f))
                    glow(c, rgb(0xAEEBFF), hx + f * w * 0.3f + (hash(i + 71) - 0.5f) * w * 0.2f * f, hy - f * h * 0.3f,
                        w * 0.012f * (1f - f), (230 * (1f - f) * fade(q) / 255f).toInt())
                }
                glow(c, rgb(0xCFFFF8), hx, hy, w * (0.22f + beat * 0.06f), fade(q) * 2 / 3)
            }
            Stage.NEBULA -> {
                val wide = w * 1.25f
                val tall = wide * 16f / 9f
                val y = fall(q, tall / 2f)
                glow(c, rgb(0x14707A), w * 0.3f, y - tall * 0.2f, w * 1.1f, fade(q) / 2)
                glow(c, rgb(0x8A2A68), w * 0.8f, y + tall * 0.1f, w * 0.9f, fade(q) / 2)
                image(c, R.drawable.voyage_nebula, w * 0.5f, y, wide, tall, fade(q))
                for (i in 0 until 18) {
                    val tw = max(0f, sin(time * 2f + i * 2.3f))
                    glow(c, rgb(0xFFF0D0), hash(i + 130) * w, y + (hash(i + 131) - 0.6f) * tall * 0.8f,
                        w * 0.035f * tw, (tw * fade(q)).toInt())
                }
            }
            Stage.SUPERNOVA -> {
                val wide = w * lerp(0.7f, 2.1f, q)
                val x = w * 0.5f
                val y = lerp(h * 0.08f, h * 0.62f, q)
                val a = fade(q)
                glow(c, rgb(0x5A2A80), x, y, wide * 0.8f, a / 2)
                image(c, R.drawable.voyage_supernova, x, y, wide, wide, a, time * 3f)
                image(c, R.drawable.voyage_supernova, x, y, wide * 0.72f, wide * 0.72f, a / 3, -time * 5f + 90f, true)
                // The dead star left at its heart sweeps two beams round.
                val turn = time * 2.2f
                for (side in 0..1) {
                    val d = turn + side * 3.1416f
                    path.rewind(); path.moveTo(x, y)
                    path.lineTo(x + cos(d - 0.07f) * w * 0.8f, y + sin(d - 0.07f) * w * 0.8f)
                    path.lineTo(x + cos(d + 0.07f) * w * 0.8f, y + sin(d + 0.07f) * w * 0.8f)
                    path.close()
                    fill(-1).shader = RadialGradient(x, y, w * 0.8f, intArrayOf(tint(rgb(0xD8F4FF), a * 3 / 4), 0x0080C8FF), null, Shader.TileMode.CLAMP)
                    p.xfermode = add
                    c.drawPath(path, p)
                    p.xfermode = null
                }
                glow(c, Color.WHITE, x, y, w * (0.1f + beat * 0.14f), a)
            }
            Stage.BLACKHOLE -> {
                val wide = w * (0.7f + 1.15f * ease(min(q, 0.6f) / 0.6f))
                val x = w * 0.5f
                val y = fall(q, wide / 2f) - h * 0.08f * sin(q * 3.1416f)
                val a = fade(q)
                glow(c, rgb(0x6A2A08), x, y, wide * 0.75f, a / 2)
                image(c, R.drawable.voyage_blackhole, x, y, wide, wide, a, sin(time * 0.4f) * 4f)
                // Matter winding in.
                for (i in 0 until 70) {
                    val f = frac(hash(i + 210) + time * (0.07f + hash(i) * 0.08f))
                    val r = wide * (0.52f - 0.36f * f)
                    val turn = hash(i + 211) * 6.2832f + f * f * 7f + time * 0.3f
                    fun px(g: Float) = x + cos(g) * r
                    fun py(g: Float) = y + sin(g) * r * 0.34f - cos(g) * r * 0.06f
                    c.drawLine(px(turn - 0.14f), py(turn - 0.14f), px(turn), py(turn),
                        line(tint(if (i % 3 == 0) rgb(0xFFE7B8) else rgb(0xFF8A2E), (a * sin(f * 3.1416f) * 0.8f).toInt()), w * 0.004f))
                }
                if (beat > 0.02f) {
                    val r = wide * (0.14f + (1f - beat) * 0.55f)
                    c.drawCircle(x, y, r, line(tint(rgb(0xFFD9A0), (beat * a * 0.5f).toInt()), w * 0.008f * beat))
                }
            }
            Stage.WORMHOLE -> {
                // A tunnel that opens ahead and swallows the screen.
                val open = ease(q * 2f)
                val a = (255 * ease(q * 5f) * ease((1f - q) * 4f)).toInt()
                val x = w * 0.5f
                val y = lerp(h * 0.24f, h * 0.45f, open)
                val wide = lerp(w * 0.5f, h * 1.55f, open)
                image(c, R.drawable.voyage_wormhole, x, y, wide, wide, a * 6 / 10, time * 40f)
                for (i in 0..2) {
                    val f = frac(time * 0.55f + i / 3f)
                    val d = wide * (0.25f + f * f * 1.5f)
                    image(c, R.drawable.voyage_wormhole, x, y, d, d, (a * sin(f * 3.1416f) * 0.22f).toInt(), -time * 25f + i * 120f, true)
                }
            }
        }
    }

    private fun rocks(c: Canvas, q: Float, time: Float, front: Boolean) {
        val count = if (front) 3 else 48
        for (i in 0 until count) {
            val seed = if (front) i + 300 else i + 330
            val near = hash(seed)
            val size = if (front) w * (0.3f + near * 0.18f) else w * (0.05f + near * near * 0.26f)
            // Each drifts down at its own pace; the close ones keep to the sides, clear of the ship.
            val pace = if (front) 2.6f else 1f + near * 1.2f
            val from = if (front) 0.25f + i * 0.23f else hash(seed + 1) * 1.1f - 0.05f
            val y = h * 0.5f + (q - from) * h * (if (front) 2.2f else 1.25f) * pace
            if (y < -size || y > h + size) continue
            val x = if (front) w * (if (i % 2 == 0) 0.02f else 0.98f) else w * (hash(seed + 2) * 1.2f - 0.1f)
            image(c, ROCKS[seed % 4], x, y, size, size, if (front) 255 else (140 + near * 115).toInt(), time * (hash(seed + 3) - 0.5f) * 50f + seed * 40f)
        }
    }

    private fun wormholeFlash(c: Canvas, t: Float) {
        val exit = plan.start(Stage.WORMHOLE) + plan.span(Stage.WORMHOLE)
        val f = 1f - abs(t - exit) / 0.8f
        if (f > 0f) c.drawRect(0f, 0f, w, h, fill(tint(rgb(0xEAF4FF), (ease(f) * 130).toInt())))
    }

    // Leaving and arriving --------------------------------------------------------------

    /** The day sky of home, thinning to black as the rocket climbs. */
    private fun homeward(c: Canvas, t: Float, lift: Float) {
        val air = 1f - ease(lift * 1.25f)
        if (air <= 0f) return
        fill(-1).shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(rgb(0x07102E), rgb(0x21417E), rgb(0xE88A62)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        p.alpha = (air * 255).toInt()
        c.drawRect(0f, 0f, w, h, p)
        glow(c, rgb(0xFFB36A), w * 0.82f, h * (0.74f + lift * 0.4f), w * 0.8f, (air * 210).toInt())
        pad(c, t, 0f, lift, false)
    }

    /** The launch pad, and in front of it the clouds of smoke off the flame trench. */
    private fun pad(c: Canvas, t: Float, time: Float, lift: Float, smoke: Boolean) {
        val drop = lift * lift * h * 1.3f
        val ground = h * GROUND + drop
        val tall = w * 760f / 1080f
        if (!smoke) {
            if (ground - tall < h) {
                image(c, R.drawable.voyage_pad, w / 2f, ground + tall * (0.5f - 612f / 760f), w, tall)
                c.drawRect(0f, ground + tall * (1f - 612f / 760f) - 1f, w, h * 2f, fill(rgb(0x10141E)))
            }
            return
        }
        val since = t - plan.ignition
        if (since <= 0f) return
        val thick = ease(since * 1.4f) * (1f - ease(lift * 1.5f - 0.3f))
        for (i in 0 until 40) {
            val f = frac(hash(i + 400) + time * (0.25f + hash(i) * 0.25f))
            val side = if (i % 2 == 0) 1f else -1f
            val x = w / 2f + side * f * w * (0.2f + hash(i + 401) * 0.5f)
            val y = ground + h * 0.02f - f * h * 0.05f * hash(i + 402)
            val r = w * (0.03f + f * 0.13f)
            val a = (110 * thick * (1f - f * 0.7f)).toInt()
            c.drawCircle(x, y, r, fill(tint(rgb(0xC9BFC4), a)))
            c.drawCircle(x - r * 0.2f, y - r * 0.3f, r * 0.62f, fill(tint(rgb(0xF5E6DC), a)))
        }
        glow(c, rgb(0xFF9A3C), w / 2f, ground, w * 0.5f, (200 * thick).toInt())
    }

    private fun newWorld(c: Canvas, t: Float, time: Float, land: Float) {
        val seen = ease((t - (plan.descent - 2f)) / 4f)
        fill(-1).shader = LinearGradient(0f, 0f, 0f, h * 0.86f, intArrayOf(rgb(0x050418), rgb(0x1B1450), rgb(0x3D8E9E)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        p.alpha = (seen * 235).toInt()
        c.drawRect(0f, 0f, w, h, p)
        for (i in 0 until 90) {
            val tw = 0.6f + 0.4f * sin(time * (1f + hash(i) * 3f) + i)
            c.drawCircle(hash(i + 3) * w, hash(i + 71) * h * 0.55f, w * (0.0008f + hash(i + 9).pow(5) * 0.003f),
                fill(tint(Color.WHITE, (seen * tw * 230).toInt())))
        }
        image(c, R.drawable.voyage_galaxy, w * 0.74f, h * 0.27f, w * 0.92f, w * 0.6f, (seen * 255).toInt(), -14f, true)
        // A ringed giant and a small moon hang in this sky.
        image(c, R.drawable.voyage_saturn, w * 0.14f, h * 0.36f, w * 0.62f, w * 0.62f * 900f / 1400f, (seen * 215).toInt(), 8f)
        image(c, R.drawable.voyage_moon, w * 0.36f, h * 0.2f, w * 0.1f, w * 0.1f, (seen * 230).toInt())
        // The ground comes up to meet the ship.
        val rise = 1f - land
        val tall = w * 900f / 1080f
        val top = h * 0.56f + rise * rise * h * 0.62f
        image(c, R.drawable.voyage_world, w / 2f, top + tall / 2f, w, tall)
        c.drawRect(0f, top + tall - 1f, w, h * 2f, fill(rgb(0x0B0919)))
        for (i in 0 until 40) {
            val f = frac(hash(i + 610) + time * (0.03f + hash(i) * 0.05f))
            val y = top + tall * 0.95f - f * h * 0.3f
            glow(c, if (i % 3 == 0) rgb(0xFF9AE0) else rgb(0x7FF6FF), hash(i + 600) * w + sin(time + i) * w * 0.02f, y,
                w * 0.014f, (220 * seen * sin(f * 3.1416f) * land).toInt())
        }
    }

    // The ship ---------------------------------------------------------------------------

    private fun ship(c: Canvas, t: Float, time: Float, beat: Float, lift: Float, land: Float) {
        val tall = h * 0.37f
        val wide = tall * 0.4f
        val nozzle = tall * 801f / 900f
        val flying = h * 0.39f
        val standing = h * GROUND - nozzle
        val ground = h * 0.56f + w * 900f / 1080f * 0.845f - nozzle
        val top = if (land > 0f) lerp(flying, ground, land) else lerp(standing, flying, ease(lift))
        val free = lift * (1f - land)
        var x = w / 2f + sin(time * 0.7f) * w * 0.025f * free
        var lean = sin(time * 0.7f + 1.2f) * 2.5f * free
        // In the belt it weaves; by the black hole it has to fight the pull.
        val belt = plan.passing(Stage.BELT, t)
        if (showing(belt)) {
            val k = sin(belt * 3.1416f)
            x += sin(belt * 18f) * w * 0.09f * k
            lean += cos(belt * 18f) * 9f * k
        }
        val hole = plan.passing(Stage.BLACKHOLE, t)
        var shake = 0f
        if (showing(hole)) shake = sin(hole * 3.1416f) * w * 0.004f
        val warp = plan.passing(Stage.WORMHOLE, t)
        if (showing(warp)) shake = sin(warp * 3.1416f) * w * 0.006f
        if (t > plan.ignition && t < plan.cruise) shake = w * 0.004f * (1f - lift)
        x += sin(time * 47f) * shake
        val y = top + sin(time * 1.3f) * h * 0.005f * free + cos(time * 53f) * shake

        c.save()
        c.rotate(lean, x, y + tall * 0.5f)
        val thrust = plan.thrust(t)
        val away = t - (plan.liftOff + (plan.cruise - plan.liftOff) * 0.72f)
        val boosterTall = tall * 0.6f
        val boosterWide = boosterTall * 90f / 640f
        // The two boosters burn alongside, then are let go and tumble behind.
        if (away < 3.5f) for (side in floatArrayOf(-1f, 1f)) {
            val g = away.coerceAtLeast(0f)
            val bx = x + side * (wide * 0.17f + g * g * w * 0.05f)
            val by = y + nozzle - boosterTall / 2f + g * g * h * 0.075f
            if (away <= 0f) flame(c, bx, y + nozzle, boosterWide * 0.55f, tall * 0.3f * thrust, time, beat, (side + 2).toInt())
            image(c, R.drawable.voyage_booster, bx, by, boosterWide, boosterTall, 255, side * g * 26f)
            if (away > 0f && away < 0.5f) glow(c, rgb(0xFFF0D0), x + side * wide * 0.15f, y + nozzle - boosterTall * 0.6f, w * 0.1f, (255 * (1f - away * 2f)).toInt())
        }
        flame(c, x, y + nozzle, wide * 0.17f, tall * (0.42f + 0.1f * beat) * thrust, time, beat, 0)
        image(c, R.drawable.voyage_rocket, x, y + tall / 2f, wide, tall)
        // Small steering jets puff now and then.
        if (free > 0.9f) for (i in 0..1) {
            val f = frac(time * 0.55f + i * 0.47f)
            if (f < 0.09f) glow(c, rgb(0xDDEBFF), x + (i * 2 - 1) * wide * 0.17f, y + tall * 0.3f, w * 0.035f, (200 * (1f - f / 0.09f)).toInt())
        }
        if (frac(time) < 0.1f) glow(c, rgb(0xFF4A4A), x, y + tall * 0.02f, w * 0.022f, 255)
        c.restore()

        // Dust thrown out as it settles.
        if (land > 0.8f && t < plan.stop + 2f) {
            val settle = ease((land - 0.8f) * 5f) * (1f - ease((t - plan.stop) / 2f))
            for (i in 0 until 26) {
                val f = frac(hash(i + 800) + time * (0.3f + hash(i) * 0.3f))
                val side = if (i % 2 == 0) 1f else -1f
                c.drawCircle(x + side * f * w * 0.45f, ground + nozzle - f * h * 0.03f * hash(i + 801), w * (0.02f + f * 0.08f),
                    fill(tint(rgb(0x9C88C4), (90 * settle * (1f - f)).toInt())))
            }
        }
    }

    /** An exhaust plume [half] wide at the nozzle and [long] downwards, with the bright knots of a real one. */
    private fun flame(c: Canvas, x: Float, y: Float, half: Float, long: Float, time: Float, beat: Float, seed: Int) {
        if (long <= 1f) return
        val flicker = 0.9f + 0.1f * sin(time * 37f + seed * 2f) + 0.05f * sin(time * 61f)
        val reach = long * flicker
        glow(c, rgb(0xFF7A26), x, y + reach * 0.25f, half * 5f + beat * half, 150)
        for ((k, col) in intArrayOf(rgb(0xFF5A14), rgb(0xFFB43C), rgb(0xFFF6DC)).withIndex()) {
            val s = 1f - k * 0.28f
            path.rewind()
            path.moveTo(x - half * s, y)
            path.quadTo(x - half * 1.7f * s, y + reach * 0.32f * s, x + sin(time * 29f + seed) * half * 0.25f, y + reach * s * s)
            path.quadTo(x + half * 1.7f * s, y + reach * 0.32f * s, x + half * s, y)
            path.close()
            fill(-1).shader = LinearGradient(0f, y, 0f, y + reach * s * s, tint(col, 235), tint(col, 0), Shader.TileMode.CLAMP)
            p.xfermode = add
            c.drawPath(path, p)
            p.xfermode = null
        }
        for (i in 1..3) glow(c, rgb(0xD8ECFF), x, y + reach * i * 0.14f, half * (1.1f - i * 0.2f), 220 - i * 45)
        // Sparks.
        for (i in 0..9) {
            val f = frac(hash(i + seed * 20) + time * 1.8f)
            glow(c, rgb(0xFFC060), x + (hash(i + 33) - 0.5f) * half * 3f * f, y + f * reach * 1.4f, half * 0.3f * (1f - f), (240 * (1f - f)).toInt())
        }
    }

    private fun caption(c: Canvas, t: Float) {
        val words = plan.caption(t)
        val y = h * 0.142f
        fill(rgb(0x8FE3FF)).textSize = w * 0.03f
        p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        val half = p.measureText(words) / 2f + w * 0.03f
        box.set(w / 2f - half, y - w * 0.043f, w / 2f + half, y + w * 0.022f)
        c.drawRoundRect(box, w * 0.012f, w * 0.012f, fill(0x990A0D18.toInt()))
        fill(rgb(0x8FE3FF))
        c.drawText(words, w / 2f, y, p)
    }

    private companion object {
        /** Where the pad's top sits, as a fraction of the screen. */
        const val GROUND = 0.86f
        val ROCKS = intArrayOf(R.drawable.voyage_rock_0, R.drawable.voyage_rock_1, R.drawable.voyage_rock_2, R.drawable.voyage_rock_3)
    }
}
