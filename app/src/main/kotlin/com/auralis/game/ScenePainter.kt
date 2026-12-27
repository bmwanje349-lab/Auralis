package com.auralis

import android.content.res.Resources
import android.graphics.*
import android.util.LruCache
import kotlin.math.*

/** The skins whose scenery and tiles are pre-rendered pictures (made by tools/theme-art) instead of shapes. */
internal val GameSkin.painted: Boolean
    get() = this >= GameSkin.AURORA && this <= GameSkin.CRYSTAL

/**
 * Shows a painted skin: the picture, plus a little motion that belongs to the place (stars, rain, embers, glints).
 * The motion stays small on purpose so the tiles are what the eye follows. Nothing is allocated per frame.
 */
internal class ScenePainter(private val res: Resources) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val box = RectF()
    private val glows = HashMap<Int, Bitmap>()

    private fun frac(v: Float) = v - floor(v)
    private fun hash(i: Int) = frac(sin(i * 127.1f) * 43758.547f)

    private fun paint(color: Int): Paint {
        p.shader = null; p.xfermode = null; p.style = Paint.Style.FILL; p.color = color
        return p
    }

    private fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    private fun glow(c: Canvas, color: Int, x: Float, y: Float, r: Float, a: Int) {
        val g = glows.getOrPut(color) {
            Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawCircle(48f, 48f, 48f, Paint().apply {
                    shader = RadialGradient(48f, 48f, 48f, intArrayOf(tint(color, 255), tint(color, 80), tint(color, 0)),
                        floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
                })
            }
        }
        paint(-1).alpha = a.coerceIn(0, 255)
        p.xfermode = add
        box.set(x - r, y - r, x + r, y + r)
        c.drawBitmap(g, null, box, p)
        p.xfermode = null
    }

    // The pictures are 1080 x 2160; points below are given in those units and follow the picture on any screen.
    private var scale = 1f
    private var left = 0f
    private var top = 0f
    private fun sx(x: Float) = left + x * scale
    private fun sy(y: Float) = top + y * scale

    fun backdrop(c: Canvas, s: GameSkin, w: Float, h: Float, time: Float, beat: Float) {
        val id = when (s) {
            GameSkin.AURORA -> R.drawable.scene_aurora
            GameSkin.NEON -> R.drawable.scene_neon
            GameSkin.LAVA -> R.drawable.scene_lava
            else -> R.drawable.scene_crystal
        }
        // Small windows (the theme page) use a half-size copy.
        val picture = picture(res, id, if (w <= 540f) 2 else 1)
        scale = max(w / 1080f, h / 2160f) * (1.004f + 0.004f * sin(time * 0.25f) + beat * 0.006f)
        left = (w - 1080f * scale) / 2f
        top = (h - 2160f * scale) / 2f
        c.save()
        c.clipRect(0f, 0f, w, h)
        box.set(left, top, left + 1080f * scale, top + 2160f * scale)
        c.drawBitmap(picture, null, box, paint(-1))
        when (s) {
            GameSkin.AURORA -> aurora(c, time, beat)
            GameSkin.NEON -> neon(c, time, beat)
            GameSkin.LAVA -> lava(c, time, beat)
            else -> crystal(c, time, beat)
        }
        c.restore()
    }

    private fun aurora(c: Canvas, time: Float, beat: Float) {
        // The northern lights breathe along their lower edge.
        for (i in 0..5) {
            val x = 90f + i * 180f + sin(time * 0.35f + i * 1.9f) * 70f
            val y = 690f - sin(i * 0.9f) * 130f + sin(time * 0.5f + i) * 40f
            glow(c, 0xFF2FE0A8.toInt(), sx(x), sy(y), 230f * scale, (30 + 26 * sin(time * 0.8f + i * 2.1f) + beat * 45f).toInt())
        }
        for (i in 0 until 24) {
            val a = sin(time * (1.2f + hash(i) * 2f) + i * 4f)
            if (a > 0f) c.drawCircle(sx(hash(i + 40) * 1080f), sy(hash(i + 80) * 1000f), (1.5f + hash(i) * 2f) * scale, paint(tint(Color.WHITE, (a * 220).toInt())))
        }
        val star = frac(time / 9f)
        if (star < 0.09f) {
            val f = star / 0.09f
            paint(tint(Color.WHITE, (sin(f * PI.toFloat()) * 210).toInt())).strokeWidth = 2.5f * scale
            c.drawLine(sx(900f - f * 520f), sy(180f + f * 240f), sx(980f - f * 520f), sy(143f + f * 240f), p)
        }
    }

    private fun neon(c: Canvas, time: Float, beat: Float) {
        val signs = floatArrayOf(115f, 950f, 258f, 1010f, 915f, 880f, 800f, 1090f)
        val colors = intArrayOf(0xFFFF2E97.toInt(), 0xFFFFC93C.toInt(), 0xFF9D5CFF.toInt(), 0xFF22E6FF.toInt())
        for (i in 0..3) {
            // Now and then a tube stutters.
            val on = sin(time * 13f + i * 2f) + sin(time * 1.7f + i * 9f) > -1.6f
            glow(c, colors[i], sx(signs[i * 2]), sy(signs[i * 2 + 1]), 150f * scale, if (on) (70 + beat * 80).toInt() else 10)
        }
        for (i in 0 until 70) {
            val z = 0.35f + hash(i) * 0.65f
            val y = frac(hash(i + 90) + time * 0.9f * z) * 2300f - 80f
            val x = hash(i + 180) * 1250f - y * 0.12f
            paint(tint(0xFFBFD8FF.toInt(), (85 * z).toInt())).strokeWidth = 2.4f * z * scale
            c.drawLine(sx(x), sy(y), sx(x - 9f * z), sy(y + 75f * z), p)
        }
    }

    private fun lava(c: Canvas, time: Float, beat: Float) {
        glow(c, 0xFFFF7A20.toInt(), sx(540f), sy(1045f), (270f + beat * 90f) * scale, (65 + 30 * sin(time * 2.3f) + beat * 90f).toInt())
        for (i in 0 until 55) {
            val f = frac(time * (0.06f + hash(i) * 0.09f) + hash(i + 7))
            val x = 540f + (hash(i + 20) - 0.5f) * (180f + 1000f * f) + sin(time * 1.4f + i) * 30f
            val y = 1050f - f * (650f + hash(i + 33) * 500f)
            val r = (2f + hash(i + 3) * 3.5f) * (1f - f * 0.6f) * scale
            glow(c, 0xFFFF8A20.toInt(), sx(x), sy(y), r * 4f, ((1f - f) * 190).toInt())
            c.drawCircle(sx(x), sy(y), r * 0.7f, paint(tint(0xFFFFD890.toInt(), ((1f - f) * 255).toInt())))
        }
    }

    private fun crystal(c: Canvas, time: Float, beat: Float) {
        val spots = floatArrayOf(160f, 1420f, 900f, 1360f, 90f, 800f, 990f, 640f, 190f, 1230f, 710f, 1070f, 250f, 110f, 1040f, 2000f, 190f, 1900f)
        for (i in 0 until spots.size / 2) {
            val x = sx(spots[i * 2])
            val y = sy(spots[i * 2 + 1])
            glow(c, if (i % 2 == 0) 0xFF35C8F0.toInt() else 0xFFB455F0.toInt(), x, y, 190f * scale,
                (30 + 30 * sin(time * 0.9f + i * 1.7f) + beat * 55f).toInt())
            val t = sin(time * 1.6f + i * 2.4f)
            if (t > 0.75f) {
                val r = (t - 0.75f) * 150f * scale
                paint(tint(Color.WHITE, ((t - 0.75f) * 900).toInt())).strokeWidth = 2f * scale
                c.drawLine(x - r, y, x + r, y, p)
                c.drawLine(x, y - r, x, y + r, p)
                glow(c, Color.WHITE, x, y, r * 0.6f, 200)
            }
        }
        for (i in 0 until 30) {
            val x = hash(i + 60) * 1080f + sin(time * 0.4f + i) * 30f
            val y = frac(hash(i + 61) - time * (0.006f + hash(i) * 0.012f)) * 1500f
            c.drawCircle(sx(x), sy(y), (1.5f + hash(i) * 2f) * scale, paint(tint(0xFFB8D8FF.toInt(), (60 + 90 * abs(sin(time + i))).toInt())))
        }
    }

    // Tiles: each picture holds a 240 x 372 tile with 48 of glow around it.
    fun tile(c: Canvas, s: GameSkin, r: RectF, lane: Int, near: Float, time: Float, failing: Boolean) {
        val ids = when (s) {
            GameSkin.AURORA -> AURORA_TILES
            GameSkin.NEON -> NEON_TILES
            GameSkin.LAVA -> LAVA_TILES
            else -> CRYSTAL_TILES
        }
        val color = s.lanes[lane]
        if (near > 0f) glow(c, color, r.centerX(), r.centerY(), r.height() * 0.75f, (near * 110).toInt())
        val padX = r.width() * 0.2f
        val padY = r.height() * (48f / 372f)
        box.set(r.left - padX, r.top - padY, r.right + padX, r.bottom + padY)
        c.drawBitmap(picture(res, ids[lane], 1), null, box, paint(-1))
        // One soft breath of light as the tile reaches the line.
        if (near > 0f) glow(c, Color.WHITE, r.centerX(), r.centerY(), r.width() * 0.55f, (near * near * 55).toInt())
        if (failing) c.drawRoundRect(r, r.width() * 0.13f, r.width() * 0.13f,
            paint(if ((time * 8f).toInt() % 2 == 0) 0xCCFF3B5C.toInt() else 0x99B3122E.toInt()))
    }

    internal companion object {
        val AURORA_TILES = intArrayOf(R.drawable.tile_aurora_0, R.drawable.tile_aurora_1, R.drawable.tile_aurora_2, R.drawable.tile_aurora_3)
        val NEON_TILES = intArrayOf(R.drawable.tile_neon_0, R.drawable.tile_neon_1, R.drawable.tile_neon_2, R.drawable.tile_neon_3)
        val LAVA_TILES = intArrayOf(R.drawable.tile_lava_0, R.drawable.tile_lava_1, R.drawable.tile_lava_2, R.drawable.tile_lava_3)
        val CRYSTAL_TILES = intArrayOf(R.drawable.tile_crystal_0, R.drawable.tile_crystal_1, R.drawable.tile_crystal_2, R.drawable.tile_crystal_3)

        // Shared by the game and every preview window, and bounded so pictures not on show are let go.
        private val cache = object : LruCache<Long, Bitmap>(32 * 1024 * 1024) {
            override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
        }

        fun picture(res: Resources, id: Int, sample: Int): Bitmap {
            val key = id.toLong() * 8 + sample
            return cache.get(key) ?: BitmapFactory.decodeResource(res, id, BitmapFactory.Options().apply {
                inSampleSize = sample
                inScaled = false
            }).also { cache.put(key, it) }
        }
    }
}
