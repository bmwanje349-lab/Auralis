package com.auralis

import android.graphics.*
import android.graphics.Paint.Style
import kotlin.math.*

internal val GameSkin.live: Boolean get() = this > GameSkin.CRYSTAL

/** Four lit, layered skins made in code. Soft art is baked once; frames move it and add light. */
internal class LivePainter {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val path = Path()
    private val box = RectF()
    private var skin = GameSkin.CLASSIC
    private var w = 0f
    private var h = 0f
    private var sky: Bitmap? = null
    private var cloud: Bitmap? = null
    private val glows = HashMap<Int, Bitmap>()
    private val tiles = arrayOfNulls<Bitmap>(4)
    private var tw = 0f
    private var th = 0f
    private var tileSkin = GameSkin.CLASSIC

    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)
    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
    private fun rgb(v: Long) = (0xFF000000 or v).toInt()
    private fun fill(c: Int): Paint { p.shader = null; p.xfermode = null; p.style = Style.FILL; p.color = c; return p }
    private fun line(c: Int, s: Float) = fill(c).apply { style = Style.STROKE; strokeWidth = s; strokeCap = Paint.Cap.ROUND }
    private fun grad(y0: Float, y1: Float, vararg c: Int): Paint = fill(-1).apply { shader = LinearGradient(0f, y0, 0f, y1, c, null, Shader.TileMode.CLAMP) }
    private fun ball(x: Float, y: Float, r: Float, color: Int): Paint = fill(-1).apply {
        shader = RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.5f, intArrayOf(mix(color, Color.WHITE, 0.75f), color, mix(color, Color.BLACK, 0.82f)), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }

    private fun glow(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Int) {
        val b = glows.getOrPut(color) {
            Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawCircle(64f, 64f, 64f, Paint().apply { shader = RadialGradient(64f, 64f, 64f, intArrayOf(tint(color, 255), tint(color, 80), tint(color, 0)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP) })
            }
        }
        fill(-1).alpha = a.coerceIn(0, 255); p.xfermode = add
        box.set(x - r, y - r, x + r, y + r); c.drawBitmap(b, null, box, p); p.xfermode = null
    }

    private fun noise(x: Float, y: Float): Float {
        val ix = floor(x).toInt(); val iy = floor(y).toInt()
        val fx = x - ix; val fy = y - iy
        val sx = fx * fx * (3 - 2 * fx); val sy = fy * fy * (3 - 2 * fy)
        fun v(a: Int, b: Int) = hash((a and 7) * 131 + b * 17)
        val top = v(ix, iy) + (v(ix + 1, iy) - v(ix, iy)) * sx
        val low = v(ix, iy + 1) + (v(ix + 1, iy + 1) - v(ix, iy + 1)) * sx
        return top + (low - top) * sy
    }

    /** Soft cloud that wraps sideways, coloured from [a] to [b]. */
    private fun makeCloud(a: Int, b: Int): Bitmap {
        val n = 128
        val px = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            var v = 0f; var amp = 0.5f; var f = 8
            for (o in 0..3) { val u = x * f / n.toFloat(); val i = floor(u)
                val here = noise(u, y * f / n.toFloat())
                // blend the last cell into the first so the edges meet
                v += amp * if (i >= f - 1) here + (noise(u - f, y * f / n.toFloat()) - here) * (u - i) else here
                amp *= 0.5f; f *= 2 }
            val d = ((v - 0.38f) * 2.4f).coerceIn(0f, 1f)
            val edge = sin(PI.toFloat() * y / n)
            px[y * n + x] = tint(mix(a, b, d), (d * edge * 255).toInt())
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun drift(c: Canvas, y: Float, tall: Float, shift: Float, a: Int, light: Boolean = false) {
        val b = cloud ?: return
        val wide = w * 1.6f
        var x = -frac(shift) * wide
        while (x < w) {
            fill(-1).alpha = a.coerceIn(0, 255); if (light) p.xfermode = add
            box.set(x, y, x + wide + 1f, y + tall); c.drawBitmap(b, null, box, p)
            x += wide
        }
        p.xfermode = null
    }

    /** A mountain line with a lit crest and mist pooled at its foot. */
    private fun ridge(c: Canvas, base: Float, tall: Float, scroll: Float, color: Int, rim: Int, seed: Int) {
        path.rewind(); path.moveTo(0f, h)
        for (i in 0..48) {
            val x = w * i / 48f
            val u = x / w * 3f + scroll
            val y = base - tall * (noise(u, seed.toFloat()) + noise(u * 3f, seed + 5f) * 0.3f)
            path.lineTo(x, y)
        }
        path.lineTo(w, h); path.close()
        c.drawPath(path, grad(base - tall, base + h * 0.14f, color, mix(color, rim, 0.35f)))
        c.drawPath(path, line(tint(rim, 150), w * 0.004f))
    }

    private fun bake(s: GameSkin) {
        val b = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val colors = when (s) {
            GameSkin.CRANES -> intArrayOf(rgb(0x120B33), rgb(0x5B2A6E), rgb(0xE0577A), rgb(0xFFC27A))
            GameSkin.FLAP -> intArrayOf(rgb(0x1C1712), rgb(0x0C0D11), rgb(0x050507))
            GameSkin.STORM -> intArrayOf(rgb(0x02040D), rgb(0x14224A), rgb(0x3B5578))
            else -> intArrayOf(rgb(0x02020A), rgb(0x0D0A2A), rgb(0x03040C))
        }
        c.drawRect(0f, 0f, w, h, grad(0f, if (s == GameSkin.CRANES) h * 0.75f else h, *colors))
        if (s == GameSkin.CRANES || s == GameSkin.ORRERY) for (i in 0..220) {
            val y = hash(i + 300) * h * if (s == GameSkin.CRANES) 0.3f else 1f
            c.drawCircle(hash(i) * w, y, w * 0.0007f + hash(i + 9).pow(4) * w * 0.004f, fill(tint(Color.WHITE, 60 + (hash(i + 4) * 190).toInt())))
        }
        sky = b
        cloud = when (s) {
            GameSkin.CRANES -> makeCloud(rgb(0x7A2F72), rgb(0xFFB59A))
            GameSkin.STORM -> makeCloud(rgb(0x0B1230), rgb(0x8FA6E8))
            GameSkin.FLAP -> makeCloud(rgb(0x6E4A86), rgb(0xFFC9A8))
            GameSkin.ORRERY -> makeCloud(rgb(0x3B1E8C), rgb(0x28C6D8))
            else -> null
        }
    }

    fun backdrop(c: Canvas, s: GameSkin, width: Float, height: Float, time: Float, beat: Float) {
        if (width != w || height != h || s != skin) { w = width; h = height; skin = s; bake(s) }
        c.save(); c.clipRect(0f, 0f, w, h)
        sky?.let { c.drawBitmap(it, 0f, 0f, fill(-1)) }
        when (s) {
            GameSkin.CRANES -> dusk(c, time, beat)
            GameSkin.FLAP -> cockpit(c, time, beat)
            GameSkin.STORM -> storm(c, time, beat)
            else -> orrery(c, time, beat)
        }
        c.drawRect(0f, 0f, w, h, fill(-1).apply { shader = RadialGradient(w / 2f, h / 2f, h * 0.7f, intArrayOf(0, 0, 0x99000000.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP) })
        c.restore()
    }

    private fun dusk(c: Canvas, t: Float, beat: Float) {
        val sx = w * 0.5f; val sy = h * 0.46f; val r = w * 0.24f * (1f + beat * 0.05f)
        glow(c, sx, sy, r * 4f, rgb(0xFF7A59), 170 + (beat * 80).toInt())
        c.drawCircle(sx, sy, r, grad(sy - r, sy + r, rgb(0xFFF6D5), rgb(0xFFB36B), rgb(0xFF5C7A)))
        drift(c, h * 0.04f, h * 0.34f, t * 0.012f, 210)
        drift(c, h * 0.27f, h * 0.26f, t * 0.022f + 0.4f, 190)
        ridge(c, h * 0.66f, h * 0.17f, t * 0.025f, rgb(0x8E3F74), rgb(0xFFB08A), 2)
        ridge(c, h * 0.73f, h * 0.13f, t * 0.05f, rgb(0x552A62), rgb(0xFF7F8E), 9)
        ridge(c, h * 0.79f, h * 0.08f, t * 0.09f, rgb(0x241442), rgb(0xB45C9C), 15)
        val lake = h * 0.79f
        c.drawRect(0f, lake, w, h, grad(lake, h, rgb(0x6A3565), rgb(0x0D0826)))
        for (i in 0..34) {
            val f = i / 34f
            val half = r * (1.1f - f * 0.5f) * (0.5f + 0.5f * abs(sin(t * 2.3f + i * 1.9f)))
            val x = sx + sin(t * 1.4f + i) * w * 0.03f
            val y = lake + f * (h - lake)
            c.drawLine(x - half, y, x + half, y, line(tint(rgb(0xFFC9A0), (210 * (1f - f)).toInt()), h * 0.003f))
        }
        for (i in 0..8) {
            val z = 0.4f + i / 13f
            val x = frac(hash(i + 20) + t * 0.05f * z) * w * 1.5f - w * 0.25f
            val y = h * (0.12f + hash(i + 40) * 0.45f) + sin(t * 1.1f + i) * h * 0.03f - beat * h * 0.015f * z
            crane(c, x, y, w * 0.13f * z, sin(t * 5.5f + i * 1.7f), GameSkin.CRANES.lanes[i % 4])
        }
        for (i in 0..45) {
            val z = 0.4f + hash(i) * 0.6f
            val x = frac(hash(i + 50) + t * 0.06f * z) * w * 1.2f - w * 0.1f + sin(t * 2f + i) * w * 0.03f
            val y = frac(hash(i + 60) + t * 0.05f * z) * h
            c.save(); c.translate(x, y); c.rotate(t * 120f * z + i * 40f); c.scale(1f, 0.25f + 0.75f * abs(sin(t * 3f + i)))
            box.set(-w * 0.018f * z, -w * 0.01f * z, w * 0.018f * z, w * 0.01f * z); c.drawOval(box, fill(tint(rgb(0xFFC4D6), (230 * z).toInt()))); c.restore()
        }
    }

    private fun wing(c: Canvas, x: Float, y: Float, tx: Float, ty: Float, bx: Float, by: Float, from: Int, to: Int) {
        path.rewind(); path.moveTo(x, y); path.lineTo(tx, ty); path.lineTo(bx, by); path.close()
        c.drawPath(path, fill(-1).apply { shader = LinearGradient(x, y, tx, ty, from, to, Shader.TileMode.CLAMP) })
        c.drawPath(path, line(tint(Color.WHITE, 110), w * 0.0015f))
    }

    private fun crane(c: Canvas, x: Float, y: Float, s: Float, flap: Float, color: Int) {
        val lit = mix(color, Color.WHITE, 0.8f); val dark = mix(color, rgb(0x2A1250), 0.55f)
        glow(c, x, y, s * 1.4f, color, 80)
        wing(c, x, y, x + s * 0.15f, y - s * 0.95f * flap - s * 0.15f, x + s * 0.35f, y + s * 0.05f, dark, color)
        wing(c, x - s * 0.45f, y, x - s * 1.1f, y - s * 0.45f, x, y + s * 0.2f, color, lit)
        wing(c, x - s * 0.45f, y, x + s * 0.5f, y, x, y + s * 0.3f, color, dark)
        wing(c, x + s * 0.5f, y, x + s * 0.95f, y - s * 0.55f, x + s * 0.15f, y + s * 0.15f, dark, lit)
        wing(c, x - s * 0.3f, y, x - s * 0.05f, y - s * 1.25f * flap, x + s * 0.3f, y + s * 0.05f, color, lit)
    }

    private var deck: Bitmap? = null

    private fun poly(vararg v: Float): Path {
        path.rewind(); path.moveTo(v[0] * w, v[1] * h)
        for (i in 2 until v.size step 2) path.lineTo(v[i] * w, v[i + 1] * h)
        path.close(); return path
    }

    private fun screw(c: Canvas, x: Float, y: Float) {
        val r = w * 0.007f
        c.drawCircle(x, y, r, ball(x, y, r, rgb(0x6E727A))); c.drawLine(x - r * 0.6f, y - r * 0.4f, x + r * 0.6f, y + r * 0.4f, line(rgb(0x15161A), r * 0.3f))
    }

    private fun knob(c: Canvas, x: Float, y: Float, r: Float) {
        c.drawCircle(x + r * 0.25f, y + r * 0.45f, r * 1.15f, fill(0x88000000.toInt()))
        c.drawCircle(x, y, r, ball(x, y, r, rgb(0x3A3D45)))
        for (i in 0 until 24) {
            val a = i * 0.2618f
            c.drawLine(x + cos(a) * r * 0.78f, y + sin(a) * r * 0.78f, x + cos(a) * r, y + sin(a) * r, line(rgb(0x14151A), r * 0.1f))
        }
        c.drawCircle(x, y, r * 0.66f, ball(x, y, r * 0.66f, rgb(0x5A5F6A)))
        c.drawLine(x, y - r * 0.15f, x, y - r * 0.6f, line(Color.WHITE, r * 0.12f))
    }

    /** Everything that never moves, with the windscreen panes cut out. */
    private fun makeDeck(): Bitmap {
        val b = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRect(0f, 0f, w, h, grad(0f, h, rgb(0x15171C), rgb(0x41454F), rgb(0x2B2E36), rgb(0x0C0D11)))
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        for (pane in arrayOf(floatArrayOf(0f, 0.1f, 0.13f, 0.062f, 0.17f, 0.47f, 0f, 0.43f), floatArrayOf(0.16f, 0.058f, 0.485f, 0.048f, 0.485f, 0.47f, 0.2f, 0.47f),
                floatArrayOf(0.515f, 0.048f, 0.84f, 0.058f, 0.8f, 0.47f, 0.515f, 0.47f), floatArrayOf(0.87f, 0.062f, 1f, 0.1f, 1f, 0.43f, 0.83f, 0.47f))) {
            c.drawPath(poly(*pane), cut); c.drawPath(path, line(rgb(0x07080A), w * 0.022f)); c.drawPath(path, line(rgb(0x6B707C), w * 0.004f))
        }
        // Slim overhead lip, leaving the view open.
        for (i in 0..2) c.drawRoundRect(w * (0.26f + i * 0.2f), h * 0.014f, w * (0.34f + i * 0.2f), h * 0.03f, w * 0.01f, w * 0.01f, fill(rgb(0x08090C)))
        // Glareshield with the autopilot strip.
        c.drawPath(poly(0f, 0.475f, 0.25f, 0.462f, 0.75f, 0.462f, 1f, 0.475f, 1f, 0.548f, 0f, 0.548f), grad(h * 0.462f, h * 0.548f, rgb(0x55596A), rgb(0x1A1C22), rgb(0x08090C)))
        c.drawRoundRect(w * 0.1f, h * 0.488f, w * 0.9f, h * 0.536f, w * 0.015f, w * 0.015f, fill(rgb(0x262930)))
        for (i in 0..3) c.drawRect(w * (0.14f + i * 0.2f), h * 0.493f, w * (0.26f + i * 0.2f), h * 0.512f, fill(rgb(0x060705)))
        for (i in 0..3) knob(c, w * (0.2f + i * 0.2f), h * 0.524f, w * 0.018f)
        // Instrument bezels.
        for (i in 0..2) {
            val l = w * floatArrayOf(0.025f, 0.355f, 0.685f)[i]; val r = l + w * 0.29f
            c.drawRoundRect(l, h * 0.563f, r, h * 0.737f, w * 0.022f, w * 0.022f, grad(h * 0.563f, h * 0.737f, rgb(0x6A6F7A), rgb(0x17181D)))
            c.drawRect(l + w * 0.016f, h * 0.572f, r - w * 0.016f, h * 0.728f, fill(rgb(0x04060A)))
            for (sx in floatArrayOf(l + w * 0.012f, r - w * 0.012f)) { screw(c, sx, h * 0.567f); screw(c, sx, h * 0.733f) }
        }
        // Centre pedestal and throttle quadrant.
        c.drawPath(poly(0.33f, 0.75f, 0.67f, 0.75f, 0.75f, 1f, 0.25f, 1f), grad(h * 0.75f, h, rgb(0x50545F), rgb(0x16181D)))
        c.drawPath(path, line(rgb(0x7C818D), w * 0.004f))
        for (x in floatArrayOf(0.44f, 0.56f)) c.drawRoundRect(w * (x - 0.012f), h * 0.775f, w * (x + 0.012f), h * 0.91f, w * 0.012f, w * 0.012f, fill(rgb(0x030304)))
        for (i in 0..4) knob(c, w * (0.36f + i * 0.07f), h * 0.955f, w * 0.022f)
        for (i in 0..11) for (side in 0..1) screw(c, w * (if (side == 0) 0.015f else 0.985f), h * (0.57f + i * 0.036f))
        // Paint grain, only where there is already metal, so the windows stay clear.
        val atop = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        for (i in 0 until 5000) {
            val dot = fill(if (i % 2 == 0) 0x16FFFFFF else 0x2A000000).apply { xfermode = atop }
            c.drawCircle(hash(i) * w, hash(i + 7001) * h, w * 0.0016f, dot)
        }
        p.xfermode = null
        // Stitched leather along the glareshield.
        val stitch = line(rgb(0xA8865C), w * 0.0028f)
        stitch.pathEffect = DashPathEffect(floatArrayOf(w * 0.012f, w * 0.009f), 0f)
        path.rewind(); path.moveTo(0f, h * 0.482f); path.lineTo(w * 0.25f, h * 0.469f); path.lineTo(w * 0.75f, h * 0.469f); path.lineTo(w, h * 0.482f)
        c.drawPath(path, stitch); p.pathEffect = null
        // Engraved placards.
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); p.textAlign = Paint.Align.CENTER
        fun label(text: String, x: Float, y: Float) { fill(rgb(0xD5D9E2)).textSize = w * 0.021f; c.drawText(text, x * w, y * h, p) }
        for ((i, n) in arrayOf("SPD", "HDG", "ALT", "V/S").withIndex()) label(n, 0.2f + i * 0.2f, 0.484f)
        label("PFD", 0.17f, 0.748f); label("NAV", 0.5f, 0.748f); label("ENG", 0.83f, 0.748f)
        label("IDLE", 0.5f, 0.904f); label("GEAR", 0.71f, 0.905f); label("FLAPS", 0.29f, 0.905f)
        // Throttle detents, gear lever with its wheel, flap lever with its wedge.
        for (i in 0..6) c.drawLine(w * 0.47f, h * (0.79f + i * 0.017f), w * 0.53f, h * (0.79f + i * 0.017f), line(rgb(0x8B909C), w * 0.0025f))
        for (x in floatArrayOf(0.29f, 0.71f)) c.drawRoundRect(w * (x - 0.008f), h * 0.79f, w * (x + 0.008f), h * 0.888f, w * 0.008f, w * 0.008f, fill(rgb(0x030304)))
        c.drawLine(w * 0.71f, h * 0.87f, w * 0.71f, h * 0.81f, line(rgb(0xB9BEC8), w * 0.012f))
        c.drawCircle(w * 0.71f, h * 0.81f, w * 0.026f, ball(w * 0.71f, h * 0.81f, w * 0.026f, rgb(0xD8D8D2)))
        c.drawCircle(w * 0.71f, h * 0.81f, w * 0.009f, fill(rgb(0x2A2C33)))
        c.drawLine(w * 0.29f, h * 0.87f, w * 0.29f, h * 0.83f, line(rgb(0xB9BEC8), w * 0.012f))
        c.drawPath(poly(0.262f, 0.822f, 0.318f, 0.816f, 0.318f, 0.84f, 0.262f, 0.834f), fill(rgb(0xE4E1D8)))
        // Gear-down lamps.
        for (i in -1..1) c.drawCircle(w * (0.71f + i * 0.026f), h * 0.775f, w * 0.009f, ball(w * (0.71f + i * 0.026f), h * 0.775f, w * 0.009f, rgb(0x2FD673)))
        // Reflections on the windscreen.
        for (x in floatArrayOf(0.24f, 0.6f)) {
            c.drawPath(poly(x, 0.47f, x + 0.13f, 0.06f, x + 0.18f, 0.06f, x + 0.05f, 0.47f), fill(0x12FFFFFF))
            c.drawPath(poly(x + 0.08f, 0.47f, x + 0.21f, 0.06f, x + 0.22f, 0.06f, x + 0.09f, 0.47f), fill(0x0EFFFFFF))
        }
        return b
    }

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    private fun cockpit(c: Canvas, t: Float, beat: Float) {
        // 24 s flight: takeoff roll, rotate, climb, bank, fade to the next runway.
        val u = t % 24f
        val alt = ease((u - 12f) / 8f)
        val bank = sin((u - 17f) * 0.8f) * 9f * ease((u - 17f) / 2f) * (1f - ease((u - 21f) / 2f))
        val dist = 1.2f * u + 0.16f * u * u
        val hz = h * (0.25f + 0.04f * alt)
        val eye = h * 0.2f * (1f + alt * alt * 9f)
        fun gx(x: Float, z: Float) = w * 0.5f + x * w / z
        fun gy(z: Float) = hz + eye / z
        fun strip(x0: Float, x1: Float, z0: Float, z1: Float, color: Int) {
            path.rewind(); path.moveTo(gx(x0, z0), gy(z0)); path.lineTo(gx(x1, z0), gy(z0))
            path.lineTo(gx(x1, z1), gy(z1)); path.lineTo(gx(x0, z1), gy(z1)); path.close()
            c.drawPath(path, fill(color))
        }
        c.save(); c.rotate(bank, w / 2f, hz)
        c.drawRect(-w, -h * 0.2f, w * 2f, hz, grad(0f, hz, rgb(0x050C28), rgb(0x2B3278), rgb(0xC85C70), rgb(0xFFC67E)))
        glow(c, w * 0.7f, hz, w * (0.5f + beat * 0.12f), rgb(0xFF9D4D), 220)
        c.drawCircle(w * 0.7f, hz - w * 0.025f, w * 0.05f, fill(rgb(0xFFF1C9)))
        drift(c, h * 0.06f, h * 0.16f, t * 0.01f, 140)
        c.drawRect(-w, hz, w * 2f, h * 0.8f, grad(hz, h * 0.48f, rgb(0x3C2A4A), rgb(0x05070F)))
        for (i in 0..90) {
            val z = 2f + (1f - frac(hash(i) + dist * 0.012f)) * 22f
            val side = if (i % 2 == 0) 1f else -1f
            c.drawCircle(gx(side * (1.3f + hash(i + 40) * 7f), z), gy(z), w * 0.006f / z + w * 0.001f, fill(tint(rgb(0xFFB347), 190)))
        }
        strip(-0.62f, 0.62f, 0.6f, 60f, rgb(0x171A24))
        strip(-0.53f, -0.51f, 0.6f, 60f, rgb(0xC9CEDA)); strip(0.51f, 0.53f, 0.6f, 60f, rgb(0xC9CEDA))
        for (k in 22 downTo 0) {
            val z = 0.7f + k * 0.8f - dist % 0.8f
            if (z > 0.6f) strip(-0.016f, 0.016f, z, z + 0.4f, rgb(0xF4F1E6))
        }
        for (k in 15 downTo 0) {
            val z = 0.7f + k * 1.1f - dist % 1.1f
            if (z <= 0.6f) continue
            val r = w * (0.012f + 0.05f / z)
            for (side in -1..1 step 2) {
                glow(c, gx(side * 0.6f, z), gy(z), r, rgb(0xFFE2A8), 255)
                c.drawCircle(gx(side * 0.6f, z), gy(z), r * 0.18f, fill(Color.WHITE))
                glow(c, gx(side * 0.86f, z), gy(z), r * 0.7f, rgb(0x3D7BFF), 210)
            }
        }
        for (i in -4..4) glow(c, gx(i * 0.12f, 20f), gy(20f), w * 0.016f, rgb(0xFF3B4E), 240)
        c.restore()
        val fade = (1f - u).coerceAtLeast(u - 23f).coerceIn(0f, 1f)
        if (fade > 0f) c.drawRect(0f, 0f, w, h * 0.5f, fill(tint(Color.BLACK, (fade * 255f).toInt())))
        val d = deck?.takeIf { it.width == w.toInt() && it.height == h.toInt() } ?: makeDeck().also { deck = it }
        c.drawBitmap(d, 0f, 0f, fill(-1))
        glow(c, w * 0.5f, h * 0.47f, w * 0.6f, rgb(0xFF8A4A), 55)
        for (i in 0..2) glow(c, w * (0.3f + i * 0.2f), h * 0.022f, w * 0.03f, rgb(0xFFB066), 120)
        p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); p.textAlign = Paint.Align.CENTER
        val values = arrayOf("%03d".format((u * 13f).toInt().coerceAtMost(250)), "%03d".format(90 + (bank * 0.6f).toInt()), "%04d".format((alt * 3500f).toInt()), "+%04d".format((alt * (1f - alt) * 7200f).toInt()))
        for (i in 0..3) { fill(rgb(0xFFB347)).textSize = w * 0.032f; c.drawText(values[i], w * (0.2f + i * 0.2f), h * 0.508f, p) }
        val top = h * 0.572f; val bottom = h * 0.728f; val my = (top + bottom) / 2f
        // Primary flight display: a horizon that rolls against the fixed aircraft mark.
        var x = w * 0.17f
        c.save(); c.clipRect(w * 0.041f, top, w * 0.299f, bottom); c.rotate(-bank, x, my)
        val pitch = sin(t * 0.5f) * h * 0.012f
        c.drawRect(0f, top - h, w * 0.5f, my + pitch, fill(rgb(0x1E78D0))); c.drawRect(0f, my + pitch, w * 0.5f, bottom + h, fill(rgb(0x8A5A2B)))
        c.drawLine(0f, my + pitch, w * 0.5f, my + pitch, line(Color.WHITE, w * 0.004f))
        for (k in -3..3) if (k != 0) c.drawLine(x - w * 0.03f, my + pitch + k * h * 0.018f, x + w * 0.03f, my + pitch + k * h * 0.018f, line(Color.WHITE, w * 0.0025f))
        c.restore()
        for (side in -1..1 step 2) c.drawLine(x + side * w * 0.025f, my, x + side * w * 0.085f, my, line(rgb(0xFFD400), w * 0.009f))
        c.drawCircle(x, my, w * 0.007f, fill(rgb(0xFFD400)))
        // Navigation display with a sweeping radar.
        x = w * 0.5f
        for (k in 1..3) c.drawCircle(x, my, w * 0.04f * k, line(tint(rgb(0x3DDC84), 90), w * 0.002f))
        for (k in 0..16) { val a = t * 2f - k * 0.07f; c.drawLine(x, my, x + cos(a) * w * 0.12f, my + sin(a) * w * 0.12f, line(tint(rgb(0x3DDC84), 190 - k * 11), w * 0.006f)) }
        c.drawLine(x, my, x + w * 0.03f, my - h * 0.04f, line(rgb(0xFF4FD8), w * 0.004f)); c.drawLine(x + w * 0.03f, my - h * 0.04f, x - w * 0.02f, my - h * 0.07f, line(rgb(0xFF4FD8), w * 0.004f))
        plane(c, x, my, w * 0.022f, -90f, Color.WHITE)
        // Engine gauges that jump with the beat.
        for (i in 0..3) {
            val gx = w * (0.76f + (i % 2) * 0.14f); val gy = h * (0.612f + (i / 2) * 0.075f); val r = w * 0.052f
            val v = 150f + beat * 60f + sin(t * 2f + i) * 8f
            box.set(gx - r, gy - r, gx + r, gy + r)
            c.drawArc(box, 140f, 260f, false, line(rgb(0x2C313C), w * 0.008f)); c.drawArc(box, 140f, v, false, line(if (v > 195f) rgb(0xFFB020) else rgb(0x38E08A), w * 0.008f))
            val a = (140f + v) * 0.017453f; c.drawLine(gx, gy, gx + cos(a) * r, gy + sin(a) * r, line(Color.WHITE, w * 0.004f))
            fill(Color.WHITE).textSize = w * 0.028f; c.drawText((v / 2.6f).toInt().toString(), gx + r * 0.3f, gy + r * 0.8f, p)
        }
        // Thrust levers.
        for ((i, px) in floatArrayOf(0.44f, 0.56f).withIndex()) {
            val y = h * (0.82f - beat * 0.012f + sin(t * 0.7f + i * 0.3f) * 0.008f)
            c.drawLine(w * px, h * 0.905f, w * px, y, line(rgb(0x9AA0AC), w * 0.022f))
            box.set(w * (px - 0.045f), y - h * 0.018f, w * (px + 0.045f), y + h * 0.014f)
            c.drawRoundRect(box, w * 0.02f, w * 0.02f, grad(box.top, box.bottom, rgb(0x5A5E68), rgb(0x0B0C0F)))
        }
        // Curved glass over each screen.
        for (l in floatArrayOf(0.041f, 0.371f, 0.701f)) {
            c.drawPath(poly(l, 0.572f, l + 0.15f, 0.572f, l + 0.045f, 0.728f, l, 0.728f), grad(h * 0.572f, h * 0.728f, 0x2AFFFFFF, 0x05FFFFFF))
        }
        // Both yokes turn together with the bank.
        for (yx in floatArrayOf(0.14f, 0.86f)) {
            val cx = w * yx; val cy = h * 0.855f
            c.drawLine(cx, h, cx, cy, line(rgb(0x0A0B0E), w * 0.075f)); c.drawLine(cx - w * 0.012f, h, cx - w * 0.012f, cy, line(rgb(0x3C404A), w * 0.012f))
            c.save(); c.rotate(bank * 3.2f, cx, cy)
            path.rewind(); path.moveTo(cx - w * 0.115f, cy - h * 0.055f); path.cubicTo(cx - w * 0.155f, cy + h * 0.03f, cx - w * 0.08f, cy + h * 0.025f, cx, cy + h * 0.008f)
            path.cubicTo(cx + w * 0.08f, cy + h * 0.025f, cx + w * 0.155f, cy + h * 0.03f, cx + w * 0.115f, cy - h * 0.055f)
            c.drawPath(path, line(rgb(0x050506), w * 0.058f)); c.drawPath(path, line(rgb(0x23252C), w * 0.04f)); c.drawPath(path, line(rgb(0x5C616E), w * 0.008f))
            c.drawRoundRect(cx - w * 0.048f, cy - h * 0.014f, cx + w * 0.048f, cy + h * 0.026f, w * 0.018f, w * 0.018f, grad(cy - h * 0.014f, cy + h * 0.026f, rgb(0x474B55), rgb(0x0E0F13)))
            glow(c, cx + w * 0.11f * if (yx < 0.5f) 1f else -1f, cy - h * 0.052f, w * 0.022f, rgb(0xFF3B4E), 230)
            c.restore()
        }
    }

    private fun fork(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, seed: Int, width: Float, depth: Int, jag: Float = w * 0.11f) {
        var x = x0; var y = y0
        path.rewind(); path.moveTo(x, y)
        var bx = x0; var by = y0
        for (i in 1..14) {
            val f = i / 14f
            x = x0 + (x1 - x0) * f + (hash(seed + i) - 0.5f) * jag * (1f - f * 0.5f)
            y = y0 + (y1 - y0) * f
            path.lineTo(x, y)
            if (i == 5) { bx = x; by = y }
        }
        c.drawPath(path, line(tint(rgb(0x7B6CFF), 45), width * 10f))
        c.drawPath(path, line(tint(rgb(0x9FB8FF), 120), width * 3.5f))
        c.drawPath(path, line(Color.WHITE, width))
        if (depth > 0) fork(c, bx, by, bx + (hash(seed) - 0.5f) * w * 0.7f, by + (y1 - y0) * 0.35f, seed + 29, width * 0.5f, depth - 1)
    }

    private fun storm(c: Canvas, t: Float, beat: Float) {
        val strike = floor(t * 1.7f).toInt()
        val flash = if (hash(strike) > 0.4f) (1f - frac(t * 1.7f) * 1.8f).coerceAtLeast(0f).coerceAtLeast(beat * 0.6f) else 0f
        val x = w * (0.2f + hash(strike + 7) * 0.6f)
        drift(c, -h * 0.08f, h * 0.55f, t * 0.015f, 255)
        drift(c, h * 0.12f, h * 0.45f, t * 0.035f + 0.3f, 220)
        if (flash > 0f) {
            glow(c, x, h * 0.2f, w * 0.9f, rgb(0x9C8CFF), (flash * 255).toInt())
            drift(c, -h * 0.04f, h * 0.5f, t * 0.015f, (flash * 190).toInt(), true)
            fork(c, x, h * 0.14f, x + (hash(strike + 3) - 0.5f) * w * 0.4f, h * 0.74f, strike * 53, w * 0.007f, 2)
        }
        ridge(c, h * 0.73f, h * 0.1f, 0.7f, rgb(0x0C1630), rgb(0x6E86C8), 4)
        ridge(c, h * 0.76f, h * 0.04f, 2.1f, rgb(0x050A16), rgb(0x354A80), 11)
        for (k in 0..1) {
            val tx = w * if (k == 0) 0.16f else 0.83f; val s = w * if (k == 0) 0.24f else 0.3f
            val base = h * 0.76f; val sway = sin(t * 1.6f + k) * s * 0.04f
            for (b in -1..1) c.drawLine(tx, base, tx + sway + b * s * 0.45f, base - s * 0.85f, line(rgb(0x02040A), s * 0.055f))
            for (j in 0..11) {
                val lx = tx + sway + (hash(j + k * 20) - 0.5f) * s * 1.5f
                val ly = base - s * (0.86f + hash(j + 40) * 0.16f)
                box.set(lx - s * 0.28f, ly - s * 0.08f, lx + s * 0.28f, ly + s * 0.08f); c.drawOval(box, fill(rgb(0x02040A)))
            }
        }
        village(c, t)
        val lake = h * 0.77f
        c.drawRect(0f, lake, w, h, grad(lake, h, rgb(0x172A52), rgb(0x02040B)))
        for (i in 0..30) {
            val f = i / 30f; val y = lake + f * (h - lake)
            val wob = sin(t * 5f + i * 1.7f) * w * 0.025f
            val half = w * (0.015f + hash(i) * 0.09f)
            c.drawLine(x + wob - half, y, x + wob + half, y, line(tint(rgb(0xC9D6FF), (40 + flash * 200 * (1f - f)).toInt()), h * 0.003f))
        }
        for (i in 0..129) {
            val z = 0.35f + hash(i) * 0.65f
            val y = frac(hash(i + 100) + t * 1.5f * z) * h
            val rx = hash(i + 200) * w * 1.25f - y * 0.16f
            c.drawLine(rx, y, rx - w * 0.015f * z, y + h * 0.045f * z, line(tint(rgb(0xCFE3FF), (130 * z * z + flash * 60).toInt()), w * 0.004f * z))
        }
        beads(c, t)
    }

    /** The frame of planet [i] for now; at most one new frame is made per picture, so nothing stalls. */
    private fun globe(i: Int, t: Float): Bitmap {
        val f = Math.floorMod((t * (5f - i)).toInt(), 32)
        spin[i][f]?.let { return it }
        val ready = spin[i].firstOrNull { it != null }
        if (ready != null && made) return ready
        made = true
        return surface(i, f).also { spin[i][f] = it }
    }
    private var made = false

    private fun gear(c: Canvas, x: Float, y: Float, r: Float, teeth: Int, turn: Float) {
        path.rewind()
        for (k in 0 until teeth * 4) {
            val a = k * PI.toFloat() * 2f / (teeth * 4) + turn
            val q = if (k % 4 < 2) r else r * 0.9f
            if (k == 0) path.moveTo(x + cos(a) * q, y + sin(a) * q) else path.lineTo(x + cos(a) * q, y + sin(a) * q)
        }
        path.close()
        c.drawPath(path, fill(-1).apply { shader = SweepGradient(x, y, intArrayOf(rgb(0x3A2610), rgb(0xC79A4E), rgb(0x4A3214), rgb(0xE9C47E), rgb(0x3A2610)), null) })
        c.drawCircle(x, y, r * 0.72f, fill(rgb(0x0B0920)))
        for (k in 0..4) { val a = k * 1.2566f + turn; c.drawLine(x, y, x + cos(a) * r * 0.74f, y + sin(a) * r * 0.74f, line(rgb(0x8A6830), r * 0.09f)) }
        c.drawCircle(x, y, r * 0.16f, ball(x, y, r * 0.16f, rgb(0xC79A4E)))
    }

    private fun plane(c: Canvas, x: Float, y: Float, s: Float, angle: Float, color: Int) {
        c.save(); c.translate(x, y); c.rotate(angle)
        path.rewind()
        val xs = floatArrayOf(1f, 0.75f, 0.15f, -0.35f, -0.2f, -0.65f, -0.95f, -0.85f)
        val ys = floatArrayOf(0f, -0.09f, -0.1f, -0.75f, -0.1f, -0.08f, -0.38f, 0f)
        path.moveTo(s, 0f)
        for (i in 1..7) path.lineTo(xs[i] * s, ys[i] * s)
        for (i in 6 downTo 1) path.lineTo(xs[i] * s, -ys[i] * s)
        path.close(); c.drawPath(path, fill(color)); c.restore()
    }

    private fun village(c: Canvas, t: Float) {
        for (i in 0..17) {
            val x = w * (0.28f + hash(i + 700) * 0.44f); val y = h * (0.725f + hash(i + 720) * 0.035f); val s = w * 0.012f
            path.rewind(); path.moveTo(x - s * 1.6f, y - s); path.lineTo(x, y - s * 2.4f); path.lineTo(x + s * 1.6f, y - s); path.close()
            c.drawPath(path, fill(rgb(0x02040A))); c.drawRect(x - s, y - s, x + s, y + s, p)
            val a = (200 + 55 * sin(t * 5f + i * 3f)).toInt()
            c.drawRect(x - s * 0.4f, y - s * 0.4f, x + s * 0.4f, y + s * 0.5f, fill(tint(rgb(0xFFC15A), a)))
            glow(c, x, y, s * 4f, rgb(0xFF9D30), a / 3)
            c.drawLine(x, h * 0.775f, x, h * 0.775f + s * (3f + 2f * sin(t * 4f + i)), line(tint(rgb(0xFFB45A), 90), s * 0.5f))
        }
    }

    /** Drops that run down the glass in front of everything. */
    private fun beads(c: Canvas, t: Float) {
        for (i in 0..13) {
            val f = frac(hash(i + 800) + t * (0.02f + hash(i + 810) * 0.07f))
            val x = hash(i + 820) * w + sin(f * 22f + i) * w * 0.012f; val y = f * f * h * 1.1f; val r = w * (0.008f + hash(i + 830) * 0.014f)
            c.drawLine(x, y - r * 9f * f, x, y, line(tint(rgb(0xBFD6FF), 45), r * 0.7f))
            c.drawCircle(x, y, r, ball(x, y, r, rgb(0x5C7BB8)))
            c.drawCircle(x - r * 0.3f, y - r * 0.35f, r * 0.22f, fill(tint(Color.WHITE, 220)))
        }
    }

    private fun orrery(c: Canvas, t: Float, beat: Float) {
        made = false
        drift(c, h * 0.02f, h * 0.6f, t * 0.008f, 190, true)
        drift(c, h * 0.4f, h * 0.6f, -t * 0.012f, 150, true)
        val cx = w / 2f; val cy = h * 0.4f; val brass = rgb(0xE8C27A)
        // Stars stream outwards, so the whole sky feels like it is flying.
        for (i in 0..90) {
            val f = frac(hash(i) + t * (0.015f + hash(i + 3) * 0.035f))
            val a = hash(i + 80) * 6.2832f; val q = f * f * h * 0.75f
            c.drawLine(cx + cos(a) * q, cy + sin(a) * q, cx + cos(a) * q * (1f + f * 0.05f), cy + sin(a) * q * (1f + f * 0.05f), line(tint(Color.WHITE, (f * 230).toInt()), w * 0.001f + w * 0.004f * f))
        }
        gear(c, w * 0.02f, h * 0.91f, w * 0.34f, 30, t * 0.2f)
        gear(c, w * 0.48f, h * 0.99f, w * 0.2f, 18, -t * 0.34f)
        gear(c, w * 0.99f, h * 0.87f, w * 0.29f, 26, t * 0.235f)
        // The whole machine slowly tips towards you and away.
        val tilt = 0.44f + 0.1f * sin(t * 0.25f)
        val zr = w * 0.68f
        box.set(cx - zr, cy - zr * tilt, cx + zr, cy + zr * tilt)
        c.drawOval(box, line(tint(brass, 90), w * 0.035f))
        for (k in 0 until 72) { val a = k * 0.08727f + t * 0.06f; val q = if (k % 6 == 0) 0.93f else 0.97f
            c.drawLine(cx + cos(a) * zr * q, cy + sin(a) * zr * tilt * q, cx + cos(a) * zr * 1.03f, cy + sin(a) * zr * tilt * 1.03f, line(tint(brass, 180), w * 0.003f)) }
        for (half in 0..1) {
            for (i in 0..3) {
                val rx = w * (0.2f + i * 0.12f); val ry = rx * tilt
                box.set(cx - rx, cy - ry, cx + rx, cy + ry)
                c.drawArc(box, 180f + half * 180f, 180f, false, line(tint(brass, 40), w * 0.02f))
                c.drawArc(box, 180f + half * 180f, 180f, false, line(tint(brass, 120 + half * 120), w * 0.004f))
                val a = t * (0.6f - i * 0.11f) + i * 2.2f
                if ((sin(a) >= 0f) != (half == 1)) continue
                val color = GameSkin.ORRERY.lanes[i]
                for (k in 26 downTo 1) glow(c, cx + cos(a - k * 0.04f) * rx, cy + sin(a - k * 0.04f) * ry, w * 0.03f * (1f - k / 28f), color, 180 - k * 6)
                val x = cx + cos(a) * rx; val y = cy + sin(a) * ry
                val r = w * floatArrayOf(0.042f, 0.056f, 0.084f, 0.064f)[i] * (1f + sin(a) * 0.3f + beat * 0.07f)
                c.drawLine(cx, cy, x, y, line(tint(brass, 80), w * 0.006f))
                glow(c, x, y, r * 1.8f, color, 80 + (beat * 100).toInt())
                val m = t * (2.6f - i * 0.3f) + i; val mx = x + cos(m) * r * 2f; val my = y + sin(m) * r * 0.7f
                val moon = r * 0.2f * (1f + sin(m) * 0.25f)
                if (sin(m) < 0f) c.drawCircle(mx, my, moon, ball(mx, my, moon, rgb(0xB9B6C8)))
                if (i == 2) rings(c, x, y, r, 180f)
                box.set(x - r, y - r, x + r, y + r); c.drawBitmap(globe(i, t), null, box, fill(-1))
                c.save(); c.rotate(atan2(cy - y, cx - x) * 57.2958f, x, y)
                c.drawCircle(x, y, r * 1.005f, fill(-1).apply { shader = LinearGradient(x + r, y, x - r, y, intArrayOf(0, 0x22000008, 0xD9000008.toInt(), 0xF7000008.toInt()), floatArrayOf(0f, 0.35f, 0.68f, 1f), Shader.TileMode.CLAMP) })
                c.restore()
                if (i == 2) rings(c, x, y, r, 0f)
                if (sin(m) >= 0f) c.drawCircle(mx, my, moon, ball(mx, my, moon, rgb(0xB9B6C8)))
            }
            // Asteroid belt between the second and third orbits.
            for (i in 0..129) {
                val a = hash(i) * 6.2832f + t * (0.12f + hash(i + 1) * 0.06f)
                if ((sin(a) >= 0f) != (half == 1)) continue
                val rx = w * (0.375f + hash(i + 2) * 0.045f)
                c.drawCircle(cx + cos(a) * rx, cy + sin(a) * rx * tilt, w * (0.0015f + hash(i + 3) * 0.005f), fill(mix(rgb(0x6D5B4B), rgb(0xE0C9A8), hash(i + 4))))
            }
            if (half == 0) sun(c, cx, cy, t, beat)
        }
        // A shockwave leaves the sun on every beat.
        if (beat > 0.02f) { val q = w * (0.1f + (1f - beat) * 0.8f); box.set(cx - q, cy - q * tilt, cx + q, cy + q * tilt)
            p.xfermode = null; c.drawOval(box, line(tint(rgb(0xFFD9A0), (beat * 190).toInt()), w * 0.012f * beat)) }
        val f = frac(t * 0.22f)
        for (k in 0..30) glow(c, w * (1.25f - f * 1.7f) + k * w * 0.014f, h * (0.03f + f * 0.5f) - k * w * 0.008f, w * 0.03f * (1f - k / 32f), rgb(0xBFE9FF), 240 - k * 8)
    }

    private fun sun(c: Canvas, x: Float, y: Float, t: Float, beat: Float) {
        val r = w * 0.085f * (1f + beat * 0.1f)
        glow(c, x, y, r * (7.5f + beat * 2f), rgb(0xFF6A1F), 210)
        glow(c, x, y, r * 3.2f, rgb(0xFFB02E), 230)
        for (i in 0..35) {
            val a = i * 0.17453f + t * 0.12f + sin(t + i) * 0.08f
            val len = r * (1.35f + 0.6f * abs(sin(t * 2.3f + i * 2.1f)) + beat * 0.5f)
            c.drawLine(x, y, x + cos(a) * len, y + sin(a) * len, line(tint(rgb(0xFFC861), 70), r * 0.09f))
        }
        c.drawCircle(x, y, r, fill(-1).apply { shader = RadialGradient(x, y, r, intArrayOf(rgb(0xFFFDF0), rgb(0xFFD25A), rgb(0xF2661A)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP) })
        // Boiling granules on the surface.
        for (i in 0..40) {
            val a = hash(i) * 6.2832f + t * 0.3f; val q = sqrt(hash(i + 9)) * r * 0.85f
            glow(c, x + cos(a) * q, y + sin(a) * q, r * 0.22f, if (i % 3 == 0) rgb(0xC23A08) else rgb(0xFFF2B0), (90 + 80 * sin(t * 4f + i)).toInt())
        }
    }

    private val spin = Array(4) { arrayOfNulls<Bitmap>(32) }

    private fun rough(u: Float, v: Float) = noise(u, v) * 0.55f + noise(u * 2f, v * 2f) * 0.27f + noise(u * 4f, v * 4f) * 0.12f + noise(u * 8f, v * 8f) * 0.06f

    /** A sphere's surface, mapped by latitude and longitude: rock, ocean world, gas giant, ice giant. */
    private fun surface(kind: Int, frame: Int): Bitmap {
        val n = 112
        val px = IntArray(n * n)
        for (j in 0 until n) for (i in 0 until n) {
            val nx = (i + 0.5f) / n * 2f - 1f; val ny = (j + 0.5f) / n * 2f - 1f
            val d = sqrt(nx * nx + ny * ny)
            if (d > 1f) continue
            val nz = sqrt(1f - d * d)
            val u = atan2(nx, nz) * 1.27324f + frame * 0.25f + 8f; val v = asin(ny) * 2.4f + 7f
            val m = rough(u, v)
            var col = when (kind) {
                0 -> { val pit = rough(u * 3f + 2f, v * 3f)
                    mix(mix(rgb(0x6B2E1C), rgb(0xD89060), m), rgb(0x3A1A12), ((pit - 0.6f) * 4f).coerceIn(0f, 1f)) }
                1 -> { val land = if (m > 0.53f) mix(rgb(0x2F5D34), rgb(0xA8905A), ((m - 0.53f) * 6f).coerceIn(0f, 1f)) else mix(rgb(0x06214E), rgb(0x1868A0), m * 1.7f)
                    mix(land, rgb(0xF2F6FA), ((rough(u * 1.3f + 9f, v * 2.6f) - 0.52f) * 3.5f).coerceIn(0f, 0.92f)) }
                2 -> { val band = frac((v + rough(u, v * 2f) * 0.9f) * 0.9f)
                    val base = mix(mix(rgb(0x8A5636), rgb(0xF1DDB4), abs(band * 2f - 1f)), rgb(0xC48B5C), noise(3f, v * 3f))
                    val spot = hypot((nx - 0.25f) * 1f, (ny - 0.3f) * 1.9f)
                    if (spot < 0.22f) mix(rgb(0xA83E28), base, (spot / 0.22f).pow(3)) else base }
                else -> mix(mix(rgb(0x2C6FA8), rgb(0x9BE4E8), noise(1f, v * 2.2f)), Color.WHITE, ((m - 0.62f) * 2f).coerceIn(0f, 0.5f))
            }
            // The edge thins into a little atmosphere.
            val air = if (kind == 0) rgb(0xE8A878) else if (kind == 2) rgb(0xF6E4C4) else rgb(0x8FD0FF)
            col = mix(mix(col, Color.BLACK, (1f - nz) * 0.45f), air, d.pow(8) * 0.6f)
            px[j * n + i] = tint(col, ((1f - d) * n * 127f).toInt().coerceAtMost(255))
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun rings(c: Canvas, x: Float, y: Float, r: Float, from: Float) {
        c.save(); c.rotate(-14f, x, y)
        val alpha = intArrayOf(90, 190, 230, 40, 170, 110)
        for (k in alpha.indices) {
            val q = r * (1.35f + k * 0.14f)
            box.set(x - q, y - q * 0.3f, x + q, y + q * 0.3f)
            c.drawArc(box, from, 180f, false, line(tint(mix(rgb(0xF3E2BC), rgb(0xA98260), k / 5f), alpha[k]), r * 0.12f).apply { strokeCap = Paint.Cap.BUTT })
        }
        c.restore()
    }

    /** The still part of a matte tile: washi slip, boarding pass, water frame or star chart. */
    private fun makeTile(s: GameSkin, lane: Int): Bitmap {
        val pad = tw * 0.3f; val color = s.lanes[lane]
        val b = Bitmap.createBitmap((tw + pad * 2).toInt(), (th + pad * 2).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val r = RectF(pad, pad, pad + tw, pad + th)
        val x = r.centerX(); val y = r.centerY()
        fun sheet(base: Int, round: Float) {
            fill(base).setShadowLayer(pad * 0.4f, 0f, pad * 0.18f, 0xAA000000.toInt())
            c.drawRoundRect(r, round, round, p); p.clearShadowLayer()
        }
        fun speckle(a: Int, d: Int) { for (i in 0..260) c.drawCircle(r.left + hash(i) * tw, r.top + hash(i + 7) * th, tw * 0.005f, fill(if (i % 2 == 0) tint(a, 70) else tint(d, 45))) }
        when (s) {
            GameSkin.CRANES -> {
                path.rewind(); path.moveTo(r.left, r.top)
                path.lineTo(r.right, r.top)
                for (i in 0..16) path.lineTo(r.right - tw * i / 16f, r.bottom - hash(i + lane) * th * 0.06f)
                path.close()
                fill(rgb(0xF4EADA)).setShadowLayer(pad * 0.4f, 0f, pad * 0.18f, 0xAA000000.toInt()); c.drawPath(path, p); p.clearShadowLayer()
                c.drawCircle(x, r.top + th * 0.34f, tw * 0.33f, fill(color))
                for (k in 0..2) { path.rewind(); val top = r.top + th * (0.62f + k * 0.09f)
                    path.moveTo(r.left, top); path.cubicTo(x - tw * 0.2f, top - th * (0.14f - k * 0.03f), x + tw * 0.1f, top + th * 0.06f, r.right, top - th * 0.05f)
                    c.drawPath(path, line(tint(rgb(0x1E1830), 230 - k * 60), tw * (0.07f - k * 0.015f))) }
                box.set(x + tw * 0.16f, r.bottom - th * 0.19f, x + tw * 0.36f, r.bottom - th * 0.08f); c.drawRect(box, fill(rgb(0xC8362B)))
                c.drawCircle(x, r.top + th * 0.06f, tw * 0.035f, fill(rgb(0x3A2A40)))
                speckle(rgb(0xFFFFFF), rgb(0x8A7458))
                c.drawRect(r.left + tw * 0.05f, r.top + th * 0.025f, r.right - tw * 0.05f, r.bottom - th * 0.09f, line(rgb(0xC9A24B), tw * 0.018f))
                for (k in 0..11) c.drawCircle(r.left + tw * (0.12f + hash(k + 40) * 0.76f), r.top + th * (0.08f + hash(k + 60) * 0.45f), tw * 0.012f, fill(rgb(0xD9B45A)))
            }
            GameSkin.FLAP -> {
                sheet(rgb(0xEFE6D0), tw * 0.1f)
                c.drawRect(r.left, r.top + th * 0.04f, r.right, r.top + th * 0.22f, fill(color))
                p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                fill(rgb(0x14151A)).textSize = tw * 0.14f; c.drawText("BOARDING", x, r.top + th * 0.17f, p)
                p.textSize = tw * 0.36f; c.drawText(arrayOf("KLA", "NBO", "LOS", "TYO")[lane], x, r.top + th * 0.45f, p)
                p.textSize = tw * 0.14f; c.drawText("GATE " + (lane * 3 + 4), x, r.top + th * 0.57f, p)
                for (i in 0..10) c.drawCircle(r.left + tw * (0.08f + i * 0.084f), r.top + th * 0.68f, tw * 0.014f, fill(rgb(0x8C8470)))
                var bx = r.left + tw * 0.14f; var i = 0
                while (bx < r.right - tw * 0.14f) { val bw = tw * (0.012f + hash(i++ + lane) * 0.03f); c.drawRect(bx, r.top + th * 0.74f, bx + bw, r.bottom - th * 0.07f, fill(rgb(0x14151A))); bx += bw + tw * 0.022f }
                for (side in floatArrayOf(r.left, r.right)) c.drawCircle(side, r.top + th * 0.68f, tw * 0.09f, fill(rgb(0x0C0D11)))
                speckle(rgb(0xFFFFFF), rgb(0x9A8E70))
            }
            GameSkin.STORM -> sheet(rgb(0x0A1226), tw * 0.16f)
            else -> {
                sheet(rgb(0x171A3A), tw * 0.06f)
                val brass = rgb(0xD9B36A)
                box.set(r); box.inset(tw * 0.06f, tw * 0.06f); c.drawRect(box, line(brass, tw * 0.014f))
                box.inset(tw * 0.035f, tw * 0.035f); c.drawRect(box, line(tint(brass, 120), tw * 0.006f))
                for (k in 0..2) c.drawCircle(x, y, tw * (0.16f + k * 0.09f), line(tint(color, 210 - k * 55), tw * 0.012f))
                for (k in 0 until 36) { val a = k * 0.17453f; val q = tw * if (k % 3 == 0) 0.29f else 0.32f
                    c.drawLine(x + cos(a) * q, y + sin(a) * q, x + cos(a) * tw * 0.35f, y + sin(a) * tw * 0.35f, line(brass, tw * 0.006f)) }
                path.rewind(); for (k in 0 until 16) { val a = k * 0.3927f - 1.5708f; val q = tw * if (k % 2 != 0) 0.04f else if (k % 4 == 0) 0.2f else 0.11f
                    if (k == 0) path.moveTo(x + cos(a) * q, y + sin(a) * q) else path.lineTo(x + cos(a) * q, y + sin(a) * q) }
                path.close(); c.drawPath(path, fill(color))
                speckle(rgb(0xC8D0FF), rgb(0x05061A))
            }
        }
        return b
    }

    fun tile(c: Canvas, s: GameSkin, r: RectF, lane: Int, near: Float, time: Float, failing: Boolean) {
        if (r.width() != tw || abs(r.height() - th) > 1f || s != tileSkin) { tw = r.width(); th = r.height(); tileSkin = s; tiles.fill(null) }
        val color = s.lanes[lane]; val x = r.centerX(); val y = r.centerY(); val pad = tw * 0.3f
        val sprite = tiles[lane] ?: makeTile(s, lane).also { tiles[lane] = it }
        glow(c, x, y, th * (0.6f + near * 0.2f), color, 25 + (near * 90).toInt())
        c.save()
        // Paper slips swing on their cord; tickets flutter.
        if (s == GameSkin.CRANES) c.rotate(sin(time * 3f + lane * 1.7f) * 3f, x, r.top)
        if (s == GameSkin.FLAP) c.rotate(sin(time * 5f + lane) * 1.6f, x, y)
        c.drawBitmap(sprite, r.left - pad, r.top - pad, fill(-1))
        when (s) {
            GameSkin.STORM -> {
                c.save(); path.rewind(); box.set(r); path.addRoundRect(box, tw * 0.16f, tw * 0.16f, Path.Direction.CW); c.clipPath(path)
                for (layer in 0..2) {
                    path.rewind(); path.moveTo(r.left, r.bottom)
                    for (i in 0..12) path.lineTo(r.left + tw * i / 12f, r.top + th * (0.3f + layer * 0.19f - near * 0.08f) + sin(i * 0.55f + time * (4f + layer) + layer * 2f + lane) * th * 0.045f)
                    path.lineTo(r.right, r.bottom); path.close()
                    c.drawPath(path, fill(mix(color, rgb(0x0A1226), 0.15f + layer * 0.27f)))
                }
                for (i in 0..5) { val dy = r.top + frac(time * 1.6f + hash(i)) * th * 0.4f; val dx = r.left + tw * (0.1f + i * 0.16f)
                    c.drawLine(dx, dy, dx - tw * 0.03f, dy + th * 0.08f, line(tint(Color.WHITE, 170), tw * 0.022f)) }
                for (k in -2..2) c.drawCircle(x + k * tw * 0.19f, r.top + th * 0.06f + abs(k) * th * 0.02f, tw * (0.24f - abs(k) * 0.035f), fill(rgb(0x55679C)))
                if (frac(time * 1.3f + lane * 0.3f) < 0.3f) fork(c, x, r.top + th * 0.12f, x + sin(lane * 3f + floor(time * 1.3f)) * tw * 0.2f, r.top + th * 0.62f, (time * 12f).toInt() + lane, tw * 0.018f, 0, tw * 0.3f)
                for (k in 0..1) { val q = frac(time + k * 0.5f); box.set(x - tw * 0.4f * q, r.bottom - th * 0.12f - tw * 0.09f * q, x + tw * 0.4f * q, r.bottom - th * 0.12f + tw * 0.09f * q)
                    c.drawOval(box, line(tint(Color.WHITE, ((1f - q) * 180).toInt()), tw * 0.016f)) }
                c.restore()
                box.set(r); c.drawRoundRect(box, tw * 0.16f, tw * 0.16f, line(color, tw * 0.035f))
            }
            GameSkin.ORRERY -> {
                made = false
                val pr = tw * 0.23f; box.set(x - pr, y - pr, x + pr, y + pr)
                c.drawBitmap(globe(lane, time), null, box, fill(-1))
                c.drawCircle(x, y, pr, fill(-1).apply { shader = LinearGradient(x - pr, y - pr, x + pr, y + pr, intArrayOf(0, 0, 0xE0000008.toInt()), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP) })
                if (lane == 2) rings(c, x, y, pr * 0.8f, 0f)
                for (k in 0..1) { val a = time * (1.4f + k) + k * 3f + lane; val q = tw * (0.25f + k * 0.09f)
                    c.drawCircle(x + cos(a) * q, y + sin(a) * q, tw * (0.045f - k * 0.012f), fill(rgb(0xFFF1CF))) }
                for (i in 0..3) { val sx = r.left + tw * (0.2f + hash(i + lane) * 0.6f); val sy = r.top + th * (if (i < 2) 0.1f + i * 0.08f else 0.74f + (i - 2) * 0.1f)
                    val nx = r.left + tw * (0.2f + hash(i + lane + 1) * 0.6f); val ny = sy + th * 0.07f
                    c.drawLine(sx, sy, nx, ny, line(tint(Color.WHITE, 90), tw * 0.008f))
                    c.drawCircle(sx, sy, tw * 0.022f * (1f + 0.4f * sin(time * 4f + i)), fill(Color.WHITE)) }
            }
            GameSkin.CRANES -> {
                val cy = r.top + th * 0.34f
                crane(c, x, cy + sin(time * 4f + lane) * th * 0.015f, tw * 0.4f, sin(time * 7f + lane), mix(color, rgb(0x3A1C50), 0.2f))
                val sway = sin(time * 4f + lane) * tw * 0.07f; val end = r.bottom + th * 0.1f
                c.drawLine(x, r.bottom - th * 0.05f, x + sway, end, line(rgb(0xC8362B), tw * 0.025f))
                for (k in -3..3) c.drawLine(x + sway, end, x + sway * 1.5f + k * tw * 0.035f, end + th * 0.11f, line(color, tw * 0.018f))
                c.drawCircle(x + sway, end, tw * 0.05f, fill(rgb(0xD9B45A)))
            }
            GameSkin.FLAP -> {
                val f = frac(time * 0.5f + lane * 0.25f)
                val px = r.left + tw * (0.14f + f * 0.72f); val py = r.top + th * 0.68f - sin(f * PI.toFloat()) * th * 0.06f
                for (k in 0..8) { val q = k / 9f; if (q < f) c.drawCircle(r.left + tw * (0.14f + q * 0.72f), r.top + th * 0.68f - sin(q * PI.toFloat()) * th * 0.06f, tw * 0.014f, fill(color)) }
                plane(c, px, py, tw * 0.13f, cos(f * PI.toFloat()) * -20f, rgb(0x14151A))
                glow(c, r.right - tw * 0.14f, r.top + th * 0.13f, tw * 0.13f, Color.WHITE, if ((time * 2.5f + lane).toInt() % 2 == 0) 230 else 40)
            }
            else -> Unit
        }
        if (failing) { box.set(r); c.drawRoundRect(box, tw * 0.1f, tw * 0.1f, fill(if ((time * 8f).toInt() % 2 == 0) 0xCCFF3B5C.toInt() else 0x99B3122E.toInt())) }
        c.restore()
    }
}
