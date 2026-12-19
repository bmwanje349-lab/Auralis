package com.auralis

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/** The cover shown while the app opens, and the turning circle on it. */
internal class SplashViews(val root: View, val circle: View)

/** The icon with the motto under it. The circle stays hidden until the songs are being read. */
internal fun MainActivity.splashViews(): SplashViews {
    val circle = loadingCircle().apply { alpha = 0f }
    val stack = column {
        gravity = Gravity.CENTER_HORIZONTAL
        add(ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher)
            contentDescription = "Auralis Music"
            elevation = dpf(12f)
        }, dp(104), dp(104))
        add(text("Music sounding its best", 16f, Theme.c.muted, 600).apply { gravity = Gravity.CENTER }, WRAP, WRAP, top = 22)
        add(circle, dp(44), dp(44), top = 34)
    }
    val page = FrameLayout(this).apply {
        setBackgroundColor(Theme.c.bg)
        isClickable = true
        addView(stack, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
    }
    return SplashViews(page, circle)
}
