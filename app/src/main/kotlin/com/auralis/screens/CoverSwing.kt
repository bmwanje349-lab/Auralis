package com.auralis

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.min

/**
 * Deals the covers on the shuffle card while music plays. The front cover slides off the fan, goes
 * beneath it and tucks in at the back while the others step forward. Frames are drawn only while a card is moving;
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
    private var scrolledAt = 0L

    // The frames are asked of the screen's clock, not of a card: a request made through a view cannot be taken back
    // once the view has left the screen, and a left-over request ran a second deal beside the first (no pauses).
    private val clock = Choreographer.getInstance()

    private val frame: Choreographer.FrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val host = cards.firstOrNull()?.view
            if (!running || host == null || !host.isAttachedToWindow || !host.isShown || (time == 0f && (!playing() || !onScreen(host)))) {
                rest()
                return
            }
            // The page gets every frame while it is being scrolled; the covers wait where they are.
            if (SystemClock.uptimeMillis() - scrolledAt < SETTLE_MS) {
                last = 0L
                next(SETTLE_MS)
                return
            }
            if (last != 0L) time += min((now - last) / 1e9f, 0.05f)
            last = now
            if (time < MOVE) {
                apply()
                next(0L)
                return
            }
            deals = (deals + 1) % cards.size
            time = 0f
            last = 0L
            apply()
            if (playing()) next(HOLD_MS) else running = false
        }
    }

    fun scrolled() {
        scrolledAt = SystemClock.uptimeMillis()
    }

    /** Only ever one frame is waiting. */
    private fun next(delayMs: Long) {
        clock.removeFrameCallback(frame)
        clock.postFrameCallbackDelayed(frame, delayMs)
    }

    /** Nothing is drawn for a card that has been scrolled out of sight. */
    private fun onScreen(view: View) = view.getGlobalVisibleRect(seen)

    private val seen = android.graphics.Rect()

    fun clear() {
        rest()
        cards.clear()
    }

    fun add(view: View, place: Int) {
        cards.add(Card(view, place))
    }

    /** Starts dealing if music is playing; harmless to call often. */
    fun wake() {
        if (running || !playing() || !ValueAnimator.areAnimatorsEnabled()) return
        val host = cards.firstOrNull()?.view ?: return
        if (!host.isAttachedToWindow || !host.isShown || !onScreen(host)) return
        running = true
        last = 0L
        // The first deal follows the press of play almost at once.
        next(FIRST_MS)
    }

    /** Stops at once, each cover squarely in its place. */
    fun rest() {
        running = false
        time = 0f
        last = 0L
        clock.removeFrameCallback(frame)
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

    /**
     * The front cover: slides out until it is clear of the others, and only then goes beneath them and
     * returns. It never changes layer while it overlaps another cover, so nothing pops through.
     */
    private fun sweep(view: View, to: Int, t: Float) {
        val out = t < 0.5f
        val e = smooth(if (out) t * 2f else t * 2f - 1f)
        val x = if (out) mix(0f, CLEAR, e) else mix(CLEAR, 30f * to, e)
        val y = if (out) mix(0f, -LIFT, e) else mix(-LIFT, 4f * to, e)
        val angle = if (out) mix(angle(0), TURN, e) else mix(TURN, angle(to), e)
        val scale = if (out) 1f else mix(1f, size(to), e)
        put(view, x, y, angle, scale, if (out) 8f else 0.5f)
    }

    /** The covers behind wait until the front one is clear, then move one place forward. */
    private fun step(view: View, from: Int, to: Int, t: Float) {
        val u = ((t - 0.5f) * 2f).coerceIn(0f, 1f) - 1f
        val e = 1f + u * u * (2.4f * u + 1.4f)
        put(view, mix(30f * from, 30f * to, e), mix(4f * from, 4f * to, e), mix(angle(from), angle(to), e),
            mix(size(from), size(to), smooth((t * 2f - 1f).coerceIn(0f, 1f))), 3f - from)
    }

    /** [x] is how far left of the front place, in dp. */
    private fun put(view: View, x: Float, y: Float, angle: Float, scale: Float, height: Float) {
        val dp = view.resources.displayMetrics.density
        view.translationX = -x * dp
        view.translationY = y * dp
        view.translationZ = height * dp
        view.rotation = angle
        view.scaleX = scale
        view.scaleY = scale
    }

    private fun angle(slot: Int) = -8f + slot * 11f
    /** Covers further back are a little smaller. They stay solid, so none shows through another. */
    private fun size(slot: Int) = 1f - slot * 0.05f
    private fun smooth(t: Float) = t * t * (3f - 2f * t)
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    private companion object {
        const val FIRST_MS = 120L
        const val HOLD_MS = 1500L
        const val MOVE = 1.6f
        const val SETTLE_MS = 180L
        const val CLEAR = 178f
        const val TURN = -20f
        const val LIFT = 14f
    }
}
