package com.pietro.cockpit.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** Colour of the altitude: warm near the ground, cold at cruise level. The same scale as Aerei Radar. */
object AltitudeScale {
    /** 40,000 ft */
    const val TOP_M = 12_192f

    private val STOPS = listOf(
        CockpitTokens.AccentOrange, CockpitTokens.AccentAmber, Color(0xFFA8E234),
        CockpitTokens.AccentEmerald, CockpitTokens.AccentSky, CockpitTokens.AccentViolet,
    )

    fun colour(altitudeM: Double): Color {
        val at = (altitudeM.toFloat() / TOP_M).coerceIn(0f, 1f) * (STOPS.size - 1)
        val i = at.toInt().coerceAtMost(STOPS.size - 2)
        return lerp(STOPS[i], STOPS[i + 1], at - i)
    }

    /**
     * Colour of a quality, from 0 (poor, orange) through yellow to 1 (good, green). Red is left out on purpose:
     * it only means an emergency.
     */
    fun quality(value: Float): Color {
        val at = value.coerceIn(0f, 1f) * 3
        val i = at.toInt().coerceAtMost(2)
        return lerp(STOPS[i], STOPS[i + 1], at - i)
    }
}
