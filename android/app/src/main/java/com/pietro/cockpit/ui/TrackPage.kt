package com.pietro.cockpit.ui

import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Point
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pietro.cockpit.sensors.FlightUiState
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentCrimson
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface2
import com.pietro.cockpit.ui.theme.SurfacePanel
import com.pietro.cockpit.ui.theme.VoloIcons
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import kotlin.math.cos
import kotlin.math.hypot

/** Where the flight went, with the line in the colour of the altitude, and the recording. */
@Composable
fun TrackPage(
    s: FlightUiState,
    onSettings: () -> Unit,
    onRecord: () -> Unit,
    onShare: () -> Unit,
    onAutoLog: (Boolean) -> Unit,
    onClearTrack: () -> Unit,
) {
    Column {
        PageHeader(Page.TRACK.title) {
            if (s.track.isNotEmpty()) RoundAction(VoloIcons.Clear, "Pulisci la traccia", click = onClearTrack)
            RoundAction(VoloIcons.Settings, "Impostazioni", click = onSettings)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            var follow by remember { mutableStateOf(true) }
            Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(380.dp).clip(RoundedCornerShape(36.dp)).background(CockpitTokens.PlotBg)) {
                FlightMap(s, follow, onMoved = { follow = false })
                if (!follow && s.lat != null) Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                    RoundAction(VoloIcons.Target, "Torna alla posizione", Color.White, CockpitTokens.Night) { follow = true }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (s.track.size < 2) "La linea parte dalle prime posizioni" else "Il colore è la quota", color = InkSecondary, style = MaterialTheme.typography.labelMedium)
                Text(if (s.track.size == 1) "1 punto" else "${number(s.track.size)} punti", color = InkSecondary, style = MaterialTheme.typography.labelMedium)
            }
            RecorderPanel(s, onRecord, onShare, onAutoLog)
            NavBarSpacer()
        }
    }
}

@Composable
private fun RecorderPanel(s: FlightUiState, onRecord: () -> Unit, onShare: () -> Unit, onAutoLog: (Boolean) -> Unit) {
    SurfacePanel("Registrazione", trailing = if (s.recording) "${number(s.recordedRows)} righe" else "Una riga al secondo") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton(if (s.recording) "Ferma" else "Registra il volo", Modifier.weight(1f), if (s.recording) AccentCrimson else Color.White, onClick = onRecord)
            if (s.lastLogFile != null) BigButton("Condividi", container = Surface2, ink = Color.White, icon = VoloIcons.Share, onClick = onShare)
        }
        s.lastExportedPath?.let { Text(it, Modifier.padding(top = 12.dp), color = InkSecondary, style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Parte da sola al decollo", "All'atterraggio si ferma e salva in Download/VoloCockpit", s.autoLog, onChange = onAutoLog)
        Text(
            "La mappa è OpenStreetMap: i pezzi già visti restano anche senza rete.", Modifier.padding(top = 8.dp),
            color = CockpitTokens.InkDim, style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun FlightMap(s: FlightUiState, follow: Boolean, onMoved: () -> Unit) {
    val context = LocalContext.current
    remember { initOsmdroidConfig(context); true }
    AndroidView(
        modifier = Modifier.fillMaxSize().clipToBounds(),
        factory = { ctx ->
            // At 800 km/h a close map would show ten seconds of flight
            darkMap(ctx, if ((s.speedKmh ?: 0f) > 200f) 8.5 else 14.0, if (s.lat != null && s.lon != null) GeoPoint(s.lat, s.lon) else null).apply {
                maxZoomLevel = 18.0
                setOnTouchListener { v, e ->
                    // The page must not scroll while the map is being dragged
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) v.parent.requestDisallowInterceptTouchEvent(true)
                    if (e.actionMasked == MotionEvent.ACTION_MOVE) onMoved()
                    false
                }
                onResume()
            }
        },
        update = { map ->
            map.overlays.clear()
            val points = s.track
            // One line for each stretch of the same colour: steps of 250 m are enough to see the scale change
            fun step(i: Int) = points[i].altM?.let { (it / 250).toInt() }
            var from = 0
            for (i in 1 until points.size) {
                if (i < points.lastIndex && step(i + 1) == step(i)) continue
                map.overlays.add(Polyline().apply {
                    infoWindow = null
                    setPoints(points.subList(from, i + 1).map { GeoPoint(it.lat, it.lon) })
                    outlinePaint.color = (points[i].altM?.let(AltitudeScale::colour) ?: Color.White).toArgb()
                    outlinePaint.strokeWidth = 5f * context.resources.displayMetrics.density
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                    outlinePaint.isAntiAlias = true
                })
                from = i
            }
            // The bridge already moves lat and lon along the course while the position is estimated
            val here = if (s.lat != null && s.lon != null) GeoPoint(s.lat, s.lon) else null
            val lastSeen = points.lastOrNull()?.let { GeoPoint(it.lat, it.lon) }
            if (s.deadReckoning != null && here != null && lastSeen != null) map.overlays.add(Polyline().apply {
                infoWindow = null
                setPoints(listOf(lastSeen, here))
                outlinePaint.color = Color.White.toArgb()
                outlinePaint.strokeWidth = 3f * context.resources.displayMetrics.density
                outlinePaint.pathEffect = DashPathEffect(floatArrayOf(18f, 16f), 0f)
                outlinePaint.isAntiAlias = true
            })
            map.overlays.add(Position(here, points.firstOrNull()?.let { GeoPoint(it.lat, it.lon) }, s.shownAltitude?.let(AltitudeScale::colour) ?: Color.White, s.deadReckoning != null))
            if (here != null && follow) {
                val c = map.mapCenter
                val north = (here.latitude - c.latitude) * 111_320.0
                val east = (here.longitude - c.longitude) * 111_320.0 * cos(Math.toRadians(here.latitude))
                if (hypot(north, east) > 25.0) map.controller.setCenter(here)
            }
            map.invalidate()
        },
        onRelease = { it.onPause(); it.onDetach() },
    )
}

/** Start of the track and present position; hollow while it is only an estimate. */
private class Position(private val here: GeoPoint?, private val start: GeoPoint?, private val colour: Color, private val estimated: Boolean) : Overlay() {
    private val at = Point()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: android.graphics.Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val dp = map.resources.displayMetrics.density
        fun dot(p: GeoPoint, radius: Float, c: Color) {
            map.projection.toPixels(p, at)
            paint.color = c.toArgb()
            canvas.drawCircle(at.x.toFloat(), at.y.toFloat(), radius * dp, paint)
        }
        start?.let { dot(it, 6f, Color.White); dot(it, 3f, CockpitTokens.Night) }
        here?.let {
            dot(it, 13f, CockpitTokens.Night)
            dot(it, 10f, colour)
            if (estimated) dot(it, 6f, CockpitTokens.Night)
        }
    }
}
