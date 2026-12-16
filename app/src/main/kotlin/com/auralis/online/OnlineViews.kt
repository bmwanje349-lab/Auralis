package com.auralis

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Building blocks shared by the Music page and the artist page.

/** The listener's own copies of online songs, so a song they have plays in full. */
internal object OwnedSongs {
    private var from: LibraryData? = null
    private var byKey: Map<String, MusicTrack> = emptyMap()

    fun find(song: OnlineSong): MusicTrack? {
        val data = Library.data
        if (from !== data) {
            from = data
            byKey = data.tracks.associateBy { SongNames.key(it.title, it.artist) }
        }
        return byKey[SongNames.key(song.title, song.artist)]
    }
}

/** True for songs released in the last five weeks. */
internal fun isNewRelease(released: String): Boolean {
    if (released.isEmpty()) return false
    val since = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - 35L * 86_400_000L))
    return released >= since
}

private val releaseMonths = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "2026-11-19" as "19 Nov 2026" (the same in every language, so it can be checked against a store page), or just the year when only that is known. */
internal fun releaseDate(day: String): String {
    val month = day.takeIf { it.length >= 10 && it[4] == '-' && it[7] == '-' }?.substring(5, 7)?.toIntOrNull()
    val date = day.takeIf { it.length >= 10 }?.substring(8, 10)?.toIntOrNull()
    if (month == null || date == null || month !in 1..12) return day.take(4)
    return "$date ${releaseMonths[month - 1]} ${day.take(4)}"
}

internal fun MainActivity.openWeb(url: String) {
    if (url.isEmpty()) return
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { toast("No app can open that link") }
}

internal fun MainActivity.findOnYouTube(text: String) =
    openWeb("https://www.youtube.com/results?search_query=" + Urls.encode(text))

/** Tapping a song: the whole song when the listener has it, otherwise the preview. */
internal fun MainActivity.playOnline(song: OnlineSong) {
    val owned = OwnedSongs.find(song)
    if (owned != null) {
        preview.stop()
        play(listOf(owned), 0, false)
        openNowPlaying()
    } else if (song.previewUrl.isNotEmpty()) preview.toggle(song)
    else onlineMenu(song)
}

internal fun MainActivity.onlineMenu(song: OnlineSong, fromArtist: Boolean = false) {
    val items = ArrayList<MenuItem>()
    val owned = OwnedSongs.find(song)
    if (owned != null) items.add(MenuItem(R.drawable.ic_play, "Play from your library") { preview.stop(); play(listOf(owned), 0, false) })
    if (song.previewUrl.isNotEmpty()) items.add(MenuItem(R.drawable.ic_headphones,
        if (preview.isPlaying(song)) "Stop preview" else "Hear 30 second preview") { preview.toggle(song) })
    if (!fromArtist) items.add(MenuItem(R.drawable.ic_artist, "Go to artist") { openOnlineArtist(song.artistId, song.artist) })
    items.add(MenuItem(R.drawable.ic_search, "Find full song on YouTube") { findOnYouTube("${song.artist} ${song.title}") })
    if (song.storeUrl.isNotEmpty()) {
        items.add(MenuItem(R.drawable.ic_note, "Get it on Apple Music / iTunes") { openWeb(song.storeUrl) })
        items.add(MenuItem(R.drawable.ic_share, "Share") {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "${song.title} by ${song.artist}\n${song.storeUrl}")
            runCatching { startActivity(Intent.createChooser(send, "Share song")) }
        })
    }
    val art = ImageView(this).apply { roundCorners(12) }
    RemoteArt.bind(art, song.artUrl, song.album, dp(52))
    sheets.menu(song.title, song.artist, art, items)
}

