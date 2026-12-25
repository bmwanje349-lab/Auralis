package com.auralis

import android.media.AudioManager
import kotlin.math.roundToInt

/**
 * One volume scale from 0 to 200 percent, like the volume on the phone but with room to go louder.
 *
 * 0 to 100 percent is the phone's music volume and nothing else. From 100 to 200 percent the phone stays at full
 * volume and the Volume boost gain rises in two stretches: 100 to 150 percent adds the first [HALFWAY_BOOST_DB]
 * (9 dB, a jump that is heard straight away) and 150 to 200 percent adds the rest, up to [SoundPresets.MAX_BOOST_DB]
 * (6 dB more, 15 dB in all). Nothing turns the boosted music back down: what goes past what the No-DVC headroom
 * controls is passed on as it is, so some clipping and harshness is expected near the top. The boost only exists
 * while the phone is at full volume.
 */
internal object VolumeScale {
    const val FULL_PERCENT = 100
    const val HALFWAY_PERCENT = 150
    const val MAX_PERCENT = 200

    /** The boost gain reached at [HALFWAY_PERCENT]; the rest of [SoundPresets.MAX_BOOST_DB] comes after it. */
    const val HALFWAY_BOOST_DB = 9f

    /** Colour of the slider and the volume figure from 0 to 100 percent: the phone's own volume. */
    val SAFE_COLOR: Int = 0xFF30D158.toInt()

    /** Colour from 100 to 150 percent: the boost, up to the 9 dB that is heard straight away. */
    val BOOST_COLOR: Int = 0xFFFF9F0A.toInt()

    /** Colour past 150 percent, up to 200: the loudest stretch. The colour is the only warning; no message is shown. */
    val LOUD_COLOR: Int = 0xFFFF453A.toInt()

    /** Where the colours are pure; between two of these places one melts into the next. */
    private const val GREEN_UNTIL = 75
    private const val ORANGE_AT = 125
    private const val RED_FROM = 175

    /** The colour of [percent] on the scale: green, melting into orange above the phone's volume and then into red. */
    fun colorAt(percent: Int): Int = when {
        percent <= GREEN_UNTIL -> SAFE_COLOR
        percent <= ORANGE_AT -> mix(SAFE_COLOR, BOOST_COLOR, (percent - GREEN_UNTIL) / (ORANGE_AT - GREEN_UNTIL).toFloat())
        percent < RED_FROM -> mix(BOOST_COLOR, LOUD_COLOR, (percent - ORANGE_AT) / (RED_FROM - ORANGE_AT).toFloat())
        else -> LOUD_COLOR
    }

    private fun mix(from: Int, to: Int, t: Float): Int {
        fun channel(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * t).roundToInt() shl shift
        }
        return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
    }

    private const val FIRST_STRETCH_PERCENT = (HALFWAY_PERCENT - FULL_PERCENT).toFloat()
    private const val SECOND_STRETCH_PERCENT = (MAX_PERCENT - HALFWAY_PERCENT).toFloat()
    private const val SECOND_STRETCH_DB = SoundPresets.MAX_BOOST_DB - HALFWAY_BOOST_DB

    /** The boost gain at [percent] of the scale: none up to 100 percent. */
    fun boostDbAt(percent: Int): Float = boostDbAtPercent(percent.toFloat())

    private fun boostDbAtPercent(percent: Float): Float {
        val p = percent.coerceIn(FULL_PERCENT.toFloat(), MAX_PERCENT.toFloat())
        return if (p <= HALFWAY_PERCENT) (p - FULL_PERCENT) / FIRST_STRETCH_PERCENT * HALFWAY_BOOST_DB
        else HALFWAY_BOOST_DB + (p - HALFWAY_PERCENT) / SECOND_STRETCH_PERCENT * SECOND_STRETCH_DB
    }

    /** Where a boost gain sits on the 100 to 200 percent stretch: the other way round from [boostDbAt]. */
    private fun percentAtBoost(boostDb: Float): Float {
        val db = boostDb.coerceIn(0f, SoundPresets.MAX_BOOST_DB)
        return if (db <= HALFWAY_BOOST_DB) FULL_PERCENT + db / HALFWAY_BOOST_DB * FIRST_STRETCH_PERCENT
        else HALFWAY_PERCENT + (db - HALFWAY_BOOST_DB) / SECOND_STRETCH_DB * SECOND_STRETCH_PERCENT
    }

    /** The phone volume step that stands for [percent] (0 to 100) when the phone has [systemMax] steps. */
    fun systemIndexAt(percent: Int, systemMax: Int): Int =
        (percent.coerceIn(0, FULL_PERCENT) * systemMax / 100f).roundToInt().coerceIn(0, systemMax)

    /** Where the volume stands on the 0 to 200 scale. The boost only counts while the phone is at full volume. */
    fun percentOf(systemIndex: Int, systemMax: Int, boostDb: Float): Int {
        if (systemMax <= 0) return 0
        if (systemIndex < systemMax) return (systemIndex * 100f / systemMax).roundToInt().coerceIn(0, FULL_PERCENT - 1)
        return percentAtBoost(boostDb).roundToInt().coerceIn(FULL_PERCENT, MAX_PERCENT)
    }

    /** One press of a volume button past full volume is as big as one step of the phone volume, on the percent scale. */
    fun keyStepPercent(systemMax: Int): Float = if (systemMax <= 0) 0f else (MAX_PERCENT - FULL_PERCENT) / systemMax.toFloat()

    /**
     * The scale the phone's own volume panel works on while the app is closed: one unit for every press of a volume
     * button, [systemMax] units for the phone volume (0 to 100 percent) and [systemMax] more for the boost (100 to 200).
     * The phone guesses that one press moves such a scale by one unit and shows that guess for a second before it shows
     * the real volume, so the scale has to be this one or the panel moves by one thing while the sound moves by another.
     */
    fun unitsOf(systemIndex: Int, systemMax: Int, boostDb: Float): Int {
        if (systemMax <= 0) return 0
        if (systemIndex < systemMax) return systemIndex.coerceIn(0, systemMax)
        val boosted = ((percentAtBoost(boostDb) - FULL_PERCENT) * systemMax / FULL_PERCENT).roundToInt()
        return (systemMax + boosted).coerceIn(systemMax, 2 * systemMax)
    }

    /** The phone volume step at [units] on the panel's scale (see [unitsOf]). */
    fun indexAtUnits(units: Int, systemMax: Int): Int = units.coerceIn(0, maxOf(systemMax, 0))

    /** The boost gain at [units] on the panel's scale: none up to full phone volume. */
    fun boostDbAtUnits(units: Int, systemMax: Int): Float {
        if (systemMax <= 0 || units <= systemMax) return 0f
        return boostDbAtPercent(FULL_PERCENT + (units - systemMax).coerceAtMost(systemMax) * FULL_PERCENT.toFloat() / systemMax)
    }

    fun steppedBoostDb(current: Float, up: Boolean, systemMax: Int): Float {
        val max = SoundPresets.MAX_BOOST_DB
        val step = keyStepPercent(systemMax)
        val next = boostDbAtPercent(percentAtBoost(current) + if (up) step else -step)
        return when {
            next > max - 0.05f -> max
            next < 0.05f -> 0f
            else -> next
        }
    }
}

