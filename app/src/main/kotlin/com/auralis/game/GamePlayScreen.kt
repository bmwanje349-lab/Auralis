package com.auralis

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** One song being played as a game. The tiles are drawn by [GameView]; this page runs the song and the pages around it. */
internal class GamePlayScreen(app: MainActivity, private val track: MusicTrack, private val chart: GameChart) : Screen(app) {
    private val scores = GameScores(app)
    private lateinit var frame: FrameLayout
    private lateinit var game: GameView
    private lateinit var pauseButton: View
    private var overlay: View? = null
    private var choosingTheme = false
    private var levelIndex = scores.level
    private var level: Level = chart.level(levelIndex)
    private var entered = false
    private var closed = false

    // The song clock ------------------------------------------------------------
    private var clockReady = false
    private var refPos = 0.0
    private var refNs = 0L
    private var lastPos = -1L
    private var lastTime = 0.0
    private var stalledFrames = 0

    // Starting and resuming -----------------------------------------------------
    private var countdownEnd = 0L
    private var resuming = false
    private var playbackRequested = false
    private var requestedAt = 0L
    private var rewindTo = 0.0

    override fun create(): View {
        frame = FrameLayout(app).apply { setBackgroundColor(Color.BLACK) }
        game = GameView(app).apply {
            clock = { songTime() }
            onFrame = { frameTick() }
            onFail = { failed() }
            onComplete = { completed() }
        }
        frame.addView(game, FrameLayout.LayoutParams(MATCH, MATCH))
        pauseButton = app.iconButton(R.drawable.ic_pause, "Pause", Color.WHITE, 44, 20, alpha(Color.WHITE, 36)) { pause() }
        pauseButton.visibility = View.GONE
        frame.addView(pauseButton, FrameLayout.LayoutParams(app.dp(44), app.dp(44), Gravity.TOP or Gravity.START)
            .apply { setMargins(app.dp(12), app.dp(16), 0, 0) })
        game.load(level)
        Thread {
            val own = runCatching { CoverArt.load(app, track.uri, 160) }.getOrNull()
            val sleeve = PlaceholderCover(track.uri.toString())
            val bitmap = own ?: PlaceholderCover.bitmap(track.uri.toString(), 160)
            val tint = if (own == null) sleeve.tone else runCatching { CoverArt.accentOf(own) }.getOrDefault(0)
            app.runOnUiThread {
                if (!closed && !app.isDestroyed) {
                    game.setColors(tint)
                    game.setCover(bitmap)
                    // The page was built with the app's colours; show the ready page again in the cover's.
                    if (game.phase == GameView.IDLE && overlay != null && !choosingTheme) showReady()
                }
            }
        }.apply { isDaemon = true }.start()
        return frame
    }

    override fun refresh() {
        if (!::game.isInitialized) return
        game.topInset = app.insetTop()
        game.bottomInset = app.insetBottom()
        (pauseButton.layoutParams as FrameLayout.LayoutParams).topMargin = app.insetTop() + app.dp(16)
        if (!entered) {
            entered = true
            app.preview.stop()
            app.setGameMode(true)
            showReady()
        }
    }

    // The clock -------------------------------------------------------------------

    /** The song position in ms as heard, smoothed between the player's coarse updates. */
    private fun songTime(): Double {
        val service = app.service ?: return lastTime
        if (!service.isPlaying()) {
            clockReady = false
            return lastTime
        }
        val position = service.playbackPositionMs()
        val now = SystemClock.elapsedRealtimeNanos()
        val speed = service.playbackSpeed().toDouble().coerceIn(0.25, 4.0)
        if (!clockReady) {
            refPos = position.toDouble()
            refNs = now
            lastPos = position
            clockReady = true
        } else if (position != lastPos) {
            lastPos = position
            val estimate = refPos + (now - refNs) / 1e6 * speed
            val error = position - estimate
            if (abs(error) > 90.0) {
                refPos = position.toDouble()
            } else {
                // The player reports in chunks; follow it gently so the tiles glide instead of stepping.
                refPos = estimate + error * 0.12
            }
            refNs = now
        }
        lastTime = refPos + (now - refNs) / 1e6 * speed
        return lastTime
    }

