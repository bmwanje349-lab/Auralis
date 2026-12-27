package com.auralis

import kotlin.math.*

/**
 * Where the airliner of the Departures theme is at any moment of a song: take off as it starts, cruise through
 * the middle, touch down as it ends. Everything follows from the song position alone, so a pause, a rewind or a
 * revived round always shows the right picture.
 */
internal class FlightPlan(val length: Float) {
    private val total = length.coerceAtLeast(20f)
    val takeoff = min(22f, total * 0.24f)
    val landing = min(26f, total * 0.28f)
    val rotateAt = takeoff * 0.42f
    val liftOff = takeoff * 0.52f
    val descent = total - landing
    val touchdown = total - landing * 0.26f
    val stop = total

    private val step = 0.1f
    private val travelled = FloatArray((total / step).toInt() + 2).also { d ->
        for (i in 1 until d.size) d[i] = d[i - 1] + speed((i - 0.5f) * step) * step
    }

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }
    private fun part(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)

    /** 0 standing still, 1 cruising. */
    fun speed(t: Float): Float = when {
        t <= 0f || t >= stop -> 0f
        t < liftOff -> 0.72f * (t / liftOff).pow(1.5f)
        t < takeoff -> 0.72f + 0.28f * ease(part(t, liftOff, takeoff))
        t < descent -> 1f
        t < touchdown -> 1f - 0.34f * ease(part(t, descent, touchdown))
        else -> 0.66f * (1f - part(t, touchdown, stop)).pow(1.6f)
    }

    /** How far it has come, in seconds of cruising; the scenery scrolls by this. */
    fun distance(t: Float): Float {
        val at = t.coerceIn(0f, total) / step
        val i = at.toInt().coerceAtMost(travelled.size - 2)
        return travelled[i] + (travelled[i + 1] - travelled[i]) * (at - i)
    }

    /** 0 on the runway, 1 at cruising height. */
    fun altitude(t: Float): Float = when {
        t <= liftOff -> 0f
        t < takeoff -> ease(part(t, liftOff, takeoff))
        t < descent -> 1f
        t < touchdown -> 1f - ease(part(t, descent, touchdown))
        else -> 0f
    }

    /** Nose-up angle in degrees. */
    fun pitch(t: Float): Float = when {
        t < rotateAt -> 0f
        t < liftOff -> 9f * ease(part(t, rotateAt, liftOff))
        t < takeoff -> 9f + 3f * ease(part(t, liftOff, liftOff + (takeoff - liftOff) * 0.3f)) -
            12f * ease(part(t, takeoff - (takeoff - liftOff) * 0.45f, takeoff))
        t < descent -> sin((t - takeoff) * 0.55f) * 1.1f * ease(part(t, takeoff, takeoff + 3f)) *
            (1f - ease(part(t, descent - 3f, descent)))
        t < touchdown -> {
            val down = -4f * ease(part(t, descent, descent + 3f))
            down + 9f * ease(part(t, touchdown - landing * 0.16f, touchdown))
        }
        else -> 5f * (1f - ease(part(t, touchdown + 0.3f, touchdown + (stop - touchdown) * 0.4f)))
    }

    /** 1 with the wheels fully down, 0 tucked away. */
    fun gear(t: Float): Float {
        val up = ease(part(t, liftOff + takeoff * 0.08f, liftOff + takeoff * 0.22f))
        val out = ease(part(t, descent + landing * 0.24f, descent + landing * 0.42f))
        return (1f - up + out).coerceIn(0f, 1f)
    }

    /** 0 morning at departure, 1 night on arrival. */
    fun hour(t: Float): Float = (t / total).coerceIn(0f, 1f)

    fun caption(t: Float): String = when {
        t < 0.5f -> "READY FOR TAKEOFF"
        t < liftOff -> "TAKING OFF"
        t < takeoff -> "CLIMBING"
        t < descent -> if (hour(t) < 0.5f) "CRUISING  35,000 FT" else if (hour(t) < 0.68f) "GOLDEN HOUR" else "NIGHT FLIGHT"
        t < touchdown -> "PREPARING TO LAND"
        t < stop - 1f -> "TOUCHDOWN"
        else -> "ARRIVED"
    }
}
