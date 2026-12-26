package com.auralis

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/** Keeps its single child square and as large as the space allows. */
private class SquareHolder(context: Context) : FrameLayout(context) {
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = MeasureSpec.getSize(h)
        setMeasuredDimension(width, height)
        val side = min(width - dp(48), height - dp(16)).coerceAtLeast(0)
        val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(spec, spec)
    }
}

/** The full-screen player. */
internal class NowPlaying(private val app: MainActivity) {
    val view = FrameLayout(app)
    var isOpen = false
        private set
    private var built = false
    private var shownUri: Uri? = null
    private var tint = 0
    private var lyricsOpen = false
    private var lyrics: Lyrics? = null
    private var lyricsStatus = OnlineStatus.NOT_USED
    private var lyricLines = ArrayList<TextView>()
    private var activeLine = -1
    private var scrolledAt = 0L
    private var shownBrowsing = false

    private lateinit var column: LinearLayout
    private lateinit var source: TextView
    private lateinit var art: ImageView
    private lateinit var artHolder: SquareHolder
    private lateinit var lyricsBox: ScrollView
    private lateinit var lyricsColumn: LinearLayout
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var heart: ImageView
    private lateinit var gameChip: TextView
    private lateinit var spectrum: SpectrumView
    private lateinit var seek: WaveSeekBar
    private lateinit var position: TextView
    private lateinit var duration: TextView
    private lateinit var shuffle: ImageView
    private lateinit var play: ImageView
    private lateinit var repeat: ImageView
    private lateinit var repeatBadge: TextView
    private lateinit var timerLabel: TextView
    private lateinit var timerButton: ImageView
    private lateinit var speedButton: TextView
    private lateinit var volumeButton: TextView
    private var soundBlink: Blink? = null

    // Double tap on the cover to jump 10 seconds; every further tap on that side adds 10 more.
    private lateinit var seekBadge: TextView
    private var tappedAt = 0L
    private var tappedForward = false
    private var jumpUntil = 0L
    private var jumped = 0
    private val hideBadge = Runnable {
        seekBadge.animate().alpha(0f).setDuration(180).withEndAction { seekBadge.visibility = View.GONE }.start()
    }

    private var topInset = 0
    private var bottomInset = 0

    init {
        view.visibility = View.GONE
        view.isClickable = true
    }

    fun insets(top: Int, bottom: Int) {
        topInset = top
        bottomInset = bottom
        if (built) column.setPadding(0, top, 0, bottom + app.dp(6))
    }

    fun open() {
        if (app.service?.currentEntry() == null) return
        if (!built) build()
        if (isOpen) return
        // The player always opens on the cover, not on the lyrics page it was left on.
        if (lyricsOpen) showLyrics(false)
        isOpen = true
        view.animate().cancel()
        view.visibility = View.VISIBLE
        view.translationY = app.resources.displayMetrics.heightPixels.toFloat()
        view.animate().translationY(0f).setDuration(300).setInterpolator(DecelerateInterpolator(2f)).start()
        update()
        tick()
        startVisuals()
        applySoundHint()
    }

    /**
     * The sound button blinks light green until it has been tapped or the stereo widener has been touched, and then
     * rests in the same colour as the buttons beside it.
     */
    private fun applySoundHint() {
        if (SoundHints.buttonBlinks(app.prefs.soundButtonTapped, app.prefs.wideHintDone)) soundBlink?.start()
        else soundBlink?.stop()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        stopVisuals()
        soundBlink?.stop()
        view.animate().translationY(view.height.toFloat()).setDuration(220).withEndAction {
            if (!isOpen) view.visibility = View.GONE
            view.translationY = 0f
        }.start()
        app.nowPlayingClosed()
    }

    fun back(): Boolean {
        if (!isOpen) return false
        if (lyricsOpen) showLyrics(false) else close()
        return true
    }

    fun startVisuals() {
        if (isOpen && built && spectrum.visibility == View.VISIBLE) spectrum.start()
    }

    fun stopVisuals() {
        if (built) spectrum.stop()
    }