    /** Runs once per frame, before anything is drawn. */
    private fun frameTick() {
        val service = app.service
        when (game.phase) {
            GameView.COUNTDOWN -> {
                val left = (countdownEnd - SystemClock.uptimeMillis()) / 1000f
                game.countdown = left.coerceAtLeast(0f)
                if (left <= 0f) {
                    if (!playbackRequested) requestPlayback(service)
                    else if (service != null && service.isPlaying() && onRightSong(service) &&
                        (resuming || service.playbackPositionMs() < 2500L)) {
                        clockReady = false
                        stalledFrames = 0
                        game.phase = GameView.PLAY
                    } else if (SystemClock.uptimeMillis() - requestedAt > 5000L) {
                        app.toast("That song could not be started")
                        game.post { if (game.phase == GameView.COUNTDOWN) showReady() }
                    }
                }
            }
            GameView.PLAY -> {
                if (!game.cleared && (service == null || !service.isPlaying() || !onRightSong(service))) {
                    if (++stalledFrames > 18) game.post { pause() }
                } else stalledFrames = 0
            }
        }
    }

    private fun onRightSong(service: PlaybackService) = service.currentEntry()?.uri == track.uri

    private fun requestPlayback(service: PlaybackService?) {
        playbackRequested = true
        requestedAt = SystemClock.uptimeMillis()
        app.withService {
            if (resuming && onRightSong(it)) it.resumePlayback()
            else {
                resuming = false
                it.playQueue(listOf(track), 0, false)
            }
        }
    }

    // Rounds ----------------------------------------------------------------------

    private fun startRound() {
        choosingTheme = false
        hideOverlay()
        app.preview.stop()
        game.load(level)
        lastTime = 0.0
        resuming = false
        beginCountdown(3000L)
    }

    private fun beginCountdown(ms: Long) {
        playbackRequested = false
        clockReady = false
        stalledFrames = 0
        countdownEnd = SystemClock.uptimeMillis() + ms
        pauseButton.visibility = View.VISIBLE
        game.countdown = ms / 1000f
        game.phase = GameView.COUNTDOWN
    }

    private fun pause() {
        when (game.phase) {
            GameView.PLAY -> {
                game.phase = GameView.PAUSED
                app.service?.pausePlayback()
                showPaused()
            }
            GameView.COUNTDOWN -> {
                app.service?.pausePlayback()
                if (resuming) {
                    game.phase = GameView.PAUSED
                    showPaused()
                } else showReady()
            }
        }
    }

    private fun resume() {
        hideOverlay()
        val service = app.service
        if (service == null || !onRightSong(service)) {
            // The player moved on to something else: start this song over.
            game.load(level)
            lastTime = 0.0
            resuming = false
            beginCountdown(3000L)
            return
        }
        // Go back a moment so there is time to find the beat again; tiles already hit stay hit.
        rewindTo = (lastTime - 1500.0).coerceAtLeast(0.0)
        service.seekTo(rewindTo.toLong())
        game.seekTo(rewindTo)
        lastTime = rewindTo
        resuming = true
        beginCountdown(3000L)
    }

    private fun failed() {
        app.service?.pausePlayback()
        val stats = game.stats()
        scores.record(chart.key, levelIndex, stats.score, stats.stars)
        pauseButton.visibility = View.GONE
        game.postDelayed({ if (!closed && game.phase == GameView.FAILED) showResult(false, stats) }, 900L)
    }

    private fun continueRound() {
        if (closed || game.phase != GameView.FAILED) return
        game.revive()
        pauseButton.visibility = View.VISIBLE
        resume()
    }

    /** Premium was bought from the page shown after a miss. */
    fun premiumChanged() {
        if (!closed && overlay != null && game.phase == GameView.FAILED) showResult(false, game.stats())
        else if (!closed && overlay != null && game.phase == GameView.IDLE) { if (choosingTheme) showThemes() else showReady() }
    }

