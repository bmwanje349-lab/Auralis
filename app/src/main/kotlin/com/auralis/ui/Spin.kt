package com.auralis

import android.animation.ObjectAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator

/** Turns a refresh arrow while the answer is on its way, always for at least one whole turn. */
internal class Spin(private val view: View) {
    private val handler = Handler(Looper.getMainLooper())
    private var turning: ObjectAnimator? = null
    private var started = 0L

    /** False when it is already turning, so one tap is not answered twice. */
    fun start(): Boolean {
        if (turning != null) return false
        started = SystemClock.uptimeMillis()
        turning = ObjectAnimator.ofFloat(view, View.ROTATION, 0f, 360f).apply {
            duration = TURN_MS
            interpolator = LinearInterpolator()
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
        return true
    }

    /** Lets the arrow finish its turn, then runs [done]. */
    fun finish(done: () -> Unit) {
        val spun = SystemClock.uptimeMillis() - started
        handler.postDelayed({
            turning?.cancel()
            turning = null
            view.rotation = 0f
            done()
        }, TURN_MS - spun % TURN_MS)
    }

    private companion object {
        const val TURN_MS = 700L
    }
}