    private fun build() {
        built = true
        column = app.column { setPadding(0, topInset, 0, bottomInset + dp(6)) }
        view.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))

        source = app.text("", 13f, Theme.c.text, 700, 1).apply { gravity = Gravity.CENTER_HORIZONTAL }
        column.add(app.row {
            setPadding(dp(8), dp(6), dp(8), dp(2))
            add(app.iconButton(R.drawable.ic_down, "Close player") { close() }, dp(48), dp(48))
            add(app.column {
                add(app.text("NOW PLAYING", 10.5f, Theme.c.muted, 700, 1).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    letterSpacing = 0.14f
                })
                add(source, top = 4)
            }, 0, WRAP, 1f)
            add(app.iconButton(R.drawable.ic_more, "More options") { more() }, dp(48), dp(48))
        })

        art = (if (Theme.aurum) VinylView(app) else if (Theme.tape) CassetteView(app) else if (Theme.aurora) OrbitView(app) else ImageView(app)).apply {
            if (!Theme.aurum && !Theme.tape && !Theme.aurora) roundCorners(26)
            elevation = app.dpf(18f)
            contentDescription = "Album cover"
        }
        artHolder = SquareHolder(app).apply {
            clipChildren = false
            clipToPadding = false
            addView(art, FrameLayout.LayoutParams(0, 0, Gravity.CENTER))
        }
        lyricsColumn = app.column { setPadding(dp(28), dp(28), dp(28), dp(120)) }
        lyricsBox = object : ScrollView(app) {
            private var downX = 0f
            private var downY = 0f
            private var swiping = false

            /** Swiping the lyrics to the right slides them away and shows the cover again. */
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; swiping = false }
                    MotionEvent.ACTION_MOVE -> if (!swiping) {
                        val sideways = e.rawX - downX
                        val upDown = e.rawY - downY
                        if (sideways > app.dp(16) && sideways > abs(upDown) * 1.5f) {
                            swiping = true
                            scrolledAt = System.currentTimeMillis()
                            val cancel = MotionEvent.obtain(e)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                        }
                    }
                }
                if (!swiping) return super.dispatchTouchEvent(e)
                val moved = (e.rawX - downX).coerceAtLeast(0f)
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        translationX = moved
                        alpha = (1f - moved / width * 1.2f).coerceIn(0f, 1f)
                    }
                    MotionEvent.ACTION_UP -> {
                        swiping = false
                        if (moved > width * 0.25f) showLyrics(false)
                        else animate().translationX(0f).alpha(1f).setDuration(160).start()
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        swiping = false
                        animate().translationX(0f).alpha(1f).setDuration(160).start()
                    }
                }
                return true
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(app.dp(96))
            visibility = View.GONE
            addView(lyricsColumn)
            setOnTouchListener { _, _ -> scrolledAt = System.currentTimeMillis(); false }
        }
        val stage = FrameLayout(app).apply {
            clipChildren = false
            addView(artHolder, FrameLayout.LayoutParams(MATCH, MATCH))
            // The stage lets the cover spill past its edges; the words must not. This frame cuts them
            // off at its own edge, a little above the song title.
            addView(FrameLayout(app).apply {
                addView(lyricsBox, FrameLayout.LayoutParams(MATCH, MATCH))
            }, FrameLayout.LayoutParams(MATCH, MATCH).apply { bottomMargin = app.dp(12) })
            seekBadge = app.text("", 16f, Color.WHITE, 780, 1).apply {
                setPadding(app.dp(18), app.dp(12), app.dp(18), app.dp(12))
                background = app.box(Color.argb(175, 0, 0, 0), 24)
                // Above the cover, which is raised.
                elevation = app.dpf(30f)
                visibility = View.GONE
            }
            addView(seekBadge, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
        column.clipChildren = false
        column.add(stage, MATCH, 0, 1f)
        artGestures()

        title = app.text("", 22f, Theme.c.text, 760, 1).apply {
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = 2
            isSingleLine = true
            isSelected = true
        }
        artist = app.text("", 15f, Theme.c.muted, 500, 1)
        heart = app.iconButton(R.drawable.ic_heart, "Favourite", Theme.c.text, 48, 26) {
            app.service?.toggleCurrentFavourite()
            heart.animate().scaleX(1.3f).scaleY(1.3f).setDuration(110).withEndAction {
                heart.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }.start()
            update()
            app.listsChanged()
        }
        gameChip = app.text("", 12f, Theme.c.text, 700, 2).apply {
            gravity = Gravity.CENTER
            setPadding(app.dp(12), app.dp(7), app.dp(12), app.dp(7))
            pressable(app.box(alpha(Theme.c.text, 28), 16), 16) { gameTapped() }
        }
        column.add(app.row {
            add(app.column {
                add(title)
                add(artist, top = 7)
                pressable(null, 10) { openArtist() }
            }, 0, WRAP, 1f, right = 8)
            add(gameChip, WRAP, WRAP, right = 2)
            add(heart, dp(48), dp(48))
        }, left = 28, right = 16, top = 8)

        spectrum = SpectrumView(app) { app.service }
        column.add(spectrum, MATCH, app.dp(30), left = 28, right = 28, top = 10)

        position = app.text("0:00", 12f, Theme.c.muted, 600, 1)
        duration = app.text("0:00", 12f, Theme.c.muted, 600, 1)
        seek = WaveSeekBar(app, { f ->
            position.text = formatTime((f * (app.service?.playbackDurationMs() ?: 0L)).toLong())
        }, { f ->
            val service = app.service ?: return@WaveSeekBar
            val total = service.playbackDurationMs()
            if (total > 0L) service.seekTo((f * total).toLong())
        })
        column.add(seek, left = 24, right = 24, top = 4)
        column.add(app.row {
            add(position, WRAP, WRAP)
            space()
            add(duration, WRAP, WRAP)
        }, left = 28, right = 28)

        shuffle = app.iconButton(R.drawable.ic_shuffle, "Shuffle", Theme.c.text, 52, 24) {
            val service = app.service ?: return@iconButton
            service.setShuffle(!service.isShuffleEnabled())
            app.toast(if (service.isShuffleEnabled()) "Shuffle on" else "Shuffle off")
            update()
        }
        val previous = app.iconButton(R.drawable.ic_previous, "Previous", Theme.c.text, 60, 32) { app.service?.skipToPrevious() }
        play = app.iconButton(R.drawable.ic_play, "Play", Color.WHITE, 76, 34, Theme.c.accent) { app.togglePlayback() }
        play.elevation = app.dpf(6f)
        play.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        val next = app.iconButton(R.drawable.ic_next, "Next", Theme.c.text, 60, 32) { app.service?.skipToNext() }
        repeat = app.iconButton(R.drawable.ic_repeat, "Repeat", Theme.c.text, 52, 24) {
            val service = app.service ?: return@iconButton
            val mode = (service.getRepeatMode() + 1) % 3
            service.setRepeatMode(mode)
            app.toast(arrayOf("Repeat off", "Repeating the queue", "Repeating this song")[mode])
            update()
        }
        repeatBadge = app.text("1", 9f, Theme.c.onAccent, 760, 1).apply { gravity = Gravity.CENTER }
        val repeatBox = FrameLayout(app).apply {
            addView(repeat, FrameLayout.LayoutParams(app.dp(52), app.dp(52)))
            addView(repeatBadge, FrameLayout.LayoutParams(app.dp(14), app.dp(14), Gravity.END or Gravity.TOP).apply {
                topMargin = app.dp(8)
                marginEnd = app.dp(6)
            })
        }
        column.add(app.row {
            add(shuffle, dp(52), dp(52))
            space()
            add(previous, dp(60), dp(60))
            space()
            add(play, dp(76), dp(76))
            space()
            add(next, dp(60), dp(60))
            space()
            add(repeatBox, dp(52), dp(52))
        }, left = 18, right = 18, top = 6)

        timerButton = app.iconButton(R.drawable.ic_timer, "Sleep timer", Theme.c.muted, 48, 23) { app.sleepSheet() }
        timerLabel = app.text("", 9.5f, Theme.c.muted, 700, 1).apply { gravity = Gravity.CENTER_HORIZONTAL }
        speedButton = app.text("1×", 14f, Theme.c.muted, 760, 1).apply {
            gravity = Gravity.CENTER
            contentDescription = "Playback speed"
            pressable(null, 24) { app.speedSheet() }
        }
        volumeButton = app.text("100%", 12.5f, Theme.c.muted, 760, 1).apply {
            gravity = Gravity.CENTER
            contentDescription = "Volume"
            pressable(null, 24) { app.volumeSheet() }
        }
        val equalizer = app.iconButton(R.drawable.ic_equalizer, "Equalizer and effects", Theme.c.muted, 48, 23) {
            app.prefs.soundButtonTapped = true
            soundBlink?.stop()
            close()
            app.openEffects()
        }
        // Until it has been tapped once, the sound button blinks light green.
        val haloColor = alpha(HINT_GREEN, 70)
        val halo = View(app).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(haloColor) }
            this.alpha = 0f
        }
        val soundBox = FrameLayout(app).apply {
            addView(halo, FrameLayout.LayoutParams(app.dp(44), app.dp(44), Gravity.CENTER))
            addView(equalizer, FrameLayout.LayoutParams(app.dp(48), app.dp(48), Gravity.CENTER))
        }
        soundBlink = Blink(equalizer) { t ->
            halo.alpha = t
            halo.scaleX = 0.8f + 0.25f * t
            halo.scaleY = halo.scaleX
            equalizer.scaleX = 1f + 0.1f * t
            equalizer.scaleY = equalizer.scaleX
            equalizer.tint(if (t == 0f) Theme.c.muted else blend(Theme.c.muted, HINT_GREEN, t))
        }
        val queue = app.iconButton(R.drawable.ic_queue, "Queue", Theme.c.muted, 48, 23) { app.queueSheet() }
        val timerBox = FrameLayout(app).apply {
            addView(timerButton, FrameLayout.LayoutParams(app.dp(48), app.dp(48), Gravity.CENTER_HORIZONTAL))
            addView(timerLabel, FrameLayout.LayoutParams(app.dp(48), WRAP, Gravity.BOTTOM))
        }
        if (Theme.aurum) {
            // Aurum layout: heart on the left, centred titles, transport in a brass-edged console.
            val names = heart.parent as LinearLayout
            names.removeView(heart); names.addView(heart, 0)
            title.gravity = Gravity.CENTER_HORIZONTAL; artist.gravity = Gravity.CENTER_HORIZONTAL
            val from = column.indexOfChild(seek)
            val console = app.column { setPadding(0, dp(8), 0, dp(10)); background = app.box(Theme.c.surface, 30, Theme.c.line) }
            repeat(3) { val v = column.getChildAt(from); column.removeViewAt(from); console.addView(v) }
            column.addView(console, from, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(app.dp(12), app.dp(8), app.dp(12), app.dp(4)) })
        }
        if (Theme.tape) {
            // Cassette layout: the keys sit right under the deck, the song card follows.
            val keys = play.parent as LinearLayout
            column.removeView(keys)
            keys.background = app.box(Theme.c.raised, 8, Theme.c.line)
            keys.setPadding(0, app.dp(6), 0, app.dp(6))
            column.addView(keys, column.indexOfChild(stage) + 1, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(app.dp(14), 0, app.dp(14), app.dp(10)) })
        }
        if (Theme.aurora) {
            // Aurora layout: the song is named above its orbit, the keys float in a glass pill.
            column.background = AuroraDrawable()
            val names = heart.parent as LinearLayout
            column.removeView(names); column.addView(names, 1)
            val keys = play.parent as LinearLayout
            keys.background = app.box(Theme.c.surface, 36, Theme.c.line)
            keys.setPadding(0, app.dp(4), 0, app.dp(4))
            (keys.layoutParams as LinearLayout.LayoutParams).setMargins(app.dp(12), app.dp(6), app.dp(12), app.dp(6))
        }
        column.add(app.row {
            add(timerBox, dp(48), dp(54))
            space()
            add(speedButton, dp(48), dp(48))
            space()
            add(volumeButton, dp(48), dp(48))
            space()
            add(soundBox, dp(48), dp(48))
            space()
            add(queue, dp(48), dp(48))
        }, left = 26, right = 26, top = 4)
        paint(Theme.c.accent)
        updateVolume()
    }

    /** Shows the volume on the 0 to 200 percent scale: green up to 100, orange up to 150, red past 150. */
    fun updateVolume() {
        if (!built) return
        val percent = app.volumePercent()
        volumeButton.text = "$percent%"
        volumeButton.setTextColor(VolumeScale.colorAt(percent))
    }

    private fun artGestures() {
        var startX = 0f
        var startY = 0f
        var axis = 0
        artHolder.setOnTouchListener { _, e ->
            val dx = e.rawX - startX
            val dy = e.rawY - startY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = e.rawX; startY = e.rawY; axis = 0; art.animate().cancel() }
                MotionEvent.ACTION_MOVE -> {
                    if (axis == 0 && (abs(dx) > app.dp(12) || abs(dy) > app.dp(12))) axis = if (abs(dx) > abs(dy)) 1 else 2
                    if (axis == 1) {
                        art.translationX = dx
                        art.rotation = dx / artHolder.width * 6f
                    } else if (axis == 2 && dy > 0) view.translationY = dy
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (up && axis == 0 && e.eventTime - e.downTime < 300L) tapped(e.x > artHolder.width / 2f, e.eventTime)
                    if (axis == 1 && up && dx < 0 && abs(dx) > artHolder.width * 0.24f) {
                        // Swiping the cover to the left shows the lyrics.
                        art.animate().translationX(-artHolder.width * 0.3f).alpha(0f).setDuration(140).withEndAction {
                            art.translationX = 0f
                            art.rotation = 0f
                            art.alpha = 1f
                            showLyrics(true)
                        }.start()
                    } else if (axis == 1 && up && abs(dx) > artHolder.width * 0.24f) {
                        val direction = if (dx < 0) -1f else 1f
                        art.animate().translationX(direction * artHolder.width).alpha(0f).setDuration(150).withEndAction {
                            if (direction < 0) app.service?.skipToNext() else app.service?.skipToPrevious()
                            art.translationX = -direction * artHolder.width * 0.5f
                            art.rotation = 0f
                            art.animate().translationX(0f).alpha(1f).setDuration(220).start()
                        }.start()
                    } else {
                        art.animate().translationX(0f).rotation(0f).setDuration(180).start()
                    }
                    if (axis == 2) {
                        if (up && dy > app.dp(130)) close()
                        else view.animate().translationY(0f).setDuration(180).start()
                    }
                }
            }
            true
        }
    }

    private fun tapped(forward: Boolean, now: Long) {
        val sameSide = forward == tappedForward
        val goingOn = sameSide && now < jumpUntil
        val double = sameSide && now - tappedAt < 350L
        tappedAt = now
        tappedForward = forward
        if (!goingOn && !double) return
        val service = app.service ?: return
        jumped = if (goingOn) jumped + 10 else 10
        jumpUntil = now + 700L
        val total = service.playbackDurationMs()
        val target = service.playbackPositionMs() + if (forward) 10_000L else -10_000L
        service.seekTo(target.coerceIn(0L, if (total > 0L) total else Long.MAX_VALUE))
        tick()  // the bar and the time move with the tap, not at the next tick
        showJump(forward)
    }

    private fun showJump(forward: Boolean) {
        seekBadge.removeCallbacks(hideBadge)
        seekBadge.animate().cancel()
        seekBadge.text = if (forward) "+$jumped s  »" else "«  −$jumped s"
        seekBadge.translationX = artHolder.width * (if (forward) 0.24f else -0.24f)
        seekBadge.visibility = View.VISIBLE
        seekBadge.alpha = 1f
        seekBadge.scaleX = 0.85f
        seekBadge.scaleY = 0.85f
        seekBadge.animate().scaleX(1f).scaleY(1f).setDuration(140).withEndAction(null).start()
        seekBadge.postDelayed(hideBadge, 700L)
    }

    private fun currentTrack() = app.service?.currentEntry()?.let { Library.data.byUri[it.uri] }

    /** The corner button: make a level for this song, or play it once it is ready. */
    private fun updateGameChip() {
        val track = currentTrack()
        gameChip.visibility = if (track == null) View.GONE else View.VISIBLE
        if (track == null) return
        gameChip.show(when {
            GameQueue.current?.id == track.id -> "Making game\n${(GameQueue.progress * 100).toInt().coerceIn(0, 100)}%"
            GameQueue.isQueued(track) -> "Waiting to\nmake game"
            GameStore.isReady(app, track) -> "Play this\ngame"
            else -> "Make this song\na game"
        })
    }

    private fun gameTapped() {
        val track = currentTrack() ?: return
        // Being made or waiting its turn: show where it is in the queue.
        if (GameQueue.isQueued(track)) {
            app.showGameSongs()
            return
        }
        if (GameStore.isReady(app, track)) {
            close()
            app.playGame(track)
        } else {
            app.makeGameLevels(listOf(track))
            updateGameChip()
        }
    }

    private fun openArtist() {
        val artistName = app.service?.currentEntry()?.artist ?: return
        val group = Library.data.artists.firstOrNull { it.key == artistName } ?: return
        close()
        app.openGroup(group, GroupKind.ARTIST)
    }

    private fun more() {
        val entry = app.service?.currentEntry() ?: return
        val track = Library.data.byUri[entry.uri]
        if (track != null) {
            app.trackMenu(track, null, true)
            return
        }
        app.sheets.menu(entry.title, entry.artist, null, listOf(
            MenuItem(R.drawable.ic_lyrics, "Add lyrics") { app.lyricsSheet() },
            MenuItem(R.drawable.ic_equalizer, "Equalizer and effects") { close(); app.openEffects() }
        ))
    }

    /** Colours the page from the cover. */
    private fun paint(color: Int) {
        tint = color
        val strength = if (Theme.c.light) 0.34f else 0.46f
        view.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(blend(Theme.c.bg, color, strength), blend(Theme.c.bg, color, strength * 0.34f), Theme.c.bg))
        val bright = if (Theme.c.light) blend(color, Color.BLACK, 0.22f) else blend(color, Color.WHITE, 0.14f)
        seek.color = bright
        spectrum.color = bright
        val deep = if (Theme.c.light) blend(color, Color.BLACK, 0.16f) else color
        play.pressable(app.gradient(deep, blend(deep, Theme.c.accent2, 0.45f), 38), 38) { app.togglePlayback() }
    }

    fun update() {
        if (!isOpen || !built) return
        val service = app.service ?: return
        val entry = service.currentEntry()
        if (entry == null) {
            close()
            return
        }
        if (entry.uri != shownUri) {
            shownUri = entry.uri
            jumpUntil = 0L
            tappedAt = 0L
            title.text = entry.title
            title.isSelected = true
            artist.text = if (entry.album.isBlank() || entry.album == "Unknown album") entry.artist
                else "${entry.artist} · ${entry.album}"
            Artwork.bind(art, entry.uri, entry.uri.toString(), app.dp(360)) { bitmap ->
                if (shownUri == entry.uri) {
                    val found = if (bitmap != null) CoverArt.accentOf(bitmap)
                        else PlaceholderCover(entry.uri.toString()).tone
                    paint(if (found != 0) found else Theme.c.accent)
                }
            }
            seek.progress = 0f
            lyrics = null
            // A new song starts on the cover, even if the last one's lyrics were open.
            if (lyricsOpen) showLyrics(false)
        }
        source.text = "${service.currentQueueIndex() + 1} of ${service.queueSize()}" +
            if (service.isShuffleEnabled()) " · shuffled" else ""
        val playing = service.isPlaying()
        (art as? VinylView)?.spinning = playing
        (art as? CassetteView)?.spinning = playing
        (art as? OrbitView)?.spinning = playing
        play.setImageResource(com.auralis.Theme.icon(if (playing) R.drawable.ic_pause else R.drawable.ic_play))
        play.contentDescription = if (playing) "Pause" else "Play"
        shuffle.tint(if (service.isShuffleEnabled()) Theme.c.accent else Theme.c.text)
        shuffle.alpha = if (service.isShuffleEnabled()) 1f else 0.62f
        val mode = service.getRepeatMode()
        repeat.tint(if (mode != PlaybackService.REPEAT_OFF) Theme.c.accent else Theme.c.text)
        repeat.alpha = if (mode != PlaybackService.REPEAT_OFF) 1f else 0.62f
        repeatBadge.visibility = if (mode == PlaybackService.REPEAT_ONE) View.VISIBLE else View.GONE
        repeatBadge.background = app.box(Theme.c.accent, 7)
        val id = service.currentMediaId()
        heart.visibility = if (id >= 0L) View.VISIBLE else View.INVISIBLE
        val liked = id >= 0L && app.playlists.isFavourite(id)
        heart.setImageResource(com.auralis.Theme.icon(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart))
        heart.tint(if (liked) Theme.c.accent else Theme.c.text)
        updateGameChip()
        val speed = service.playbackSpeed()
        speedButton.text = speedLabel(speed)
        speedButton.setTextColor(if (speed != 1.0f) Theme.c.accent else Theme.c.muted)
        updateVolume()
        val tall = app.resources.configuration.screenHeightDp >= 660
        spectrum.visibility = if (app.prefs.visualizer && tall && !lyricsOpen) View.VISIBLE else View.GONE
        if (spectrum.visibility == View.VISIBLE) spectrum.start() else spectrum.stop()
    }

    fun tick() {
        if (!isOpen || !built) return
        val service = app.service ?: return
        val total = service.playbackDurationMs()
        val at = service.playbackPositionMs().coerceAtMost(if (total > 0L) total else Long.MAX_VALUE)
        if (!seek.scrubbing) {
            seek.progress = if (total > 0L) at.toFloat() / total else 0f
            position.show(formatTime(at))
        }
        duration.show(if (total > 0L) formatTime(total) else "--:--")
        val remaining = service.sleepTimerRemainingMs()
        val sleeping = remaining > 0L || service.sleepsAtEndOfTrack()
        timerLabel.show(when {
            remaining > 0L -> formatTime(remaining)
            service.sleepsAtEndOfTrack() -> "end"
            else -> ""
        })
        timerLabel.setTextColor(Theme.c.accent)
        timerButton.tint(if (sleeping) Theme.c.accent else Theme.c.muted)
        updateGameChip()
        if (lyricsOpen) followLyrics(at)
    }

    // Lyrics ---------------------------------------------------------------

    fun showLyrics(show: Boolean) {
        if (!built) return
        lyricsOpen = show
        lyricsBox.animate().cancel()
        lyricsBox.translationX = 0f
        lyricsBox.alpha = 1f
        lyricsBox.visibility = if (show) View.VISIBLE else View.GONE
        artHolder.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            lyricsBox.alpha = 0f
            lyricsBox.animate().alpha(1f).setDuration(220).start()
            loadLyrics()
        } else {
            artHolder.alpha = 0f
            artHolder.animate().alpha(1f).setDuration(220).start()
        }
        update()
    }

    /** Reads the lyrics again after the listener added or removed them, or asked to search online. */
    fun reloadLyrics(searchOnline: Boolean = false) {
        lyrics = null
        if (isOpen && lyricsOpen) loadLyrics(searchOnline)
    }

    /** Words were saved in the background: a page still saying there are none reads again. */
    fun lyricsArrived() {
        if (!isOpen || !lyricsOpen || lyrics != null) return
        val track = currentTrack() ?: return
        if (LyricsStore.has(app, track)) loadLyrics()
    }

    /** Opens the lyrics and asks the online services now. */
    fun searchLyrics() {
        if (!built) return
        if (!lyricsOpen) showLyrics(true)
        loadLyrics(true)
    }

    private fun loadLyrics(searchOnline: Boolean = false) {
        val entry = app.service?.currentEntry() ?: return
        lyrics = null
        lyricLines.clear()
        lyricsColumn.removeAllViews()
        lyricsColumn.add(app.text(if (searchOnline) "Searching online\u2026" else "Looking for lyrics\u2026", 16f, Theme.c.muted, 600))
        val mode = when {
            searchOnline -> OnlineMode.REFRESH
            app.prefs.onlineLyrics -> OnlineMode.AUTO
            else -> OnlineMode.OFF
        }
        LyricsStore.load(app, entry.uri, entry.title, entry.artist, entry.album, entry.durationMs, mode) { outcome ->
            if (shownUri == entry.uri || app.service?.currentEntry()?.uri == entry.uri) {
                lyrics = outcome.found?.lyrics
                lyricsStatus = outcome.online
                drawLyrics()
            }
        }
    }

    private fun drawLyrics() {
        lyricsColumn.removeAllViews()
        lyricLines.clear()
        activeLine = -1
        lyricsBox.scrollTo(0, 0)
        val found = lyrics
        if (found == null) {
            val (title, detail) = when (lyricsStatus) {
                OnlineStatus.UNAVAILABLE -> "Couldn't reach the lyrics services" to "You may be offline."
                OnlineStatus.NO_MATCH -> "No lyrics found" to "Nothing online matched this song. You can add them yourself."
                else -> "No lyrics yet" to "Add an .lrc or text file, or paste the words yourself."
            }
            lyricsColumn.add(app.emptyState(R.drawable.ic_lyrics, title, detail, "Add lyrics") { app.lyricsSheet() })
            when (lyricsStatus) {
                OnlineStatus.UNAVAILABLE, OnlineStatus.NO_MATCH -> lyricsColumn.add(app.pillButton("Search online again", R.drawable.ic_refresh, false) {
                    reloadLyrics(true)
                }, MATCH, app.dp(46), top = 10)
                else -> Unit
            }
            if (android.os.Build.VERSION.SDK_INT >= 30 && app.prefs.lyricsFolders.isEmpty()) {
                lyricsColumn.add(app.pillButton("Allow lyric files in my music folder", R.drawable.ic_folder, false) {
                    app.pickFolder(REQUEST_LYRICS_FOLDER)
                }, MATCH, app.dp(46), top = 10)
            }
            lyricsColumn.add(app.pillButton("Back to cover", null, false) { showLyrics(false) }, MATCH, app.dp(46), top = 10)
            return
        }
        for (line in found.lines) {
            val text = app.text(line.text.ifBlank { "♪" }, if (found.synced) 22f else 17f,
                Theme.c.text, if (found.synced) 760 else 500)
            if (found.synced) {
                text.setPadding(0, app.dp(9), 0, app.dp(9))
                // Tapping a line while the words move does nothing: it used to seek, which restarted the song from that line.
            } else {
                // Plain words stay put when tapped; the page closes by swiping it right or by Back, never by a tap on the words.
                text.setPadding(0, app.dp(4), 0, app.dp(4))
            }
            lyricsColumn.add(text)
            lyricLines.add(text)
        }
        if (found.synced) shadeLyrics(-1)
        lyricsColumn.add(app.pillButton("Edit", R.drawable.ic_edit, false) { app.editLyrics(LyricsText.format(found)) },
            MATCH, app.dp(46), top = 22)
    }

    /** Only the sung line and its neighbours show; the rest disappear until the listener scrolls. */
    private fun shadeLyrics(active: Int, browsing: Boolean = false) {
        shownBrowsing = browsing
        lyricLines.forEachIndexed { i, view ->
            view.alpha = when {
                i == active -> 1f
                browsing -> 0.45f
                i - active == 1 -> 0.4f
                i - active == 2 || active - i == 1 -> 0.12f
                else -> 0f
            }
        }
    }

    private fun followLyrics(at: Long) {
        val found = lyrics ?: return
        // Nothing can be placed until the page has been laid out.
        if (lyricsBox.height == 0 || lyricLines.firstOrNull()?.height == 0) return
        // Plain words have no times, so the listener scrolls them.
        if (!found.synced) return
        var index = -1
        for (i in found.lines.indices) if (found.lines[i].timeMs <= at + 250) index = i else break
        val browsing = System.currentTimeMillis() - scrolledAt < 3_000L
        if (index == activeLine && browsing == shownBrowsing) return
        activeLine = index
        shadeLyrics(index, browsing)
        val line = lyricLines.getOrNull(index) ?: return
        // Leave the page alone for a moment after the listener scrolls it.
        if (!browsing) {
            lyricsBox.smoothScrollTo(0, (line.top - lyricsBox.height / 3).coerceAtLeast(0))
        }
    }
}

/** Sets the text only when it differs, so the page is not redrawn and announced several times a second. */
private fun TextView.show(value: String) {
    if (text.toString() != value) text = value
}

internal fun speedLabel(speed: Float): String =
    "%.2f".format(java.util.Locale.US, speed).trimEnd('0').trimEnd('.') + "×"
