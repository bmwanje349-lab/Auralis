package com.auralis

/** How long the app is free of the banner: it is counted in days of use, not in times opened. */
internal object UseDays {
    const val BANNER_FREE_DAYS = 15

    /** Bass boost and the stereo widener are free for this many days of use, see [EffectsPass]. */
    const val EFFECTS_FREE_DAYS = 15

    fun count(days: Int, lastDay: Long, today: Long): Int = if (today == lastDay) days else days + 1

    /** True from the 16th day of use. */
    fun bannerDue(days: Int): Boolean = days > BANNER_FREE_DAYS

    /** True from the 16th day of use. */
    fun effectsNeedPass(days: Int): Boolean = days > EFFECTS_FREE_DAYS
}
