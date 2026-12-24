package com.auralis

import android.content.Context

/**
 * Who may use bass boost and the stereo widener. Both are free for the first [UseDays.EFFECTS_FREE_DAYS] days of use;
 * after that they need premium, or an ad. What an ad opens is kept in memory only, so it lasts until the app is
 * fully closed: not when it merely goes to the background, or plays on there.
 */
internal object EffectsPass {
    @Volatile private var adWatched = false
    /** The app was swiped away from the recent apps; the pass ends once the player stops too. */
    @Volatile var swipedAway = false

    fun allows(premium: Boolean, useDays: Int, watched: Boolean): Boolean =
        premium || watched || !UseDays.effectsNeedPass(useDays)

    fun open(context: Context): Boolean =
        allows(Premium.isOwned(context), Prefs(context).useDays, adWatched)

    fun adEarned() {
        adWatched = true
    }

    fun end() {
        adWatched = false
    }
}