private fun MainActivity.musicAudio(): AudioManager? = getSystemService(AudioManager::class.java)

/** The volume now, on the 0 to 200 percent scale. */
internal fun MainActivity.volumePercent(): Int {
    val audio = musicAudio() ?: return 0
    return VolumeScale.percentOf(
        audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        service?.sound?.boostDb ?: 0f)
}

/** Sets the volume on the 0 to 200 percent scale: the phone volume up to 100, the boost above it. */
internal fun MainActivity.setVolumePercent(percent: Int) {
    service?.applyVolume(percent)
}

/** The same, from the service: the volume sheet uses it. */
internal fun PlaybackService.applyVolume(percent: Int) {
    val audio = getSystemService(AudioManager::class.java) ?: return
    val p = percent.coerceIn(0, VolumeScale.MAX_PERCENT)
    setVolumeState(VolumeScale.systemIndexAt(p, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), VolumeScale.boostDbAt(p))
}

/** The same, for a place on the phone's volume panel while the app is closed (see [VolumeScale.unitsOf]). */
internal fun PlaybackService.applyVolumeUnits(units: Int) {
    val audio = getSystemService(AudioManager::class.java) ?: return
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= 0) return
    setVolumeState(VolumeScale.indexAtUnits(units, max), VolumeScale.boostDbAtUnits(units, max))
}

private fun PlaybackService.setVolumeState(index: Int, boost: Float) {
    val audio = getSystemService(AudioManager::class.java) ?: return
    // Going down, the boost is taken off before the phone volume drops; going up, the phone gets to full first.
    if (boost == 0f && sound.boostDb != 0f) {
        sound.boostDb = 0f
        soundChanged(SoundPart.OUTPUT)
    }
    if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != index) audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    if (boost > 0f && sound.boostDb != boost) {
        sound.boostDb = boost
        soundChanged(SoundPart.OUTPUT)
    }
    publishVolume()
}

/**
 * One press of a volume button while the app is closed: the phone volume moves a step, and past full volume the boost
 * does, exactly as the volume buttons do inside the app.
 */
internal fun PlaybackService.stepVolume(up: Boolean) {
    val audio = getSystemService(AudioManager::class.java) ?: return
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= 0) return
    val index = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    val boost = sound.boostDb
    if (up && index < max) {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, index + 1, 0)
    } else if (up || boost > 0f) {
        val next = VolumeScale.steppedBoostDb(boost, up, max)
        if (next != boost) {
            sound.boostDb = next
            soundChanged(SoundPart.OUTPUT)
        }
    } else {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (index - 1).coerceAtLeast(0), 0)
    }
    publishVolume()
}

/**
 * The phone's volume buttons carry on past 100 percent into the boost. Returns true when the press was used here;
 * false leaves it to the phone, which moves its own volume and shows its own panel.
 */
internal fun MainActivity.volumeKey(up: Boolean): Boolean {
    val audio = musicAudio() ?: return false
    val current = service ?: return false
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= 0) return false
    val atFull = audio.getStreamVolume(AudioManager.STREAM_MUSIC) >= max
    val boost = current.sound.boostDb
    if (up && atFull || !up && boost > 0f) {
        // At 200% another press changes nothing and shows the same message again.
        current.sound.boostDb = VolumeScale.steppedBoostDb(boost, up, max)
        if (current.sound.boostDb != boost) current.soundChanged(SoundPart.OUTPUT)
        toast("Volume ${volumePercent()}%")
        return true
    }
    return false
}