    private fun completed() {
        val stats = game.stats()
        val before = scores.best(chart.key, levelIndex)
        pauseButton.visibility = View.GONE
        scores.record(chart.key, levelIndex, stats.score, stats.stars)
        // Saved at once so nothing is lost by leaving early; Collect is the show of it.
        val reward = coinReward(stats.stars, levelIndex, stats.perfect, stats.tiles)
        val balance = scores.coins
        scores.addCoins(reward)
        // The flight and voyage themes get a moment to roll to a stop and welcome the player before the result covers it.
        val wait = if (game.skin == GameSkin.FLAP || game.skin == GameSkin.ORRERY) 3200L else 700L
        game.postDelayed({ if (!closed) showResult(true, stats, stats.score > before, reward, balance) }, wait)
    }

    private fun leave() {
        if (closed) return
        closed = true
        game.phase = GameView.IDLE
        game.onFrame = null
        game.onFail = null
        game.onComplete = null
        app.service?.pausePlayback()
        app.setGameMode(false)
        app.backToGameSongs()
    }

    // Pages -----------------------------------------------------------------------

    override fun back(): Boolean {
        when {
            closed -> return true
            choosingTheme -> showReady()
            overlay == null && game.phase == GameView.PLAY -> pause()
            overlay == null && game.phase == GameView.COUNTDOWN -> pause()
            game.phase == GameView.PAUSED -> resume()
            else -> leave()
        }
        return true
    }

    override fun paused() {
        if (!closed && overlay == null && (game.phase == GameView.PLAY || game.phase == GameView.COUNTDOWN)) pause()
    }

    private fun hideOverlay() {
        overlay?.let { frame.removeView(it) }
        overlay = null
    }

    /** A dim page over the game with [build] inside it. */
    private fun page(build: LinearLayout.() -> Unit) {
        val old = overlay
        pauseButton.visibility = View.GONE
        val scrim = FrameLayout(app).apply {
            // A theme's moving backdrop stays in view behind the ready page.
            setBackgroundColor(alpha(0xFF0B0712.toInt(), if (choosingTheme) 250 else if (game.phase == GameView.IDLE && game.skin != GameSkin.CLASSIC) 120 else 215))
            isClickable = true
        }
        val column = app.column {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(app.dp(28), app.insetTop() + app.dp(24), app.dp(28), app.insetBottom() + app.dp(24))
            build()
        }
        scrim.addView(column, FrameLayout.LayoutParams(MATCH, MATCH).apply { gravity = Gravity.CENTER })
        frame.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay = scrim
        if (old == null) {
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(160).start()
        } else {
            // Swap in the same frame: no gap and no fade, so changing level does not blink.
            frame.removeView(old)
        }
    }

