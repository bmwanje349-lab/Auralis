package com.auralis

import android.content.res.Resources
import android.graphics.*
import android.graphics.Paint.Style
import com.auralis.VoyagePlan.Stage
import kotlin.math.*

/**
 * The Orrery theme: one rocket voyage per song. The rocket, the worlds, the far places and the clouds are pictures
 * rendered by tools/theme-art/voyage.py and layers.py; this flies the one rocket past them as the song goes (see
 * [VoyagePlan]). Depth is parallax: the farther a thing is, the smaller it is and the slower it moves.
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
    /** The black hole's place on screen and how far round it starlight is bent; no bending when the reach is 0. */
    private var lensX = 0f
    private var lensY = 0f
    private var lensR = 0f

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
        val a = strength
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

    private fun picture(id: Int) = ScenePainter.picture(res, id, if (id in PUFFS) 1 else sample)

    private fun puff(c: Canvas, id: Int, x: Float, y: Float, size: Float, alpha: Float, turn: Float = 0f, light: Boolean = false) =
        image(c, id, x, y, size, size, (alpha * 255f).toInt().coerceIn(0, 255), turn, light)

    /** A picture centred on ([x], [y]), [wide] across, turned by [turn] degrees. */
    private fun image(c: Canvas, id: Int, x: Float, y: Float, wide: Float, tall: Float, alpha: Int = 255, turn: Float = 0f, light: Boolean = false) {
        val solid = alpha
        if (solid <= 0) return
        val reach = if (turn == 0f) 0f else max(wide, tall) * 0.25f
        if ((y - tall / 2f - reach >= h || y + tall / 2f + reach <= 0f || x - wide / 2f - reach >= w || x + wide / 2f + reach <= 0f)) return
        if (turn != 0f) { c.save(); c.rotate(turn, x, y) }
        fill(-1).alpha = solid.coerceAtMost(255)
        if (light) p.xfermode = add
        box.set(x - wide / 2f, y - tall / 2f, x + wide / 2f, y + tall / 2f)
        c.drawBitmap(picture(id), null, box, p)
        p.xfermode = null
        if (turn != 0f) c.restore()
    }

    private fun showing(q: Float) = q > 0f && q < 1f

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
        val hole = plan.passing(Stage.BLACKHOLE, t)
        lensR = 0f
        if (showing(hole)) {
            val k = approach(hole)
            lensX = holeX(k); lensY = holeY(k); lensR = w * 0.36f * min(k, 1.4f)
        }

        c.save()
        c.clipRect(0f, 0f, w, h)
        fetch(plan.stage(t))
        c.drawRect(0f, 0f, w, h, fill(rgb(0x03040C)))
        sky(c, gone, time)
        air(c, t)
        stars(c, gone, time)
        sun(c)
        warp(c, gone, plan.speed(t), time)
        drift(c, gone)
        for (s in Stage.values().reversed()) {
            val q = plan.passing(s, t)
            if (!showing(q) || s == Stage.WORMHOLE) continue
            when (s) {
                Stage.NEBULA -> nebula(c, q, time, beat, false)
                Stage.SUPERNOVA -> supernova(c, q, time, beat, false)
                Stage.BLACKHOLE -> blackHole(c, q, time, beat)
                else -> scene(c, s, q, time, beat)
            }
        }
        if (t < plan.cruise + plan.span(Stage.EARTH) * 1.3f) homeward(c, t, lift)
        if (t < plan.cruise) launchClouds(c, lift, false)
        val through = passage(t)
        if (through > 0f && t < plan.descent) wormhole(c, through, time)
        if (t >= plan.descent) newWorld(c, t, time, land)
        ship(c, t, time, beat, lift, land)
        if (t < plan.cruise) {
            pad(c, t, time, lift, true)
            launchClouds(c, lift, true)
        }
        val belt = plan.passing(Stage.BELT, t)
        if (showing(belt)) rocks(c, belt, time, true)
        val cloud = plan.passing(Stage.NEBULA, t)
        if (showing(cloud)) nebula(c, cloud, time, beat, true)
        val blast = plan.passing(Stage.SUPERNOVA, t)
        if (showing(blast)) supernova(c, blast, time, beat, true)
        arrival(c, t)
        caption(c, t)
        c.restore()
    }

    /** How far through the wormhole, 0 to 1, ending exactly as the descent begins. */
    private fun passage(t: Float): Float {
        val from = plan.start(Stage.WORMHOLE) - plan.span(Stage.WORMHOLE) * 0.2f
        return ((t - from) / (plan.descent - from)).coerceIn(0f, 1f)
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
        val ids = if (next == null) intArrayOf(R.drawable.voyage_world, R.drawable.voyage_saturn) else pictures(next)
        val size = sample
        Thread { for (id in ids) ScenePainter.picture(res, id, if (id in PUFFS) 1 else size) }.start()
    }

    private fun pictures(s: Stage) = when (s) {
        Stage.EARTH -> intArrayOf(R.drawable.voyage_earth, R.drawable.voyage_station)
        Stage.MOON -> intArrayOf(R.drawable.voyage_moon)
        Stage.MARS -> intArrayOf(R.drawable.voyage_mars)
        Stage.BELT -> intArrayOf(R.drawable.voyage_rock_0, R.drawable.voyage_rock_1, R.drawable.voyage_rock_2, R.drawable.voyage_rock_3)
        Stage.JUPITER -> intArrayOf(R.drawable.voyage_jupiter)
        Stage.SATURN -> intArrayOf(R.drawable.voyage_saturn)
        Stage.COMET -> intArrayOf(R.drawable.voyage_comet)
        Stage.NEBULA -> intArrayOf(R.drawable.voyage_pillars, R.drawable.voyage_puff_teal, R.drawable.voyage_puff_rose,
            R.drawable.voyage_puff_gold, R.drawable.voyage_puff_dust)
        Stage.SUPERNOVA -> intArrayOf(R.drawable.voyage_supernova, R.drawable.voyage_puff_fire, R.drawable.voyage_puff_ice)
        Stage.BLACKHOLE -> intArrayOf(R.drawable.voyage_blackhole)
        Stage.WORMHOLE -> intArrayOf(R.drawable.voyage_wormhole)
    }

    // The sky ------------------------------------------------------------------------

    /** The farthest layer: deep space, which repeats from top to bottom and barely moves. */
    private fun sky(c: Canvas, gone: Float, time: Float) {
        val wide = max(w, h * 540f / 1170f) * 1.1f
        val tall = wide * 1170f / 540f
        val x = w / 2f + sin(time * 0.05f) * w * 0.04f
        val down = frac(gone * 0.006f) * tall
        image(c, R.drawable.voyage_deep, x, down - tall / 2f, wide, tall + 1f)
        image(c, R.drawable.voyage_deep, x, down + tall / 2f, wide, tall + 1f)
        image(c, R.drawable.voyage_deep, x, down + tall * 1.5f, wide, tall + 1f)
        // A far galaxy, sliding down the sky over the length of the voyage.
        val far = frac(gone * 0.0045f + 0.42f) * (h + w) - w * 0.3f
        image(c, R.drawable.voyage_galaxy, w * 0.2f, far, w * 0.55f, w * 0.36f, 190, -14f, true)
    }

    /** Three fields of stars, each nearer one bigger and faster: the parallax of flight. */
    private fun stars(c: Canvas, gone: Float, time: Float) {
        for (layer in 0..2) {
            val pace = when (layer) { 0 -> 0.014f; 1 -> 0.038f; else -> 0.095f }
            val size = w * when (layer) { 0 -> 0.0013f; 1 -> 0.0022f; else -> 0.0036f }
            for (i in 0 until 90 - layer * 30) {
                val seed = i + layer * 211
                var x = hash(seed + 1000) * w
                var y = frac(hash(seed + 1301) + gone * pace) * h * 1.04f - h * 0.02f
                if (lensR > 0f) {
                    // Light passing the black hole is bent outward round it.
                    val dx = x - lensX
                    val dy = y - lensY
                    val d = max(dx * dx + dy * dy, 1f)
                    val push = 1f + lensR * lensR / d
                    if (push < 6f) { x = lensX + dx * push; y = lensY + dy * push }
                }
                val twinkle = 0.65f + 0.35f * sin(time * (1f + hash(seed) * 3f) + seed)
                c.drawCircle(x, y, size * (0.6f + hash(seed + 7) * 0.8f),
                    fill(tint(rgb(when (i % 5) { 0 -> 0xFFE2BC; 1 -> 0xBFD8FF; else -> 0xFFFFFF }), (230 * twinkle).toInt())))
            }
        }
    }

    /** Thin gas in the middle distance, always drifting by, so that empty space still has depth. */
    private fun drift(c: Canvas, gone: Float) {
        for (i in 0 until 6) {
            val size = w * (0.7f + 0.22f * (i % 3))
            val f = frac(hash(i + 60) + gone * (0.022f + 0.012f * (i % 3)))
            puff(c, if (i % 2 == 0) R.drawable.voyage_puff_teal else R.drawable.voyage_puff_rose,
                if (i % 2 == 0) w * (0.02f + 0.2f * hash(i + 61)) else w * (0.78f + 0.2f * hash(i + 61)),
                f * (h + size) - size / 2f, size, 0.22f, i * 67f)
        }
    }

    /** Stars born at the point far ahead and streaming out past the ship: the sense of flying in. */
    private fun warp(c: Canvas, gone: Float, speed: Float, time: Float) {
        val fast = (speed - 1f).coerceAtLeast(0f)
        for (i in 0 until 80 + (fast * 30f).toInt().coerceAtMost(110)) {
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

    /** How near a thing met head on has come: a speck at 0, then swelling ever faster. */
    private fun approach(q: Float) = 0.05f * exp(4f * q)

    /** Sideways from the line of flight: gently at first, then well clear, so that nothing has to fade away. */
    private fun aside(k: Float, side: Float) = w * (0.5f + side * k * (1f + 0.35f * k * k))

    private fun holeX(k: Float) = aside(k, 0.40f)
    private fun holeY(k: Float) = h * (FAR + 0.2f * k)

    /** A world met head on: a speck far ahead that swells and sweeps past one side. */
    private fun world(c: Canvas, s: Stage, q: Float, time: Float) {
        val side = if (s == Stage.MOON || s == Stage.JUPITER) -0.4f else 0.4f
        val k = approach(q)
        val a = (255 * ease(q * 6f)).toInt()
        val x = aside(k, side)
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

    /**
     * The nebula: clouds standing at many depths, with the great pillars among them. It shows first as a small glow far
     * ahead, then opens as the ship comes, and its banks go by on every side; [front] draws the nearest over the ship.
     */
    private fun nebula(c: Canvas, q: Float, time: Float, beat: Float, front: Boolean) {
        val cam = lerp(-7f, 11.5f, q)
        val strike = (time / 1.7f).toInt()
        val since = time / 1.7f - strike
        val flash = max(beat * 0.7f, if (since < 0.25f) 1f - since * 4f else 0f)
        var pillars = front
        for (i in CLOUDS - 1 downTo 0) {
            // Clouds are numbered nearest first, so this draws from the back.
            val z = 1f + 9f * (i + hash(i + 140)) / CLOUDS
            if (!pillars && z < 7.4f) {
                pillars = true
                val d = 7.4f - cam
                if (d > 0.5f) {
                    val k = 1.6f / d
                    val wide = w * 2.3f * k
                    val seen = ease((11f - d) / 5f) * ease((d - 1.1f) / 1.6f)
                    image(c, R.drawable.voyage_pillars, w * 0.5f - w * 0.25f * k, h * (FAR + 0.03f) + h * 0.22f * k, wide, wide * 16f / 9f, (235 * seen).toInt())
                }
            }
            val d = z - cam
            if (d < 0.22f || d > 12f || (d < 1.25f) != front) continue
            val k = 1.6f / d
            val side = if (i % 2 == 0) 1f else -1f
            val x = w * 0.5f + side * (0.18f + hash(i + 141) * 1.0f) * w * k
            val y = h * (FAR + 0.05f) + (hash(i + 142) - 0.4f) * h * 0.95f * k
            val size = w * (0.85f + hash(i + 143) * 0.6f) * k
            if (x + size / 2f < 0f || x - size / 2f > w || y + size / 2f < 0f || y - size / 2f > h) continue
            var a = ease((12f - d) / 6f) * ease((d - 0.22f) / 0.7f) * ease((w * 2.5f - size) / (w * 0.8f))
            if (front) a *= 0.6f
            val id = if (i % 7 == 3) R.drawable.voyage_puff_dust else when ((i / 2 + i / 9) % 3) {
                0 -> R.drawable.voyage_puff_teal; 1 -> R.drawable.voyage_puff_rose; else -> R.drawable.voyage_puff_gold }
            puff(c, id, x, y, size, a, hash(i + 144) * 360f)
            // Young stars buried in the clouds light them from inside.
            if (i % 5 == 0) {
                glow(c, rgb(0xFFF0D0), x, y, size * 0.14f, (220 * a).toInt())
                glow(c, rgb(0xE6D4FF), x, y, size * 0.6f, (130 * a * if ((strike + i) % 3 == 0) flash else 0f).toInt())
            }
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
                // The station slides by; home itself is drawn with the launch, see [homeward].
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
                val x = w * lerp(1.9f, -0.9f, q)
                val y = h * lerp(-0.55f, 1.25f, q)
                image(c, R.drawable.voyage_comet, x, y, wide, wide * 2f)
                // Grains shed from the head.
                val hx = x - wide * (350f - 180f) / 700f
                val hy = y + wide * (1130f - 700f) / 700f
                for (i in 0 until 40) {
                    val f = frac(hash(i + 70) + time * (0.3f + hash(i) * 0.4f))
                    glow(c, rgb(0xAEEBFF), hx + f * w * 0.3f + (hash(i + 71) - 0.5f) * w * 0.2f * f, hy - f * h * 0.3f,
                        w * 0.012f * (1f - f), (230 * (1f - f)).toInt())
                }
                glow(c, rgb(0xCFFFF8), hx, hy, w * (0.22f + beat * 0.06f), 170)
            }
            Stage.NEBULA, Stage.SUPERNOVA, Stage.BLACKHOLE, Stage.WORMHOLE -> {} // Flown through: drawn on their own.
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
                val f = q * 2f - hash(seed + 1)
                if (f <= 0f || f >= 1.03f) continue
                val k = 0.1f / (1.06f - f)
                val size = w * (0.04f + near * 0.1f) * k
                val a = (255 * ease(f * 4f)).toInt()
                image(c, ROCKS[seed % 4], w * 0.5f + (hash(seed + 2) - 0.5f) * w * 1.6f * k,
                    h * FAR + (hash(seed + 4) - 0.4f) * h * 0.7f * k, size, size, a, turn)
            }
        }
    }

    /**
     * A star at the end of its life, ahead and to one side: it swells, bursts, and throws out a ball of burning gas with
     * real depth, the far side small and dim, the near side rushing past; [front] draws what is nearer than the ship.
     */
    private fun supernova(c: Canvas, q: Float, time: Float, beat: Float, front: Boolean) {
        val k = approach(q)
        val x = aside(k, -0.16f)
        val y = h * (FAR + 0.11f * k)
        val burst = 0.3f
        val e = ((q - burst) / (1f - burst)).coerceIn(0f, 1f)
        if (q < burst) {
            if (front) return
            // The swelling, shuddering star.
            val swell = ease(q / burst)
            val r = w * (0.012f + 0.07f * swell * swell) * (1f + 0.12f * sin(time * (8f + 14f * swell)) * swell)
            val a = (255 * ease(q * 8f)).toInt()
            glow(c, rgb(0xFF4A20), x, y, r * 6f, a * 3 / 4)
            glow(c, rgb(0xFFB060), x, y, r * 2.4f, a)
            c.drawCircle(x, y, r * 0.8f, fill(tint(rgb(0xFFF2D8), a)))
            return
        }
        val out = 1f - (1f - e) * (1f - e) * (1f - e)
        val grow = 0.25f + 1.05f * out
        val scale = w * (0.3f + 0.85f * min(k, 1.6f))
        val last = ease((1f - q) * 3.5f)
        if (!front) {
            glow(c, rgb(0x6A2A90), x, y, scale * grow * 1.1f, (170 * last).toInt())
            // Far half, then the glowing remnant at its heart.
            shell(c, x, y, scale, grow, time, last, false)
            val heart = scale * grow * 1.05f
            image(c, R.drawable.voyage_supernova, x, y, heart, heart, (235 * last).toInt(), time * 3f)
            image(c, R.drawable.voyage_supernova, x, y, heart * 0.62f, heart * 0.62f, (120 * last).toInt(), -time * 5f + 90f, true)
            // The dead star left behind sweeps two beams round.
            val turn = time * 2.2f
            for (side in 0..1) {
                val d = turn + side * 3.1416f
                path.rewind(); path.moveTo(x, y)
                path.lineTo(x + cos(d - 0.06f) * scale * 0.8f, y + sin(d - 0.06f) * scale * 0.8f)
                path.lineTo(x + cos(d + 0.06f) * scale * 0.8f, y + sin(d + 0.06f) * scale * 0.8f)
                path.close()
                fill(-1).shader = RadialGradient(x, y, scale * 0.8f, intArrayOf(tint(rgb(0xD8F4FF), (170 * last).toInt()), 0x0080C8FF), null, Shader.TileMode.CLAMP)
                p.xfermode = add
                c.drawPath(path, p)
                p.xfermode = null
            }
            glow(c, Color.WHITE, x, y, w * (0.09f + beat * 0.1f), (255 * last).toInt())
            // The shock wave runs out ahead of the gas.
            val ring = scale * (0.2f + 1.5f * out)
            box.set(x - ring, y - ring * 0.42f, x + ring, y + ring * 0.42f)
            c.drawOval(box, line(tint(rgb(0xBFE4FF), (200 * (1f - out) * last).toInt()), w * 0.012f * (1f - out) + 1f))
        } else {
            shell(c, x, y, scale, grow, time, last, true)
        }
        // Burning fragments flung out, the nearer ones longer and faster.
        for (i in 0 until 70) {
            val near = hash(i + 517)
            if ((near > 0.6f) != front) continue
            val turn = hash(i + 511) * 6.2832f
            val far = scale * out * (0.35f + 1.1f * near)
            val tail = far * (1f - 0.22f * (0.4f + near))
            c.drawLine(x + cos(turn) * tail, y + sin(turn) * tail * 0.85f, x + cos(turn) * far, y + sin(turn) * far * 0.85f,
                line(tint(rgb(if (i % 3 == 0) 0xBFE4FF else 0xFFC878), (230 * (1f - e * 0.7f) * last).toInt()), w * (0.002f + 0.006f * near)))
        }
        if (front) {
            val flash = 1f - abs(q - burst - 0.025f) / 0.05f
            if (flash > 0f) c.drawRect(0f, 0f, w, h, fill(tint(rgb(0xFFF4E0), (ease(flash) * 110).toInt())))
        }
    }

    private fun shell(c: Canvas, x: Float, y: Float, scale: Float, grow: Float, time: Float, last: Float, front: Boolean) {
        val turn = time * 0.12f
        for (i in 0 until SHELL) {
            // Spread evenly over a ball.
            val up = 1f - 2f * (i + 0.5f) / SHELL
            val round = sqrt(1f - up * up)
            val angle = i * 2.39996f + turn
            val depth = sin(angle) * round
            if ((depth > 0.25f) != front) continue
            val reach = grow * (0.82f + 0.36f * hash(i + 450))
            val near = 1f / (1f - 0.42f * depth * min(reach, 1.3f))
            val px = x + cos(angle) * round * reach * scale * 0.55f * near
            val py = y + up * reach * scale * 0.55f * near
            val size = scale * (0.13f + 0.15f * grow) * near * near * (0.7f + 0.7f * hash(i + 451))
            val a = last * (0.62f + 0.33f * depth) * (if (front) 0.8f else 1f) * ease((w * 1.9f - size) / w)
            puff(c, if (i % 4 == 0) R.drawable.voyage_puff_ice else R.drawable.voyage_puff_fire, px, py, size, a, i * 47f + time * 4f)
        }
    }

    /**
     * The black hole, met like a world: a speck of light ahead that swells and goes by on the right, dragging matter in
     * and bending the stars behind it (see [stars]).
     */
    private fun blackHole(c: Canvas, q: Float, time: Float, beat: Float) {
        val k = approach(q)
        val x = holeX(k)
        val y = holeY(k)
        val wide = w * (0.03f + 1.35f * k)
        val a = (255 * ease(q * 6f)).toInt()
        glow(c, rgb(0x6A2A08), x, y, wide * 0.8f, a / 2)
        image(c, R.drawable.voyage_blackhole, x, y, wide, wide, a, sin(time * 0.4f) * 4f - 6f)
        // Matter winding in: the far side of each orbit is hidden where the hole stands in front of it.
        for (i in 0 until 90) {
            val f = frac(hash(i + 210) + time * (0.07f + hash(i) * 0.08f))
            val r = wide * (0.72f - 0.54f * f)
            val turn = hash(i + 211) * 6.2832f + f * f * 7f + time * 0.3f
            if (sin(turn) < 0f && r < wide * 0.3f) continue
            fun px(g: Float) = x + cos(g) * r
            fun py(g: Float) = y + sin(g) * r * 0.3f - cos(g) * r * 0.1f
            c.drawLine(px(turn - 0.22f), py(turn - 0.22f), px(turn), py(turn),
                line(tint(if (i % 3 == 0) rgb(0xFFE7B8) else rgb(0xFF8A2E), (a * sin(f * 3.1416f) * 0.85f).toInt()),
                    w * 0.002f + wide * 0.003f * (1f + sin(turn))))
        }
        if (beat > 0.02f) {
            val r = wide * (0.14f + (1f - beat) * 0.5f)
            c.drawCircle(x, y, r, line(tint(rgb(0xFFD9A0), (beat * a * 0.4f).toInt()), w * 0.008f * beat))
        }
    }

    /**
     * Into the wormhole and out the other side: its mouth opens ahead, the ship flies in, walls of light rush past round
     * a bending tunnel, and the new world's sky opens at the far end. [u] runs from 0 to 1.
     */
    private fun wormhole(c: Canvas, u: Float, time: Float) {
        val mx = w * 0.5f
        val my = h * 0.36f
        val opening = ease(u / 0.34f)
        val swallow = ease((u - 0.3f) / 0.16f)
        val mouth = w * 0.34f * opening * opening + h * 1.25f * swallow * swallow
        if (mouth < 1f) return
        // Space wound round the mouth.
        if (swallow < 1f) {
            val round = mouth * 3.3f
            image(c, R.drawable.voyage_wormhole, mx, my, round, round, (230 * opening).toInt(), time * 40f)
            glow(c, rgb(0x6AA8FF), mx, my, mouth * 1.8f, (200 * opening).toInt())
        }
        c.save()
        path.rewind()
        circle(path, mx, my, mouth)
        c.clipPath(path)
        tunnel(c, mx, my, time)
        val leaving = ((u - 0.72f) / 0.28f).coerceIn(0f, 1f)
        if (leaving > 0f) {
            val far = w * 0.015f + h * 1.3f * leaving.pow(3f)
            val ex = mx + sin(time * 1.3f) * w * 0.1f * (1f - leaving)
            glow(c, rgb(0xCFF2FF), ex, my, far * 1.6f + w * 0.12f, (255 * (1f - leaving * 0.6f)).toInt())
            c.save()
            path.rewind()
            circle(path, ex, my, far)
            c.clipPath(path)
            newSky(c, time)
            c.restore()
            c.drawCircle(ex, my, far, line(tint(rgb(0xD8F6FF), (255 * (1f - leaving)).toInt()), w * 0.03f * (1f - leaving) + 1f))
        }
        c.restore()
        if (swallow < 1f) {
            c.drawCircle(mx, my, mouth, line(tint(rgb(0x9FD8FF), (230 * opening * (1f - swallow)).toInt()), w * 0.02f))
            c.drawCircle(mx, my, mouth * 1.05f, line(tint(rgb(0xC88CFF), (150 * opening * (1f - swallow)).toInt()), w * 0.035f))
        }
    }

    private fun circle(to: Path, x: Float, y: Float, r: Float) {
        val k = r * 0.5523f
        to.moveTo(x + r, y)
        to.cubicTo(x + r, y + k, x + k, y + r, x, y + r)
        to.cubicTo(x - k, y + r, x - r, y + k, x - r, y)
        to.cubicTo(x - r, y - k, x - k, y - r, x, y - r)
        to.cubicTo(x + k, y - r, x + r, y - k, x + r, y)
        to.close()
    }

    private fun tunnel(c: Canvas, mx: Float, my: Float, time: Float) {
        // The far end wanders, so the tunnel bends; near rings stay round the ship.
        val bx = sin(time * 1.3f) * w * 0.14f
        val by = cos(time * 0.9f) * h * 0.04f
        c.drawRect(0f, 0f, w, h, fill(rgb(0x060A30)))
        image(c, R.drawable.voyage_wormhole, mx + bx, my + by, h * 2.3f, h * 2.3f, 135, time * 55f)
        for (i in 0 until 16) {
            // Sorted from the far end forward.
            val f = (i + frac(time * 9.6f)) / 16f
            val z = 1f - f
            val k = 0.07f / (z + 0.05f)
            val x = mx + bx * z
            val y = my + by * z
            val r = h * 0.62f * k
            val born = i - floor(time * 9.6f).toInt()
            val wall = if (born.mod(2) == 0) R.drawable.voyage_puff_ice else R.drawable.voyage_puff_rose
            for (j in 0 until 3) {
                val turn = born * 0.9f + j * 2.0944f + time * 0.7f
                val size = r * 1.35f
                puff(c, wall, x + cos(turn) * r, y + sin(turn) * r, size, ease(f * 4f) * ease(z * 6f) * 0.6f * ease((w * 2.2f - size) / w), turn * 57.3f)
            }
            box.set(x - r, y - r, x + r, y + r)
            val col = rgb(when (born.mod(3)) { 0 -> 0x6FD8FF; 1 -> 0x7A7CFF; else -> 0xD58CFF })
            for (j in 0 until 5) {
                val from = born * 23f + j * 72f + time * 60f
                c.drawArc(box, from, 46f, false, line(tint(col, (210 * ease(f * 3f) * ease(z * 9f)).toInt()), w * 0.004f + w * 0.02f * k))
            }
        }
        // Light racing by along the walls.
        for (i in 0 until 46) {
            val f = frac(hash(i + 970) + time * (0.8f + hash(i + 971) * 0.6f))
            val turn = hash(i + 972) * 6.2832f + time * 0.5f
            val near = f * f * h * 0.95f
            val tail = near * 0.72f
            c.drawLine(mx + bx * (1f - f) + cos(turn) * tail, my + by * (1f - f) + sin(turn) * tail,
                mx + bx * (1f - f) + cos(turn) * near, my + by * (1f - f) + sin(turn) * near,
                line(tint(rgb(0xE8F8FF), (220 * f).toInt()), w * 0.001f + w * 0.006f * f))
        }
        glow(c, rgb(0xBFE8FF), mx + bx, my + by, w * 0.24f, 230)
    }

    // Leaving and arriving --------------------------------------------------------------

    /**
     * Home, seen all the way up: the day sky thins to black, the pad and hills drop out of sight below, cloud goes by,
     * and the ground is then a great globe under the ship that curves and falls away. Nothing is swapped on the way.
     */
    private fun homeward(c: Canvas, t: Float, lift: Float) {
        val air = 1f - ease(lift * 1.2f)
        if (air > 0f) {
            fill(-1).shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(rgb(0x07102E), rgb(0x21417E), rgb(0xE88A62)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            p.alpha = (air * 255).toInt()
            c.drawRect(0f, 0f, w, h, p)
            glow(c, rgb(0xFFB36A), w * 0.82f, h * (0.74f + lift * 0.4f), w * 0.8f, (air * 210).toInt())
        }
        val seen = ease((lift - 0.3f) * 3.5f)
        if (seen > 0f) {
            val u = ((t - plan.cruise) / (plan.span(Stage.EARTH) * 1.2f)).coerceIn(0f, 1f)
            val climb = ease((lift - 0.3f) / 0.7f)
            val wide = if (u > 0f) w * lerp(2.3f, 1.3f, u) else w * lerp(4.6f, 2.3f, climb)
            val top = if (u > 0f) h * lerp(0.70f, 1.14f, ease(u)) else h * lerp(0.64f, 0.70f, climb)
            val x = w * (0.5f - 0.22f * ease(u))
            val middle = top + wide * 0.466f
            c.drawCircle(x, middle, wide * 0.478f, line(tint(rgb(0x66C8FF), (110 * seen).toInt()), w * 0.055f))
            image(c, R.drawable.voyage_earth, x, middle - wide * 0.008f, wide, wide, (255 * seen).toInt(), 105f)
            c.drawCircle(x, middle - wide * 0.008f, wide * 0.466f, line(tint(rgb(0xA8E4FF), (200 * seen).toInt()), w * 0.011f))
        }
        if (lift < 0.6f) pad(c, t, 0f, lift, false)
    }

    /** The cloud layer climbed through: the nearer banks bigger and faster, some of them over the ship. */
    private fun launchClouds(c: Canvas, lift: Float, front: Boolean) {
        if (lift <= 0f || lift >= 1f) return
        for (i in 0 until 26) {
            val pace = 1.8f + hash(i + 660) * 3.4f
            if ((pace > 3.9f) != front) continue
            // The height at which this bank is level with the ship.
            val at = 0.2f + 0.45f * hash(i + 661)
            val size = w * (0.45f + (pace - 1.8f) * 0.3f)
            val y = h * 0.55f + (lift - at) * h * pace * 1.5f
            if (y + size / 2f < 0f || y - size / 2f > h) continue
            val x = w * (hash(i + 662) * 1.3f - 0.15f)
            val a = ease((lift - 0.04f) * 8f) * ease((0.92f - lift) * 5f)
            puff(c, R.drawable.voyage_puff_white, x, y, size, a * if (front) 0.34f else 0.46f, hash(i + 663) * 360f)
        }
    }

    /** The launch pad, and in front of it the clouds of smoke off the flame trench. */
    private fun pad(c: Canvas, t: Float, time: Float, lift: Float, smoke: Boolean) {
        val low = lift / 0.45f
        val drop = low * low * h * 0.55f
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
        val thick = ease(since * 1.4f) * (1f - ease(lift * 3f - 0.3f))
        if (thick <= 0f) return
        glow(c, rgb(0xFF9A3C), w / 2f, ground, w * 0.55f, (220 * thick).toInt())
        for (i in 0 until 30) {
            val f = frac(hash(i + 400) + time * (0.22f + hash(i) * 0.22f))
            val side = if (i % 2 == 0) 1f else -1f
            val x = w / 2f + side * f * w * (0.2f + hash(i + 401) * 0.55f)
            val y = ground + h * 0.015f - f * h * 0.07f * hash(i + 402)
            puff(c, R.drawable.voyage_puff_white, x, y, w * (0.12f + f * 0.45f), thick * (1f - f * f) * 0.95f, i * 71f + time * side * 12f)
        }
        glow(c, rgb(0xFFC070), w / 2f, ground - h * 0.01f, w * 0.3f, (150 * thick).toInt())
    }

    /** The sky of the world at the journey's end, also seen from inside the wormhole as its far end opens. */
    private fun newSky(c: Canvas, time: Float) {
        fill(-1).shader = LinearGradient(0f, 0f, 0f, h * 0.86f, intArrayOf(rgb(0x050418), rgb(0x1B1450), rgb(0x3D8E9E)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        for (i in 0 until 90) {
            val tw = 0.6f + 0.4f * sin(time * (1f + hash(i) * 3f) + i)
            c.drawCircle(hash(i + 3) * w, hash(i + 71) * h * 0.55f, w * (0.0008f + hash(i + 9).pow(5) * 0.003f),
                fill(tint(Color.WHITE, (tw * 230).toInt())))
        }
        image(c, R.drawable.voyage_galaxy, w * 0.74f, h * 0.27f, w * 0.92f, w * 0.6f, 255, -14f, true)
        for (i in 0 until 5) puff(c, if (i % 2 == 0) R.drawable.voyage_puff_teal else R.drawable.voyage_puff_rose,
            w * (0.1f + 0.2f * i), h * (0.46f + 0.07f * ((i * 3) % 5)), w * 0.8f, 0.3f, i * 73f)
        // A ringed giant and a small moon hang in this sky.
        image(c, R.drawable.voyage_saturn, w * 0.14f, h * 0.36f, w * 0.62f, w * 0.62f * 900f / 1400f, 215, 8f)
        image(c, R.drawable.voyage_moon, w * 0.36f, h * 0.2f, w * 0.1f, w * 0.1f, 230)
    }

    private fun newWorld(c: Canvas, t: Float, time: Float, land: Float) {
        newSky(c, time)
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
                w * 0.014f, (220 * sin(f * 3.1416f) * land).toInt())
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
        // It tips into its climb and straightens again above the air.
        var lean = sin(time * 0.7f + 1.2f) * 3.5f * free + sin(lift * 3.1416f) * 7f * (1f - land)
        // In the belt it weaves; the black hole drags at it.
        val belt = plan.passing(Stage.BELT, t)
        if (showing(belt)) {
            val k = sin(belt * 3.1416f)
            x += sin(belt * 18f) * w * 0.09f * k
            lean += cos(belt * 18f) * 9f * k
        }
        var shake = 0f
        val hole = plan.passing(Stage.BLACKHOLE, t)
        if (showing(hole)) {
            val pull = sin(hole * 3.1416f).pow(2)
            x += w * 0.07f * pull
            lean += 13f * pull
            shake = w * 0.004f * pull
        }
        // Into the mouth of the wormhole, growing small with distance, and back as the view follows it in.
        val through = passage(t)
        val enter = if (t < plan.descent) ease((through - 0.18f) / 0.2f) * (1f - ease((through - 0.46f) / 0.3f)) else 0f
        if (through > 0.3f && through < 0.95f) shake = w * 0.005f
        if (t > plan.ignition && t < plan.cruise) shake = w * 0.004f * (1f - lift)
        x += sin(time * 47f) * shake
        val y = top + sin(time * 1.3f) * h * 0.005f * free + cos(time * 53f) * shake - h * 0.13f * enter

        val outer = c.save()
        val size = 1f - 0.08f * free - 0.42f * enter
        c.scale(size, size, x, y + tall * 0.5f)
        c.rotate(lean, x, y + tall * 0.5f)
        val thrust = plan.thrust(t)
        val away = t - (plan.liftOff + (plan.cruise - plan.liftOff) * 0.72f)
        val boosterTall = tall * 0.6f
        val boosterWide = boosterTall * 90f / 640f
        // The two boosters burn alongside, then are let go and tumble away toward home.
        if (away < 3.5f) for (side in floatArrayOf(-1f, 1f)) {
            val g = away.coerceAtLeast(0f)
            val bx = x + side * (wide * 0.17f + g * g * w * 0.05f)
            val by = y + nozzle - boosterTall / 2f + g * g * h * 0.075f
            if (away <= 0f) flame(c, bx, y + nozzle, boosterWide * 0.55f, tall * 0.3f * thrust, time, beat, (side + 2).toInt())
            image(c, R.drawable.voyage_booster, bx, by, boosterWide, boosterTall, 255, side * g * 26f)
            if (away > 0f && away < 0.5f) glow(c, rgb(0xFFF0D0), x + side * wide * 0.15f, y + nozzle - boosterTall * 0.6f, w * 0.1f, (255 * (1f - away * 2f)).toInt())
        }
        // With no air to hold it in, the exhaust spreads wide and blue.
        val vacuum = ease((lift - 0.45f) * 2.2f) * (1f - ease(land * 3f))
        if (vacuum > 0f && thrust > 0f) {
            val flick = 1f + 0.06f * sin(time * 41f) + 0.1f * beat
            val long = tall * 0.75f * thrust * flick
            for (i in 0..7) {
                val f = i / 7f
                glow(c, rgb(if (i < 3) 0x8FD0FF else 0x5A78FF), x, y + nozzle + long * f, wide * (0.2f + 0.5f * f),
                    (105f * (1f - f * 0.85f) * vacuum).toInt())
            }
        }
        flame(c, x, y + nozzle, wide * 0.17f, tall * (0.54f + 0.12f * beat) * thrust, time, beat, 0)
        image(c, R.drawable.voyage_rocket, x, y + tall / 2f, wide, tall)
        // Small steering jets puff now and then.
        if (free > 0.9f) for (i in 0..1) {
            val f = frac(time * 0.55f + i * 0.47f)
            if (f < 0.09f) glow(c, rgb(0xDDEBFF), x + (i * 2 - 1) * wide * 0.17f, y + tall * 0.3f, w * 0.035f, (200 * (1f - f / 0.09f)).toInt())
        }
        if (frac(time) < 0.1f) glow(c, rgb(0xFF4A4A), x, y + tall * 0.02f, w * 0.022f, 255)
        c.restoreToCount(outer)

        // Dust thrown out as it settles.
        if (land > 0.8f && t < plan.stop + 2f) {
            val settle = ease((land - 0.8f) * 5f) * (1f - ease((t - plan.stop) / 2f))
            for (i in 0 until 26) {
                val f = frac(hash(i + 800) + time * (0.3f + hash(i) * 0.3f))
                val side = if (i % 2 == 0) 1f else -1f
                puff(c, R.drawable.voyage_puff_white, x + side * f * w * 0.45f, ground + nozzle - f * h * 0.03f * hash(i + 801),
                    w * (0.07f + f * 0.26f), 0.5f * settle * (1f - f), i * 71f)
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
        /** How far down the screen the point the ship flies toward lies. */
        const val FAR = 0.24f
        const val CLOUDS = 46
        const val SHELL = 44
        val PUFFS = intArrayOf(R.drawable.voyage_puff_teal, R.drawable.voyage_puff_rose, R.drawable.voyage_puff_gold,
            R.drawable.voyage_puff_dust, R.drawable.voyage_puff_white, R.drawable.voyage_puff_fire, R.drawable.voyage_puff_ice)
        val ROCKS = intArrayOf(R.drawable.voyage_rock_0, R.drawable.voyage_rock_1, R.drawable.voyage_rock_2, R.drawable.voyage_rock_3)
    }
}
