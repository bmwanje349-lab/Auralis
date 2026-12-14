package com.auralis

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** Theme and colour choices, shared by Settings and the welcome page. */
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
            background = context.gradient(Theme.swatch(i), Theme.partner(i), 20)
            if (chosen) {
                setImageResource(R.drawable.ic_check)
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

    private fun LinearLayout.link(icon: Int, title: String, detail: String, onClick: () -> Unit) {
        add(app.row {
            minimumHeight = dp(56)
            add(app.icon(icon, Theme.c.accent), dp(22), dp(22), right = 16)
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
            label("Theme")
            add(app.themeChips(), top = 10)
            label("Colour")
            add(app.accentSwatches(), top = 12, bottom = 12)
        }

        section("Player") {
            toggle("Visualizer", "Bars that move with the music", prefs.visualizer) { prefs.visualizer = it }
            toggle("Keep screen on", "While the full player is open", prefs.keepScreenOn) { prefs.keepScreenOn = it }
        }

        val service = app.service
        if (service != null) section("Playback") {
            val t = service.getTransitionSettings()
            fun change(next: (PowerampTransitionSettings) -> PowerampTransitionSettings) {
                service.setTransitionSettings(next(service.getTransitionSettings()))
            }
            label("Crossfade between songs", "Blend the end of one song into the next")
            val mode = when (t.autoAdvanceFading) {
                PowerampTransitionSettings.AUTO_ALL_SONGS -> 1
                PowerampTransitionSettings.AUTO_SHUFFLED_SONGS -> 2
                else -> 0
            }
            add(app.strip(0, 8, arrayOf("Off", "Always", "Only on shuffle").mapIndexed { i, name ->
                app.chip(name, mode == i) {
                    change {
                        it.copy(autoAdvanceFading = intArrayOf(PowerampTransitionSettings.AUTO_NO_FADING,
                            PowerampTransitionSettings.AUTO_ALL_SONGS, PowerampTransitionSettings.AUTO_SHUFFLED_SONGS)[i])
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
            link(R.drawable.ic_speed, "Playback speed", speedLabel(service.playbackSpeed())) { app.speedSheet() }
            link(R.drawable.ic_timer, "Sleep timer", "Pause the music after a while") { app.sleepSheet() }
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

        section("Lyrics") {
            toggle("Find lyrics online",
                "Looks up your songs on LRCLIB and lyrics.ovh by title, artist, album and length, automatically. Lyrics that are found are saved on this phone.",
                prefs.onlineLyrics) {
                prefs.onlineLyrics = it
                if (it) LyricsEngine.kick(app)
                app.lyricsChanged()
            }
            val allowed = prefs.lyricsFolders.size
            link(R.drawable.ic_folder, "Lyric files",
                if (allowed == 0) "Allow a folder so .lrc and .txt files next to your songs are found"
                else "$allowed folder${if (allowed == 1) "" else "s"} allowed") { lyricFolders() }
            link(R.drawable.ic_delete, "Clear saved online lyrics", "Removes lyrics fetched online. Lyrics you added stay.") { clearOnlineLyrics() }
        }

        section("Artwork") {
            toggle("Find covers online",
                "A song with no cover of its own is looked up on Deezer, iTunes and MusicBrainz by its artist and title. Covers that are found are saved on this phone.",
                prefs.onlineArtwork) {
                prefs.onlineArtwork = it
                if (it) MetaEngine.kick(app)
            }
            toggle("Wi-Fi only", "Does not look for covers, or lyrics for your whole library, while you are on mobile data.", prefs.onlineWifiOnly) {
                prefs.onlineWifiOnly = it
                if (!it) {
                    MetaEngine.kick(app)
                    LyricsEngine.kick(app)
                }
            }
            link(R.drawable.ic_refresh, "Look for covers again", "Tries the songs that had no cover once more") {
                MetaEngine.lookAgain(app)
                app.toast("Looking for covers")
            }
            link(R.drawable.ic_delete, "Clear covers found online", "Covers inside your songs stay") {
                MetaEngine.clearDownloaded(app)
                app.listsChanged()
                app.toast("Online covers cleared")
            }
        }

        section("About") {
            label("Auralis ${app.versionName()}", "Your music stays on your phone. No account and no tracking. Lyrics and covers are only looked up online while you leave those on. The Music page goes online only when you open it; your country is worked out on the phone to pick the charts.")
            link(R.drawable.ic_info, "Font licence", "Plus Jakarta Sans, SIL Open Font License") { fontLicence() }
        }
    }

    private fun clearOnlineLyrics() {
        val removed = LyricsStore.clearOnline(app)
        app.toast(if (removed == 0) "No saved online lyrics" else "Saved online lyrics cleared")
        app.lyricsChanged()
    }

    private fun folderLabel(tree: String): String = runCatching {
        val id = DocumentsContract.getTreeDocumentId(Uri.parse(tree))
        val path = id.substringAfter(':', "").ifBlank { "Whole storage" }
        if (id.substringBefore(':') == "primary") path else "$path (memory card)"
    }.getOrDefault("Allowed folder")

    private fun lyricFolders() {
        app.sheets.show { close ->
            setPadding(dp(22), 0, dp(22), dp(14))
            add(app.text("Lyric files", 19f, Theme.c.text, 780))
            add(app.text("Android only lets Auralis read .lrc and .txt files in folders you allow. Choose the folder that holds your music.",
                13f, Theme.c.muted), top = 6, bottom = 8)
            for (tree in app.prefs.lyricsFolders) {
                add(app.row {
                    minimumHeight = dp(52)
                    add(app.text(folderLabel(tree), 14f, Theme.c.text, 650, 2), 0, WRAP, 1f, right = 12)
                    add(app.iconButton(R.drawable.ic_delete, "Stop reading this folder") {
                        runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        app.prefs.lyricsFolders = app.prefs.lyricsFolders - tree
                        close()
                        app.lyricsChanged()
                        refresh()
                    }, dp(44), dp(44))
                })
            }
            add(app.pillButton("Allow a folder", R.drawable.ic_folder, true) {
                close()
                app.pickFolder(REQUEST_LYRICS_FOLDER)
            }, MATCH, dp(48), top = 14)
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

    private fun fontLicence() {
        val text = runCatching { app.assets.open("licenses/PlusJakartaSans-OFL.txt").bufferedReader().use { it.readText() } }
            .getOrDefault("SIL Open Font License 1.1")
        app.sheets.show { _ ->
            setPadding(dp(22), 0, dp(22), dp(14))
            add(app.text(text, 12f, Theme.c.muted))
        }
    }
}

/** The first thing a new listener sees. */
internal fun MainActivity.welcomePage(top: Int, bottom: Int, done: () -> Unit): View {
    val content = column {
        setPadding(dp(28), top + dp(28), dp(28), bottom + dp(20))
        gravity = Gravity.CENTER_HORIZONTAL
        add(android.widget.ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher)
            elevation = dpf(12f)
        }, dp(96), dp(96), top = 12)
        add(text("Auralis", 36f, Theme.c.text, 780).apply { gravity = Gravity.CENTER }, top = 22)
        add(text("Your music, sounding its best.", 15f, Theme.c.muted, 600).apply { gravity = Gravity.CENTER }, top = 8)
        fun feature(icon: Int, from: Int, to: Int, title: String, detail: String) {
            add(row {
                add(iconTile(icon, from, to, 16, 13), dp(50), dp(50), right = 16)
                add(column {
                    add(text(title, 15.5f, Theme.c.text, 780))
                    add(text(detail, 13f, Theme.c.muted), top = 4)
                }, 0, WRAP, 1f)
            }, top = 22)
        }
        feature(R.drawable.ic_equalizer, 0xFFFF5A8A.toInt(), 0xFFC026A8.toInt(), "Sound you can shape",
            "Equalizer, bass boost and stereo widener")
        feature(R.drawable.ic_library, 0xFF8B6CFF.toInt(), 0xFF4B35C9.toInt(), "Everything in its place",
            "Albums, artists, playlists, folders and search")
        feature(R.drawable.ic_headphones, 0xFF22B8E8.toInt(), 0xFF2563D9.toInt(), "Made for listening",
            "Crossfade, lyrics, sleep timer and a home-screen player")
        add(text("Pick your look", 13f, Theme.c.muted, 700), top = 30)
        add(accentSwatches(), MATCH, WRAP, top = 12)
        add(themeChips(), WRAP, WRAP, top = 14)
        add(pillButton("Get started", null, true, done), MATCH, dp(54), top = 28)
        add(text("Auralis asks for permission to read your audio files. Your music never leaves your phone. To find lyrics and covers, a song's title, artist, album and length are sent online. You can switch that off in Settings.", 12f, Theme.c.muted)
            .apply { gravity = Gravity.CENTER }, top = 14)
    }
    return scroller(content).apply {
        setBackgroundColor(Theme.c.bg)
        isClickable = true
    }
}
