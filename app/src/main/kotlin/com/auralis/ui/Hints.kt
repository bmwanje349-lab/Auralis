package com.auralis

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout

/** The light green that points at something the listener has not tried yet. */
internal const val HINT_GREEN = 0xFF7DF5A8.toInt()

/** When the light-green hints blink: the sound button on the playback page, and bass boost and the stereo widener on the
 * Effects page. */
internal object SoundHints {
    /**
     * The sound button blinks until it has been tapped once, and it also stops once the stereo widener has been touched,
     * however the listener came to the Effects page: the widener is what the blink points at.
     */
    fun buttonBlinks(buttonTapped: Boolean, widenerTouched: Boolean): Boolean = !buttonTapped && !widenerTouched

    /** Bass boost blinks until it has been touched once, the same as the stereo widener; each stops on its own. */
    fun bassBlinks(bassTouched: Boolean): Boolean = !bassTouched

    /** The stereo widener blinks until it has been touched once, however the listener came to the Effects page. */
    fun widenerBlinks(widenerTouched: Boolean): Boolean = !widenerTouched
}

/**
 * A soft blink that runs while [target] is on screen, from [start] until [stop]. [render] is given the strength of the
 * blink, 0 to 1; it is given exactly 0 when the blink ends, so the view goes back to its own colours.
 */
internal class Blink(private val target: View, private val render: (Float) -> Unit) {
    private var animator: ValueAnimator? = null
    private var wanted = false

    init {
        target.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { if (wanted) run() }
            override fun onViewDetachedFromWindow(v: View) { halt() }
        })
    }

    fun start() {
        wanted = true
        if (target.isAttachedToWindow) run()
    }

    fun stop() {
        wanted = false
        halt()
        render(0f)
    }

    private fun run() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 750
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { render(it.animatedValue as Float) }
            start()
        }
    }

    private fun halt() {
        animator?.cancel()
        animator = null
    }
}

/** A column that tells when it is first touched, without taking the touch from what is inside it. */
internal class TouchWatch(context: Context, private val touched: () -> Unit) : LinearLayout(context) {
    private var told = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !told) {
            told = true
            touched()
        }
        return super.dispatchTouchEvent(e)
    }
}
