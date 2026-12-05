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
    var accent: Int
        get() = p.getInt("accent", 0)
        set(v) = p.edit().putInt("accent", v).apply()
    var keepScreenOn: Boolean
        get() = flag("keep_screen_on", false)
        set(v) = put("keep_screen_on", v)
    var waveform: Boolean
        get() = flag("waveform", true)
        set(v) = put("waveform", v)
    var visualizer: Boolean
        get() = flag("visualizer", true)
        set(v) = put("visualizer", v)
    var resumeOnHeadset: Boolean
        get() = flag("resume_headset", false)
        set(v) = put("resume_headset", v)
    var welcomed: Boolean
        get() = flag("welcomed", false)
        set(v) = put("welcomed", v)
    var speed: Float
        get() = p.getFloat("speed", 1.0f)
        set(v) = p.edit().putFloat("speed", v).apply()
    var libraryTab: Int
        get() = p.getInt("library_tab", 0)
        set(v) = p.edit().putInt("library_tab", v).apply()
    var songSort: Int
        get() = p.getInt("song_sort", 0)
        set(v) = p.edit().putInt("song_sort", v).apply()
    var searches: List<String>
        get() = p.getString("searches", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = p.edit().putString("searches", v.take(8).joinToString("\n")).apply()
}
