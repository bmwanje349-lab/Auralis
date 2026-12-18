package com.auralis

import android.content.Context
import android.content.res.Configuration
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fits the hand-built pages to the phone they run on.
 *
 * Every page is laid out in dp for a phone of at least [MIN_WIDTH_DP] x [MIN_HEIGHT_DP]. A small phone, or one
 * set to "Large" or "Largest" display size, has fewer dp than that: rows then run past the edge and the
 * player's lower rows and cover are cut off. [fit] gives such a phone a slightly smaller dp so the same
 * layout fits whole. A phone that is already big enough is not touched. The font size is also held to
 * [MAX_FONT_SCALE], because the fixed-height rows cannot grow with it.
 *
 * [factor] and [dpi] are plain arithmetic so they can be unit tested.
 */
internal object UiScale {
    const val MIN_WIDTH_DP = 360f
    const val MIN_HEIGHT_DP = 560f
    const val MAX_FONT_SCALE = 1.15f

    /** Never shrink the pages by more than this, however small the screen. */
    const val FLOOR = 0.7f

    /** 1 when the screen is big enough, otherwise the share of today's dp that makes it big enough. */
    fun factor(widthDp: Int, heightDp: Int): Float {
        if (widthDp <= 0 || heightDp <= 0) return 1f
        return min(1f, min(widthDp / MIN_WIDTH_DP, heightDp / MIN_HEIGHT_DP)).coerceAtLeast(FLOOR)
    }

    /** The density to use: [current] when nothing needs to shrink. */
    fun dpi(current: Int, factor: Float): Int =
        if (factor >= 1f || current <= 0) current else (current * factor).roundToInt().coerceAtLeast(1)

    fun fit(base: Context): Context {
        val old = base.resources.configuration
        val config = Configuration(old)
        var changed = false
        if (config.fontScale > MAX_FONT_SCALE) {
            config.fontScale = MAX_FONT_SCALE
            changed = true
        }
        val dpi = dpi(old.densityDpi, factor(old.screenWidthDp, old.screenHeightDp))
        if (dpi != old.densityDpi) {
            // Fewer pixels per dp means more dp on the same screen.
            val grow = old.densityDpi.toFloat() / dpi
            config.densityDpi = dpi
            config.screenWidthDp = (old.screenWidthDp * grow).roundToInt()
            config.screenHeightDp = (old.screenHeightDp * grow).roundToInt()
            config.smallestScreenWidthDp = (old.smallestScreenWidthDp * grow).roundToInt()
            changed = true
        }
        return if (changed) base.createConfigurationContext(config) else base
    }
}
