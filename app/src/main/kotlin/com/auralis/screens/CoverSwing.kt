package com.auralis

import android.animation.ValueAnimator
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Swings a fan of covers from their top edges: they stay together above while the bottoms part a little
 * and close again. At rest every cover is exactly where the layout put it.
 */
internal class CoverSwing(private val playing: () -> Boolean) {
    private class Card(val view: View, val place: Int, val size: Float)

    private val cards = ArrayList<Card>()
    private var strength = 0f
    private var phase = 0.0
    private var last = 0L
    private var running = false

    private val frame: Runnable = object : Runnable {
        override fun run() {
            val host = cards.firstOrNull()?.view
            if (!running || host == null || !host.isAttachedToWindow) {
                rest()
                return
            }
            val now = System.nanoTime()
            val seconds = if (last == 0L) 0f else min((now - last) / 1e9f, 0.05f)
            last = now
            val on = playing() && host.isShown
            // Eases in on play and settles back on pause, without a jump.
            strength = if (on) min(1f, strength + seconds / 0.5f) else maxOf(0f, strength - seconds / 0.35f)
            phase += seconds * 2.0 * Math.PI / PERIOD_SECONDS
            cards.forEach { place(it) }
            if (!on && strength == 0f) running = false else host.postOnAnimation(this)
        }
    }

    fun clear() {
        rest()
        cards.clear()
    }

    fun add(view: View, place: Int, size: Float) {
        cards.add(Card(view, place, size))
    }

    /** Starts moving if music is playing; harmless to call often. */
    fun wake() {
        if (running || !playing() || !ValueAnimator.areAnimatorsEnabled()) return
        val host = cards.firstOrNull()?.view ?: return
        if (!host.isAttachedToWindow || !host.isShown) return
        running = true
        last = 0L
        phase = 0.0
        host.postOnAnimation(frame)
    }

    /** Stops at once and puts every cover back. */
    fun rest() {
        running = false
        strength = 0f
        cards.forEach {
            it.view.removeCallbacks(frame)
            place(it)
        }
    }

    private fun place(card: Card) {
        // Clockwise is positive, which carries a bottom edge to the left.
        val outward = (card.place - (cards.size - 1) / 2f)
        val lag = phase - card.place * 0.55
        val sway = SWAY_DEGREES * sin(lag)
        val part = PART_DEGREES * outward * (0.5 - 0.5 * cos(phase * 2))
        val turn = ((sway + part) * strength).toFloat()

        // Turning about the middle of the top edge: rotate about the centre, then move the centre to match.
        val rest = Math.toRadians((-8f + card.place * 11f).toDouble())
        val delta = Math.toRadians(turn.toDouble())
        val x = -sin(rest) * card.size / 2
        val y = cos(rest) * card.size / 2
        card.view.rotation = -8f + card.place * 11f + turn
        card.view.translationX = (x * cos(delta) - y * sin(delta) - x).toFloat()
        card.view.translationY = (x * sin(delta) + y * cos(delta) - y).toFloat()
    }

    private companion object {
        const val PERIOD_SECONDS = 1.8
        const val SWAY_DEGREES = 4.0
        const val PART_DEGREES = 6.0
    }
}
