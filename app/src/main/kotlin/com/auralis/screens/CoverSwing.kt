package com.auralis

import android.animation.ValueAnimator
import android.view.View
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Deals the covers on the shuffle card while music plays. The front cover sweeps out over the others,
 * turns, and tucks in at the back while they step forward. Frames are drawn only while a card is moving;
 * between deals nothing is redrawn. On pause the deal in hand is finished, so the covers stop as a neat fan.
 */
internal class CoverSwing(private val playing: () -> Boolean) {
    private class Card(val view: View, val start: Int)

    private val cards = ArrayList<Card>()
    private var deals = 0
    /** Seconds into the deal in hand; zero while the fan is still. */
    private var time = 0f
    private var last = 0L
    private var running = false

    private val frame: Runnable = object : Runnable {
        override fun run() {
            val host = cards.firstOrNull()?.view
            if (!running || host == null || !host.isAttachedToWindow || !host.isShown || (time == 0f && !playing())) {
                rest()
                return
            }
            val now = System.nanoTime()
            if (last != 0L) time += min((now - last) / 1e9f, 0.05f)
            last = now
            if (time < MOVE) {
                apply()
                host.postOnAnimation(this)
                return
            }
            deals = (deals + 1) % cards.size
            time = 0f
            last = 0L
            apply()
            if (playing()) host.postDelayed(this, HOLD_MS) else running = false
        }
    }

    fun clear() {
        rest()
        cards.clear()
    }

    fun add(view: View, place: Int) {
        view.cameraDistance = view.resources.displayMetrics.density * 2400f
        cards.add(Card(view, place))
    }

    /** Starts dealing if music is playing; harmless to call often. */
    fun wake() {
        if (running || !playing() || !ValueAnimator.areAnimatorsEnabled()) return
        val host = cards.firstOrNull()?.view ?: return
        if (!host.isAttachedToWindow || !host.isShown) return
        running = true
        last = 0L
        // The first deal follows the press of play almost at once.
        host.postDelayed(frame, FIRST_MS)
    }

    /** Stops at once, each cover squarely in its place. */
    fun rest() {
        running = false
        time = 0f
        last = 0L
        cards.forEach { it.view.removeCallbacks(frame) }
        apply()
    }

    /** Puts every cover where this moment of the deal has it. */
    fun apply() {
        val count = cards.size
        val t = (time / MOVE).coerceIn(0f, 1f)
        cards.forEach { card ->
            val from = Math.floorMod(card.start - deals, count)
            val to = Math.floorMod(from - 1, count)
            if (from == 0) sweep(card.view, to, t) else step(card.view, from, to, t)
        }
    }

    /** The front cover: out in a high arc past the others, then in behind them. */
    private fun sweep(view: View, to: Int, t: Float) {
        val e = t * t * (3f - 2f * t)
        val arc = sin(PI * e).toFloat()
        val dp = view.resources.displayMetrics.density
        view.translationX = -(mix(0f, 30f * to, e) + arc * REACH) * dp
        view.translationY = (mix(0f, 4f * to, e) - arc * LIFT) * dp
        view.rotation = mix(angle(0), angle(to), e) - arc * 16f
        view.rotationY = sin(2 * PI * e).toFloat() * 32f
        val scale = 1f + arc * 0.04f
        view.scaleX = scale
        view.scaleY = scale
        view.alpha = mix(shade(0), shade(to), e)
        // It changes from top to bottom of the pile at the far end of the arc.
        view.translationZ = (if (t < 0.5f) 8f else 3f - to) * dp
    }

    /** The covers behind move one place forward, with a small overshoot as they land. */
    private fun step(view: View, from: Int, to: Int, t: Float) {
        val u = ((t - 0.2f) / 0.8f).coerceIn(0f, 1f) - 1f
        val e = 1f + u * u * (2.4f * u + 1.4f)
        val dp = view.resources.displayMetrics.density
        view.translationX = -mix(30f * from, 30f * to, e) * dp
        view.translationY = mix(4f * from, 4f * to, e) * dp
        view.rotation = mix(angle(from), angle(to), e)
        view.rotationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.alpha = mix(shade(from), shade(to), min(1f, t * 1.5f))
        view.translationZ = (3f - from) * dp
    }

    private fun angle(slot: Int) = -8f + slot * 11f
    private fun shade(slot: Int) = 1f - slot * 0.15f
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    private companion object {
        const val FIRST_MS = 120L
        const val HOLD_MS = 900L
        const val MOVE = 0.85f
        const val REACH = 96f
        const val LIFT = 20f
    }
}
