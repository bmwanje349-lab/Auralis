package com.auralis

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** Reads a song's cover picture from the media library or the file itself. */
internal object CoverArt {
    /**
     * The song's own picture, in this order: the one inside its file, one found online for it, and the library's
     * picture for its album when the song truly has an album. A song without a cover of its own is left without
     * one (and looked up online) rather than given the cover of some other song in the same folder.
     */
    fun load(context: Context, uri: Uri, px: Int): Bitmap? {
        val albumCover = albumIsReal(context, uri)
        if (px > 800) {
            return embedded(context, uri, px) ?: downloaded(context, uri, px)
                ?: if (albumCover) thumbnail(context, uri, px) else null
        }
        return (if (albumCover) thumbnail(context, uri, px) else null)
            ?: embedded(context, uri, px) ?: downloaded(context, uri, px)
    }

    private fun albumIsReal(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DATA), null, null, null)?.use {
                if (!it.moveToFirst()) return@use false
                val folder = it.getString(1).orEmpty().substringBeforeLast('/', "").substringAfterLast('/')
                ArtRules.isRealAlbum(it.getString(0), folder)
            }
        }.getOrNull() ?: false
    }

    /** A cover found online for this song and kept on the phone. */
    private fun downloaded(context: Context, uri: Uri, px: Int): Bitmap? {
        val key = MetaEngine.keyFor(uri) ?: return null
        val file = ArtFiles.original(context, key)
        if (!file.isFile) return null
        return runCatching { decode(file.readBytes(), px) }.getOrNull()
    }

    private fun thumbnail(context: Context, uri: Uri, px: Int): Bitmap? {
        if (uri.scheme != "content") return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(uri, Size(px, px), null)
            else legacyAlbumArt(context, uri, px)
        }.getOrNull()
    }

    private fun legacyAlbumArt(context: Context, uri: Uri, px: Int): Bitmap? {
        val albumId = context.contentResolver.query(uri, arrayOf("album_id"), null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else null
        } ?: return null
        val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)
        val bytes = context.contentResolver.openInputStream(art)?.use { it.readBytes() } ?: return null
        return decode(bytes, px)
    }

    private fun embedded(context: Context, uri: Uri, px: Int): Bitmap? = runCatching {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            reader.embeddedPicture?.let { decode(it, px) }
        } finally {
            reader.release()
        }
    }.getOrNull()

    private fun decode(bytes: ByteArray, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** The most colourful tone in a cover, adjusted to work as a background tint; 0 if the cover is grey. */
    fun accentOf(bitmap: Bitmap): Int {
        val readable = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        val small = Bitmap.createScaledBitmap(readable, 24, 24, true)
        val pixels = IntArray(24 * 24)
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24)
        val weight = FloatArray(18)
        val sum = Array(18) { FloatArray(3) }
        val hsv = FloatArray(3)
        for (p in pixels) {
            Color.colorToHSV(p, hsv)
            val w = hsv[1] * hsv[1] * (1f - abs(hsv[2] - 0.62f)).coerceAtLeast(0f)
            if (w < 0.04f) continue
            val bin = (hsv[0] / 20f).toInt().coerceIn(0, 17)
            weight[bin] += w
            sum[bin][0] += Color.red(p) * w
            sum[bin][1] += Color.green(p) * w
            sum[bin][2] += Color.blue(p) * w
        }
        val best = weight.indices.maxByOrNull { weight[it] } ?: return 0
        if (weight[best] < 2.5f) return 0
        val color = Color.rgb((sum[best][0] / weight[best]).toInt(), (sum[best][1] / weight[best]).toInt(),
            (sum[best][2] / weight[best]).toInt())
        return asTint(color)
    }

    /** [color] kept strong enough, and neither too dark nor too pale, to wash a page with. */
    fun asTint(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.88f)
        return Color.HSVToColor(hsv)
    }
}

/**
 * Drawn when a song has no cover: a record in a printed company sleeve, as records without their own artwork were
 * sold. Flat inks only; the colours are chosen from [seed], so a song keeps its sleeve everywhere it is shown.
 */
