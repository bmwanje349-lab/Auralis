package com.auralis

import android.widget.ImageView
import android.widget.FrameLayout
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** One picture card for each app theme. */
internal fun MainActivity.themeCards(): View = row {
    Theme.styleNames.forEachIndexed { i, name ->
        val chosen = prefs.style == i
        val picture = FrameLayout(context).apply {
            clipToOutline = true
            background = when (i) {
                0 -> gradient(Theme.swatch(prefs.accent), Theme.partner(prefs.accent), 14, plain = true)
                else -> box(0xFF101010.toInt(), 14)
            }
            fun layer(res: Int, scale: ImageView.ScaleType, inset: Int) = addView(ImageView(context).apply {
                scaleType = scale
                setImageBitmap(Art.get(context, res))
                setPadding(dp(inset), dp(inset), dp(inset), dp(inset))
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            when (i) {
                1 -> { layer(R.drawable.bg_aurum, ImageView.ScaleType.CENTER_CROP, 0); layer(R.drawable.vinyl, ImageView.ScaleType.FIT_CENTER, 9); layer(R.drawable.knob_brass, ImageView.ScaleType.FIT_CENTER, 26) }
                2 -> { layer(R.drawable.bg_deck, ImageView.ScaleType.CENTER_CROP, 0); layer(R.drawable.cassette_shell, ImageView.ScaleType.FIT_CENTER, 7) }
                3 -> layer(R.drawable.bg_aurora, ImageView.ScaleType.CENTER_CROP, 0)
                else -> {}
            }
            foreground = box(0, 14, if (chosen) Theme.c.accent else Theme.c.line)
        }
        add(column {
            add(picture, MATCH, dp(96))
            add(text(name, 12.5f, if (chosen) Theme.c.accent else Theme.c.muted, if (chosen) 780 else 600, 1).apply { gravity = Gravity.CENTER_HORIZONTAL }, top = 7)
            contentDescription = "$name theme"
            pressable(null, 14) { if (prefs.style != i) { prefs.style = i; restyle() } }
        }, 0, WRAP, 1f, left = 3, right = 3)
    }
}

/** Theme and colour choices for Settings. */
internal fun MainActivity.themeChips(): View {
    val chosen = prefs.theme
    return strip(0, 8, Theme.themeNames.mapIndexed { i, name ->
        chip(name, chosen == i) {
            if (prefs.theme != i) {
                prefs.theme = i
                restyle()
            }
        }
    })
}

internal fun MainActivity.accentSwatches(): View = row {
    Theme.accentNames.forEachIndexed { i, name ->
        val chosen = prefs.accent == i
        val dot = android.widget.ImageView(context).apply {
            contentDescription = "$name colour"
            background = context.gradient(Theme.swatch(i), Theme.partner(i), 20, plain = true)
            if (chosen) {
                glyph(R.drawable.ic_check)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
            setOnClickListener {
                if (prefs.accent != i) {
                    prefs.accent = i
                    restyle()
                }
            }
        }
        add(dot, dp(40), dp(40))
        if (i < Theme.accentNames.lastIndex) space()
    }
}

internal class SettingsScreen(app: MainActivity) : Screen(app) {
    private lateinit var body: LinearLayout

    override fun create(): View = app.column {
        add(app.row {
            setPadding(dp(8), dp(10), dp(8), dp(4))
            add(app.iconButton(R.drawable.ic_back, "Back") { app.pop() }, dp(46), dp(46))
            add(app.text("Settings", 24f, Theme.c.text, 780, 1), 0, WRAP, 1f, left = 6)
        })
        body = app.column { setPadding(dp(20), dp(4), dp(20), dp(28)) }
        add(app.scroller(body), MATCH, 0, 1f)
        refresh()
    }

    private fun section(title: String, build: LinearLayout.() -> Unit) {
        body.add(app.text(title, 13f, Theme.c.accent, 780), left = 4, top = 20, bottom = 8)
        body.add(app.column {
            background = context.box(Theme.c.surface, 24, Theme.c.line)
            setPadding(dp(18), dp(8), dp(18), dp(8))
            build()
        })
    }

    private fun LinearLayout.label(title: String, detail: String = "") {
        add(app.text(title, 15f, Theme.c.text, 700), top = 10)
        if (detail.isNotEmpty()) add(app.text(detail, 12.5f, Theme.c.muted), top = 4)
    }

    private fun LinearLayout.toggle(title: String, detail: String, value: Boolean, set: (Boolean) -> Unit) {
        add(app.row {
            minimumHeight = dp(56)
            add(app.column {
                add(app.text(title, 15f, Theme.c.text, 700))
                if (detail.isNotEmpty()) add(app.text(detail, 12.5f, Theme.c.muted), top = 4)
            }, 0, WRAP, 1f, right = 12)
            add(ToggleView(context, value, set), WRAP, WRAP)
        }, top = 4, bottom = 4)
    }

    /** [tint] is null for an icon that brings its own colours. */
    private fun LinearLayout.link(icon: Int, title: String, detail: String, tint: Int? = Theme.c.accent,
                                  onClick: () -> Unit) {
        add(app.row {
            minimumHeight = dp(56)
            if (Theme.tape) {
                // A mark with its own colours, such as the crown, is left as it is but keeps the same column.
                val mark = if (tint != null) app.metalBadge(icon, tint.takeIf { it != Theme.c.accent })
                    else app.icon(icon).apply { imageTintList = null; setPadding(dp(7), dp(7), dp(7), dp(7)) }
                add(mark, dp(36), dp(36), right = 14)
            } else add(app.icon(icon).apply { imageTintList = tint?.let { ColorStateList.valueOf(it) } }, dp(22), dp(22), right = 16)
            add(app.column {
                add(app.text(title, 15f, Theme.c.text, 700))
                if (detail.isNotEmpty()) add(app.text(detail, 12.5f, Theme.c.muted, 400, 2), top = 4)
            }, 0, WRAP, 1f)
            add(app.icon(R.drawable.ic_chevron, Theme.c.muted), dp(16), dp(16), left = 8)
            pressable(null, 14, onClick)
        })
    }

    private fun LinearLayout.slider(title: String, value: Int, min: Int, max: Int, format: (Int) -> String, set: (Int) -> Unit) {
        val shown = app.text(format(value), 14f, Theme.c.accent, 700)
        add(app.row {
            add(app.text(title, 14f, Theme.c.text, 600), 0, WRAP, 1f)
            add(shown, WRAP, WRAP)
        }, top = 10)
        add(SliderView(context, min, max, value, { shown.text = format(it) ; set(it) }), top = 2)
    }

    override fun refresh() {
        if (!::body.isInitialized) return
        body.removeAllViews()
        val prefs = app.prefs

        section("Look") {
            label("App theme", "Aurum is a walnut turntable, Cassette a tape deck, Aurora the northern lights")
            add(app.themeCards(), top = 12, bottom = 12)
            if (prefs.style == 0) {
                label("Brightness")
                add(app.themeChips(), top = 10)
                label("Colour")
                add(app.accentSwatches(), top = 12, bottom = 12)
            }
        }

        if (app.ads.privacyOptionsRequired) section("Ads") {
            link(R.drawable.ic_check, "Ad privacy choices", "Change what you agreed to") { app.ads.showPrivacyOptions() }
        }

        section("Premium") {
            if (app.premium.owned) {
                label("You have premium", "No banner, Virtual Bass Boost and stereo widener, unlimited game songs, every game skin, continue without ads")
                if (app.premium.subscribed) link(R.drawable.ic_refresh, "Manage subscription", "Change or cancel it in Google Play") { app.premium.manage() }
            }
            else {
                link(R.drawable.ic_crown_gold, "Go premium · ${app.premium.price}",
                    "No banner, Virtual Bass Boost and stereo widener, unlimited game songs, every game skin, continue without ads", tint = null) { app.premium.buy() }
                link(R.drawable.ic_refresh, "Restore purchase", "If you bought premium before") { app.premium.restore(true) }
            }
        }

        section("Player") {
            toggle("Visualizer", "Bars that move with the music", prefs.visualizer) { prefs.visualizer = it }
            toggle("Keep screen on", "While the full player is open", prefs.keepScreenOn) { prefs.keepScreenOn = it }
        }

        val service = app.service
        if (service != null) section("Playback") {
            val t = service.getTransitionSettings()
            fun change(next: (MBSTransitionSettings) -> MBSTransitionSettings) {
                service.setTransitionSettings(next(service.getTransitionSettings()))
            }
            label("Crossfade between songs", "Blend the end of one song into the next")
            val mode = when (t.autoAdvanceFading) {
                MBSTransitionSettings.AUTO_ALL_SONGS -> 1
                MBSTransitionSettings.AUTO_SHUFFLED_SONGS -> 2
                else -> 0
            }
            add(app.strip(0, 8, arrayOf("Off", "Always", "Only on shuffle").mapIndexed { i, name ->
                app.chip(name, mode == i) {
                    change {
                        it.copy(autoAdvanceFading = intArrayOf(MBSTransitionSettings.AUTO_NO_FADING,
                            MBSTransitionSettings.AUTO_ALL_SONGS, MBSTransitionSettings.AUTO_SHUFFLED_SONGS)[i])
                    }
                    refresh()
                }
            }), top = 10)
            if (mode != 0) slider("Crossfade length", (t.crossfadeLengthMs / 1000f).roundToInt().coerceIn(1, 15), 1, 15,
                { "$it s" }) { v -> change { it.copy(crossfadeLengthMs = v * 1000) } }
            label("When you skip")
            add(app.strip(0, 8, arrayOf("Cut", "Quick blend", "Long crossfade").mapIndexed { i, name ->
                app.chip(name, t.manualAdvanceFading == i) { change { it.copy(manualAdvanceFading = i) }; refresh() }
            }), top = 10, bottom = 6)
            toggle("Soft pause and play", "Fade instead of stopping sharply", t.fadePlayPause) { v -> change { it.copy(fadePlayPause = v) } }
            toggle("Soft seeking", "Fade when you jump within a song", t.fadeSeek) { v -> change { it.copy(fadeSeek = v) } }
            slider("Pause between songs", t.trackEndSilenceMs / 500, 0, 10,
                { if (it == 0) "None" else "%.1f s".format(it / 2f) }) { v -> change { it.copy(trackEndSilenceMs = v * 500) } }
            toggle("Resume with headphones", "Carry on when they are plugged back in", prefs.resumeOnHeadset) { prefs.resumeOnHeadset = it }
        }

        section("Library") {
            val filter = LibraryFilter(app)
            label("Hide short clips", "Keeps ringtones and voice notes out of your music")
            val lengths = intArrayOf(0, 30, 60, 90, 120)
            add(app.strip(0, 8, arrayOf("Show all", "Under 30 s", "Under 1 min", "Under 1:30", "Under 2 min").mapIndexed { i, name ->
                app.chip(name, filter.minSeconds == lengths[i]) {
                    filter.minSeconds = lengths[i]
                    app.rescan(false)
                    refresh()
                }
            }), top = 10, bottom = 8)
            val hidden = filter.hiddenFolders.size
            link(R.drawable.ic_folder, "Folders", if (hidden == 0) "Choose which folders to show" else "$hidden hidden") { folders() }
            link(R.drawable.ic_refresh, "Scan for new music", songCount(Library.data.tracks.size) + " in your library") { app.rescan(true) }
            link(R.drawable.ic_note, "Open a file", "Play any audio file on this phone") { app.openFile() }
            link(R.drawable.ic_history, "Clear listening history", "Resets Recently played and Most played") { app.clearHistory() }
        }

        section("About") {
            label("MBS Player ${app.versionName()}", "Your music files stay on your phone. No account is needed. The app shows Google AdMob ads, which collect device data such as the advertising ID. Lyrics and covers are looked up online automatically. The Music page goes online only when you open it; your country is worked out on the phone to pick the charts.")
            link(R.drawable.ic_info, "Privacy policy", "What leaves your phone and why") {
                val page = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(PRIVACY_POLICY))
                runCatching { app.startActivity(page) }.onFailure { app.toast("No app can open the page") }
            }
            link(R.drawable.ic_info, "Font licence", "Plus Jakarta Sans, SIL Open Font License") { licence("licenses/PlusJakartaSans-OFL.txt", "SIL Open Font License 1.1") }
            link(R.drawable.ic_info, "Aurum font licence", "Vollkorn, SIL Open Font License") { licence("licenses/Vollkorn-OFL.txt", "SIL Open Font License 1.1") }
            link(R.drawable.ic_info, "WebRTC licence", "Limiter tables, BSD licence") { licence("licenses/WebRTC-BSD.txt", "WebRTC project authors, BSD licence") }
        }
    }

    private fun folders() {
        val filter = LibraryFilter(app)
        val hidden = filter.hiddenFolders.toMutableSet()
        val all = Library.data.allFolders
        if (all.isEmpty()) {
            app.toast("No folders found yet")
            return
        }
        app.sheets.show(onClose = {
            if (hidden != filter.hiddenFolders) {
                filter.hiddenFolders = hidden
                app.rescan(false)
                refresh()
            }
        }) { _ ->
            setPadding(dp(22), 0, dp(22), dp(14))
            add(app.text("Folders", 19f, Theme.c.text, 780))
            add(app.text("Switch off the folders you don't want in your music.", 13f, Theme.c.muted), top = 6, bottom = 8)
            for ((path, count) in all) {
                add(app.row {
                    minimumHeight = dp(60)
                    add(app.column {
                        add(app.text(path.substringAfterLast('/').ifBlank { "Storage" }, 15f, Theme.c.text, 700, 1))
                        add(app.text("${songCount(count)} · ${shortFolder(path)}", 12f, Theme.c.muted, 400, 1), top = 4)
                    }, 0, WRAP, 1f, right = 12)
                    add(ToggleView(context, path !in hidden) { on -> if (on) hidden.remove(path) else hidden.add(path) }, WRAP, WRAP)
                })
            }
        }
    }

    private fun licence(file: String, fallback: String) {
        val text = runCatching { app.assets.open(file).bufferedReader().use { it.readText() } }
            .getOrDefault(fallback)
        app.sheets.show { _ ->
            setPadding(dp(22), 0, dp(22), dp(14))
            add(app.text(text, 12f, Theme.c.muted))
        }
    }
}

private const val PRIVACY_POLICY = "https://github.com/bmwanje349-lab/Auralis/blob/feature/home-cover-deal/docs/PRIVACY.md"