    private fun showReady() {
        choosingTheme = false
        game.visibility = View.VISIBLE
        game.phase = GameView.IDLE
        game.countdown = 0f
        // A skin that came with premium goes back to Classic if premium ends.
        game.skin = scores.skin.takeIf { app.premium.owned || scores.bought(it) } ?: GameSkin.CLASSIC
        page {
            gravity = Gravity.CENTER
            add(app.iconButton(R.drawable.ic_back, "Back", Color.WHITE, 44, 22) { leave() }, app.dp(44), app.dp(44)).also {
                (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.START
            }
            space()
            val art = app.cover(track, 104, 24)
            add(art, app.dp(104), app.dp(104)).also { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
            add(app.text(track.title, 22f, Color.WHITE, 780, 2).apply { gravity = Gravity.CENTER }, top = 20)
            add(app.text(track.artist, 14f, alpha(Color.WHITE, 170), 500, 1).apply { gravity = Gravity.CENTER }, top = 6)
            val best = scores.best(chart.key, levelIndex)
            val stars = scores.stars(chart.key, levelIndex)
            add(app.text(if (best > 0) "Best  ${"%,d".format(best)}   ${starText(stars)}" else "Not played at this level yet",
                13f, alpha(Color.WHITE, 150), 600, 1).apply { gravity = Gravity.CENTER }, top = 14)
            add(app.text("Coins  ${"%,d".format(scores.coins)}", 13f, 0xFFFFC53D.toInt(), 700, 1)
                .apply { gravity = Gravity.CENTER }, top = 6)
            add(app.text("${level.size} tiles · ${chart.result.bpm.toInt()} BPM", 12f, alpha(Color.WHITE, 110), 500, 1)
                .apply { gravity = Gravity.CENTER }, top = 6)
            add(app.row {
                gravity = Gravity.CENTER
                for (i in LEVEL_NAMES.indices) {
                    add(levelChip(LEVEL_NAMES[i], i == levelIndex) {
                        levelIndex = i
                        scores.level = i
                        level = chart.level(i)
                        game.load(level)
                        showReady()
                    }, WRAP, app.dp(40), left = if (i == 0) 0 else 8)
                }
            }, top = 22)
            add(gameButton("✦  Select theme  ·  ${game.skin.title}", false) { showThemes() }, MATCH, app.dp(50), left = 8, right = 8, top = 18)
            space()
            add(gameButton("Start", true) { startRound() }, MATCH, app.dp(54), left = 8, right = 8)
            add(app.text("Touch each tile to hit it; on the line scores most. Miss one and it is over.", 12f,
                alpha(Color.WHITE, 120), 500).apply { gravity = Gravity.CENTER }, top = 14)
        }
    }

    private fun showPaused() {
        page {
            gravity = Gravity.CENTER
            space()
            add(app.text("Paused", 30f, Color.WHITE, 780, 1).apply { gravity = Gravity.CENTER })
            val stats = game.stats()
            add(app.text("${"%,d".format(stats.score)}  ·  ${(stats.progress * 100).toInt()}% through",
                14f, alpha(Color.WHITE, 160), 600, 1).apply { gravity = Gravity.CENTER }, top = 10)
            space()
            add(gameButton("Resume", true) { resume() }, MATCH, app.dp(54), left = 8, right = 8)
            add(gameButton("Restart", false) { startRound() }, MATCH, app.dp(54), left = 8, right = 8, top = 12)
            add(gameButton("Back to songs", false) { leave() }, MATCH, app.dp(54), left = 8, right = 8, top = 12)
        }
    }

    private fun showResult(won: Boolean, stats: GameStats, newBest: Boolean = false, reward: Int = 0, balance: Int = 0) {
        val total = coinLabel(balance)
        page {
            gravity = Gravity.CENTER
            if (won) add(total, WRAP, app.dp(36)).also {
                (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.END
            }
            space()
            add(app.text(if (won) "Level complete" else "You missed one", 28f, Color.WHITE, 780, 1)
                .apply { gravity = Gravity.CENTER })
            if (won) {
                add(app.row {
                    gravity = Gravity.CENTER
                    for (i in 0 until 3) {
                        val star = app.text("★", 46f, if (i < stats.stars) 0xFFFFC53D.toInt() else alpha(Color.WHITE, 60), 780, 1)
                        add(star, WRAP, WRAP, left = 4, right = 4)
                        star.scaleX = 0f
                        star.scaleY = 0f
                        star.animate().scaleX(1f).scaleY(1f).setStartDelay(150L + i * 170L).setDuration(260)
                            .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
                    }
                }, top = 14)
            } else {
                add(app.text(starText(stats.stars), 24f, 0xFFFFC53D.toInt(), 780, 1)
                    .apply { gravity = Gravity.CENTER }, top = 12)
                add(app.text("${(stats.progress * 100).toInt()}% of the song", 15f, alpha(Color.WHITE, 170), 600, 1)
                    .apply { gravity = Gravity.CENTER }, top = 10)
            }
            add(app.text("%,d".format(stats.score), 44f, Color.WHITE, 780, 1).apply { gravity = Gravity.CENTER }, top = 18)
            if (newBest) add(app.text("NEW BEST", 12f, 0xFFFFC53D.toInt(), 780, 1).apply { gravity = Gravity.CENTER }, top = 4)
            add(app.row {
                gravity = Gravity.CENTER
                add(statColumn("ACCURACY", "${(stats.accuracy * 100).toInt()}%"), 0, WRAP, 1f)
                add(statColumn("BEST COMBO", "${stats.maxCombo}"), 0, WRAP, 1f)
                add(statColumn("PERFECT", "${stats.perfect}"), 0, WRAP, 1f)
            }, top = 24)
            space()
            if (won) {
                lateinit var collect: TextView
                collect = gameButton("Collect  +$reward coins", true) {
                    collect.isEnabled = false
                    collect.text = "Collected  ✓"
                    collect.animate().alpha(0.55f).setDuration(200).start()
                    flyCoins(collect, total, balance, reward)
                }
                add(collect, MATCH, app.dp(54), left = 8, right = 8)
            }
            val tall = app.dp(if (won) 54 else 46)
            if (won) {
                add(gameButton("Play again", false) { startRound() }, MATCH, tall, left = 8, right = 8, top = 12)
                add(gameButton("Back to songs", false) { leave() }, MATCH, tall, left = 8, right = 8, top = 12)
            } else {
                if (app.premium.owned) add(gameButton("Continue", true) { continueRound() }, MATCH, tall, left = 8, right = 8)
                else {
                    app.ads.loadRewarded()
                    add(app.continueCard(app.premium.price, { app.ads.showRewarded { continueRound() } }) { app.premium.buy() },
                        left = 8, right = 8)
                }
                // Side by side, so the offers above have room on a short phone.
                add(app.row {
                    add(gameButton("Try again", false) { startRound() }, 0, tall, 1f)
                    add(gameButton("Back to songs", false) { leave() }, 0, tall, 1f, left = 10)
                }, left = 8, right = 8, top = 10)
            }
        }
    }

    // Pieces ----------------------------------------------------------------------

    private fun coinFace(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(0xFFFFC53D.toInt())
        setStroke(app.dp(3), 0xFFD9921A.toInt())
    }

    /** The coin balance in the corner of the result page. */
    private fun coinLabel(value: Int): TextView =
        app.text("%,d".format(value), 17f, Color.WHITE, 780, 1).apply {
            gravity = Gravity.CENTER
            setPadding(app.dp(12), 0, app.dp(16), 0)
            background = app.box(alpha(Color.WHITE, 30), 18)
            val icon = coinFace().apply { setBounds(0, 0, app.dp(18), app.dp(18)) }
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = app.dp(8)
        }

    /** Coins burst out of the button and move up into the balance, which counts up as each one lands. */
    private fun flyCoins(from: View, to: TextView, start: Int, reward: Int) {
        val scrim = overlay as? FrameLayout ?: return
        val home = IntArray(2).also { scrim.getLocationInWindow(it) }
        val a = IntArray(2).also { from.getLocationInWindow(it) }
        val b = IntArray(2).also { to.getLocationInWindow(it) }
        val size = app.dp(24)
        val x0 = a[0] - home[0] + from.width / 2f - size / 2f
        val y0 = a[1] - home[1] + from.height / 2f - size / 2f
        val x1 = b[0] - home[0] + app.dp(9).toFloat()
        val y1 = b[1] - home[1] + (to.height - size) / 2f
        val n = 12
        var landed = 0
        for (i in 0 until n) {
            val coin = View(app).apply { background = coinFace(); translationX = x0; translationY = y0 }
            scrim.addView(coin, FrameLayout.LayoutParams(size, size))
            // First a small scatter, then up to the balance.
            val scatterX = x0 + (i % 4 - 1.5f) * app.dp(34)
            val scatterY = y0 - app.dp(24 + (i * 29) % 60)
            coin.animate().translationX(scatterX).translationY(scatterY).setStartDelay(i * 25L).setDuration(220)
                .withEndAction {
                    coin.animate().translationX(x1).translationY(y1).scaleX(0.7f).scaleY(0.7f)
                        .setStartDelay(i * 45L).setDuration(520)
                        .setInterpolator(android.view.animation.AccelerateInterpolator(1.4f))
                        .withEndAction {
                            scrim.removeView(coin)
                            landed++
                            to.text = "%,d".format(start + reward * landed / n)
                            to.animate().cancel()
                            to.scaleX = 1.18f
                            to.scaleY = 1.18f
                            to.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                            to.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        }.start()
                }.start()
        }
    }

    private fun starText(n: Int) = "★".repeat(n.coerceIn(0, 3)) + "☆".repeat(3 - n.coerceIn(0, 3))

    private fun statColumn(label: String, value: String): LinearLayout = app.column {
        gravity = Gravity.CENTER_HORIZONTAL
        add(app.text(value, 22f, Color.WHITE, 780, 1).apply { gravity = Gravity.CENTER })
        add(app.text(label, 10.5f, alpha(Color.WHITE, 130), 700, 1).apply { gravity = Gravity.CENTER }, top = 6)
    }

    /** Every theme as a large picture, two to a row. */
    private fun showThemes() {
        choosingTheme = true
        // The page covers the game, so it stops drawing behind it.
        game.visibility = View.INVISIBLE
        page {
            add(app.iconButton(R.drawable.ic_back, "Back", Color.WHITE, 44, 22) { showReady() }, app.dp(44), app.dp(44))
            add(app.text("Select theme", 24f, Color.WHITE, 780, 1).apply { gravity = Gravity.CENTER }, top = 4)
            val list = app.column {
                GameSkin.values().filter { it != GameSkin.CLASSIC }.sortedByDescending { if (it.live) 2 else if (it.painted) 1 else 0 }.plus(GameSkin.CLASSIC).chunked(2).forEach { pair ->
                    add(app.row {
                        for ((i, skin) in pair.withIndex()) {
                            add(app.column {
                                gravity = Gravity.CENTER_HORIZONTAL
                                add(SkinPreview(app, skin, skin == game.skin), MATCH, app.dp(230))
                                add(app.text(skin.title, 14f, Color.WHITE, 780, 1), WRAP, WRAP, top = 8)
                                val open = app.premium.owned || scores.bought(skin)
                                add(app.text(if (skin == game.skin) "In use" else if (open) "Tap to use" else if (skin.price < 0) "Premium" else "%,d coins or premium".format(skin.price),
                                    11f, 0xFFFFC53D.toInt(), 600, 1), WRAP, WRAP)
                                contentDescription = skin.title + " theme"
                                setOnClickListener { chooseSkin(skin) }
                            }, 0, WRAP, 1f, left = if (i == 0) 0 else 12)
                        }
                        if (pair.size == 1) add(View(app), 0, 1, 1f, left = 12)
                    }, top = 16)
                }
            }
            add(android.widget.ScrollView(app).apply { isVerticalScrollBarEnabled = false; addView(list) }, MATCH, 0, 1f, top = 8)
        }
    }

    private fun chooseSkin(skin: GameSkin) {
        fun use() {
            scores.skin = skin
            showReady()
        }
        if (app.premium.owned || scores.bought(skin)) use()
        else if (skin.price < 0) app.sheets.confirm("Get ${skin.title}",
            "This skin comes with premium (${app.premium.price}), along with every other skin.",
            "Go premium") { app.premium.buy() }
        else if (scores.coins >= skin.price) app.sheets.confirm("Unlock ${skin.title}?",
            "It costs ${"%,d".format(skin.price)} coins and is yours to keep.", "Unlock") { if (scores.buy(skin)) use() }
        else app.sheets.confirm("Get ${skin.title}",
            "Earn ${"%,d".format(skin.price - scores.coins)} more coins by playing, or unlock every skin with premium (${app.premium.price}).",
            "Go premium") { app.premium.buy() }
    }

    private fun levelChip(label: String, selected: Boolean, onClick: () -> Unit): TextView =
        app.text(label, 13.5f, Color.WHITE, if (selected) 780 else 600, 1).apply {
            gravity = Gravity.CENTER
            setPadding(app.dp(20), 0, app.dp(20), 0)
            val face = if (selected) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(game.laneColorOf(1), game.laneColorOf(3))).apply { cornerRadius = app.dp(20).toFloat() }
            else app.box(alpha(Color.WHITE, 28), 20)
            pressable(face, 20, onClick)
        }

    private fun gameButton(label: String, filled: Boolean, onClick: () -> Unit): TextView =
        app.text(label, 16f, Color.WHITE, 760, 1).apply {
            gravity = Gravity.CENTER
            val face = if (filled) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(game.laneColorOf(1), game.laneColorOf(3))).apply { cornerRadius = app.dp(27).toFloat() }
            else app.box(alpha(Color.WHITE, 30), 27)
            pressable(face, 27, onClick)
        }
}
