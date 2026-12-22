package com.pietro.cockpit

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.pietro.cockpit.sensors.CellularUiState
import com.pietro.cockpit.sensors.FlightUiState
import com.pietro.cockpit.ui.decimal
import com.pietro.cockpit.ui.duration
import com.pietro.cockpit.ui.label
import com.pietro.cockpit.ui.number
import com.pietro.cockpit.ui.placeName
import com.pietro.cockpit.ui.shownAltitude
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTokens
import uniffi.cockpit_core.FlightPhase
import uniffi.cockpit_core.cellTechLabel
import kotlin.math.roundToInt

/** The phases as a bar, each with the altitude it is usually flown at: that gives the colour. */
private val BAR = listOf(
    FlightPhase.RULLAGGIO to 0.0, FlightPhase.DECOLLO to 1_500.0, FlightPhase.SALITA to 6_000.0,
    FlightPhase.CROCIERA to 11_500.0, FlightPhase.DISCESA to 5_000.0, FlightPhase.ATTERRATO to 0.0,
)

/**
 * What stays visible while the app is in background: altitude next to the clock, and in the notification the flight
 * with its phases. On the ground there is no bar, and the network has more room.
 */
internal fun liveStatus(context: Context, channel: String, f: FlightUiState, c: CellularUiState): NotificationCompat.Builder {
    val altitude = f.shownAltitude
    // Without a fix the figures are the last ones known, and they must say so
    val guess = f.deadReckoning
    val about = if (guess != null) "~" else ""
    val phase = f.phaseSnapshot?.phase ?: FlightPhase.FERMO
    val flying = f.phaseSnapshot?.airborne == true
    val used = (f.sky?.satsUsed ?: 0u).toInt()
    val seen = (f.sky?.satsInView ?: 0u).toInt()
    val score = c.assessment?.score ?: 0

    val title = when {
        altitude == null -> "Cerco il segnale"
        flying -> "$about${number(altitude.roundToInt())} m · $about${f.speedKmh?.roundToInt() ?: "—"} km/h"
        else -> "${phase.label} · $about${number(altitude.roundToInt())} m"
    }
    val place = placeName(f.overflight, flying)
    val recording = listOfNotNull(
        if (f.recording) "volo ${number(f.recordedRows)} righe" else null, if (c.recording) "rete ${number(c.recordedRows)} righe" else null,
    ).joinToString(", ").ifEmpty { null }?.let { "Registro $it" }
    val satellites = "$used satelliti su $seen"
    val cabin = f.pressureHpa?.let { p ->
        if (flying && f.cabinAltFt != null) "Cabina a ${number((f.cabinAltFt * 0.3048f).roundToInt())} m, ${decimal(p)} hPa" else "${decimal(p)} hPa"
    }
    val network = listOfNotNull(
        c.operatorName.ifBlank { null }, cellTechLabel(c.displayTech).takeIf { it != "—" }, c.serving?.band, c.serving?.rsrpDbm?.let { "$it dBm".replace('-', '−') },
    ).joinToString(" ")
    val fakeAntennas = "IMSI $score/100"
    val spoofing = f.spoof?.takeIf { it.level >= 2u }?.summary

    val first = listOfNotNull(spoofing, guess?.let { "Stimata da ${duration(it.ageS)}" }, if (flying) phase.label else null, place.takeIf { altitude != null }).joinToString(" · ").ifEmpty { satellites }
    val details = if (flying) {
        // The bar leaves room for two lines: the network goes in the header
        first + "\n" + listOfNotNull("$used satelliti", cabin?.replaceFirstChar(Char::lowercase), fakeAntennas.takeIf { score >= 25 }).joinToString(" · ")
    } else listOfNotNull(
        first, listOfNotNull(satellites.takeIf { it != first }, cabin).joinToString(" · ").ifEmpty { null }, listOf(network, fakeAntennas).filter { it.isNotEmpty() }.joinToString(" · "), recording,
    ).joinToString("\n")

    return NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_cockpit_notif)
        .setColor((altitude?.let(AltitudeScale::colour) ?: CockpitTokens.InkSecondary).toArgb())
        .setContentTitle(title)
        .setContentText(if (flying) details else first)
        // Next to the clock there is room for about seven characters
        .setShortCriticalText(if (altitude != null) "$about${number(altitude.roundToInt())} m" else "$used sat")
        .setRequestPromotedOngoing(true)
        .setStyle(if (flying && phase in BAR.map { it.first }) phases(context, phase) else NotificationCompat.BigTextStyle().bigText(details))
        .setSubText(listOfNotNull("Rec".takeIf { recording != null }, network.takeIf { flying && it.isNotEmpty() }).joinToString(" · ").ifEmpty { null })
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
}

private fun phases(context: Context, phase: FlightPhase) = NotificationCompat.ProgressStyle()
    .setProgressSegments(BAR.map { (_, m) -> NotificationCompat.ProgressStyle.Segment(100).setColor(AltitudeScale.colour(m).toArgb()) })
    // The plane sits in the middle of its phase
    .setProgress(BAR.indexOfFirst { it.first == phase } * 100 + 50)
    .setProgressTrackerIcon(IconCompat.createWithResource(context, R.drawable.ic_live_plane))
