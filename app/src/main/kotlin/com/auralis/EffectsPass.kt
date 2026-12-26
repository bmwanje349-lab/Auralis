package com.auralis

import android.content.Context

/**
 * Who may use bass boost and the stereo widener. Both are free for the first [UseDays.EFFECTS_FREE_DAYS] days of use;
 * after that they need premium, or an ad. Each has its own ad, which opens that one only. What an ad opens is kept
 * in memory only, so it lasts until the app is
 * fully closed: not when it merely goes to the background, or plays on there.
 */
internal enum class PaidEffect(val title: String) { BASS("Virtual Bass Boost"), WIDE("Stereo widener") }

internal object EffectsPass {
    @Volatile private var bassWatched = false
    @Volatile private var wideWatched = false
    /** The app was swiped away from the recent apps; the pass ends once the player stops too. */
    @Volatile var swipedAway = false

    fun allows(premium: Boolean, useDays: Int, watched: Boolean): Boolean =
        premium || watched || !UseDays.effectsNeedPass(useDays)

    fun watched(effect: PaidEffect): Boolean = if (effect == PaidEffect.BASS) bassWatched else wideWatched

    fun open(context: Context, effect: PaidEffect): Boolean =
        allows(Premium.isOwned(context), Prefs(context).useDays, watched(effect))

    fun adEarned(effect: PaidEffect) {
        if (effect == PaidEffect.BASS) bassWatched = true else wideWatched = true
    }

    fun end() {
        bassWatched = false
        wideWatched = false
    }
}
