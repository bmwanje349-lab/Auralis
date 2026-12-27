package com.auralis

import android.content.Context

/** The listener's app preferences. */
internal class Prefs(context: Context) {
    private val p = context.getSharedPreferences("auralis.prefs", Context.MODE_PRIVATE)
    private fun flag(key: String, default: Boolean) = p.getBoolean(key, default)
    private fun put(key: String, value: Boolean) = p.edit().putBoolean(key, value).apply()

    var theme: Int
        get() = p.getInt("theme", 0)
        set(v) = p.edit().putInt("theme", v).apply()
    var style: Int
        // Anything else was a theme that has since been removed: back to the original.
        get() = p.getInt("style", 0).takeIf { it in 0..2 } ?: 0
        set(v) = p.edit().putInt("style", v).apply()
    var accent: Int
        get() = p.getInt("accent", 0)
        set(v) = p.edit().putInt("accent", v).apply()
    var keepScreenOn: Boolean
        get() = flag("keep_screen_on", false)
        set(v) = put("keep_screen_on", v)
    var visualizer: Boolean
        get() = flag("visualizer", true)
        set(v) = put("visualizer", v)
    var resumeOnHeadset: Boolean
        get() = flag("resume_headset", false)
        set(v) = put("resume_headset", v)
    var welcomed: Boolean
        get() = flag("welcomed", false)
        set(v) = put("welcomed", v)
    /** True once the sound button on the playback page has been tapped; until then it blinks light green. */
    var soundButtonTapped: Boolean
        get() = flag("sound_button_tapped", false)
        set(v) = put("sound_button_tapped", v)
    /** True once bass boost has been touched; until then it blinks light green on the Effects page. */
    var bassHintDone: Boolean
        get() = flag("bass_hint_done", false)
        set(v) = put("bass_hint_done", v)
    /** True once the stereo widener has been touched; until then it blinks light green on the Effects page. */
    var wideHintDone: Boolean
        get() = flag("wide_hint_done", false)
        set(v) = put("wide_hint_done", v)
    /** Days on which the app has been used. Opening it many times in one day still counts once. */
    val useDays: Int
        get() = p.getInt("use_days", 0)
    fun recordUse(today: Long) {
        val days = UseDays.count(useDays, p.getLong("last_use_day", Long.MIN_VALUE), today)
        p.edit().putInt("use_days", days).putLong("last_use_day", today).apply()
    }
    var speed: Float
        get() = p.getFloat("speed", 1.0f)
        set(v) = p.edit().putFloat("speed", v).apply()

    var libraryTab: Int
        get() = p.getInt("library_tab", 0)
        set(v) = p.edit().putInt("library_tab", v).apply()
    var songSort: Int
        get() = p.getInt("song_sort", 3) // Date added: newest first
        set(v) = p.edit().putInt("song_sort", v).apply()
    /** Words typed in the Library search, newest first. */
    var searchHistory: List<String>
        get() = p.getString("search_queries", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = p.edit().putString("search_queries", v.take(15).joinToString("\n")).apply()
    // Lyrics and covers are always found automatically. These are fixed, so a choice saved by an older version is ignored.
    val onlineLyrics = true
    val onlineArtwork = true
    val onlineWifiOnly = false
    /** Folders the listener allowed Auralis to read lyric files from (document tree addresses). */
    var lyricsFolders: List<String>
        get() = p.getString("lyrics_folders", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = p.edit().putString("lyrics_folders", v.distinct().joinToString("\n")).apply()
    /** The country whose charts Discover shows; empty until the listener has chosen one. */
    var chartCountry: String
        get() = p.getString("chart_country", "")!!
        set(v) = p.edit().putString("chart_country", v).apply()
}
