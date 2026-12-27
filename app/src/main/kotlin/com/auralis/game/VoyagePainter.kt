package com.auralis

import android.content.res.Resources
import android.graphics.*
import android.graphics.Paint.Style
import com.auralis.VoyagePlan.Stage
import kotlin.math.*

/**
 * The Orrery theme: one rocket voyage per song. The rocket, the worlds and the far places are pictures rendered by
 * tools/theme-art/voyage.py for phones that cannot draw [SpaceRenderer]'s space; this flies past them as the song goes (see [VoyagePlan]).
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
    /** How solid the place being drawn is, and whether it is drawn in depth (so nothing may be skipped as off screen). */
    private var veil = 1f
    private var deep = false
    private var puffs: Array<Bitmap>? = null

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

    private fun glow(c: Canvas, color: Int, x: Float, y: Float, r: Float, strength: Int) {
        val a = (strength * veil).toInt()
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
        val solid = (alpha * veil).toInt()
        if (solid <= 0) return
        val reach = if (turn == 0f) 0f else max(wide, tall) * 0.25f
        if (!deep && (y - tall / 2f - reach >= h || y + tall / 2f + reach <= 0f || x - wide / 2f - reach >= w || x + wide / 2f + reach <= 0f)) return
        if (turn != 0f) { c.save(); c.rotate(turn, x, y) }
        fill(-1).alpha = solid.coerceAtMost(255)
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
        val s = q + 0.3f * sin(q * 6.2832f) / 6.2832f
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

        c.save()
        c.clipRect(0f, 0f, w, h)
        fetch(plan.stage(t))
        c.drawRect(0f, 0f, w, h, fill(rgb(0x03040C)))
        sky(c, gone, time)
        air(c, t)
        sun(c)
        warp(c, gone, plan.speed(t), time)
        tunnel(c, gone)
        for (s in Stage.values().reversed()) {
            val q = plan.passing(s, t)
            if (!showing(q)) continue
            if (s == Stage.NEBULA) nebula(c, q, time, beat, gone) else scene(c, s, q, time, beat)
        }
        if (t < plan.cruise + 4f) homeward(c, t, lift)
        if (t > plan.descent - 2f) newWorld(c, t, time, land)
        ship(c, t, time, beat, lift, land)
        if (t < plan.cruise) pad(c, t, time, lift, true)
        for (s in Stage.values()) if (s == Stage.BELT) {
            val q = plan.passing(s, t)
            if (showing(q)) rocks(c, q, time, true)
        }
        val cloud = plan.passing(Stage.NEBULA, t)
        if (showing(cloud)) wisps(c, cloud, gone, 4, 1.7f, 70)
        wormholeFlash(c, t)
        arrival(c, t)
        caption(c, t)
        c.restore()
    }

    /**
     * The theme page's still card: the rocket climbing past Saturn, with home below. It is put together from
     * pictures rather than traced by [SpaceRenderer], so it is there at once, and in full colour, on every phone.
     */
    fun cover(c: Canvas, width: Float, height: Float) {
        w = width; h = height
        sample = if (w <= 540f) 2 else 1
        val u = min(w, h / 1.5f)
        c.save()
        c.clipRect(0f, 0f, w, h)
        c.drawRect(0f, 0f, w, h, fill(rgb(0x03040C)))
        val sky = max(w, h * 9f / 16f)
        image(c, R.drawable.voyage_nebula, w / 2f, h / 2f, sky, sky * 16f / 9f)
        fill(-1).shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0x665B3CF0, 0x14123A78, 0x5512B5CF), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        for (i in 0 until 40) {
            glow(c, if (i % 4 == 0) rgb(0xFFD9A8) else rgb(0xD6E6FF), hash(i + 7) * w, hash(i + 50) * h,
                u * (0.008f + hash(i + 3) * 0.018f), 120 + (hash(i) * 135).toInt())
        }
        glow(c, rgb(0xFFB36A), w * 0.72f, h * 0.15f, u * 0.62f, 165)
        image(c, R.drawable.voyage_saturn, w * 0.72f, h * 0.15f, u * 0.98f, u * 0.98f * 900f / 1400f)
        image(c, R.drawable.voyage_moon, w * 0.17f, h * 0.11f, u * 0.17f, u * 0.17f)
        // Home, with the thin blue line of its air.
        val globe = w * 1.6f
        val x = w * 0.28f
        val middle = h * 0.81f + globe * 0.466f
        c.drawCircle(x, middle, globe * 0.474f, line(0x4466C8FF, u * 0.05f))
        image(c, R.drawable.voyage_earth, x, middle, globe, globe)
        c.drawCircle(x, middle, globe * 0.466f, line(0x99A8E4FF.toInt(), u * 0.01f))
        // The rocket, under full power and leaning into its climb.
        val tall = u * 0.83f
        val top = h * 0.47f - tall * 0.45f
        val nozzle = top + tall * 801f / 900f
        c.save()
        c.rotate(28f, w / 2f, h * 0.47f)
        flame(c, w / 2f, nozzle, tall * 0.068f, tall * 0.42f, 1.3f, 0.4f, 0)
        image(c, R.drawable.voyage_rocket, w / 2f, top + tall / 2f, tall * 0.4f, tall)
        c.restore()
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

    private fun sky(c: Canvas, gone: Float, time: Float) {
        val wide = max(w, h * 9f / 16f) * 1.18f
        image(c, R.drawable.voyage_nebula, w / 2f + sin(time * 0.05f) * w * 0.06f, h / 2f + sin(gone * 0.04f) * h * 0.07f,
            wide, wide * 16f / 9f)
        image(c, R.drawable.voyage_galaxy, w * 0.2f, h * (0.3f + 0.04f * sin(gone * 0.06f)), w * 0.62f, w * 0.4f, 170, -14f, true)
    }

    /** Stars born at the point far ahead and streaming out past the ship: the sense of flying in. */
    private fun warp(c: Canvas, gone: Float, speed: Float, time: Float) {
        val fast = (speed - 1f).coerceAtLeast(0f)
        for (i in 0 until 170) {
            val f = frac(hash(i + 900) + gone * 0.09f)
            val k = 0.09f / (1.04f - f)
            val back = 0.09f / (1.04f - f + 0.008f * speed + 0.025f * fast)
            val dx = (hash(i + 920) - 0.5f) * w * 1.5f
            val dy = (hash(i + 930) - 0.5f) * h * 1.1f
            val x = w * 0.5f + dx * k
            val y = h * FAR + dy * k
            if (x < 0f || x > w || y < 0f || y > h) continue
            val color = rgb(when (i % 6) { 0 -> 0xFFD9A8; 1 -> 0x9FD0FF; 2 -> 0xFFC6F0; else -> 0xFFFFFF })
            c.drawLine(w * 0.5f + dx * back, h * FAR + dy * back, x, y,
                line(tint(color, (240 * ease(f * 3f)).toInt()), w * (0.0015f + 0.006f * f * f)))
            if (i % 9 == 0 && f > 0.5f) glow(c, color, x, y, w * 0.03f * f, (200 * f * (0.7f + 0.3f * sin(time * 4f + i))).toInt())
        }
    }

    /** Banks of coloured cloud that open out as they come near, a tunnel to fly through. */
    private fun tunnel(c: Canvas, gone: Float) {
        val banks = clouds()
        for (i in 0 until 12) {
            val f = frac(hash(i + 40) + gone * 0.06f)
            val k = 0.12f / (1.05f - f)
            val turn = hash(i + 41) * 6.2832f
            val x = w * 0.5f + cos(turn) * w * 0.55f * k
            val y = h * FAR + sin(turn) * h * 0.3f * k
            val r = w * 0.28f * k
            fill(-1).alpha = (95 * ease(f * 3f) * ease((1f - f) * 4f)).toInt().coerceIn(0, 255)
            box.set(x - r, y - r, x + r, y + r)
            c.drawBitmap(banks[i % 3], null, box, p)
        }
    }

    /** The one sun that lights every world, with the flare it leaves in the glass. */
    private fun sun(c: Canvas) {
        val x = w * 0.07f
        val y = h * 0.09f
        glow(c, rgb(0xFF9A48), x, y, w * 0.65f, 150)
        glow(c, rgb(0xFFE6B0), x, y, w * 0.22f, 235)
        glow(c, Color.WHITE, x, y, w * 0.07f, 255)
        for (i in 1..4) glow(c, rgb(if (i % 2 == 0) 0x7FE0FF else 0xFFB070), x + i * w * 0.17f, y + i * h * 0.075f,
            w * (0.02f + 0.014f * (i % 3)), 75)
    }

    /** Night on the side of a world turned from the sun, and a bright edge of air on the side toward it. */
    private fun shade(c: Canvas, x: Float, y: Float, r: Float, air: Int, a: Int) {
        if (r < 2f || a <= 0) return
        fill(-1).shader = RadialGradient(x - r * 0.5f, y - r * 0.55f, r * 1.9f,
            intArrayOf(0, 0, tint(rgb(0x02030C), a * 215 / 255)), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p)
        box.set(x - r, y - r, x + r, y + r)
        c.drawArc(box, 140f, 170f, false, line(tint(air, a * 3 / 4), r * 0.03f))
    }

    /** A world met head on: a speck far ahead that swells and sweeps past one side. */
    private fun world(c: Canvas, s: Stage, q: Float, time: Float) {
        val side = if (s == Stage.MOON || s == Stage.JUPITER) -0.4f else 0.4f
        val k = 0.05f * exp(4f * q)
        val a = (255 * ease(q * 6f) * ease((1f - q) * 8f)).toInt()
        val x = w * (0.5f + side * k)
        val y = h * (FAR + 0.2f * k)
        val size = when (s) { Stage.JUPITER -> 1.15f; Stage.SATURN -> 1.5f; Stage.MARS -> 0.75f; else -> 0.68f }
        val d = w * size * k
        val air = rgb(when (s) { Stage.MARS -> 0xFF9466; Stage.JUPITER -> 0xFFD29A; Stage.SATURN -> 0xFFC480; else -> 0xC4D4FF })
        glow(c, air, x, y, d * 0.75f, a * 3 / 5)
        if (s == Stage.SATURN) {
            image(c, R.drawable.voyage_saturn, x, y, d, d * 900f / 1400f, a)
            return
        }
        val moons = when (s) { Stage.JUPITER -> 3; Stage.MARS -> 2; else -> 0 }
        // Moons on the far side are drawn first, so they pass behind their world.
        fun orbit(front: Boolean) {
            for (i in 0 until moons) {
                val turn = time * (0.5f - i * 0.12f) + i * 2.2f
                if ((sin(turn) > 0f) != front) continue
                val m = d * (0.13f - i * 0.025f) * (1f + 0.25f * sin(turn))
                val mx = x + cos(turn) * d * (0.66f + i * 0.14f)
                val my = y + sin(turn) * d * 0.2f
                image(c, R.drawable.voyage_moon, mx, my, m, m, a)
                shade(c, mx, my, m * 0.48f, rgb(0xC4D4FF), a)
            }
        }
        orbit(false)
        val id = when (s) { Stage.MARS -> R.drawable.voyage_mars; Stage.JUPITER -> R.drawable.voyage_jupiter; else -> R.drawable.voyage_moon }
        image(c, id, x, y, d, d, a)
        shade(c, x, y, d * when (s) { Stage.MARS -> 0.468f; Stage.JUPITER -> 0.482f; else -> 0.484f }, air, a)
        orbit(true)
    }

    private fun hue(s: Stage) = rgb(when (s) {
        Stage.EARTH -> 0x3D7BF0; Stage.MOON -> 0x6A6FD8; Stage.MARS -> 0xE0603A; Stage.BELT -> 0xB08050
        Stage.JUPITER -> 0xD89048; Stage.SATURN -> 0xC8A040; Stage.COMET -> 0x18B0B8; Stage.NEBULA -> 0xA040D0
        Stage.SUPERNOVA -> 0xE04890; Stage.BLACKHOLE -> 0xD06018; Stage.WORMHOLE -> 0x3860F0
    })

    private fun air(c: Canvas, t: Float) {
        val now = plan.stage(t)
        val before = Stage.values()[max(0, now.ordinal - 1)]
        val k = ease((t - plan.start(now) + 0.6f) / 1.8f)
        val from = hue(before); val to = hue(now)
        val color = Color.rgb(
            lerp(Color.red(from).toFloat(), Color.red(to).toFloat(), k).toInt(),
            lerp(Color.green(from).toFloat(), Color.green(to).toFloat(), k).toInt(),
            lerp(Color.blue(from).toFloat(), Color.blue(to).toFloat(), k).toInt())
        fill(-1).shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(tint(color, 100), tint(color, 22), tint(rgb(0x12B5CF), 80)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
    }

    private fun clouds(): Array<Bitmap> = puffs ?: Array(3) { n ->
        val color = rgb(longArrayOf(0x2FC6C0, 0xC4488E, 0xE89A5C)[n])
        Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { b ->
            val on = Canvas(b)
            val soft = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until 46) {
                val a = hash(n * 97 + i) * 6.2832f
                val d = hash(n * 97 + i + 50) * 46f
                val x = 80f + cos(a) * d; val y = 80f + sin(a) * d * 0.75f
                val r = 10f + hash(n * 97 + i + 100) * 22f
                soft.shader = RadialGradient(x, y, r, tint(color, 46), tint(color, 0), Shader.TileMode.CLAMP)
                on.drawCircle(x, y, r, soft)
            }
        }
    }.also { puffs = it }

    /** Banks of cloud rushing out of the distance and past the ship. */
    private fun wisps(c: Canvas, q: Float, gone: Float, count: Int, size: Float, strength: Int) {
        val banks = clouds()
        val here = ease(q * 4f) * ease((1f - q) * 4f)
        for (i in 0 until count) {
            val seed = i + count * 31
            val f = frac(hash(seed + 500) + gone * 0.13f)
            val side = (if (i % 2 == 0) 1f else -1f) * (0.15f + hash(seed + 501) * 0.6f)
            val x = w / 2f + side * w * (0.2f + f * f * 1.3f)
            val y = h * 0.14f + f * f * h
            val r = w * (0.08f + f * f * 0.85f) * size
            fill(-1).alpha = (strength * here * sin(f * 3.1416f)).toInt().coerceIn(0, 255)
            box.set(x - r, y - r, x + r, y + r)
            c.drawBitmap(banks[i % 3], null, box, p)
        }
    }

    /** Flying into the nebula: it opens up from ahead until it is all around, with lightning deep inside. */
    private fun nebula(c: Canvas, q: Float, time: Float, beat: Float, gone: Float) {
        val here = ease(q * 3.5f) * ease((1f - q) * 3.5f)
        val zoom = 0.35f + 0.75f * ease(q * 2.5f) + q * q * 0.9f
        val tall = max(h, w * 16f / 9f) * 1.15f
        c.save()
        c.scale(zoom, zoom, w / 2f, h * 0.3f)
        deep = true
        image(c, R.drawable.voyage_nebula, w / 2f, h * 0.45f, tall * 9f / 16f, tall, (235 * here).toInt())
        deep = false
        c.restore()
        wisps(c, q, gone, 16, 1f, 200)
        val strike = (time / 1.7f).toInt()
        val since = time / 1.7f - strike
        val flash = max(beat * 0.7f, if (since < 0.25f) 1f - since * 4f else 0f)
        glow(c, rgb(0xE6D4FF), w * (0.15f + hash(strike + 40) * 0.7f), h * (0.1f + hash(strike + 41) * 0.4f),
            w * 0.55f, (170 * flash * here).toInt())
        // Young stars lighting up as they come near.
        for (i in 0 until 22) {
            val f = frac(hash(i + 130) + gone * 0.17f)
            val x = w / 2f + (hash(i + 131) - 0.5f) * w * (0.3f + f * f * 2f)
            glow(c, rgb(0xFFF0D0), x, h * 0.14f + f * f * h, w * (0.006f + f * f * 0.05f), (240 * here * sin(f * 3.1416f)).toInt())
        }
    }

    /** The name of each new place, large for a moment as the rocket enters it. */
    private fun arrival(c: Canvas, t: Float) {
        if (t < plan.cruise || t >= plan.descent) return
        val s = plan.stage(t)
        if (s == Stage.EARTH) return
        val long = min(2.4f, plan.span(s) * 0.85f)
        val x = (t - plan.start(s)) / long
        if (x < 0f || x > 1f) return
        val a = ease(x * 5f) * ease((1f - x) * 3f)
        val y = h * 0.27f
        p.shader = null
        fill(tint(Color.WHITE, (a * 255).toInt()))
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        p.letterSpacing = 0.16f - 0.08f * ease(x * 2f)
        p.textSize = w * 0.075f
        val wide = p.measureText(s.caption)
        if (wide > w * 0.9f) p.textSize *= w * 0.9f / wide
        p.setShadowLayer(w * 0.03f, 0f, 0f, tint(Color.BLACK, (a * 230).toInt()))
        c.drawText(s.caption, w / 2f, y, p)
        p.clearShadowLayer()
        p.letterSpacing = 0f
        val half = w * 0.36f * ease(x * 3f)
        c.drawLine(w / 2f - half, y + w * 0.035f, w / 2f + half, y + w * 0.035f, line(tint(rgb(0x8FE3FF), (a * 220).toInt()), w * 0.004f))
    }

    // The wonders ----------------------------------------------------------------------

    private fun scene(c: Canvas, s: Stage, q: Float, time: Float, beat: Float) {
        when (s) {
            Stage.EARTH -> {
                // Home, huge below, falling away; then the station slides by.
                val wide = w * lerp(2.3f, 1.5f, q)
                val top = lerp(h * 0.6f, h * 1.04f, ease(q))
                val x = w * lerp(0.5f, 0.2f, q)
                val seen = ease((q - 0.05f) * 7f)
                if (seen > 0f) c.drawCircle(x, top + wide * 0.466f, wide * 0.474f, line(tint(rgb(0x66C8FF), (90 * seen).toInt()), w * 0.05f))
                image(c, R.drawable.voyage_earth, x, top + wide * 0.458f, wide, wide, (255 * seen).toInt())
                if (seen > 0f) c.drawCircle(x, top + wide * 0.458f, wide * 0.466f, line(tint(rgb(0xA8E4FF), (170 * seen).toInt()), w * 0.01f))
                val sx = w * lerp(1.45f, -0.45f, q)
                val sy = h * lerp(0.2f, 0.34f, q)
                image(c, R.drawable.voyage_station, sx, sy, w * 0.56f, w * 0.56f * 420f / 620f, 255, sin(time * 0.3f) * 6f - 8f)
                if (frac(time * 0.8f) < 0.12f) glow(c, rgb(0xFF4A4A), sx, sy - w * 0.1f, w * 0.02f, 255)
            }
            Stage.MOON, Stage.MARS -> world(c, s, q, time)
            Stage.BELT -> rocks(c, q, time, false)
            Stage.JUPITER, Stage.SATURN -> world(c, s, q, time)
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
            Stage.NEBULA -> {} // Flown through, not passed: see [nebula].
            Stage.SUPERNOVA -> {
                val wide = w * (0.12f + 2f * q * q)
                val x = w * 0.5f
                val y = lerp(h * FAR, h * 0.45f, q)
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
                val wide = w * (0.1f + 1.9f * q * q)
                val x = w * 0.5f
                val y = lerp(h * FAR, h * 0.42f, ease(q))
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
        for (i in 0 until if (front) 3 else 40) {
            val seed = if (front) i + 300 else i + 330
            val near = hash(seed)
            val turn = time * (hash(seed + 3) - 0.5f) * 50f + seed * 40f
            if (front) {
                // The close ones keep to the sides, clear of the ship.
                val size = w * (0.3f + near * 0.18f)
                val y = h * 0.5f + (q - 0.25f - i * 0.23f) * h * 5.7f
                image(c, ROCKS[seed % 4], w * (if (i % 2 == 0) 0.02f else 0.98f), y, size, size, 255, turn)
            } else {
                val f = frac(hash(seed + 1) + q * 1.7f)
                val k = 0.1f / (1.06f - f)
                val size = w * (0.04f + near * 0.1f) * k
                val a = (255 * ease(f * 4f) * ease(q * 6f) * ease((1f - q) * 6f)).toInt()
                image(c, ROCKS[seed % 4], w * 0.5f + (hash(seed + 2) - 0.5f) * w * 1.6f * k,
                    h * FAR + (hash(seed + 4) - 0.4f) * h * 0.7f * k, size, size, a, turn)
            }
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
        val tall = h * 0.33f
        val wide = tall * 0.4f
        val nozzle = tall * 801f / 900f
        val flying = h * 0.39f
        val standing = h * GROUND - nozzle
        val ground = h * 0.56f + w * 900f / 1080f * 0.845f - nozzle
        val top = if (land > 0f) lerp(flying, ground, land) else lerp(standing, flying, ease(lift))
        val free = lift * (1f - land)
        var x = w / 2f + sin(time * 0.7f) * w * 0.025f * free
        var lean = sin(time * 0.7f + 1.2f) * 3.5f * free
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

        // Upright to leave the pad and to land; in between it has tipped over and is seen from behind.
        val turn = ease((lift - 0.55f) / 0.45f) * (1f - ease(land * 3f))
        if (turn < 1f) {
        val side = if (turn > 0f) c.saveLayerAlpha(0f, 0f, w, h, (255 * (1f - turn)).toInt()) else c.save()
        c.scale(1f, 1f - 0.4f * turn, x, y + tall)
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
        flame(c, x, y + nozzle, wide * 0.17f, tall * (0.54f + 0.12f * beat) * thrust, time, beat, 0)
        image(c, R.drawable.voyage_rocket, x, y + tall / 2f, wide, tall)
        // Small steering jets puff now and then.
        if (free > 0.9f) for (i in 0..1) {
            val f = frac(time * 0.55f + i * 0.47f)
            if (f < 0.09f) glow(c, rgb(0xDDEBFF), x + (i * 2 - 1) * wide * 0.17f, y + tall * 0.3f, w * 0.035f, (200 * (1f - f / 0.09f)).toInt())
        }
        if (frac(time) < 0.1f) glow(c, rgb(0xFF4A4A), x, y + tall * 0.02f, w * 0.022f, 255)
        c.restoreToCount(side)
        }
        if (turn > 0f) {
            val rear = if (turn < 1f) c.saveLayerAlpha(0f, 0f, w, h, (255 * turn).toInt()) else c.save()
            astern(c, x - w / 2f, sin(time * 1.3f) * h * 0.006f, lean, time, beat, max(plan.thrust(t), 0.6f))
            c.restoreToCount(rear)
        }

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
    /** The ship from behind and a little above, nose toward the far point, so that it flies into the picture. */
    private fun astern(c: Canvas, sway: Float, bob: Float, lean: Float, time: Float, beat: Float, thrust: Float) {
        val r = w * 0.115f
        val tx = w * 0.5f + sway
        val ty = h * 0.69f + bob
        // The nose is farther off, so it moves less than the tail.
        val nx = w * 0.5f + sway * 0.35f
        val ny = h * 0.47f + bob * 0.5f
        val len = ty - ny
        fun cx(f: Float) = lerp(tx, nx, f)
        fun cy(f: Float) = lerp(ty, ny, f)

        // Rings of hot gas widening as they come back toward the player.
        for (i in 0 until 5) {
            val f = frac(time * 1.3f + i / 5f)
            val rr = r * (0.5f + f * 1.7f)
            val y = ty + f * h * 0.2f
            box.set(tx - rr, y - rr * 0.35f, tx + rr, y + rr * 0.35f)
            c.drawOval(box, line(tint(rgb(0x8FD8FF), (160 * (1f - f) * thrust).toInt().coerceIn(0, 255)), r * 0.08f * (1f - f) + 1f))
        }
        glow(c, rgb(0xFF8A30), tx, ty + r * 0.4f, r * (2.7f + beat), (190 * thrust).toInt())

        c.save()
        c.rotate(lean * 1.6f, tx, ty)
        for (s in floatArrayOf(-1f, 1f)) {
            path.rewind()
            path.moveTo(cx(0.55f) + s * r * 0.55f, cy(0.55f))
            path.lineTo(tx + s * r * 2.2f, ty + len * 0.06f)
            path.lineTo(tx + s * r * 2.05f, ty + len * 0.17f)
            path.lineTo(tx + s * r * 0.75f, ty)
            path.close()
            fill(-1).shader = LinearGradient(tx, 0f, tx + s * r * 2.2f, 0f, rgb(0xC9D2EA), rgb(0x46527E), Shader.TileMode.CLAMP)
            c.drawPath(path, p)
            c.drawLine(cx(0.55f) + s * r * 0.55f, cy(0.55f), tx + s * r * 2.2f, ty + len * 0.06f, line(rgb(0xFF5A48), r * 0.09f))
            glow(c, rgb(if (s < 0f) 0xFF4A4A else 0x4AFF9A), tx + s * r * 2.15f, ty + len * 0.11f, r * 0.3f, 230)
        }
        path.rewind()
        path.moveTo(tx - r, ty)
        path.cubicTo(tx - r * 1.05f, cy(0.45f), nx - r * 0.45f, cy(0.85f), nx, ny)
        path.cubicTo(nx + r * 0.45f, cy(0.85f), tx + r * 1.05f, cy(0.45f), tx + r, ty)
        path.close()
        fill(-1).shader = LinearGradient(tx - r, 0f, tx + r, 0f,
            intArrayOf(rgb(0x8C9BC4), Color.WHITE, rgb(0xC9D2EA), rgb(0x343E66)),
            floatArrayOf(0f, 0.3f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        // Bands arch round the hull, closer together and narrower the farther they are.
        for ((i, f) in floatArrayOf(0.16f, 0.34f, 0.5f, 0.63f, 0.84f).withIndex()) {
            val half = r * (1f - 0.7f * f * f)
            box.set(cx(f) - half, cy(f) - half * 0.42f, cx(f) + half, cy(f) + half * 0.42f)
            val red = i == 1 || i == 4
            c.drawArc(box, 184f, 172f, false, line(if (red) rgb(0xE8432F) else 0x66303A60, r * if (red) 0.13f else 0.025f))
        }
        // The cockpit, lit from within.
        val glassY = cy(0.71f) - r * 0.16f
        glow(c, rgb(0x5FE8FF), cx(0.71f), glassY, r * 0.55f, 170)
        box.set(cx(0.71f) - r * 0.22f, glassY - r * 0.27f, cx(0.71f) + r * 0.22f, glassY + r * 0.2f)
        c.drawOval(box, fill(rgb(0x1E6E9E)))
        c.drawCircle(cx(0.71f) - r * 0.08f, glassY - r * 0.1f, r * 0.06f, fill(Color.WHITE))
        // The upright tail fin.
        path.rewind()
        path.moveTo(cx(0.48f), cy(0.48f) - r * 0.3f)
        path.lineTo(tx - r * 0.07f, ty - r * 1.35f)
        path.lineTo(tx + r * 0.09f, ty - r * 1.3f)
        path.lineTo(tx + r * 0.13f, ty - r * 0.3f)
        path.close()
        fill(-1).shader = LinearGradient(tx - r * 0.1f, 0f, tx + r * 0.13f, 0f, rgb(0xFF7A5A), rgb(0x8A1E22), Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        // The engine end, facing the player, with its three bells burning.
        box.set(tx - r, ty - r * 0.5f, tx + r, ty + r * 0.5f)
        c.drawOval(box, fill(rgb(0x1A2038)))
        c.drawOval(box, line(rgb(0xAEBBE0), r * 0.08f))
        val bells = floatArrayOf(-0.48f, 0.07f, 0.48f, 0.07f, 0f, -0.17f)
        for (i in 0..2) {
            val bx = tx + bells[i * 2] * r
            val by = ty + bells[i * 2 + 1] * r
            box.set(bx - r * 0.29f, by - r * 0.2f, bx + r * 0.29f, by + r * 0.2f)
            c.drawOval(box, fill(rgb(0x39435F)))
            c.drawOval(box, line(rgb(0xD5DEF5), r * 0.04f))
            flame(c, bx, by, r * 0.17f, h * 0.12f * thrust * (1f + 0.2f * beat), time, beat, i)
            glow(c, rgb(0xFFE9B0), bx, by, r * 0.34f, 255)
        }
        c.restore()
    }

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
        /** How far down the screen the point the ship flies toward lies. */
        const val FAR = 0.24f
        val ROCKS = intArrayOf(R.drawable.voyage_rock_0, R.drawable.voyage_rock_1, R.drawable.voyage_rock_2, R.drawable.voyage_rock_3)
    }
}
