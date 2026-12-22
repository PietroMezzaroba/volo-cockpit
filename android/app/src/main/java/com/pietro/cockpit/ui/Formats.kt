package com.pietro.cockpit.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentAmber
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentEmerald
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentOrange
import com.pietro.cockpit.ui.theme.CockpitTokens.InkDim
import com.pietro.cockpit.ui.theme.CockpitTokens.InkPrimary
import uniffi.cockpit_core.FlightPhase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// ---- Text

internal const val FEET = 3.280839895

internal fun number(v: Int): String = String.format(Locale.ITALY, "%,d", v)

internal fun decimal(v: Number, digits: Int = 1): String =
    if (digits == 0) number(v.toDouble().roundToInt()) else String.format(Locale.ITALY, "%.${digits}f", v.toDouble())

/** With a real minus sign, and no sign at all for what rounds to zero */
internal fun signed(v: Number, digits: Int = 1): String {
    val text = decimal(abs(v.toDouble()), digits)
    val zero = text.none { it in '1'..'9' }
    return (if (zero) "" else if (v.toDouble() > 0) "+" else "−") + text
}

internal fun hhmm(utcMs: Long): String = SimpleDateFormat("HH:mm", Locale.ITALY).format(Date(utcMs))

internal fun hhmmss(utcMs: Long): String = SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(Date(utcMs))

internal fun duration(s: Long): String = when {
    s < 60 -> "$s s"
    s < 3600 -> "${s / 60} min"
    else -> "%d h %02d".format(s / 3600, (s % 3600) / 60)
}

internal fun latLon(lat: Double, lon: Double): String =
    "%.4f° %s  %.4f° %s".format(Locale.ITALY, abs(lat), if (lat >= 0) "N" else "S", abs(lon), if (lon >= 0) "E" else "O")

internal fun compass(deg: Float): String {
    val names = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
    return names[(((deg % 360f) + 360f) % 360f / 45f + 0.5f).toInt() % 8]
}

internal fun compassWords(deg: Double): String {
    val names = listOf("nord", "nord-est", "est", "sud-est", "sud", "sud-ovest", "ovest", "nord-ovest")
    return names[(((deg % 360.0) + 360.0) % 360.0 / 45.0 + 0.5).toInt() % 8]
}

internal fun metres(m: Int): String = if (m >= 1000) "${decimal(m / 1000.0)} km" else "$m m"

internal val FlightPhase.label
    get() = when (this) {
        FlightPhase.FERMO -> "Fermo"
        FlightPhase.RULLAGGIO -> "Rullaggio"
        FlightPhase.DECOLLO -> "Decollo"
        FlightPhase.SALITA -> "Salita"
        FlightPhase.CROCIERA -> "Crociera"
        FlightPhase.DISCESA -> "Discesa"
        FlightPhase.ATTERRATO -> "Atterrato"
    }

// ---- Colours that are data

/** Green from 40 dB-Hz up, yellow around 30, orange below 22 */
internal fun cn0Color(cn0: Float?): Color = when {
    cn0 == null || cn0 <= 0f -> InkDim
    cn0 < 30f -> AltitudeScale.quality((cn0 - 22f) / 8f / 3f)
    else -> AltitudeScale.quality(1f / 3f + (cn0 - 30f) / 10f * 2f / 3f)
}

/** Position uncertainty: green up to 30 m, orange from 300 m */
internal fun accColor(m: Float?): Color = when {
    m == null -> InkDim
    m <= 100f -> AltitudeScale.quality(1f - (m - 30f) / 70f * 2f / 3f)
    else -> AltitudeScale.quality((300f - m) / 200f / 3f)
}

internal fun satColor(used: Int): Color = when {
    used >= 8 -> AccentEmerald
    used >= 5 -> lerp(AccentAmber, AccentEmerald, (used - 5) / 3f)
    used >= 3 -> lerp(AccentOrange, AccentAmber, (used - 3) / 2f)
    else -> AccentOrange
}

internal fun vsColor(fpm: Float?): Color = when {
    fpm == null -> InkDim
    fpm > 150f -> AccentEmerald
    fpm < -150f -> AccentAmber
    else -> InkPrimary
}

/** Cabin altitude: green up to 6,500 ft, yellow at 8,000, red above 10,000 because there it is an emergency */
internal fun cabinColor(ft: Float?): Color = when {
    ft == null -> InkDim
    ft <= 6_500f -> AccentEmerald
    ft <= 8_000f -> lerp(AccentEmerald, AccentAmber, (ft - 6_500f) / 1_500f)
    ft <= 10_000f -> lerp(AccentAmber, AccentOrange, (ft - 8_000f) / 2_000f)
    else -> CockpitTokens.AccentCrimson
}

internal fun rsrpColor(dbm: Int?): Color = if (dbm == null) InkDim else AltitudeScale.quality((dbm + 115) / 35f)

/** RSRQ from -19 to -10 dB */
internal fun rsrqColor(db: Int?): Color = if (db == null) InkDim else AltitudeScale.quality((db + 19) / 9f)

/** SINR from 0 to 15 dB */
internal fun sinrColor(db: Int?): Color = if (db == null) InkDim else AltitudeScale.quality(db / 15f)
