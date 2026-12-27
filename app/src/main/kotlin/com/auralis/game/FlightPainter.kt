package com.auralis

import android.content.res.Resources
import android.graphics.*
import android.graphics.Paint.Style
import kotlin.math.*

/**
 * The Departures theme: one flight per song. The airliner, clouds, land and town are pictures rendered by
 * tools/theme-art/flight.py; this moves and lights them by where the song is (see [FlightPlan]).
 */
internal class FlightPainter(private val res: Resources) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val path = Path()
    private val box = RectF()
    private val glows = HashMap<Int, Bitmap>()
    private var plan = FlightPlan(30f)
    private var w = 0f
    private var h = 0f
    private var sample = 1

    // The light of the current moment. Rebuilt only when the hour has moved on enough to see.
    private var lit = -1
    private var sky: Shader? = null
    private var skyTop = 0
    private var horizon = 0
    private var night = 0f
    private var cloudFilter: ColorFilter? = null
    private var farFilter: ColorFilter? = null
    private var landFilter: ColorFilter? = null
    private var townFilter: ColorFilter? = null
    private var planeFilter: ColorFilter? = null

    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)
    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
    private fun rgb(v: Long) = (0xFF000000 or v).toInt()
    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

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

    private fun image(c: Canvas, id: Int, l: Float, t: Float, wide: Float, tall: Float, alpha: Int, filter: ColorFilter?) {
        if (alpha <= 0 || t >= h || t + tall <= 0f || l >= w || l + wide <= 0f) return
        fill(-1).alpha = alpha.coerceAtMost(255)
        p.colorFilter = filter
        box.set(l, t, l + wide, t + tall)
        c.drawBitmap(picture(id), null, box, p)
        p.colorFilter = null
    }

    /** A picture that repeats sideways, [shift] counted in picture widths. */
    private fun band(c: Canvas, id: Int, top: Float, wide: Float, tall: Float, shift: Float, alpha: Int, filter: ColorFilter?) {
        if (top >= h) return
        var x = -frac(shift) * wide
        while (x < w) {
            image(c, id, x, top, wide + 1f, tall, alpha, filter)
            x += wide
        }
    }

    // Time of day ----------------------------------------------------------------

    private fun key(t: Float, values: IntArray): Int {
        var i = 0
        while (i < HOURS.size - 2 && t > HOURS[i + 1]) i++
        return mix(values[i], values[i + 1], ((t - HOURS[i]) / (HOURS[i + 1] - HOURS[i])).coerceIn(0f, 1f))
    }

    /** Gray pictures of clouds become [dark] in shadow and [bright] where the light falls. */
    private fun duotone(dark: Int, bright: Int): ColorFilter {
        fun row(a: Int, b: Int) = (b - a) / 255f
        return ColorMatrixColorFilter(floatArrayOf(
            row(Color.red(dark), Color.red(bright)), 0f, 0f, 0f, Color.red(dark).toFloat(),
            0f, row(Color.green(dark), Color.green(bright)), 0f, 0f, Color.green(dark).toFloat(),
            0f, 0f, row(Color.blue(dark), Color.blue(bright)), 0f, Color.blue(dark).toFloat(),
            0f, 0f, 0f, 1f, 0f))
    }

    private fun light(hour: Float) {
        val step = (hour * 240f).toInt()
        if (step == lit) return
        lit = step
        val t = step / 240f
        skyTop = key(t, TOP)
        horizon = key(t, HORIZON)
        sky = LinearGradient(0f, 0f, 0f, h * 0.74f, intArrayOf(skyTop, key(t, MIDDLE), horizon),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        night = ease((t - 0.62f) / 0.18f)
        val bright = key(t, CLOUD_LIT)
        val dark = key(t, CLOUD_SHADE)
        cloudFilter = duotone(dark, bright)
        farFilter = duotone(mix(dark, horizon, 0.6f), mix(bright, horizon, 0.45f))
        val haze = key(t, LAND)
        landFilter = duotone(mix(haze, Color.BLACK, 0.55f), mix(haze, horizon, 0.55f))
        townFilter = duotone(mix(haze, Color.BLACK, 0.75f), mix(haze, horizon, 0.25f))
        planeFilter = LightingColorFilter(key(t, PLANE), 0)
    }

    // The flight -------------------------------------------------------------------

    /**
     * [at] is the song position and [end] its length in seconds. With no length (the theme picker) a short flight
     * plays over and over, driven by [time].
     */
    fun backdrop(c: Canvas, width: Float, height: Float, time: Float, beat: Float, at: Float, end: Float) {
        val demo = end <= 0f
        val length = if (demo) 30f else end
        if (plan.length != length) plan = FlightPlan(length)
        if (width != w || height != h) { w = width; h = height; lit = -1 }
        sample = if (w <= 540f) 2 else 1
        val t = if (demo) time % 30f else at.coerceAtLeast(0f)
        val hour = plan.hour(t)
        light(hour)
        val alt = plan.altitude(t)
        val speed = plan.speed(t)
        val gone = plan.distance(t)
        val ground = h * 0.70f + alt * h * 0.8f

        c.save()
        c.clipRect(0f, 0f, w, h)
        fill(-1).shader = sky
        c.drawRect(0f, 0f, w, h, p)
        heavens(c, t, time, hour, beat)
        farClouds(c, gone, alt)
        if (alt > 0.55f) otherPlane(c, time, ease((alt - 0.55f) / 0.45f))
        if (hour < 0.4f && t > plan.rotateAt && alt < 0.98f) balloons(c, t, alt)
        cloudSea(c, gone, alt)
        landscape(c, gone, alt, time)
        if (ground < h + w * 0.3f) airfield(c, t, time, gone, ground, beat)
        nearClouds(c, gone, alt, false)
        aircraft(c, t, time, beat, alt, speed)
        nearClouds(c, gone, alt, true)
        // Breaking through the cloud layer whites the window out for a moment.
        val through = max(0f, 1f - abs(alt - 0.46f) / 0.17f)
        if (through > 0f) c.drawRect(0f, 0f, w, h, fill(tint(mix(horizon, Color.WHITE, 0.55f * (1f - night)), (ease(through) * 150).toInt())))
        if (t >= plan.stop - 1f) fireworks(c, t - (plan.stop - 1f), time)
        fill(-1).shader = RadialGradient(w / 2f, h * 0.45f, h * 0.72f, intArrayOf(0, 0, 0x88000008.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        caption(c, t)
        c.restore()
    }

    private fun heavens(c: Canvas, t: Float, time: Float, hour: Float, beat: Float) {
        if (night > 0f) {
            for (i in 0 until 130) {
                val tw = 0.6f + 0.4f * sin(time * (1f + hash(i) * 3f) + i)
                c.drawCircle(hash(i + 3) * w, hash(i + 71) * h * 0.62f, w * (0.0008f + hash(i + 9).pow(5) * 0.003f),
                    fill(tint(Color.WHITE, (night * tw * 235).toInt())))
            }
            val star = frac(time / 7f)
            if (star < 0.1f) {
                val f = star / 0.1f
                val x = w * (0.9f - f * 0.55f)
                val y = h * (0.08f + f * 0.11f)
                c.drawLine(x, y, x + w * 0.13f, y - h * 0.026f, line(tint(Color.WHITE, (sin(f * PI.toFloat()) * 220 * night).toInt()), w * 0.003f))
            }
            val moonAt = w * 0.16f
            val mx = w * 0.76f
            val my = h * (0.3f - 0.13f * night)
            glow(c, rgb(0x8FB2FF), mx, my, moonAt * 1.8f, (night * 150).toInt())
            image(c, R.drawable.flight_moon, mx - moonAt / 2f, my - moonAt / 2f, moonAt, moonAt, (night * 255).toInt(), null)
        }
        // The sun comes up at departure, stands high at noon and sinks into the far edge at dusk.
        if (hour < 0.66f) {
            val d = hour / 0.66f
            val x = w * (0.12f + 0.74f * d)
            val y = h * (0.56f - 0.42f * sin(d * PI.toFloat()))
            val low = 1f - sin(d * PI.toFloat())
            val warm = mix(rgb(0xFFF4D6), rgb(0xFF9238), low)
            val fade = (1f - ease((hour - 0.6f) / 0.06f))
            glow(c, warm, x, y, w * (0.62f + beat * 0.08f), (210 * fade).toInt())
            glow(c, rgb(0xFFF4D6), x, y, w * 0.16f, (255 * fade).toInt())
            c.drawCircle(x, y, w * 0.045f, fill(tint(mix(Color.WHITE, warm, low * 0.5f), (255 * fade).toInt())))
            // Rays, and the small ghosts a lens throws back towards the middle.
            c.save()
            c.translate(x, y)
            c.rotate(time * 3f)
            for (i in 0..11) {
                path.rewind(); path.moveTo(0f, 0f)
                val a = i * 0.5236f
                val reach = w * (0.3f + 0.22f * hash(i))
                path.lineTo(cos(a - 0.035f) * reach, sin(a - 0.035f) * reach)
                path.lineTo(cos(a + 0.035f) * reach, sin(a + 0.035f) * reach)
                path.close()
                fill(tint(warm, ((8 + 16 * low + beat * 14) * fade).toInt())).xfermode = add
                c.drawPath(path, p)
            }
            p.xfermode = null
            c.restore()
            for (i in 1..4) {
                val f = 0.45f * i
                glow(c, intArrayOf(rgb(0xFF8A5C), rgb(0x6FD6B8), rgb(0x8C9BFF), rgb(0xFFC15E))[i - 1],
                    x + (w * 0.5f - x) * f, y + (h * 0.5f - y) * f, w * (0.03f + 0.02f * (i % 3)), (55 * fade).toInt())
            }
        }
    }

    private fun farClouds(c: Canvas, gone: Float, alt: Float) {
        for (i in 0..5) {
            val wide = w * (0.26f + hash(i + 2) * 0.3f)
            val x = frac(hash(i + 11) - gone * (0.006f + hash(i) * 0.006f)) * (w + wide) - wide
            val y = h * (0.11f + hash(i + 23) * 0.34f) + alt * h * 0.07f
            image(c, CLOUDS[i % 4], x, y, wide, wide * 300f / 560f, 190, farFilter)
        }
    }

    private fun cloudSea(c: Canvas, gone: Float, alt: Float) {
        val rise = ease((alt - 0.4f) / 0.6f)
        if (rise <= 0f) return
        for (layer in 0..1) {
            val wide = w * (1.7f + layer * 0.8f)
            val tall = wide * 280f / 768f
            val top = h * (1.08f + layer * 0.12f) - rise * h * (0.55f - layer * 0.02f)
            band(c, R.drawable.flight_sea, top, wide, tall, gone * (0.012f + layer * 0.02f) + layer * 0.43f,
                (255 * ease(rise * 2f)).toInt(), if (layer == 0) farFilter else cloudFilter)
        }
    }

    private fun landscape(c: Canvas, gone: Float, alt: Float, time: Float) {
        if (alt >= 0.85f) return
        val wide = w * 1.9f
        val tall = wide * 360f / 1440f
        val base = h * 0.665f + alt * h * 0.55f
        band(c, R.drawable.flight_land, base - tall, wide, tall, gone * 0.014f, 255, landFilter)
        val town = base - tall * 0.93f
        band(c, R.drawable.flight_town, town, wide, tall, gone * 0.045f + 0.1f, 255, townFilter)
        if (night > 0f) band(c, R.drawable.flight_townlights, town, wide, tall, gone * 0.045f + 0.1f, (night * 255).toInt(), null)
        // The country below, down to the bottom of the screen.
        val soil = key(plan.hour(0f), LAND)
        fill(-1).shader = LinearGradient(0f, base - 2f, 0f, base + h * 0.3f, mix(soil, Color.BLACK, 0.45f + night * 0.3f),
            mix(soil, Color.BLACK, 0.85f), Shader.TileMode.CLAMP)
        c.drawRect(0f, base - 2f, w, h, p)
        // From above, the streets light up as a carpet of small lamps.
        if (night > 0f) for (i in 0 until 150) {
            val depth = hash(i + 500)
            val y = base + h * 0.005f + depth * depth * h * 0.34f
            if (y > h) continue
            val x = frac(hash(i + 640) - gone * (0.02f + depth * 0.09f)) * w * 1.1f - w * 0.05f
            val color = if (i % 7 == 0) rgb(0xBFE0FF) else rgb(0xFFB457)
            glow(c, color, x, y, w * (0.006f + depth * 0.012f), (night * (150 + 60 * sin(time * 2f + i))).toInt())
        }
    }

    /** Grass, the runway with its paint and lamps, and the things that stand beside it. */
    private fun airfield(c: Canvas, t: Float, time: Float, gone: Float, ground: Float, beat: Float) {
        val top = ground - h * 0.022f
        val low = ground + h * 0.075f
        val scroll = gone * w * 1.25f
        val dim = night * 0.7f
        fill(-1).shader = LinearGradient(0f, top - h * 0.02f, 0f, h.coerceAtLeast(low),
            mix(rgb(0x4F6B3A), rgb(0x0A1210), dim), mix(rgb(0x152214), rgb(0x020405), dim), Shader.TileMode.CLAMP)
        c.drawRect(0f, top - h * 0.012f, w, h * 2f, p)
        fill(-1).shader = LinearGradient(0f, top, 0f, low, mix(rgb(0x5A5F6B), rgb(0x14161D), dim),
            mix(rgb(0x2B2E37), rgb(0x07080C), dim), Shader.TileMode.CLAMP)
        c.drawRect(0f, top, w, low, p)
        val paintColor = mix(rgb(0xEDEBE3), rgb(0x767A86), dim)
        c.drawRect(0f, top + h * 0.006f, w, top + h * 0.0085f, fill(paintColor))
        c.drawRect(0f, low - h * 0.01f, w, low - h * 0.0065f, fill(paintColor))
        // Centre line.
        val gap = w * 0.34f
        var x = -(scroll % gap)
        while (x < w) {
            c.drawRect(x, ground + h * 0.026f, x + gap * 0.52f, ground + h * 0.031f, fill(paintColor))
            x += gap
        }
        // Piano keys at the threshold, where the roll begins and where it ends.
        for (mark in floatArrayOf(w * 0.55f - scroll, w * 0.55f + plan.distance(plan.stop) * w * 1.25f - scroll)) {
            if (mark > w || mark < -w * 0.4f) continue
            for (i in 0..4) c.drawRect(mark, top + h * (0.014f + i * 0.011f), mark + w * 0.3f, top + h * (0.019f + i * 0.011f), fill(paintColor))
        }
        // Rubber left by earlier landings.
        for (i in 0..7) {
            val sx = frac(hash(i + 900) - scroll / (w * 3f)) * w * 3f - w
            c.drawLine(sx, ground + h * (0.008f + hash(i) * 0.03f), sx + w * 0.3f, ground + h * (0.008f + hash(i) * 0.03f), line(0x33000000, h * 0.003f))
        }
        val lamp = w * 0.2f
        for ((row, y) in floatArrayOf(top, low).withIndex()) {
            var lx = -((scroll * (1f + row * 0.15f)) % lamp)
            while (lx < w + lamp) {
                val warm = if (row == 0) rgb(0xFFE7B0) else rgb(0x6FA8FF)
                val size = w * (0.014f + row * 0.012f) * (1f + beat * 0.5f)
                glow(c, warm, lx, y, size * (1f + night * 1.4f), (110 + night * 145).toInt())
                c.drawCircle(lx, y, w * 0.0028f * (1f + row), fill(Color.WHITE))
                lx += lamp
            }
        }
        // Nearer the window: a taxiway with its yellow line and blue lamps, then long grass rushing past.
        val taxi = ground + h * 0.135f
        c.drawRect(0f, taxi, w, taxi + h * 0.045f, fill(mix(rgb(0x3A3E48), rgb(0x090A0F), dim)))
        c.drawRect(0f, taxi + h * 0.021f, w, taxi + h * 0.0245f, fill(mix(rgb(0xE7B42C), rgb(0x6B5420), dim)))
        var bx = -((scroll * 1.5f) % (w * 0.31f))
        while (bx < w + w * 0.1f) {
            glow(c, rgb(0x4C8DFF), bx, taxi - h * 0.004f, w * 0.022f, (90 + night * 150).toInt())
            bx += w * 0.31f
        }
        for (i in 0 until 90) {
            val near = hash(i + 1200)
            val gx = frac(hash(i + 1300) - scroll * (1.6f + near) / (w * 1.4f)) * w * 1.4f - w * 0.2f
            val gy = taxi + h * 0.06f + near * h * 0.13f
            val tall = h * (0.008f + near * 0.012f)
            val blade = tint(mix(mix(rgb(0x7E9A4E), rgb(0x2E4426), near), rgb(0x0C1614), dim), 210)
            val lean = sin(time * 3f + i) * w * 0.004f - plan.speed(t) * w * 0.02f
            for (k in -1..1) c.drawLine(gx + k * w * 0.006f, gy, gx + k * w * 0.014f + lean, gy - tall, line(blade, w * 0.0035f))
        }
        // A windsock and marker boards slide past close by.
        val post = w * 2.3f
        var px = w * 0.86f - (scroll % post)
        if (px < -w * 0.2f) px += post
        val foot = low + h * 0.035f
        c.drawLine(px, foot, px, foot - h * 0.075f, line(mix(rgb(0xC9CEDA), Color.BLACK, dim), w * 0.008f))
        for (i in 0..3) {
            path.rewind()
            val sx = px + i * w * 0.032f
            val sag = sin(time * 4f + i) * h * 0.003f * i
            path.moveTo(sx, foot - h * 0.075f + i * h * 0.001f + sag)
            path.lineTo(sx + w * 0.032f, foot - h * 0.074f + i * h * 0.0014f + sag)
            path.lineTo(sx + w * 0.032f, foot - h * 0.061f - i * h * 0.0006f + sag)
            path.lineTo(sx, foot - h * 0.06f - i * h * 0.001f + sag)
            path.close()
            c.drawPath(path, fill(mix(if (i % 2 == 0) rgb(0xFF6A2C) else rgb(0xF4F1E6), Color.BLACK, dim)))
        }
        // Birds lift off the grass as the engines come up.
        val scare = (t - plan.rotateAt * 0.55f) / 7f
        if (scare > 0f && scare < 1f) for (i in 0..11) {
            val bx = w * (0.95f + hash(i) * 0.25f) - scare * w * (1.0f + hash(i + 4) * 0.7f)
            val by = top - h * 0.01f - scare * h * (0.12f + hash(i + 8) * 0.2f) + sin(time * 3f + i) * h * 0.006f
            val span = w * 0.016f
            val flap = sin(time * 13f + i * 1.7f) * span * 0.7f
            path.rewind(); path.moveTo(bx - span, by - flap); path.quadTo(bx - span * 0.4f, by, bx, by + span * 0.15f)
            path.quadTo(bx + span * 0.4f, by, bx + span, by - flap)
            c.drawPath(path, line(tint(mix(rgb(0x1B1F2B), rgb(0x9AA6C4), night), (255 * (1f - scare)).toInt()), w * 0.004f))
        }
    }

    private fun balloons(c: Canvas, t: Float, alt: Float) {
        for (i in 0..2) {
            val r = w * (0.035f + i * 0.012f)
            val x = frac(hash(i + 301) - (t - plan.rotateAt) * (0.008f + i * 0.004f)) * (w * 1.3f) - w * 0.15f
            val y = h * (0.2f + hash(i + 303) * 0.2f) + alt * h * 0.55f + sin(t * 0.8f + i) * h * 0.006f
            val color = intArrayOf(rgb(0xE8462B), rgb(0xF2A81D), rgb(0x1FA97A))[i]
            box.set(x - r, y - r, x + r, y + r * 1.05f)
            fill(-1).shader = RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.8f, intArrayOf(mix(color, Color.WHITE, 0.6f), color, mix(color, Color.BLACK, 0.55f)), null, Shader.TileMode.CLAMP)
            c.drawOval(box, p)
            path.rewind(); path.moveTo(x - r * 0.72f, y + r * 0.72f); path.lineTo(x - r * 0.2f, y + r * 1.55f)
            path.lineTo(x + r * 0.2f, y + r * 1.55f); path.lineTo(x + r * 0.72f, y + r * 0.72f); path.close()
            c.drawPath(path, fill(mix(color, Color.BLACK, 0.25f)))
            for (k in -1..1) c.drawArc(box.apply { set(x - r * (0.35f + 0.3f * abs(k)), y - r, x + r * (0.35f + 0.3f * abs(k)), y + r) }, 0f, 360f, false, line(0x44FFF4DC, r * 0.06f))
            c.drawRect(x - r * 0.18f, y + r * 1.75f, x + r * 0.18f, y + r * 2.05f, fill(rgb(0x6B4424)))
            c.drawLine(x - r * 0.18f, y + r * 1.55f, x - r * 0.16f, y + r * 1.76f, line(0x99221810.toInt(), r * 0.04f))
            c.drawLine(x + r * 0.18f, y + r * 1.55f, x + r * 0.16f, y + r * 1.76f, line(0x99221810.toInt(), r * 0.04f))
            glow(c, rgb(0xFFB066), x, y + r * 1.55f, r * 0.7f, (120 + 100 * sin(t * 5f + i * 2f)).toInt())
        }
    }

    /** Another airliner far off, drawing its trail across the sky. */
    private fun otherPlane(c: Canvas, time: Float, seen: Float) {
        val f = frac(time / 26f + 0.35f)
        val x = w * (1.3f - f * 1.7f)
        val y = h * (0.17f + f * 0.035f)
        fill(-1).shader = LinearGradient(x, 0f, x + w * 0.55f, 0f, tint(Color.WHITE, (170 * seen).toInt()), 0x00FFFFFF, Shader.TileMode.CLAMP)
        p.style = Style.STROKE; p.strokeWidth = w * 0.004f
        c.drawLine(x + w * 0.02f, y, x + w * 0.55f, y - h * 0.012f, p)
        val wide = w * 0.075f
        c.save()
        c.scale(-1f, 1f, x, y)
        image(c, R.drawable.flight_plane, x - wide / 2f, y - wide / 4f, wide, wide / 2f, (235 * seen).toInt(), planeFilter)
        c.restore()
        if (frac(time * 0.9f) < 0.08f) glow(c, Color.WHITE, x, y, w * 0.02f, (255 * seen).toInt())
    }

    private fun nearClouds(c: Canvas, gone: Float, alt: Float, front: Boolean) {
        if (alt <= 0.04f) return
        val seen = ease(alt * 3f)
        val count = if (front) 2 else 4
        for (i in 0 until count) {
            val seed = if (front) i + 40 else i + 60
            val wide = w * (if (front) 0.95f + hash(seed) * 0.5f else 0.5f + hash(seed) * 0.4f)
            val tall = wide * 300f / 560f
            val pace = if (front) 0.17f + i * 0.05f else 0.04f + hash(seed + 1) * 0.04f
            val x = frac(hash(seed + 2) - gone * pace) * (w * 1.4f + wide) - wide
            // Climbing carries them down past the window.
            val y = if (front) h * (if (i == 0) 0.02f else 0.62f) + (alt - 1f) * h * 0.5f
                else h * (0.14f + i * 0.15f) + (alt - 1f) * h * 0.3f
            image(c, CLOUDS[seed % 4], x, y, wide, tall, ((if (front) 120 else 225) * seen).toInt(), cloudFilter)
        }
    }

    private fun aircraft(c: Canvas, t: Float, time: Float, beat: Float, alt: Float, speed: Float) {
        val wide = w * 0.98f
        val tall = wide / 2f
        val landed = h * 0.70f - tall * WHEEL_Y
        val cruising = h * 0.43f - tall * 0.55f
        val air = ease(min(1f, alt * 1.25f))
        val bob = sin(time * 1.3f) * h * 0.004f * air + sin(time * 31f) * h * 0.0009f * speed * (1f - air)
        val left = w * 0.01f + sin(time * 0.37f) * w * 0.012f * air
        val top = lerp(landed, cruising, air) + bob
        fun ax(f: Float) = left + wide * f
        fun ay(f: Float) = top + tall * f
        val px = ax(WHEEL_X)
        val py = ay(WHEEL_Y)
        // Its shadow stays on the ground as it leaves.
        if (alt < 0.45f) {
            val spread = 1f - alt * 1.6f
            box.set(ax(0.16f), h * 0.70f + alt * h * 0.8f, ax(0.9f), h * 0.714f + alt * h * 0.8f)
            c.drawOval(box, fill(tint(Color.BLACK, (110 * spread * (1f - night * 0.6f)).toInt())))
        }
        val gear = plan.gear(t)
        val dark = max(night, 0f)
        c.save()
        c.rotate(-plan.pitch(t), px, py)
        // Vapour trails behind both engines once it is high.
        val trail = ease((alt - 0.7f) / 0.3f)
        if (trail > 0f) for ((ex, ey, strength) in TRAILS) {
            fill(-1).shader = LinearGradient(ax(ex), 0f, ax(ex) - w * 0.75f, 0f, tint(mix(Color.WHITE, horizon, 0.25f + night * 0.4f), (strength * trail).toInt()), 0x00FFFFFF, Shader.TileMode.CLAMP)
            path.rewind(); path.moveTo(ax(ex), ay(ey) - tall * 0.012f)
            path.lineTo(ax(ex) - w * 0.8f, ay(ey) - tall * 0.075f)
            path.lineTo(ax(ex) - w * 0.8f, ay(ey) + tall * 0.075f)
            path.lineTo(ax(ex), ay(ey) + tall * 0.012f); path.close()
            c.drawPath(path, p)
        }
        // Heat at full power.
        if (speed > 0.05f && t < plan.takeoff) for (e in floatArrayOf(0.4625f, 0.7265f, 0.5848f, 0.6695f).let { listOf(it[0] - 0.09f to it[1], it[2] - 0.08f to it[3]) })
            glow(c, rgb(0xFF9A50), ax(e.first), ay(e.second), tall * (0.1f + beat * 0.05f + 0.01f * sin(time * 40f)), (150 * (1f - alt)).toInt())
        // Wheels fold up into the belly.
        if (gear > 0.01f) {
            c.save()
            c.translate(0f, -(1f - gear) * tall * 0.13f)
            image(c, R.drawable.flight_gear, left, top, wide, tall, (255 * ease(gear * 2f)).toInt(), planeFilter)
            c.restore()
        }
        image(c, R.drawable.flight_plane, left, top, wide, tall, 255, planeFilter)
        if (dark > 0f) image(c, R.drawable.flight_windows, left, top, wide, tall, (255 * dark).toInt(), null)
        // The setting sun runs along the upper edge.
        val gold = max(0f, 1f - abs(plan.hour(t) - 0.55f) / 0.14f)
        if (gold > 0f) for (i in 0..5) glow(c, rgb(0xFFB45A), ax(0.34f + i * 0.11f), ay(0.49f + i * 0.012f), tall * 0.13f, (60 * gold).toInt())

        // Lights: steady green near wingtip and red far one, a red beacon, and double white strobes.
        val lamps = 0.45f + dark * 0.55f
        glow(c, rgb(0x32FF8C), ax(0.1772f), ay(0.4832f), tall * 0.085f, (255 * lamps).toInt())
        glow(c, rgb(0xFF3B4E), ax(0.5594f), ay(0.379f), tall * 0.065f, (240 * lamps).toInt())
        if (frac(time * 0.85f) < 0.12f) glow(c, rgb(0xFF2233), ax(0.5303f), ay(0.46f), tall * (0.2f + beat * 0.08f), 255)
        val beatLoop = frac(time * 0.8f)
        if (beatLoop < 0.05f || (beatLoop > 0.12f && beatLoop < 0.17f)) {
            glow(c, Color.WHITE, ax(0.1772f), ay(0.4832f), tall * 0.3f, 255)
            glow(c, Color.WHITE, ax(0.1172f), ay(0.4814f), tall * 0.14f, 230)
        }
        // Landing lights cut ahead into the air.
        if (gear > 0.5f && t > 0.3f && t < plan.stop - 1.5f) {
            val x = ax(0.8506f)
            val y = ay(0.73f)
            fill(-1).shader = LinearGradient(x, y, x + w * 0.6f, y + h * 0.07f, tint(rgb(0xFFF1CC), (40 + 130 * dark).toInt()), 0x00FFF1CC, Shader.TileMode.CLAMP)
            p.xfermode = add
            path.rewind(); path.moveTo(x, y - tall * 0.012f); path.lineTo(x + w * 0.7f, y + h * 0.015f)
            path.lineTo(x + w * 0.6f, y + h * 0.13f); path.lineTo(x, y + tall * 0.012f); path.close()
            c.drawPath(path, p)
            p.xfermode = null
            glow(c, rgb(0xFFF1CC), x, y, tall * 0.16f, 230)
        }
        c.restore()

        // Smoke where the tyres meet the runway, and spray from reverse thrust after.
        val since = t - plan.touchdown
        if (since > 0f && since < 4.5f) for (i in 0 until 26) {
            val born = hash(i + 700) * if (i < 12) 0.25f else 2.6f
            val age = (since - born) / 1.6f
            if (age <= 0f || age >= 1f) continue
            val from = if (i < 12) WHEEL_X else 0.5f
            val x = ax(from) - age * w * (0.35f + hash(i + 5) * 0.3f)
            val y = h * 0.70f - age * h * (0.015f + hash(i + 6) * 0.03f)
            val r = w * (0.02f + age * 0.09f)
            val smoke = mix(rgb(0xE9E6E0), rgb(0x55607A), night)
            c.drawCircle(x, y, r, fill(tint(smoke, (80 * (1f - age)).toInt())))
            c.drawCircle(x + r * 0.5f, y - r * 0.3f, r * 0.6f, fill(tint(smoke, (60 * (1f - age)).toInt())))
        }
    }

    /** A welcome over the field once it has stopped. */
    private fun fireworks(c: Canvas, since: Float, time: Float) {
        for (burst in 0..5) {
            val clock = since - burst * 0.45f
            if (clock <= 0f) continue
            val age = clock % 2.4f / 1.5f
            if (age >= 1f) continue
            val cx = w * (0.14f + hash(burst + 80) * 0.72f)
            val cy = h * (0.12f + hash(burst + 90) * 0.24f)
            val color = GameSkin.FLAP.lanes[burst % 4]
            val reach = w * (0.1f + hash(burst) * 0.1f) * (1f - (1f - age) * (1f - age))
            val a = (255 * (1f - age)).toInt()
            for (i in 0 until 26) {
                val angle = i * 0.2417f + burst
                val r = reach * (0.7f + 0.3f * hash(i + burst * 31))
                val x = cx + cos(angle) * r
                val y = cy + sin(angle) * r + age * age * h * 0.035f
                c.drawLine(x, y, x - cos(angle) * r * 0.16f, y - sin(angle) * r * 0.16f, line(tint(color, a), w * 0.005f))
                if (i % 2 == 0) glow(c, color, x, y, w * 0.018f, a)
            }
            glow(c, color, cx, cy, reach * 2f, a / 3)
        }
    }

    /** The departures-board line that says what the flight is doing, just under the score. */
    private fun caption(c: Canvas, t: Float) {
        val words = plan.caption(t)
        val y = h * 0.142f
        fill(rgb(0xFFC45C)).textSize = w * 0.03f
        p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        val half = p.measureText(words) / 2f + w * 0.03f
        box.set(w / 2f - half, y - w * 0.043f, w / 2f + half, y + w * 0.022f)
        c.drawRoundRect(box, w * 0.012f, w * 0.012f, fill(0x99101216.toInt()))
        fill(rgb(0xFFC45C))
        c.drawText(words, w / 2f, y, p)
    }

    private companion object {
        // Where the near main wheels are in the airliner picture, as fractions of it.
        const val WHEEL_X = 0.4775f
        const val WHEEL_Y = 0.8206f
        val TRAILS = listOf(Triple(0.585f, 0.665f, 120), Triple(0.375f, 0.722f, 190))
        val CLOUDS = intArrayOf(R.drawable.flight_cloud_0, R.drawable.flight_cloud_1, R.drawable.flight_cloud_2, R.drawable.flight_cloud_3)

        // Dawn, morning, noon, afternoon, golden hour, dusk, night, late night.
        val HOURS = floatArrayOf(0f, 0.13f, 0.3f, 0.45f, 0.55f, 0.66f, 0.8f, 1f)
        fun of(vararg v: Long) = IntArray(v.size) { (0xFF000000 or v[it]).toInt() }
        val TOP = of(0x22336E, 0x2763B8, 0x0D55B0, 0x1B5AA8, 0x2E3C86, 0x17184E, 0x030822, 0x02061A)
        val MIDDLE = of(0x8A6AA8, 0x5FA3E6, 0x3F93E0, 0x6FA8DC, 0xC8688A, 0x5B3478, 0x0C1B46, 0x0A1538)
        val HORIZON = of(0xFFB57A, 0xCDE8FF, 0xB4E2FF, 0xFFE3B8, 0xFFB052, 0xF0725A, 0x29406E, 0x1D3058)
        val CLOUD_LIT = of(0xFFD9B8, 0xFFFFFF, 0xFFFFFF, 0xFFF3DC, 0xFFC98A, 0xFF9A88, 0x6F84B8, 0x56699C)
        val CLOUD_SHADE = of(0x67548A, 0x7C99C4, 0x6E92C6, 0x7E8DB4, 0x86507C, 0x3A2A62, 0x0E1634, 0x0A1028)
        val LAND = of(0x52496E, 0x4C7A72, 0x47796A, 0x6A7458, 0x7A4A52, 0x3A2A56, 0x101A38, 0x0C142C)
        val PLANE = of(0xFFD6C0, 0xFFFFFF, 0xFFFFFF, 0xFFF4E2, 0xFFC496, 0xC79AB8, 0x6E7CA8, 0x5C6A96)
    }
}
