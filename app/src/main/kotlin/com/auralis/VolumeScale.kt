package com.auralis

import android.media.AudioManager
import kotlin.math.roundToInt

/**
 * One volume scale from 0 to 200 percent, like the volume on the phone but with room to go louder.
 *
 * 0 to 100 percent is the phone's music volume and nothing else. From 100 to 200 percent the phone stays at full
 * volume and the Volume boost gain rises from 0 dB to [SoundPresets.MAX_BOOST_DB]: the same boost that used to have
 * its own slider in the effects page. So 150 percent is half of the boost. The boost only exists while the phone is
 * at full volume.
 */
internal object VolumeScale {
    const val FULL_PERCENT = 100
    const val MAX_PERCENT = 200

    /** Colour of the slider and the volume label above 100 percent. */
    val BOOST_COLOR: Int = 0xFFFF9F0A.toInt()

    /** The boost gain at [percent] of the scale: none up to 100 percent. */
    fun boostDbAt(percent: Int): Float =
        (percent.coerceIn(FULL_PERCENT, MAX_PERCENT) - FULL_PERCENT) / 100f * SoundPresets.MAX_BOOST_DB

    /** The phone volume step that stands for [percent] (0 to 100) when the phone has [systemMax] steps. */
    fun systemIndexAt(percent: Int, systemMax: Int): Int =
        (percent.coerceIn(0, FULL_PERCENT) * systemMax / 100f).roundToInt().coerceIn(0, systemMax)

    /** Where the volume stands on the 0 to 200 scale. The boost only counts while the phone is at full volume. */
    fun percentOf(systemIndex: Int, systemMax: Int, boostDb: Float): Int {
        if (systemMax <= 0) return 0
        if (systemIndex < systemMax) return (systemIndex * 100f / systemMax).roundToInt().coerceIn(0, FULL_PERCENT - 1)
        val over = (boostDb / SoundPresets.MAX_BOOST_DB * 100f).roundToInt().coerceIn(0, 100)
        return FULL_PERCENT + over
    }

    /** One press of a volume button past full volume is as big as one step of the phone volume. */
    fun keyStepDb(systemMax: Int): Float = if (systemMax <= 0) 0f else SoundPresets.MAX_BOOST_DB / systemMax

    fun steppedBoostDb(current: Float, up: Boolean, systemMax: Int): Float {
        val max = SoundPresets.MAX_BOOST_DB
        val next = current + if (up) keyStepDb(systemMax) else -keyStepDb(systemMax)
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
    val audio = musicAudio() ?: return
    val current = service ?: return
    val p = percent.coerceIn(0, VolumeScale.MAX_PERCENT)
    val boost = VolumeScale.boostDbAt(p)
    val index = VolumeScale.systemIndexAt(p, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    // Going down, the boost is taken off before the phone volume drops; going up, the phone gets to full first.
    if (boost == 0f && current.sound.boostDb != 0f) {
        current.sound.boostDb = 0f
        current.soundChanged(SoundPart.OUTPUT)
    }
    if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != index) audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    if (boost > 0f && current.sound.boostDb != boost) {
        current.sound.boostDb = boost
        current.soundChanged(SoundPart.OUTPUT)
    }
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
    when {
        up && atFull && boost >= SoundPresets.MAX_BOOST_DB - 0.001f -> {
            toast("Volume 200% is the loudest")
            return true
        }
        up && atFull || !up && boost > 0f -> {
            current.sound.boostDb = VolumeScale.steppedBoostDb(boost, up, max)
            current.soundChanged(SoundPart.OUTPUT)
            toast("Volume ${volumePercent()}%" + if (current.sound.boostDb > 0f) " · boosted" else "")
            return true
        }
    }
    return false
}