/** A song from the internet: place in the list, cover, names, preview button and menu. */
internal class OnlineRow(private val app: MainActivity, val song: OnlineSong, rank: Int?, fromArtist: Boolean = false,
                         exactDate: Boolean = false) {
    private val owned = OwnedSongs.find(song) != null
    private val title: TextView = app.text(song.title, 15f, Theme.c.text, 600, 1)
    private val button = app.iconButton(R.drawable.ic_play, "Preview ${song.title}", Theme.c.accent, 40, 18, Theme.c.raised) {
        if (song.previewUrl.isEmpty()) app.onlineMenu(song, fromArtist) else app.preview.toggle(song)
    }
    /** Turns over the play button from the tap until the preview starts. */
    private val waiting = ProgressBar(app).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(Theme.c.accent)
        visibility = View.GONE
        isClickable = false
    }
    val view: LinearLayout = app.row {
        setPadding(dp(if (rank == null) 20 else 10), dp(8), dp(6), dp(8))
        minimumHeight = dp(70)
        if (rank != null) add(app.text("$rank", if (rank > 99) 12f else 15f, if (rank <= 3) Theme.c.accent else Theme.c.muted, 780, 1)
            .apply { gravity = Gravity.CENTER }, dp(34), WRAP, right = 6)
        val art = ImageView(app).apply { roundCorners(12) }
        RemoteArt.bind(art, song.artUrl, song.album, dp(52))
        add(art, dp(52), dp(52), right = 13)
        add(app.column {
            add(title)
            add(app.row {
                val tag = if (owned) "IN LIBRARY" else if (isNewRelease(song.released)) "NEW" else null
                if (tag != null) add(app.text(tag, 9.5f, Theme.c.accent, 780, 1).apply {
                    background = app.box(alpha(Theme.c.accent, 32), 6)
                    setPadding(dp(5), dp(2), dp(5), dp(2))
                }, WRAP, WRAP, right = 6)
                val year = if (!fromArtist) "" else if (exactDate) releaseDate(song.released) else song.released.take(4)
                val under = if (fromArtist) listOf(year, song.album).filter { it.isNotEmpty() }.joinToString(" · ") else song.artist
                add(app.text(under, 12.5f, Theme.c.muted, 400, 1), 0, WRAP, 1f)
            }, top = 5)
        }, 0, WRAP, 1f, right = 8)
        add(FrameLayout(app).apply {
            addView(button, FrameLayout.LayoutParams(app.dp(40), app.dp(40)))
            addView(waiting, FrameLayout.LayoutParams(app.dp(24), app.dp(24), Gravity.CENTER))
        }, dp(40), dp(40))
        add(app.iconButton(R.drawable.ic_more, "More options", Theme.c.muted, 40, 20) { app.onlineMenu(song, fromArtist) }, dp(40), dp(40))
        pressable(null, 0) { app.playOnline(song) }
        setOnLongClickListener { app.onlineMenu(song, fromArtist); true }
    }

    init { update() }

    fun update() {
        val on = app.preview.isPlaying(song)
        val starting = on && app.preview.loading
        waiting.visibility = if (starting) View.VISIBLE else View.GONE
        button.alpha = if (starting) 0f else 1f
        button.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
        button.contentDescription = if (on) "Stop preview" else "Preview ${song.title}"
        title.setTextColor(if (on) Theme.c.accent else Theme.c.text)
    }
}

/** A square cover with two lines under it, for sideways strips. */
internal fun MainActivity.onlineCard(artUrl: String, title: String, subtitle: String, widthDp: Int, round: Boolean = false,
                                     onClick: () -> Unit): LinearLayout = column {
    val art = SquareImage(context).apply { roundCorners(if (round) widthDp / 2 else 16) }
    RemoteArt.bind(art, artUrl, title, dp(widthDp))
    add(art, MATCH, WRAP)
    add(text(title, 13.5f, Theme.c.text, 600, 1).apply { if (round) gravity = Gravity.CENTER_HORIZONTAL }, top = 9)
    if (subtitle.isNotEmpty()) add(text(subtitle, 12f, Theme.c.muted, 400, 1)
        .apply { if (round) gravity = Gravity.CENTER_HORIZONTAL }, top = 4)
    setPadding(0, 0, 0, dp(4))
    pressable(null, 16, onClick)
    layoutParams = LinearLayout.LayoutParams(dp(widthDp), WRAP)
}

/** A large picture with words and buttons over its darkened lower half. */
internal fun MainActivity.heroCard(artUrl: String, seed: String, badge: String, title: String, subtitle: String,
                                   heightDp: Int, buttons: List<View>, onClick: () -> Unit): FrameLayout =
    FrameLayout(this).apply {
        roundCorners(26)
        val art = ImageView(context)
        RemoteArt.bind(art, artUrl, seed, dp(400))
        addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(240, 10, 6, 20), Color.argb(150, 10, 6, 20), Color.argb(0, 10, 6, 20)))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(column {
            setPadding(dp(18), 0, dp(18), dp(18))
            add(text(badge, 11f, Color.WHITE, 780, 1).apply {
                background = accentFill(10)
                setPadding(dp(10), dp(5), dp(10), dp(5))
            }, WRAP, WRAP)
            add(text(title, 25f, Color.WHITE, 780, 2), top = 10)
            add(text(subtitle, 14f, Color.argb(215, 255, 255, 255), 550, 1), top = 5)
            if (buttons.isNotEmpty()) add(row {
                buttons.forEachIndexed { i, b -> add(b, WRAP, dp(44), left = if (i == 0) 0 else 10) }
            }, top = 14)
        }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        setOnClickListener { onClick() }
        minimumHeight = dp(heightDp)
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(heightDp))
    }

/** A button that reads well on top of a picture. */
internal fun MainActivity.glassButton(label: String, iconRes: Int, filled: Boolean, onClick: () -> Unit): LinearLayout = row {
    gravity = Gravity.CENTER
    setPadding(dp(16), 0, dp(18), 0)
    add(icon(iconRes, Color.WHITE), dp(17), dp(17), right = 8)
    add(text(label, 13.5f, Color.WHITE, 700, 1), WRAP, WRAP)
    pressable(if (filled) accentFill(22) else box(Color.argb(70, 255, 255, 255), 22), 22, onClick)
}

