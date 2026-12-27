package com.auralis

import android.graphics.*
import android.util.LruCache
import kotlin.math.*

/** Lights a flat shape as a solid piece with a rounded edge, using the same light as the wooden tonearm. */
internal object Relief {
    val cache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private var wood: IntArray? = null
    private var woodW = 1
    private var woodH = 1

    /** [grain] null means smooth metal. */
    fun carve(mask: Bitmap, grain: Bitmap?, stain: Int, bevel: Float, texScale: Float, gloss: Float = 0.3f): Bitmap {
        val w = mask.width
        val h = mask.height
        val px = IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) }
        if (grain != null && wood == null) {
            woodW = grain.width; woodH = grain.height
            wood = IntArray(woodW * woodH).also { grain.getPixels(it, 0, woodW, 0, 0, woodW, woodH) }
        }
        val d = FloatArray(w * h) { if (px[it] ushr 24 > 110) 1e6f else 0f }
        fun at(x: Int, y: Int) = if (x < 0 || y < 0 || x >= w || y >= h) 0f else d[y * w + x]
        for (y in 0 until h) for (x in 0 until w) if (d[y * w + x] > 0f)
            d[y * w + x] = minOf(d[y * w + x], at(x - 1, y) + 1f, at(x, y - 1) + 1f, minOf(at(x - 1, y - 1), at(x + 1, y - 1)) + 1.414f)
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) if (d[y * w + x] > 0f)
            d[y * w + x] = minOf(d[y * w + x], at(x + 1, y) + 1f, at(x, y + 1) + 1f, minOf(at(x + 1, y + 1), at(x - 1, y + 1)) + 1.414f)
        // Height follows a quarter circle in from the edge, so the edge reads as turned, not chamfered.
        val z = FloatArray(w * h) { val t = 1f - min(d[it] / bevel, 1f); sqrt(1f - t * t) * bevel }
        fun height(x: Int, y: Int) = if (x < 0 || y < 0 || x >= w || y >= h) 0f else z[y * w + x]
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val a = px[i] ushr 24
            if (a == 0) continue
            val gx = (height(x + 1, y - 1) + 2 * height(x + 1, y) + height(x + 1, y + 1) - height(x - 1, y - 1) - 2 * height(x - 1, y) - height(x - 1, y + 1)) / 8f
            val gy = (height(x - 1, y + 1) + 2 * height(x, y + 1) + height(x + 1, y + 1) - height(x - 1, y - 1) - 2 * height(x, y - 1) - height(x + 1, y - 1)) / 8f
            val len = sqrt(gx * gx + gy * gy + 1f)
            val nx = -gx / len
            val ny = -gy / len
            val nz = 1f / len
            val light = 0.30f + 0.92f * max(0f, -0.55f * nx - 0.50f * ny + 0.67f * nz)
            val spec = max(0f, -0.30f * nx - 0.275f * ny + 0.913f * nz).pow(28) * gloss
            var r = (stain shr 16 and 255).toFloat()
            var g = (stain shr 8 and 255).toFloat()
            var b = (stain and 255).toFloat()
            val tex = wood
            if (grain != null && tex != null) {
                val u = (x * texScale).toInt() % (2 * woodW)
                val v = (y * texScale).toInt() % (2 * woodH)
                val c = tex[(if (v < woodH) v else 2 * woodH - 1 - v) * woodW + (if (u < woodW) u else 2 * woodW - 1 - u)]
                r *= (c shr 16 and 255) / 255f; g *= (c shr 8 and 255) / 255f; b *= (c and 255) / 255f
            }
            fun lit(v: Float, hi: Int) = (v * light + hi * spec).toInt().coerceIn(0, 255)
            out[i] = Color.argb(a, lit(r, 255), lit(g, 232), lit(b, 196))
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Puts a carved piece on the board: soft cast shadow, end-grain sides, then the lit face. */
    fun stand(c: Canvas, face: Bitmap, depth: Float, x: Float = 0f, y: Float = 0f) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.maskFilter = BlurMaskFilter(max(depth, 1f), BlurMaskFilter.Blur.NORMAL)
        val offset = IntArray(2)
        val shadow = face.extractAlpha(paint, offset)
        paint.maskFilter = null
        paint.color = 0xB0080300.toInt()
        c.drawBitmap(shadow, x + offset[0] + depth * 0.7f, y + offset[1] + depth * 1.5f, paint)
        paint.color = Color.BLACK
        paint.colorFilter = LightingColorFilter(0x6A5448, 0)
        for (i in depth.roundToInt() downTo 1) c.drawBitmap(face, x + i * 0.3f, y + i, paint)
        paint.colorFilter = null
        c.drawBitmap(face, x, y, paint)
    }
}
