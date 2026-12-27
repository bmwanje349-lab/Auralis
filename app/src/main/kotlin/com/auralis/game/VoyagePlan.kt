package com.auralis

import kotlin.math.*

/**
 * Where the Orrery rocket is at each second of a song: it lifts off as the song starts, flies past one wonder after
 * another, and has set down on a new world as the song ends. All times are in seconds.
 */
internal class VoyagePlan(val length: Float) {
    enum class Stage(val caption: String, val share: Float) {
        EARTH("EARTH ORBIT", 1f), MOON("THE MOON", 1f), MARS("MARS", 0.9f), BELT("ASTEROID BELT", 1f),
        JUPITER("JUPITER", 1.15f), SATURN("RINGS OF SATURN", 1.2f), COMET("COMET TRAIL", 0.8f),
        NEBULA("PILLARS NEBULA", 1.2f), SUPERNOVA("SUPERNOVA", 1f), BLACKHOLE("BLACK HOLE", 1.3f), WORMHOLE("WORMHOLE", 0.8f)
    }

    val liftOff = min(1.8f, length * 0.06f)
    val ignition = liftOff * 0.25f
    /** The rocket has left the ground behind and the voyage proper begins. */
    val cruise = (length * 0.09f).coerceIn(min(4f, length * 0.2f), 18f)
    val descent = length - (length * 0.09f).coerceIn(min(5f, length * 0.25f), 18f)
    /** Feet on the ground, engine out: just before the last note. */
    val stop = length - min(0.8f, length * 0.03f)

    private val starts = FloatArray(Stage.values().size + 1).also { a ->
        val total = Stage.values().sumOf { it.share.toDouble() }.toFloat()
        var at = cruise
        for ((i, s) in Stage.values().withIndex()) { a[i] = at; at += (descent - cruise) * s.share / total }
        a[a.size - 1] = descent
    }

    private val step = 0.05f
    private val path = FloatArray((length / step).toInt() + 3).also { a ->
        for (i in 1 until a.size) a[i] = a[i - 1] + speed((i - 0.5f) * step) * step
    }

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }
    private fun part(t: Float, from: Float, to: Float) = (t - from) / (to - from)

    fun start(s: Stage) = starts[s.ordinal]
    fun span(s: Stage) = starts[s.ordinal + 1] - starts[s.ordinal]

    /** How far [s]'s scenery has gone past: 0 as it shows at the top, 1 as it leaves. Neighbours overlap. */
    fun passing(s: Stage, t: Float) = (t - (start(s) - span(s) * 0.2f)) / (span(s) * 1.4f)

    /** 0 on the pad, 1 once clear of the ground. */
    fun lift(t: Float) = ease(part(t, liftOff, cruise))

    /** 0 while flying, 1 standing on the new world. */
    fun land(t: Float) = part(t, descent, stop).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) }

    /** How hard the engine burns, 0 to 1. */
    fun thrust(t: Float): Float = when {
        t < ignition -> 0f
        t < descent -> ease(part(t, ignition, liftOff))
        else -> (1f - 0.3f * ease(part(t, descent, descent + 2f))) * (1f - ease(part(t, stop - 0.4f, stop)))
    }

    /** How fast the sky rushes by: 1 is cruising, the wormhole much more. */
    fun speed(t: Float): Float {
        val go = ease(part(t, liftOff, cruise))
        val w = Stage.WORMHOLE
        val rush = if (t > start(w) - 1f) ease(part(t, start(w) - 1f, start(w) + span(w) * 0.5f)) *
            (1f - ease(part(t, start(w) + span(w) * 0.6f, start(w) + span(w) + 1f))) else 0f
        return go * (1f + 4f * rush + surge(t)) * (1f - ease(part(t, descent - 1f, descent + (stop - descent) * 0.6f)))
    }

    /** A burst of speed as the rocket crosses into each new place, gentler when a short song packs them close. */
    private fun surge(t: Float): Float {
        var most = 0f
        for (s in Stage.values()) {
            if (s == Stage.EARTH) continue
            val wide = min(1.8f, span(s) * 0.8f)
            val x = (t - start(s) + wide / 2f) / wide
            if (x > 0f && x < 1f) most = max(most, sin(x * PI.toFloat()).pow(2) * 2.4f * min(1f, span(s) / 3f))
        }
        return most
    }

    /** Distance flown, in seconds of cruising. */
    fun travel(t: Float): Float {
        val x = (t / step).coerceIn(0f, path.size - 1.001f)
        val i = x.toInt()
        return path[i] + (path[i + 1] - path[i]) * (x - i)
    }

    fun stage(t: Float): Stage = Stage.values().last { t >= start(it) || it == Stage.EARTH }

    fun caption(t: Float) = when {
        t < ignition -> "READY FOR LAUNCH"
        t < liftOff -> "IGNITION"
        t < cruise -> "LIFTOFF"
        t < descent -> stage(t).caption
        t < stop -> "LANDING"
        else -> "A NEW WORLD"
    }
}