/** The circle that turns while songs, an artist or a record are on their way. */
internal fun MainActivity.loadingCircle(): View = FrameLayout(this).apply {
    contentDescription = "Loading"
    addView(ProgressBar(context).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(Theme.c.accent)
    }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
}

/** Grey shapes shown while the internet answers. */
internal fun MainActivity.loadingShapes(hero: Boolean): LinearLayout = column {
    contentDescription = "Loading"
    if (hero) add(View(context).apply { background = box(Theme.c.raised, 26) }, MATCH, dp(280), left = 20, right = 20, top = 8, bottom = 12)
    repeat(6) {
        add(row {
            setPadding(dp(20), dp(9), dp(20), dp(9))
            add(View(context).apply { background = box(Theme.c.raised, 12) }, dp(52), dp(52), right = 13)
            add(column {
                add(View(context).apply { background = box(Theme.c.raised, 6) }, dp(170), dp(12))
                add(View(context).apply { background = box(Theme.c.raised, 6) }, dp(100), dp(10), top = 9)
            }, 0, WRAP, 1f)
        })
    }
    val pulse = android.animation.ObjectAnimator.ofFloat(this, "alpha", 1f, 0.45f).apply {
        duration = 700L
        repeatCount = android.animation.ValueAnimator.INFINITE
        repeatMode = android.animation.ValueAnimator.REVERSE
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = pulse.start()
        override fun onViewDetachedFromWindow(v: View) = pulse.cancel()
    })
}

/** The offline page: its curved arrow, and the button, turn the arrow while trying again. */
private fun MainActivity.offlineState(retry: () -> Unit): View {
    var arrow: View? = null
    val again = {
        arrow?.animate()?.rotationBy(360f)?.setDuration(700L)?.start()
        retry()
    }
    val state = emptyState(R.drawable.ic_refresh, "You're offline",
        "Turn on mobile data or Wi-Fi to see what is popular. Your own music still plays.", "Try again", again)
    arrow = state.getChildAt(0).apply {
        contentDescription = "Try again"
        setOnClickListener { again() }
    }
    return state
}

internal fun MainActivity.problemState(problem: OnlineProblem?, retry: () -> Unit): View = when (problem) {
    OnlineProblem.OFFLINE -> offlineState(retry)
    OnlineProblem.BUSY -> emptyState(R.drawable.ic_clock, "One moment",
        "The music service is busy. Wait a minute and try again.", "Try again", retry)
    else -> emptyState(R.drawable.ic_note, "Nothing to show",
        "This list is not available right now.", "Try again", retry)
}

internal fun MainActivity.onlineCredit(note: String = "Charts, covers and previews provided courtesy of iTunes."): TextView =
    text(note, 11.5f, Theme.c.muted).apply {
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(22), dp(24), dp(8))
    }

/** Shown above the mini player while a preview plays, on every page. */
internal class PreviewBar(private val app: MainActivity) {
    private val art = ImageView(app).apply { roundCorners(10) }
    private val title: TextView = app.text("", 13.5f, Theme.c.text, 700, 1)
    private val subtitle: TextView = app.text("", 11.5f, Theme.c.muted, 500, 1)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f
    private val line = object : View(app) {
        override fun onDraw(canvas: Canvas) {
            paint.color = alpha(Theme.c.text, 28)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.color = Theme.c.accent
            canvas.drawRect(0f, 0f, width * progress, height.toFloat(), paint)
        }
    }
    val view = app.column {
        visibility = View.GONE
        background = app.box(Theme.c.surface, 18, alpha(Theme.c.accent, 120))
        roundCorners(18)
        add(app.row {
            setPadding(dp(10), dp(8), dp(6), dp(8))
            add(art, dp(40), dp(40), right = 11)
            add(app.column {
                add(title)
                add(subtitle, top = 4)
            }, 0, WRAP, 1f, right = 8)
            add(app.text("Get song", 12f, Theme.c.accent, 700, 1).apply {
                setPadding(dp(10), dp(9), dp(10), dp(9))
                pressable(null, 14) { app.preview.song?.let { app.onlineMenu(it) } }
            }, WRAP, WRAP)
            add(app.iconButton(R.drawable.ic_close, "Stop preview", Theme.c.text, 40, 18) { app.preview.stop() }, dp(40), dp(40))
        })
        add(line, MATCH, dp(3))
    }

    fun update() {
        val song = app.preview.song
        view.visibility = if (song == null) View.GONE else View.VISIBLE
        if (song == null) return
        RemoteArt.bind(art, song.artUrl, song.album, app.dp(40))
        title.text = song.title
        subtitle.text = if (app.preview.loading) "Loading preview…" else "Preview courtesy of iTunes · ${song.artist}"
        tick()
    }

    fun tick() {
        if (view.visibility != View.VISIBLE) return
        progress = app.preview.progress()
        line.invalidate()
    }
}