internal class PlaceholderCover(private val seed: String) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private var fade = 255
    val label: Int get() = inks()[2]
    /** The colour this sleeve gives the screens around it, as a cover's own colour would. */
    val tone: Int get() {
        val ink = inks()
        val hsv = FloatArray(3)
        Color.colorToHSV(ink[0], hsv)
        // A cream sleeve is too pale to tint with; its printed stripes carry the colour.
        return CoverArt.asTint(if (hsv[1] < 0.3f) ink[1] else ink[0])
    }
    private fun inks() = INKS[(seed.hashCode() and 0x7FFFFFFF) % INKS.size]

    /** Cassette only: the reel turns while its song plays. */
    var spinning = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    private val next = Runnable { invalidateSelf() }

    private fun drawReel(canvas: Canvas) {
        val s = minOf(bounds.width(), bounds.height()).toFloat()
        val left = bounds.left + (bounds.width() - s) / 2f
        val top = bounds.top + (bounds.height() - s) / 2f
        val layer = if (fade < 255) canvas.saveLayerAlpha(bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat(), fade) else -1
        paint.style = Paint.Style.FILL
        paint.color = blend(0xFF8A8D94.toInt(), inks()[0], 0.45f)
        canvas.drawRect(bounds, paint)
        box.set(left, top, left + s, top + s)
        val turn = if (spinning) (SystemClock.uptimeMillis() % 3000L) * 0.12f else 0f
        TapeReel.draw(canvas, paint, box, turn, 1f, inks()[0])
        if (layer >= 0) canvas.restoreToCount(layer)
        unscheduleSelf(next)
        if (spinning && isVisible) scheduleSelf(next, SystemClock.uptimeMillis() + 32L)
    }

    /** The song's colour, for the reel's plate. */
    val plate: Int get() = inks()[0]

    override fun draw(canvas: Canvas) {
        if (TapeReel.active) {
            if (!bounds.isEmpty) drawReel(canvas)
            return
        }
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val ink = inks()
        val sleeve = ink[0]
        val s = minOf(w, h)
        val left = bounds.left + (w - s) / 2f
        val top = bounds.top + (h - s) / 2f
        val cx = left + s * 0.5f
        val cy = top + s * 0.41f
        val r = s * 0.31f
        // Faded as one picture, so the layers never show through each other while a cover replaces it.
        val layer = if (fade < 255) canvas.saveLayerAlpha(bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat(), fade) else -1

        paint.style = Paint.Style.FILL
        paint.color = sleeve
        canvas.drawRect(bounds, paint)
        paint.color = ink[1]
        for ((y, height) in STRIPES) {
            canvas.drawRect(bounds.left.toFloat(), top + s * y, bounds.right.toFloat(), top + s * (y + height), paint)
        }

        // The hole cut in the sleeve, its edge, and the record seen through it.
        paint.color = Color.rgb(Color.red(sleeve) * 18 / 25, Color.green(sleeve) * 18 / 25, Color.blue(sleeve) * 18 / 25)
        canvas.drawCircle(cx, cy, r + s * 0.012f, paint)
        paint.color = VINYL
        canvas.drawCircle(cx, cy, r, paint)

        // Grooves. Small pictures get fewer, so they do not turn to grey mush.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, s * 0.0016f)
        val step = r * (if (s >= 400f) 0.028f else 0.09f)
        var groove = r * 0.955f
        var i = 0
        while (groove > r * 0.47f) {
            paint.color = if (i % 4 == 0) GROOVE_LIGHT else GROOVE
            canvas.drawCircle(cx, cy, groove, paint)
            groove -= step
            i++
        }

        // Light caught across the record.
        paint.style = Paint.Style.FILL
        val shine = r * 0.955f
        box.set(cx - shine, cy - shine, cx + shine, cy + shine)
        for (angle in SHINE_ANGLES) for ((spread, strength) in SHINE) {
            paint.color = Color.argb(strength, 255, 245, 225)
            canvas.drawArc(box, angle - spread, spread * 2f, true, paint)
        }

        val disc = r * 0.43f
        paint.color = ink[2]
        canvas.drawCircle(cx, cy, disc, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.003f
        paint.color = CREAM
        canvas.drawCircle(cx, cy, disc * 0.9f, paint)

        // Two printed lines where the title would be.
        paint.style = Paint.Style.FILL
        for ((y, halfWidth) in LINES) {
            box.set(cx - disc * halfWidth, cy + disc * y - s * 0.0035f, cx + disc * halfWidth, cy + disc * y + s * 0.0035f)
            canvas.drawRoundRect(box, s * 0.0035f, s * 0.0035f, paint)
        }
        paint.color = sleeve
        canvas.drawCircle(cx, cy, s * 0.013f, paint)

        if (layer >= 0) canvas.restoreToCount(layer)
    }

    override fun setAlpha(alpha: Int) { fade = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        /** The sleeve as a picture, for places that take no drawable: the notification, lock screen and widget. */
        fun bitmap(seed: String, px: Int): Bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
            PlaceholderCover(seed).apply { setBounds(0, 0, px, px) }.draw(Canvas(it))
        }

        /** Sleeve, stripes, record label. */
        private val INKS = arrayOf(
            intArrayOf(0xFFC44832.toInt(), 0xFFF0E2C8.toInt(), 0xFFE2A63A.toInt()),
            intArrayOf(0xFF235256.toInt(), 0xFFE8D6B2.toInt(), 0xFFD05C3E.toInt()),
            intArrayOf(0xFFD69C34.toInt(), 0xFF342620.toInt(), 0xFFB23E2C.toInt()),
            intArrayOf(0xFF283456.toInt(), 0xFFE2CDAA.toInt(), 0xFFC44E3A.toInt()),
            intArrayOf(0xFFDED0B6.toInt(), 0xFFB2422E.toInt(), 0xFF265658.toInt()),
            intArrayOf(0xFF5C6840.toInt(), 0xFFEADCBC.toInt(), 0xFFD88E36.toInt()))
        private val VINYL = 0xFF141312.toInt()
        private val GROOVE = 0xFF2E2B28.toInt()
        private val GROOVE_LIGHT = 0xFF3A3632.toInt()
        private val CREAM = 0xFFF0E6D0.toInt()
        private val STRIPES = arrayOf(0.765f to 0.045f, 0.835f to 0.026f, 0.882f to 0.012f)
        private val SHINE_ANGLES = floatArrayOf(-58f, 122f)
        private val SHINE = arrayOf(20f to 10, 12f to 12, 5f to 14)
        private val LINES = arrayOf(0.45f to 0.42f, 0.64f to 0.28f)
    }
}

