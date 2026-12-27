package com.auralis

import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

/** The small player above the tabs. Tap or swipe up to open it; swipe left for the next song, right for the one before. */
internal class MiniPlayer(private val app: MainActivity) {
    val view = FrameLayout(app)
    private val art = ImageView(app).apply { roundCorners(14) }
    private val title: TextView = app.text("", 14f, Theme.c.text, 700, 1)
    private val artist: TextView = app.text("", 12f, Theme.c.muted, 500, 1)
    private val play = app.iconButton(R.drawable.ic_play, "Play", Theme.c.text, 46, 24) { app.togglePlayback() }
    private val next = app.iconButton(R.drawable.ic_next, "Next", Theme.c.text, 46, 22) { app.service?.skipToNext() }
    // The small x in the upper right corner: closes the player (music stops, the mini player goes away).
    // The cross only fills about half of its drawing box, so a 20 dp box shows a cross of about 10 dp.
    // Red, the same soft red the menus use for Delete.
    private val close = app.iconButton(R.drawable.ic_close, "Close the player", 0xFFFF6B6B.toInt(), 26, 20) {
        app.service?.dismissPlayer()
    }
    private var shownUri: Uri? = null
    private var tint = Theme.c.accent
    private var progress = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = object : View(app) {
        override fun onDraw(canvas: Canvas) {
            paint.color = alpha(Theme.c.text, 28)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
            paint.color = if (Theme.c.light) blend(tint, 0xFF000000.toInt(), 0.14f) else tint
            canvas.drawRoundRect(0f, 0f, width * progress, height.toFloat(), height / 2f, height / 2f, paint)
        }
    }

    init {
        view.visibility = View.GONE
        view.elevation = app.dpf(8f)
        val row = app.row {
            setPadding(dp(10), dp(9), dp(10), dp(9))
            add(art, dp(48), dp(48), right = 12)
            add(app.column {
                add(title)
                add(artist, top = 5)
            }, 0, WRAP, 1f, right = 4)
            add(play, dp(46), dp(46))
            add(next, dp(46), dp(46))
        }
        view.addView(row, FrameLayout.LayoutParams(MATCH, WRAP))
        view.addView(close, FrameLayout.LayoutParams(app.dp(26), app.dp(26), Gravity.TOP or Gravity.END).apply {
            topMargin = app.dp(1)
            rightMargin = app.dp(1)
        })
        view.addView(line, FrameLayout.LayoutParams(MATCH, app.dp(3), Gravity.BOTTOM).apply {
            leftMargin = app.dp(16)
            rightMargin = app.dp(16)
        })
        view.contentDescription = "Open the player"
        view.isClickable = true
        view.setOnClickListener { app.openNowPlaying() }
        gestures()
        background()
    }

    private fun background() {
        view.background = if (Theme.aurum) app.box(Theme.c.raised, 22) else app.box(blend(Theme.c.surface, tint, if (Theme.c.light) 0.15f else 0.24f), 22,
            alpha(tint, 50))
    }

    private fun gestures() {
        var x = 0f
        var y = 0f
        var moved = false
        view.setOnTouchListener { v, e ->
            val dx = e.rawX - x
            val dy = e.rawY - y
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = e.rawX; y = e.rawY; moved = false
                    v.animate().cancel()
                    v.alpha = 1f
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > app.dp(10) || abs(dy) > app.dp(10)) moved = true
                    if (abs(dx) > abs(dy)) v.translationX = dx
                }
                MotionEvent.ACTION_UP -> {
                    val sideways = abs(dx) > abs(dy)
                    // A short quick flick counts as much as a long drag.
                    val flick = e.eventTime - e.downTime < 250L && abs(dx) > app.dp(36)
                    if (moved && sideways && (flick || abs(dx) > v.width * 0.22f)) {
                        change(forward = dx < 0)
                    } else {
                        settle()
                        if (!moved) v.performClick()
                        else if (!sideways && dy < -app.dp(28)) app.openNowPlaying()
                    }
                }
                MotionEvent.ACTION_CANCEL -> settle()
            }
            true
        }
    }

    private fun settle() {
        view.animate().translationX(0f).alpha(1f).setDuration(160).setInterpolator(DecelerateInterpolator()).start()
    }

    /** Right to left plays the next song in the queue, left to right the one before. */
    private fun change(forward: Boolean) {
        app.service?.swipeToSong(forward)
        update()
        // The new song follows the finger in: the next one from the right, the one before from the left.
        view.translationX = view.width * (if (forward) 0.35f else -0.35f)
        view.alpha = 0.35f
        settle()
    }

    private var suppressed = false

    /** Hidden while the keyboard is up. */
    fun suppress(value: Boolean) {
        if (suppressed != value) {
            suppressed = value
            update()
        }
    }

    fun update() {
        val service = app.service
        val entry = service?.headingEntry()
        if (suppressed || service == null || entry == null) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        if (entry.uri != shownUri) {
            shownUri = entry.uri
            title.text = entry.title
            artist.text = entry.artist
            Artwork.bind(art, entry.uri, entry.uri.toString(), app.dp(48)) { bitmap ->
                if (shownUri == entry.uri) {
                    val found = if (bitmap != null) CoverArt.accentOf(bitmap)
                        else PlaceholderCover(entry.uri.toString()).tone
                    tint = if (found != 0) found else Theme.c.accent
                    background()
                    line.invalidate()
                }
            }
        }
        val playing = service.isPlaying()
        play.glyph(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        play.contentDescription = if (playing) "Pause" else "Play"
        (art.drawable as? PlaceholderCover)?.spinning = playing
        tick()
    }

    fun tick() {
        val service = app.service ?: return
        if (view.visibility != View.VISIBLE) return
        val total = service.playbackDurationMs()
        // A song still being blended in has not got a position of its own yet.
        val settled = service.headingEntry()?.uri == service.currentEntry()?.uri
        val next = if (settled && total > 0L) (service.playbackPositionMs().toFloat() / total).coerceIn(0f, 1f) else 0f
        if (next != progress) {
            progress = next
            line.invalidate()
        }
    }
}
