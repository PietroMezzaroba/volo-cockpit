package com.pietro.cockpit

import kotlin.math.cos
import kotlin.math.hypot

/** Tells when the app, forgotten in background, has stayed in one place long enough to turn the sensors off. */
internal class IdleStop {
    private var since: Long? = null
    private var place: Pair<Double, Double>? = null

    /**
     * [busy]: flying, recording or on the screen. The position only counts with a live fix; without one the time goes on.
     * Returns for how long nothing has moved once that is enough, otherwise null.
     */
    fun check(nowMs: Long, busy: Boolean, landed: Boolean, lat: Double?, lon: Double?, accuracyM: Float?): Long? {
        val here = if (lat != null && lon != null) lat to lon else null
        val from = place
        val moved = here != null && (from == null || metres(from, here) > MOVED_M + (accuracyM ?: 0f))
        if (moved) place = here
        val start = since
        if (busy || moved || start == null) {
            since = nowMs
            return null
        }
        return (nowMs - start).takeIf { it >= if (landed) AFTER_LANDING_MS else ON_THE_GROUND_MS }
    }

    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) =
        hypot(b.first - a.first, (b.second - a.second) * cos(Math.toRadians(a.first))) * 111_195

    companion object {
        /** Before a flight one may wait long at the gate or in the cabin: the takeoff must not be missed. */
        const val ON_THE_GROUND_MS = 2 * 60 * 60_000L
        const val AFTER_LANDING_MS = 30 * 60_000L
        /** More than a position wanders indoors, less than a taxi to the runway. */
        const val MOVED_M = 300f
    }
}