internal fun View.roundCorners(radiusDp: Int) {
    val r = dp(radiusDp).toFloat()
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, minOf(r, view.width / 2f, view.height / 2f))
    }
    clipToOutline = true
}

/** An image that is always square, sized by its width. */
internal class SquareImage(context: Context) : ImageView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        val w = measuredWidth
        setMeasuredDimension(w, w)
    }
}

/**
 * Small copies of covers in the app's cache folder, so that after the system has closed the app they come back at
 * once instead of being dug out of the music files again. Android may empty the folder when space runs low.
 */
private object ThumbStore {
    private val SIZES = intArrayOf(160, 384, 640)
    @Volatile private var folder: java.io.File? = null

    private fun dir(context: Context) =
        folder ?: java.io.File(context.cacheDir, "thumbs").also { it.mkdirs(); folder = it }

    fun prepare(context: Context) {
        dir(context.applicationContext)
    }

    private fun name(uri: Uri, size: Int): String {
        val digest = java.security.MessageDigest.getInstance("MD5").digest(uri.toString().toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + "_" + size
    }

    fun read(context: Context, uri: Uri, size: Int): Bitmap? = runCatching {
        val file = java.io.File(dir(context), name(uri, size))
        if (!file.isFile) null else BitmapFactory.decodeFile(file.path)
    }.getOrNull()

    /** A song found to have no picture is noted, so its file is not dug through again on every start. */
    private const val NONE = 0
    private const val NONE_FOR_MS = 3L * 24L * 3600L * 1000L

    fun knownNone(context: Context, uri: Uri): Boolean = runCatching {
        val file = java.io.File(dir(context), name(uri, NONE))
        file.isFile && System.currentTimeMillis() - file.lastModified() < NONE_FOR_MS
    }.getOrDefault(false)

    fun writeNone(context: Context, uri: Uri) {
        runCatching { java.io.File(dir(context), name(uri, NONE)).writeBytes(ByteArray(0)) }
    }

    fun write(context: Context, uri: Uri, size: Int, bitmap: Bitmap) {
        runCatching {
            val target = java.io.File(dir(context), name(uri, size))
            // Written aside and then renamed, so a half written file is never read.
            val part = java.io.File.createTempFile("part", null, dir(context))
            val kind = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            part.outputStream().use { bitmap.compress(kind, 90, it) }
            if (!part.renameTo(target)) part.delete()
        }
    }

    fun remove(uri: Uri) {
        val dir = folder ?: return
        for (size in SIZES) java.io.File(dir, name(uri, size)).delete()
        java.io.File(dir, name(uri, NONE)).delete()
    }

    fun clear() {
        folder?.listFiles()?.forEach { it.delete() }
    }
}

/** Loads covers in the background and keeps recent ones in memory. */
internal object Artwork {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 5).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024 + 1
    }
    private val missing = HashSet<String>()
    /** Pictures an artist's songs were tried for without asking online, so asking for the artist's picture never blocks a song's own online lookup. */
    private val groupMissing = HashSet<String>()
    /** How many of an artist's own songs are tried, one after another, when looking for a picture. */
    private const val GROUP_TRIES = 24
    /** How many of a playlist's songs are tried, in order, when looking for its picture. */
    private const val PLAYLIST_TRIES = 60
    /** Pictures up to this size are also kept on the phone. */
    private const val KEPT_MAX = 640
    /** Kept pictures up to this size are read straight away rather than in the background. */
    private const val NOW_MAX = 160
    /**
     * The row that has just scrolled into view is served first, and covers of rows that were scrolled past while
     * they waited are skipped, so a fling never queues up behind pictures nobody sees.
     */
    private fun pool(threads: Int, label: String) = java.util.concurrent.ThreadPoolExecutor(
        threads, threads, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        object : java.util.concurrent.LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable): Boolean = offerFirst(e)
        }) { r ->
            // Just below the screen's own thread. Android's "background" priority is not used: it holds a
            // thread to a small slice of the processor, which made covers arrive one by one.
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT +
                    android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
                r.run()
            }, label).apply { isDaemon = true }
        }
    /** Pictures already kept on the phone, so they never wait behind one being dug out of a music file. */
    private val quick = pool(2, "Auralis-art-kept")
    /** Pictures that have to be read from the music files or the media library. */
    private val executor = pool(3, "Auralis-art")
    private val main = Handler(Looper.getMainLooper())

    /** What a view was last asked to show. It lives on the view itself, so nothing here keeps a screen alive. */
    private class Request(
        val key: String, val uri: Uri?, val seed: String, val px: Int, val onLoaded: ((Bitmap?) -> Unit)?
    )

    /** Views that showed a placeholder for want of a cover, so a cover found online can be put in them. Main thread only. */
    private val waiting = ArrayList<java.lang.ref.WeakReference<ImageView>>()

    private fun keyOf(view: ImageView): String? = (view.tag as? Request)?.key

    // Sizes follow what the screens draw: list rows 160, grid cards 384, detail headers 640, the full player 1080.
    // A bucket that is too big makes every picture slow to read and fills the cache after a few rows.
    private fun bucket(px: Int) = when { px <= 200 -> 160; px <= 460 -> 384; px <= 720 -> 640; else -> 1080 }

    /** Shows the cover of [uri] in [view]; [seed] picks the placeholder colours. */
    fun bind(view: ImageView, uri: Uri?, seed: String, px: Int, onLoaded: ((Bitmap?) -> Unit)? = null) =
        bindInternal(view, uri, seed, px, true, onLoaded)

    private fun isMissing(key: String, lookOnline: Boolean): Boolean =
        synchronized(missing) { key in missing || (!lookOnline && key in groupMissing) }

    private fun bindInternal(view: ImageView, uri: Uri?, seed: String, px: Int, lookOnline: Boolean, onLoaded: ((Bitmap?) -> Unit)?) {
        val size = bucket(px)
        val key = "$uri@$size"
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        if (keyOf(view) == key && view.drawable != null && onLoaded == null) return
        view.tag = Request(key, uri, seed, px, onLoaded)
        val cached = if (uri == null) null else cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            onLoaded?.invoke(cached)
            return
        }
        // A song row's small picture kept from before is read on the spot (a few kilobytes), so a list that comes
        // back, even after the system closed the app, shows its covers at once with nothing loading in.
        if (uri != null && size <= NOW_MAX) ThumbStore.read(view.context, uri, size)?.let {
            cache.put(key, it)
            view.setImageBitmap(it)
            onLoaded?.invoke(it)
            return
        }
        view.setImageDrawable(PlaceholderCover(seed))
        if (uri != null) {
            waiting.removeAll { it.get() == null }
            if (waiting.none { it.get() === view }) waiting.add(java.lang.ref.WeakReference(view))
        }
        if (uri == null || isMissing(key, lookOnline)) {
            onLoaded?.invoke(null)
            return
        }
        val context = view.context.applicationContext
        fun deliver(bitmap: Bitmap?, kept: Boolean) {
            if (bitmap != null) {
                // Sent to the graphics chip ahead of time, so the first frame that shows it does not stall.
                bitmap.prepareToDraw()
                cache.put(key, bitmap)
            } else {
                synchronized(missing) { if (lookOnline) missing.add(key) else groupMissing.add(key) }
                // Nothing of its own: ask the online catalogues once. The cover arrives through arrived().
                if (lookOnline) MetaEngine.requestArt(context, uri)
            }
            main.post {
                if (keyOf(view) == key) {
                    // One kept from before is quick to read: it goes straight in, with nothing to see loading.
                    if (bitmap != null) {
                        if (kept) view.setImageBitmap(bitmap) else fadeIn(view, bitmap, seed)
                    }
                    onLoaded?.invoke(bitmap)
                }
            }
        }
        quick.execute {
            // Skip work for list rows that have already scrolled on to another song.
            if (keyOf(view) != key) return@execute
            val kept = if (size <= KEPT_MAX) ThumbStore.read(context, uri, size) else null
            if (kept != null) deliver(kept, true)
            else if (ThumbStore.knownNone(context, uri)) deliver(null, false)
            else executor.execute slow@{
                if (keyOf(view) != key) return@slow
                val bitmap = CoverArt.load(context, uri, size)?.let { fit(it, size) }
                if (bitmap == null) ThumbStore.writeNone(context, uri)
                else if (size <= KEPT_MAX) ThumbStore.write(context, uri, size, bitmap)
                deliver(bitmap, false)
            }
        }
    }

    /** The system may answer with a far bigger picture than asked for; that would push others out of memory. */
    private fun fit(bitmap: Bitmap, px: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= px * 5 / 4) return bitmap
        return Bitmap.createScaledBitmap(bitmap, max(1, bitmap.width * px / longest),
            max(1, bitmap.height * px / longest), true)
    }

    /**
     * Shows a picture for an artist: the first of the artist's own [songs] that has a picture of its own (inside
     * the file, found online for it, or its real album's). Only these songs are looked at, never a song of another
     * artist. The first song of each album is tried first, then the rest. When none has a picture yet, the first
     * song is shown (and looked up online), as before.
     */
    fun bindGroup(view: ImageView, songs: List<MusicTrack>, seed: String, px: Int) {
        val first = songs.firstOrNull()
        if (first == null) {
            bind(view, null, seed, px)
            return
        }
        val size = bucket(px)
        val sleeve = first.uri.toString()
        val tries = candidates(songs)
        val known = tries.firstOrNull { cache.get("${it.uri}@$size") != null }
        if (known != null) {
            bind(view, known.uri, sleeve, px)
            return
        }
        // Songs already known to have no picture are not tried again.
        tryNext(view, tries.filterNot { isMissing("${it.uri}@$size", false) }, 0, first, sleeve, px)
    }

    /**
     * A playlist's picture: the picture of the first song, in the order they were put in, that has one of its own.
     * Once found it is kept for the playlist, so it stays when songs are moved or taken out. While no song of the
     * playlist has a picture, the first song is shown (and looked up online) and the search runs again next time.
     */
    fun bindPlaylist(view: ImageView, store: PlaylistStore, name: String, songs: List<MusicTrack>, px: Int) {
        val kept = store.cover(name)
        if (kept != null) {
            bindInternal(view, Uri.parse(kept), songs.firstOrNull()?.uri?.toString() ?: name, px, false) { bitmap ->
                // The kept song's picture is gone (the song was deleted from the phone): choose again.
                if (bitmap == null) {
                    store.setCover(name, null)
                    pickPlaylist(view, store, name, songs, px)
                }
            }
            return
        }
        pickPlaylist(view, store, name, songs, px)
    }

    private fun pickPlaylist(view: ImageView, store: PlaylistStore, name: String, songs: List<MusicTrack>, px: Int) {
        val first = songs.firstOrNull()
        if (first == null) {
            bind(view, null, name, px)
            return
        }
        val size = bucket(px)
        // Songs already known to have no picture are not tried again.
        val tries = songs.take(PLAYLIST_TRIES).filterNot { isMissing("${it.uri}@$size", false) }
        tryPlaylist(view, store, name, tries, 0, first, px)
    }

    private fun tryPlaylist(view: ImageView, store: PlaylistStore, name: String, tries: List<MusicTrack>, i: Int,
                            first: MusicTrack, px: Int) {
        if (i >= tries.size) {
            view.tag = null
            bind(view, first.uri, first.uri.toString(), px)
            return
        }
        bindInternal(view, tries[i].uri, first.uri.toString(), px, false) { bitmap ->
            if (bitmap == null) tryPlaylist(view, store, name, tries, i + 1, first, px)
            else store.setCover(name, tries[i].uri.toString())
        }
    }

    private fun candidates(songs: List<MusicTrack>): List<MusicTrack> {
        val firstOfAlbum = songs.distinctBy { "${it.albumId}|${it.album}" }
        val taken = firstOfAlbum.map { it.id }.toHashSet()
        return (firstOfAlbum + songs.filter { it.id !in taken }).take(GROUP_TRIES)
    }

    private fun tryNext(view: ImageView, tries: List<MusicTrack>, i: Int, first: MusicTrack, seed: String, px: Int) {
        if (i >= tries.size) {
            // None has a picture yet: the first song asks the online catalogues and its cover arrives through arrived().
            view.tag = null
            bind(view, first.uri, seed, px)
            return
        }
        bindInternal(view, tries[i].uri, seed, px, false) { bitmap ->
            if (bitmap == null) tryNext(view, tries, i + 1, first, seed, px)
        }
    }

    /** A cover that was not ready when the row appeared melts in over its placeholder instead of popping in. */
    private fun fadeIn(view: ImageView, bitmap: Bitmap, seed: String) {
        val from = view.drawable ?: PlaceholderCover(seed)
        val fade = TransitionDrawable(arrayOf(from, BitmapDrawable(view.resources, bitmap)))
        fade.isCrossFadeEnabled = true
        view.setImageDrawable(fade)
        fade.startTransition(150)
        // Once it has settled the plain picture takes over, so rows that scroll by carry no extra layer.
        main.postDelayed({ if (view.drawable === fade) view.setImageBitmap(bitmap) }, 180L)
    }

    /** Says where the kept pictures are, so they can be thrown out before any has been read. */
    fun prepare(context: Context) = ThumbStore.prepare(context)

    /** A cover was found online for [uri]: forget that it had none and show it wherever it is waiting. Main thread. */
    fun arrived(uri: Uri) {
        val prefix = "$uri@"
        synchronized(missing) {
            missing.removeAll { it.startsWith(prefix) }
            groupMissing.removeAll { it.startsWith(prefix) }
        }
        ThumbStore.remove(uri)
        for (k in cache.snapshot().keys) if (k.startsWith(prefix)) cache.remove(k)
        val views = waiting.mapNotNull { it.get() }
        waiting.removeAll { it.get() == null }
        for (view in views) {
            val request = view.tag as? Request ?: continue
            if (request.uri != uri) continue
            view.tag = null
            bind(view, request.uri, request.seed, request.px, request.onLoaded)
        }
    }

    fun forget() {
        synchronized(missing) { missing.clear(); groupMissing.clear() }
        cache.evictAll()
        ThumbStore.clear()
    }
}

internal fun Context.cover(track: MusicTrack?, sizeDp: Int, radiusDp: Int = 10): ImageView = ImageView(this).apply {
    roundCorners(radiusDp)
    Artwork.bind(this, track?.uri, track?.uri?.toString() ?: "Auralis", dp(sizeDp))
}

/** A playlist's picture, kept from the first of its songs that has one. */
internal fun Context.playlistCover(store: PlaylistStore, name: String, songs: List<MusicTrack>, sizeDp: Int,
                                   radiusDp: Int = 10): ImageView = ImageView(this).apply {
    roundCorners(radiusDp)
    Artwork.bindPlaylist(this, store, name, songs, dp(sizeDp))
}

/** An artist's picture, taken only from the artist's own songs. */
internal fun Context.groupCover(songs: List<MusicTrack>, seed: String, sizeDp: Int, radiusDp: Int = 10): ImageView = ImageView(this).apply {
    roundCorners(radiusDp)
    Artwork.bindGroup(this, songs, seed, dp(sizeDp))
}

/** Rounded rectangle path helper shared by custom views. */
internal fun roundPath(rect: RectF, radius: Float): Path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
