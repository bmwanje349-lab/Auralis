package com.auralis

import android.widget.TextView
import android.util.TypedValue
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** The Effects page of [SoundScreen]; the Equalizer page is 0. */
internal const val SOUND_EFFECTS = 1

/** Equalizer and effects. */
internal class SoundScreen(app: MainActivity) : Screen(app) {
    private var tab = 0
    private lateinit var tabs: LinearLayout
    private lateinit var body: LinearLayout
    private var built = ""
    // Whether the Fine tuning card is open; it stays as the listener left it while the page rebuilds.
    private var fineOpen = false

    override fun create(): View = app.column {
        add(app.row {
            setPadding(dp(20), dp(14), dp(10), dp(8))
            add(app.text("Sound", 30f, Theme.c.text, 760), 0, WRAP, 1f)
            add(app.iconButton(R.drawable.ic_reset, "Reset all sound settings") { confirmReset() }, dp(44), dp(44))
        }, MATCH, dp(68))
        tabs = app.row {
            background = context.box(Theme.c.surface, 22, Theme.c.line)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        add(tabs, left = 20, right = 20, bottom = 4)
        body = app.column {
            setPadding(dp(20), dp(8), dp(20), dp(24))
            // The equalizer card reaches out into the side margin.
            clipToPadding = false
        }
        add(app.scroller(body), MATCH, 0, 1f)
        refresh()
    }

    fun showTab(index: Int) {
        tab = index
        built = ""
        refresh()
    }

    override fun refresh() {
        if (!::body.isInitialized) return
        val service = app.service
        val state = "$tab|${System.identityHashCode(service)}|${PaidEffect.values().joinToString { EffectsPass.open(app, it).toString() }}"
        if (state == built) return
        built = state
        tabs.removeAllViews()
        arrayOf("Equalizer", "Effects").forEachIndexed { i, name ->
            tabs.add(app.text(name, 14f, pillInk(if (i == tab) Theme.c.onAccent else Theme.c.muted), 700, 1).apply {
                gravity = Gravity.CENTER
                seatOnMetal()
                pressable(if (i == tab || Theme.tape) app.pillFill(i == tab, 18) else null, 18) { showTab(i) }
            }, 0, app.dp(if (Theme.tape) 42 else 38), 1f, left = if (Theme.tape) 3 else 0, right = if (Theme.tape) 3 else 0)
        }
        body.removeAllViews()
        if (service == null) {
            body.add(app.emptyState(R.drawable.ic_equalizer, "Starting the audio engine", "One moment."))
            return
        }
        if (tab == 0) equalizer(service) else effects(service)
    }

    private fun rebuild() {
        built = ""
        refresh()
    }

    private fun card(build: LinearLayout.() -> Unit): LinearLayout = app.column {
        background = context.box(Theme.c.surface, 24, Theme.c.line)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        build()
    }

    private fun LinearLayout.switchRow(title: String, detail: String, toggle: ToggleView) {
        add(app.row {
            add(app.column {
                add(app.text(title, 16f, Theme.c.text, 700))
                if (detail.isNotEmpty()) add(app.text(detail, 12.5f, Theme.c.muted), top = 5)
            }, 0, WRAP, 1f, right = 12)
            add(toggle, WRAP, WRAP)
        })
    }

    // Equalizer ---------------------------------------------------------

    private fun equalizer(service: PlaybackService) {
        val s = service.sound
        lateinit var eq: EqView
        lateinit var toggle: ToggleView
        val presetBox = app.column()
        val presets = service.soundStore.allPresets()

        fun fillPresets() {
            presetBox.removeAllViews()
            val chips = ArrayList<View>()
            var selected: View? = null
            // "Custom" always leads; the listener's own presets come straight after it, then the built-in ones.
            val custom = app.chip("Custom", s.eqOn && s.preset == SoundPresets.CUSTOM) {
                s.preset = SoundPresets.CUSTOM
                s.eqOn = true
                service.soundChanged(SoundPart.EQ)
                toggle.set(true)
                eq.active = true
                fillPresets()
            }
            chips.add(custom)
            if (s.preset == SoundPresets.CUSTOM) selected = custom
            for (p in presets) {
                val isOn = s.eqOn && s.preset == p.name
                val chip = app.chip(p.name, isOn) {
                    // A preset sets the ten bands only; bass and treble stay as they are.
                    s.preset = p.name
                    s.gains = p.gains.copyOf()
                    s.eqOn = true
                    service.soundChanged(SoundPart.EQ)
                    toggle.set(true)
                    eq.active = true
                    eq.setGains(s.gains)
                    fillPresets()
                }
                if (p.userMade) chip.setOnLongClickListener {
                    app.sheets.confirm("Delete “${p.name}”?", "This removes your saved equalizer preset.", "Delete") {
                        service.soundStore.saveUserPreset(p.name, null)
                        if (s.preset == p.name) s.preset = SoundPresets.CUSTOM
                        rebuild()
                    }
                    true
                }
                if (isOn) selected = chip
                chips.add(chip)
            }
            val strip = app.strip(0, 8, chips)
            presetBox.addView(strip)
            val target = selected
            if (target != null) strip.post { strip.scrollTo((target.left - app.dp(60)).coerceAtLeast(0), 0) }
        }

        toggle = ToggleView(app, s.eqOn) { on ->
            s.eqOn = on
            service.soundChanged(SoundPart.EQ)
            eq.active = on
            fillPresets()
        }
        // Puts the ten bands back to zero. Bass and treble have their own reset.
        fun resetBands() {
            s.gains = FloatArray(SoundPresets.BAND_COUNT)
            s.preset = SoundPresets.CUSTOM
            service.soundChanged(SoundPart.EQ)
            eq.setGains(s.gains)
            fillPresets()
        }
        // A short card for the switch, so the bands start high and their frequencies show as the page opens.
        body.add(card {
            setPadding(dp(18), dp(10), dp(18), dp(10))
            add(app.row {
                gravity = Gravity.CENTER_VERTICAL
                add(app.text("Equalizer", 16f, Theme.c.text, 700), 0, WRAP, 1f)
                add(toggle, WRAP, WRAP)
            })
        })
        body.add(presetBox, top = 10)

        fun touched() {
            if (!s.eqOn) {
                s.eqOn = true
                toggle.set(true)
                eq.active = true
            }
        }
        eq = EqView(app, { band, db ->
            touched()
            s.gains[band] = db
            val wasCustom = s.preset == SoundPresets.CUSTOM
            s.preset = SoundPresets.CUSTOM
            service.soundChanged(SoundPart.EQ)
            if (!wasCustom) fillPresets()
        }, {})
        eq.setGains(s.gains)
        eq.active = s.eqOn
        fillPresets()

        // Wider than the other cards so the ten bands have room. The reset lies over the graph's top right corner,
        // in the strip the graph keeps clear for it, so it takes no height from the page.
        body.add(card {
            setPadding(dp(4), dp(6), dp(4), dp(4))
            add(FrameLayout(app).apply {
                addView(eq, FrameLayout.LayoutParams(MATCH, WRAP))
                addView(app.iconButton(R.drawable.ic_reset, "Reset equalizer", Theme.c.muted, 34, 18) { resetBands() },
                    FrameLayout.LayoutParams(app.dp(34), app.dp(34), Gravity.TOP or Gravity.END).apply { marginEnd = app.dp(6) })
            }, MATCH, WRAP)
        }, left = -12, right = -12, top = 10)

        // Presets are for the equalizer bands only, so saving sits right under them.
        body.add(app.pillButton("Save preset", R.drawable.ic_save, true) { savePreset(service) }, MATCH, app.dp(48), top = 14)

        // Fine tuning: the parametric bands, right under Save preset.
        fineTuning(service)

        fun tone(label: String, initial: Float, set: (Float) -> Unit): KnobView = KnobView(app,
            -SoundPresets.MAX_TONE_DB.toInt(), SoundPresets.MAX_TONE_DB.toInt(), initial.roundToInt(), label,
            { v -> if (v > 0) "+$v dB" else "$v dB" },
            { v -> touched(); set(v.toFloat()); service.soundChanged(SoundPart.EQ) }, { fillPresets() })
        // Bass is a one-sided boost like MBS's: 0 to 100 percent, no cut side. It shows a percentage, not dB.
        val bassKnob = KnobView(app, 0, 100, (s.bassTone / SoundPresets.MAX_BASS_DB * 100f).roundToInt(), "Bass Boost",
            { v -> "$v%" },
            { v -> touched(); s.bassTone = v / 100f * SoundPresets.MAX_BASS_DB; service.soundChanged(SoundPart.EQ) },
            { fillPresets() })
        val trebleKnob = tone("Treble", s.trebleTone) { s.trebleTone = it }
        bassKnob.labelOnTop = true
        trebleKnob.labelOnTop = true
        fun resetTone() {
            s.bassTone = 0f
            s.trebleTone = 0f
            bassKnob.value = 0
            trebleKnob.value = 0
            service.soundChanged(SoundPart.EQ)
        }
        body.add(card {
            setPadding(dp(14), dp(8), dp(14), dp(16))
            add(app.row {
                space()
                add(app.iconButton(R.drawable.ic_reset, "Reset bass and treble", Theme.c.muted, 34, 18) { resetTone() },
                    dp(34), dp(34))
            }, MATCH, dp(34))
            add(app.row {
                gravity = Gravity.CENTER
                space()
                add(bassKnob, dp(122), WRAP)
                space()
                add(trebleKnob, dp(122), WRAP)
                space()
            })
        }, top = 14)
    }

    /**
     * The parametric bands, under Save preset on the Equalizer page. The header folds away the list of bands, since there can be
     * many; the Add band button is not part of the list, so it stays in view whether the bands are folded or not.
     */
    private fun fineTuning(service: PlaybackService) {
        val s = service.sound
        body.add(card {
            val list = app.column {
                if (s.bands.isNotEmpty()) add(app.text("Tap a band to change it.", 12.5f, Theme.c.muted))
                s.bands.forEachIndexed { i, band ->
                    add(app.row {
                        add(app.column {
                            setPadding(0, dp(6), 0, dp(6))
                            add(app.text("${BAND_TYPES[band.type]} · ${band.frequency} Hz", 14f, Theme.c.text, 600, 1))
                            add(app.text("%+.1f dB · Q %.2f · %s".format(band.gainDb, band.q, CHANNELS[band.channel]),
                                12f, Theme.c.muted, 400, 1), top = 4)
                            pressable(null, 12) { bandSheet(service, i) }
                        }, 0, WRAP, 1f)
                        add(ToggleView(app, band.enabled) { on ->
                            s.bands = s.bands.toMutableList().also { it[i] = band.copy(enabled = on) }
                            service.soundChanged(SoundPart.EQ)
                            rebuild()
                        }, WRAP, WRAP)
                        add(app.iconButton(R.drawable.ic_delete, "Remove band", Theme.c.muted, 40, 20) {
                            s.bands = s.bands.toMutableList().also { it.removeAt(i) }
                            service.soundChanged(SoundPart.EQ)
                            rebuild()
                        }, dp(40), dp(40))
                    }, top = if (i == 0) 6 else 12)
                }
            }
            val arrow = app.icon(R.drawable.ic_down, Theme.c.muted).apply { rotation = if (fineOpen) 180f else 0f }
            val count = when (s.bands.size) {
                0 -> "No bands added"
                1 -> "1 band"
                else -> "${s.bands.size} bands"
            }
            add(app.row {
                setPadding(0, dp(2), 0, dp(2))
                add(app.column {
                    add(app.text("Parametric Equalizer", 16f, Theme.c.text, 700))
                    add(app.text(count, 12.5f, Theme.c.muted), top = 4)
                }, 0, WRAP, 1f)
                add(arrow, dp(24), dp(24))
                contentDescription = "Parametric Equalizer, $count"
                pressable(null, 12) {
                    fineOpen = !fineOpen
                    list.visibility = if (fineOpen) View.VISIBLE else View.GONE
                    arrow.rotation = if (fineOpen) 180f else 0f
                }
            })
            list.visibility = if (fineOpen) View.VISIBLE else View.GONE
            add(list)
            if (s.bands.size < SoundState.MAX_CUSTOM_BANDS) {
                add(app.pillButton("Add band", R.drawable.ic_add, false) { bandSheet(service, null) }, MATCH, dp(46), top = 14)
            }
        }, top = 14)
    }

    private fun savePreset(service: PlaybackService) {
        app.sheets.prompt("Save equalizer preset", "Preset name", "", "Save") { name ->
            val clean = name.take(28)
            when {
                clean.isEmpty() -> false
                SoundPresets.builtIn.any { it.name.equals(clean, true) } || clean.equals(SoundPresets.CUSTOM, true) ||
                    clean.equals(SoundPresets.FLAT, true) -> {
                    app.toast("That name is already used")
                    false
                }
                else -> {
                    service.soundStore.saveUserPreset(clean, service.sound.gains)
                    service.sound.preset = clean
                    service.sound.eqOn = true
                    service.soundChanged(SoundPart.EQ)
                    rebuild()
                    true
                }
            }
        }
    }

    // Effects ------------------------------------------------------------

    private fun effects(service: PlaybackService) {
        val s = service.sound
        val bassOpen = EffectsPass.open(app, PaidEffect.BASS)
        val wideOpen = EffectsPass.open(app, PaidEffect.WIDE)
        if (!bassOpen || !wideOpen) app.ads.loadRewarded()

        // A locked card only offers the two ways in; its saved setting waits underneath.
        fun locked(effect: PaidEffect, amount: Int): View = card {
            val title = effect.title
            setPadding(dp(10), dp(16), dp(10), dp(14))
            gravity = Gravity.CENTER_HORIZONTAL
            add(app.text(title, 15f, Theme.c.text, 700, 1).apply { fitOneLine() }, MATCH, dp(22))
            add(KnobView(app, 0, 100, amount, "Strength", { "$it%" }, {}).apply {
                active = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, dp(124), WRAP, top = 12)
            add(app.pillButton("Watch ad", R.drawable.ic_play, true) {}.apply {
                minimumHeight = dp(36)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }, WRAP, dp(36), top = 8)
        }.let { inside ->
            FrameLayout(app).apply {
                addView(inside, FrameLayout.LayoutParams(MATCH, MATCH))
                // Lies over the knob, so a touch anywhere on the card asks instead of turning it.
                addView(View(app).apply {
                    contentDescription = "${effect.title} is locked. Watch an ad to unlock"
                    pressable(null, 24) { app.offerEffectsPass(effect) { rebuild() } }
                }, FrameLayout.LayoutParams(MATCH, MATCH))
            }
        }

        fun dial(title: String, on: Boolean, amount: Int, setOn: (Boolean) -> Unit, setAmount: (Int) -> Unit,
                 part: SoundPart, blinks: Boolean = false, touched: () -> Unit = {}): LinearLayout {
            lateinit var knob: KnobView
            lateinit var toggle: ToggleView
            toggle = ToggleView(app, on) { value ->
                setOn(value)
                knob.active = value
                service.soundChanged(part)
            }
            knob = KnobView(app, 0, 100, amount, "Strength", { "$it%" }, { v ->
                setAmount(v)
                if (!toggle.checked) {
                    toggle.set(true)
                    setOn(true)
                    knob.active = true
                }
                service.soundChanged(part)
            })
            knob.active = on
            val heading = app.text(title, 15f, Theme.c.text, 700, 1).apply { fitOneLine() }
            if (!blinks) return card {
                setPadding(dp(10), dp(16), dp(10), dp(14))
                gravity = Gravity.CENTER_HORIZONTAL
                add(heading, MATCH, dp(22))
                add(knob, dp(124), WRAP, top = 12)
                add(toggle, WRAP, WRAP, top = 8)
            }
            // This card blinks light green until the listener first touches it, then keeps its own colours.
            val shape = app.box(Theme.c.surface, 24, Theme.c.line)
            lateinit var blink: Blink
            val watched = TouchWatch(app) {
                blink.stop()
                touched()
            }.apply {
                orientation = LinearLayout.VERTICAL
                background = shape
                setPadding(dp(10), dp(16), dp(10), dp(14))
                gravity = Gravity.CENTER_HORIZONTAL
                add(heading, MATCH, dp(22))
                add(knob, dp(124), WRAP, top = 12)
                add(toggle, WRAP, WRAP, top = 8)
            }
            blink = Blink(watched) { t ->
                if (t == 0f) {
                    shape.setColor(Theme.c.surface)
                    shape.setStroke(app.dp(1), Theme.c.line)
                    heading.setTextColor(Theme.c.text)
                } else {
                    shape.setColor(blend(Theme.c.surface, HINT_GREEN, 0.16f * t))
                    shape.setStroke(app.dp(1) + (app.dpf(2.5f) * t).toInt(), blend(Theme.c.line, HINT_GREEN, t))
                    heading.setTextColor(blend(Theme.c.text, HINT_GREEN, t))
                }
            }
            blink.start()
            return watched
        }
        body.add(app.row {
            gravity = Gravity.TOP
            // Each card stands on its own: one can be open while the other still waits for its ad.
            if (!bassOpen) add(locked(PaidEffect.BASS, s.bassAmount), 0, MATCH, 1f, right = 6)
            else add(dial(PaidEffect.BASS.title, s.bassOn, s.bassAmount, { s.bassOn = it }, { s.bassAmount = it }, SoundPart.BASS,
                blinks = SoundHints.bassBlinks(app.prefs.bassHintDone), touched = { app.prefs.bassHintDone = true }),
                0, MATCH, 1f, right = 6)
            if (!wideOpen) add(locked(PaidEffect.WIDE, s.wideAmount), 0, MATCH, 1f, left = 6)
            else add(dial("Stereo widener", s.wideOn, s.wideAmount, { s.wideOn = it }, { s.wideAmount = it }, SoundPart.WIDE,
                blinks = SoundHints.widenerBlinks(app.prefs.wideHintDone), touched = {
                    app.prefs.wideHintDone = true
                    // The first touch of the blinking widener says what suits it; the message goes away by itself.
                    app.toast("Headphones recommended")
                }),
                0, MATCH, 1f, left = 6)
        })

        // Crossfeed, for headphones
        body.add(card {
            val label = app.text("Amount ${s.crossfeedAmount}%", 13f, Theme.c.muted, 600)
            val toggle = ToggleView(app, s.crossfeedOn) {
                s.crossfeedOn = it
                service.soundChanged(SoundPart.WIDE)
            }
            add(app.row {
                add(app.text("Headphone crossfeed", 16f, Theme.c.text, 700), 0, WRAP, 1f)
                add(toggle, WRAP, WRAP)
            })
            add(label, top = 12)
            add(SliderView(app, 0, 100, s.crossfeedAmount, { v ->
                s.crossfeedAmount = v
                label.text = "Amount $v%"
                if (!toggle.checked) {
                    toggle.set(true)
                    s.crossfeedOn = true
                }
                service.soundChanged(SoundPart.WIDE)
            }), top = 2)
        }, top = 12)

        // Headroom: 0.5 dB steps from -10 dB to 0 dB
        val headLabel = app.text("", 14f, Theme.c.accent, 700)
        fun headText() { headLabel.text = "%.1f dB".format(s.noDvcMb / 100f) }
        headText()
        body.add(card {
            add(app.row {
                add(app.text("Headroom", 16f, Theme.c.text, 700), 0, WRAP, 1f)
                add(headLabel, WRAP, WRAP)
            })
            add(SliderView(app, -20, 0, s.noDvcMb / 50, { v ->
                s.noDvcMb = v * 50
                headText()
                service.soundChanged(SoundPart.OUTPUT)
            }), top = 6)
        }, top = 12)

        // Room effect
        body.add(card {
            add(app.text("Mode", 16f, Theme.c.text, 700))
            add(app.strip(0, 8, RoomPresets.names.mapIndexed { i, name ->
                app.chip(name, s.room == i) {
                    s.room = i
                    service.soundChanged(SoundPart.ROOM)
                    rebuild()
                }
            }), top = 12)
            if (s.room > 0) {
                val label = app.text("Amount ${s.roomAmount}%", 13f, Theme.c.muted, 600)
                add(label, top = 12)
                add(SliderView(app, 0, 100, s.roomAmount, { v ->
                    s.roomAmount = v
                    label.text = "Amount $v%"
                    service.soundChanged(SoundPart.ROOM)
                }), top = 2)
            }
        }, top = 12)

        // Balance and mono
        fun balanceText(v: Int) = when {
            v == 0 -> "Centre"
            v < 0 -> "Left ${-v}%"
            else -> "Right $v%"
        }
        val balanceLabel = app.text(balanceText(s.balance), 14f, Theme.c.accent, 700)
        body.add(card {
            add(app.row {
                add(app.text("Balance", 16f, Theme.c.text, 700), 0, WRAP, 1f)
                add(balanceLabel, WRAP, WRAP)
            })
            add(SliderView(app, -100, 100, s.balance, { v ->
                s.balance = v
                balanceLabel.text = balanceText(v)
                service.soundChanged(SoundPart.OUTPUT)
            }), top = 4)
            switchRow("Mono", "", ToggleView(app, s.mono) {
                s.mono = it
                service.soundChanged(SoundPart.OUTPUT)
            })
        }, top = 12)

        // Levelling
        body.add(card {
            add(app.text("Volume levelling", 16f, Theme.c.text, 700))
            add(app.text(LEVELLING_ABOUT, 12.5f, Theme.c.muted), top = 6)
            add(app.strip(0, 8, arrayOf("Off", "Each song", "Whole albums").mapIndexed { i, name ->
                app.chip(name, s.levelling == i) {
                    s.levelling = i
                    service.soundChanged(SoundPart.OUTPUT)
                    rebuild()
                }
            }), top = 12)
        }, top = 12)
    }

    /** The sheet for one parametric band: a new one when [index] is null, otherwise the band at [index] to change. */
    private fun bandSheet(service: PlaybackService, index: Int?) {
        val existing = index?.let { service.sound.bands.getOrNull(it) }
        if (index != null && existing == null) return
        var type = existing?.type ?: 3
        var channel = existing?.channel ?: 0
        fun plain(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()
        app.sheets.show { close ->
            setPadding(dp(22), 0, dp(22), dp(14))
            add(app.text(if (existing == null) "New band" else "Edit band", 19f, Theme.c.text, 760))
            fun chooser(names: Array<String>, selected: () -> Int, set: (Int) -> Unit): LinearLayout {
                val box = app.column()
                fun fill() {
                    box.removeAllViews()
                    box.addView(app.strip(0, 8, names.mapIndexed { i, n -> app.chip(n, selected() == i) { set(i); fill() } }))
                }
                fill()
                return box
            }
            add(chooser(BAND_TYPES, { type }, { type = it }), top = 14)
            add(chooser(CHANNELS, { channel }, { channel = it }), top = 10)
            val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            val frequency = app.inputField("Frequency in Hz", existing?.frequency?.toString() ?: "1000", InputType.TYPE_CLASS_NUMBER)
            val gain = app.inputField("Gain in dB (-15 to 15)", existing?.let { plain(it.gainDb) } ?: "3", number or InputType.TYPE_NUMBER_FLAG_SIGNED)
            val q = app.inputField("Width (Q, 0.1 to 12)", existing?.let { plain(it.q) } ?: "1.0", number)
            fun field(label: String, view: View) {
                add(app.text(label, 12.5f, Theme.c.muted, 600), top = 12)
                add(view, top = 6)
            }
            field("Frequency (Hz)", frequency)
            field("Gain (dB)", gain)
            field("Width (Q)", q)
            add(app.pillButton(if (existing == null) "Add band" else "Save band", null, true) {
                val f = frequency.text.toString().toIntOrNull()
                val g = gain.text.toString().toDoubleOrNull()
                val w = q.text.toString().toDoubleOrNull()
                if (f == null || f !in 20..20000) app.toast("Frequency must be 20 to 20000 Hz")
                else if (g == null || g < -15.0 || g > 15.0) app.toast("Gain must be -15 to 15 dB")
                else if (w == null || w < 0.1 || w > 12.0) app.toast("Q must be 0.1 to 12")
                else {
                    val s = service.sound
                    if (existing == null || index == null) {
                        s.bands = s.bands + ParametricBand(type, f, w, g, channel, true)
                        s.eqOn = true
                        fineOpen = true
                    } else if (index in s.bands.indices) {
                        // Changing a band keeps it switched on or off as it was.
                        s.bands = s.bands.toMutableList().also { it[index] = ParametricBand(type, f, w, g, channel, existing.enabled) }
                    }
                    service.soundChanged(SoundPart.EQ)
                    close()
                    rebuild()
                }
            }, MATCH, dp(48), top = 18)
        }
    }

    private fun confirmReset() {
        val service = app.service ?: return
        app.sheets.confirm("Reset sound?", "Turns off every effect and puts the equalizer back to flat. Your saved presets stay.", "Reset") {
            service.replaceSound(SoundState())
            rebuild()
        }
    }

    private companion object {
        val BAND_TYPES = arrayOf("Low-pass", "High-pass", "Band-pass", "Peaking", "Low shelf", "High shelf")
        val CHANNELS = arrayOf("Both", "Left", "Right")
        const val LEVELLING_ABOUT = "Levels songs that have volume tags."
    }
}

/** Centres a card's title and shrinks it when the card is too narrow for it. */
private fun TextView.fitOneLine() {
    gravity = Gravity.CENTER
    setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, TypedValue.COMPLEX_UNIT_SP)
}
