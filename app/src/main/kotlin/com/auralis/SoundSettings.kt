package com.auralis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One curve for the ten-band equalizer; [gains] are dB for [SoundPresets.BAND_FREQUENCIES]. */
internal class EqPreset(val name: String, val gains: FloatArray, val userMade: Boolean = false)

internal object SoundPresets {
    const val BAND_COUNT = 10
    const val MAX_GAIN_DB = 12f
    const val MAX_TONE_DB = 9f
    /** The full Bass knob. The setting is stored on this scale (as before, so saved settings keep their place), and the
     *  page shows it as a percentage. The engine gets it as an amount from 0 to 1 (see BassTone). There is no cut side. */
    const val MAX_BASS_DB = 15f
    /** The whole Volume boost at 200 percent: 9 dB by 150 percent, then 6 dB more (see VolumeScale). */
    const val MAX_BOOST_DB = 15f
    /** The old built-in flat curve. It is no longer a preset: saved settings that used it now read as Custom. */
    const val FLAT = "Flat"
    const val CUSTOM = "Custom"

    val BAND_FREQUENCIES = intArrayOf(32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val BAND_LABELS = arrayOf("32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

    /** First band is a low shelf, last band is a high shelf, the rest are peaking filters. */
    fun bandType(index: Int): Int = when (index) {
        0 -> 4
        BAND_COUNT - 1 -> 5
        else -> 3
    }

    fun bandQ(index: Int): Double = if (index == 0 || index == BAND_COUNT - 1) 0.7 else 1.3

    private fun preset(name: String, vararg g: Int) = EqPreset(name, FloatArray(BAND_COUNT) { g[it].toFloat() })

    val builtIn: List<EqPreset> = listOf(
        preset("Bass lover", 6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
        preset("Bright", 0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
        preset("Vocal", -2, -2, -1, 1, 3, 4, 3, 1, 0, -1),
        preset("Rock", 5, 4, 3, 1, -1, -1, 1, 3, 4, 5),
        preset("Pop", -1, 1, 3, 4, 3, 0, -1, -1, 1, 2),
        preset("Hip-hop", 6, 5, 2, 3, -1, -1, 1, -1, 2, 3),
        preset("Afrobeat", 5, 5, 3, 0, -1, 1, 2, 3, 3, 3),
        preset("Reggae", 3, 5, 3, 0, -2, 0, 2, 3, 2, 2),
        preset("Electronic", 5, 4, 1, 0, -2, 2, 1, 2, 4, 5),
        preset("Gospel", 3, 3, 2, 1, 2, 3, 3, 2, 2, 2),
        preset("Jazz", 3, 2, 1, 2, -2, -2, 0, 1, 2, 3),
        preset("Classical", 3, 2, 1, 0, -1, -1, 0, 1, 2, 3),
        preset("Acoustic", 3, 3, 2, 1, 1, 1, 2, 3, 3, 2),
        preset("Loudness", 5, 3, 0, 0, -1, 0, 0, 1, 3, 5),
        preset("Podcast", -5, -3, -1, 1, 3, 4, 4, 2, 0, -2)
    )
}

/**
 * Makes the ten sliders mean what they show. Neighbouring bands overlap, so sending the slider values straight to the
 * filters gives more than asked for in the middle and less at the two ends. This finds the filter gains whose combined
 * curve passes through the slider value at every slider's frequency.
 */
internal object GraphicEq {
    /** Where each filter sits. The two shelves have their corners inside the range, so 32 Hz and 16 kHz get the full gain. */
    val FILTER_FREQUENCIES = intArrayOf(48, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 11500)
    private const val LIMIT = 15.0

    fun fit(sliders: FloatArray, sampleRate: Int): DoubleArray {
        val gains = DoubleArray(SoundPresets.BAND_COUNT) { sliders[it].toDouble() }
        if (sliders.all { it == 0f }) return gains
        repeat(40) {
            for (i in gains.indices) {
                val error = sliders[i] - responseDb(gains, SoundPresets.BAND_FREQUENCIES[i].toDouble(), sampleRate)
                gains[i] = (gains[i] + 0.7 * error).coerceIn(-LIMIT, LIMIT)
            }
        }
        return gains
    }

    /** The level change of all ten filters together at [hz], with the same formulas as the engine's filters. */
    fun responseDb(gains: DoubleArray, hz: Double, sampleRate: Int): Double {
        var total = 0.0
        val w = 2.0 * PI * min(hz, sampleRate * 0.49) / sampleRate
        for (i in gains.indices) {
            if (gains[i] == 0.0) continue
            val f = min(FILTER_FREQUENCIES[i], sampleRate / 2 - 1)
            val w0 = 2.0 * PI * f / sampleRate
            val c = cos(w0)
            val alpha = sin(w0) / (2.0 * SoundPresets.bandQ(i).toFloat())
            val a = 10.0.pow(gains[i] / 40.0)
            val beta = 2.0 * sqrt(a) * alpha
            val k = when (SoundPresets.bandType(i)) {
                4 -> doubleArrayOf(a * ((a + 1) - (a - 1) * c + beta), 2 * a * ((a - 1) - (a + 1) * c),
                    a * ((a + 1) - (a - 1) * c - beta), (a + 1) + (a - 1) * c + beta,
                    -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - beta)
                5 -> doubleArrayOf(a * ((a + 1) + (a - 1) * c + beta), -2 * a * ((a - 1) + (a + 1) * c),
                    a * ((a + 1) + (a - 1) * c - beta), (a + 1) - (a - 1) * c + beta,
                    2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - beta)
                else -> doubleArrayOf(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
            }
            total += 10.0 * log10(power(k[0], k[1], k[2], w) / power(k[3], k[4], k[5], w))
        }
        return total
    }

    private fun power(x0: Double, x1: Double, x2: Double, w: Double): Double {
        val re = x0 + x1 * cos(w) + x2 * cos(2 * w)
        val im = x1 * sin(w) + x2 * sin(2 * w)
        return re * re + im * im
    }
}

/** Room effect choices: name, size, damping. Index 0 is off. */
internal object RoomPresets {
    val names = arrayOf("Off", "Room", "Studio", "Hall", "Arena")
    val size = doubleArrayOf(0.0, 0.2, 0.4, 0.7, 1.0)
    val damping = doubleArrayOf(0.5, 0.6, 0.45, 0.35, 0.25)
}

/** A user-defined parametric EQ band. */
internal data class ParametricBand(
    val type: Int,
    val frequency: Int,
    val q: Double,
    val gainDb: Double,
    val channel: Int,
    val enabled: Boolean
)

/** Every sound setting. Owned by the playback service so it applies even with no screen open. */
internal class SoundState {
    var eqOn = false
    var preset = SoundPresets.CUSTOM
    var gains = FloatArray(SoundPresets.BAND_COUNT)
    var bassTone = 0f
    var trebleTone = 0f
    var bassOn = false
    var bassAmount = 65
    var wideOn = false
    var wideAmount = 50
    var crossfeedOn = false
    var crossfeedAmount = 60
    var boostDb = 0f
    var noDvcMb = -600          // MBS's default headroom
    var room = 0
    var roomAmount = 35
    var balance = 0
    var mono = false
    var levelling = 0          // 0 off, 1 match songs, 2 match albums
    var bands: List<ParametricBand> = emptyList()

    fun toJson(): JSONObject = JSONObject()
        .put("eqOn", eqOn).put("eqPreset", preset)
        .put("eqGains", JSONArray().also { a -> gains.forEach { a.put(it.toDouble()) } })
        .put("bassTone", bassTone.toDouble()).put("trebleTone", trebleTone.toDouble())
        .put("bassOn", bassOn).put("bassAmount", bassAmount)
        .put("stereoOn", wideOn).put("stereoWidth", wideAmount)
        .put("crossfeedOn", crossfeedOn).put("crossfeedAmount", crossfeedAmount)
        .put("boostDb", boostDb.toDouble()).put("noDvcMb", noDvcMb).put("room", room).put("roomAmount", roomAmount)
        .put("balanceValue", balance).put("mono", mono).put("levelling", levelling)
        .put("bands", JSONArray().also { a ->
            bands.forEach { b ->
                a.put(JSONObject().put("type", b.type).put("frequency", b.frequency).put("q", b.q)
                    .put("gainDb", b.gainDb).put("channel", b.channel).put("enabled", b.enabled))
            }
        })

    companion object {
        const val MAX_CUSTOM_BANDS = 64

        fun fromJson(o: JSONObject) = SoundState().apply {
            eqOn = o.optBoolean("eqOn", false)
            preset = o.optString("eqPreset", SoundPresets.CUSTOM).let { if (it == SoundPresets.FLAT) SoundPresets.CUSTOM else it }
            val g = o.optJSONArray("eqGains")
            gains = FloatArray(SoundPresets.BAND_COUNT) {
                (g?.optDouble(it, 0.0) ?: 0.0).toFloat().coerceIn(-SoundPresets.MAX_GAIN_DB, SoundPresets.MAX_GAIN_DB)
            }
            // An older saved cut (below zero) reads as zero now: the Bass knob only boosts.
            bassTone = o.optDouble("bassTone", 0.0).toFloat().coerceIn(0f, SoundPresets.MAX_BASS_DB)
            trebleTone = o.optDouble("trebleTone", 0.0).toFloat().coerceIn(-SoundPresets.MAX_TONE_DB, SoundPresets.MAX_TONE_DB)
            bassOn = o.optBoolean("bassOn", false)
            bassAmount = o.optInt("bassAmount", 65).coerceIn(0, 100)
            wideOn = o.optBoolean("stereoOn", false)
            wideAmount = o.optInt("stereoWidth", 50).coerceIn(0, 100)
            crossfeedOn = o.optBoolean("crossfeedOn", false)
            crossfeedAmount = o.optInt("crossfeedAmount", 60).coerceIn(0, 100)
            boostDb = o.optDouble("boostDb", 0.0).toFloat().coerceIn(0f, SoundPresets.MAX_BOOST_DB)
            noDvcMb = o.optInt("noDvcMb", -600).coerceIn(-1000, 0)
            room = o.optInt("room", 0).coerceIn(0, RoomPresets.names.lastIndex)
            roomAmount = o.optInt("roomAmount", 35).coerceIn(0, 100)
            balance = o.optInt("balanceValue", 0).coerceIn(-100, 100)
            mono = o.optBoolean("mono", false)
            levelling = o.optInt("levelling", 0).coerceIn(0, 2)
            val b = o.optJSONArray("bands")
            bands = (0 until (b?.length() ?: 0)).mapNotNull { i ->
                val e = b?.optJSONObject(i) ?: return@mapNotNull null
                ParametricBand(
                    e.optInt("type", 3).coerceIn(0, 5), e.optInt("frequency", 1000).coerceIn(1, 24000),
                    e.optDouble("q", 1.0).coerceIn(0.1, 12.0), e.optDouble("gainDb", 0.0).coerceIn(-15.0, 15.0),
                    e.optInt("channel", 0).coerceIn(0, 2), e.optBoolean("enabled", true))
            }.take(MAX_CUSTOM_BANDS)
        }
    }
}

/** Remembers the listener's sound settings and their own equalizer presets. */
internal class SoundStore(context: Context) {
    private val prefs = context.getSharedPreferences("auralis.sound", Context.MODE_PRIVATE)

    fun load(): SoundState = runCatching {
        SoundState.fromJson(JSONObject(prefs.getString(KEY_STATE, "{}") ?: "{}"))
    }.getOrDefault(SoundState())

    fun save(state: SoundState) = prefs.edit().putString(KEY_STATE, state.toJson().toString()).apply()

    fun userPresets(): List<EqPreset> = runCatching {
        val o = JSONObject(prefs.getString(KEY_PRESETS, "{}") ?: "{}")
        // Newest first, so a preset that was just saved sits right next to "Custom".
        o.keys().asSequence().toList().reversed().map { name ->
            val a = o.getJSONArray(name)
            EqPreset(name, FloatArray(SoundPresets.BAND_COUNT) { a.optDouble(it, 0.0).toFloat() }, true)
        }
    }.getOrDefault(emptyList())

    /** The listener's own presets first, then the built-in ones. Presets hold the ten equalizer bands only. */
    fun allPresets(): List<EqPreset> = userPresets() + SoundPresets.builtIn

    fun saveUserPreset(name: String, gains: FloatArray?) {
        val o = runCatching { JSONObject(prefs.getString(KEY_PRESETS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        // Taking the name out first means saving over an old preset moves it to the front too.
        o.remove(name)
        if (gains != null) o.put(name, JSONArray().also { a -> gains.forEach { a.put(it.toDouble()) } })
        prefs.edit().putString(KEY_PRESETS, o.toString()).apply()
    }

    private companion object {
        const val KEY_STATE = "state_v2"
        const val KEY_PRESETS = "user_presets"
    }
}

/** Which part of the sound settings changed, so only that part is sent to the audio engine. */
internal enum class SoundPart { ALL, EQ, BASS, WIDE, OUTPUT, ROOM }

/** Sends settings to one native engine. Bass boost and stereo widening use their original mappings. */
internal class SoundApplier {
    fun apply(engine: NativeAudioEngine, s: SoundState, part: SoundPart) {
        val all = part == SoundPart.ALL
        if (all || part == SoundPart.EQ) applyEq(engine, s)
        if (all || part == SoundPart.BASS) engine.setBassBoost(s.bassOn, s.bassAmount / 100.0)
        if (all || part == SoundPart.WIDE) {
            engine.setStereoWide(s.wideOn, s.wideAmount.toDouble())
            engine.setCrossfeed(s.crossfeedOn, s.crossfeedAmount.toDouble())
        }
        if (all || part == SoundPart.OUTPUT) {
            engine.setBalance(s.balance != 0, s.balance / 100.0)
            engine.setMono(s.mono)
            val type = if (s.levelling == 0) 0 else 2
            engine.setReplayGain(type, if (s.levelling == 2) 0 else 1, 0, 0)
            engine.setMasterGainDb(0.0)
            engine.setNoDvcMb(s.noDvcMb)
            engine.setVolumeBoostDb(s.boostDb.toDouble())
        }
        if (all || part == SoundPart.ROOM) {
            if (s.room > 0) {
                engine.setReverbParameter(0, RoomPresets.size[s.room])
                engine.setReverbParameter(1, RoomPresets.damping[s.room])
                engine.setReverbParameter(2, s.roomAmount / 100.0)
            }
            engine.setReverbEnabled(s.room > 0)
        }
    }

    private fun applyEq(engine: NativeAudioEngine, s: SoundState) {
        engine.setEqVolumeMatch(s.eqOn)
        val fitted = GraphicEq.fit(s.gains, engine.sampleRate)
        for (i in 0 until SoundPresets.BAND_COUNT) {
            engine.setEqBand(i, s.eqOn, SoundPresets.bandType(i), GraphicEq.FILTER_FREQUENCIES[i],
                SoundPresets.bandQ(i), fitted[i])
        }
        // The Bass knob has its own stage in the engine: Muso's bass curve and limiter, scaled by the knob (0 to 1).
        engine.setBassTone(s.eqOn && s.bassTone > 0f, (s.bassTone / SoundPresets.MAX_BASS_DB).toDouble())
        engine.setEqBand(TONE_TREBLE, s.eqOn && s.trebleTone != 0f, 5, 7500, 0.7, s.trebleTone.toDouble())
        // Counted per engine: the playing song and the preloaded one each need removed bands switched off.
        val clear = maxOf(engine.customBandCount, s.bands.size)
        for (i in 0 until clear) {
            val b = s.bands.getOrNull(i)
            if (b == null) engine.setEqBand(FIRST_CUSTOM + i, false, 3, 1000, 1.0, 0.0)
            else engine.setEqBand(FIRST_CUSTOM + i, s.eqOn && b.enabled, b.type, b.frequency, b.q, b.gainDb, b.channel)
        }
        engine.customBandCount = s.bands.size
    }

    private companion object {
        // Band 10 used to hold the bass shelf. The Bass knob has its own stage now, so that band stays unused.
        const val TONE_TREBLE = SoundPresets.BAND_COUNT + 1
        const val FIRST_CUSTOM = SoundPresets.BAND_COUNT + 2
    }
}
