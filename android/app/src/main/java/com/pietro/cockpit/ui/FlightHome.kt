package com.pietro.cockpit.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.pietro.cockpit.sensors.AltitudePoint
import com.pietro.cockpit.sensors.FlightUiState
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentAmber
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentCrimson
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentEmerald
import com.pietro.cockpit.ui.theme.CockpitTokens.BgDeep
import com.pietro.cockpit.ui.theme.CockpitTokens.Hairline
import com.pietro.cockpit.ui.theme.CockpitTokens.InkDim
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Night
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface2
import com.pietro.cockpit.ui.theme.MetricCell
import com.pietro.cockpit.ui.theme.SurfacePanel
import com.pietro.cockpit.ui.theme.VoloIcons
import kotlinx.coroutines.delay
import uniffi.cockpit_core.FlightPhase
import uniffi.cockpit_core.OverflightInfo
import kotlin.math.roundToInt

/** The altitude to show: the last one is kept while the position is only estimated, not after. */
internal val FlightUiState.shownAltitude get() = altM.takeIf { hasLocationPermission && (hasLiveFix || deadReckoning != null) }

private fun fit(max: Int) = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = max.sp, stepSize = 1.sp)

/**
 * The first page: a field with the colour of the altitude and the profile of the flight, then speed, satellites
 * and the rest of the readings.
 *
 * @param dark for a dark cabin: the field is black and only the text takes the colour
 */
@Composable
fun FlightHome(
    s: FlightUiState,
    dark: Boolean,
    missingPermissions: Boolean,
    onDark: () -> Unit,
    onSettings: () -> Unit,
    onPermissions: () -> Unit,
    onRecord: () -> Unit,
    onReset: () -> Unit,
    onOpenSky: () -> Unit,
) {
    val altitude = s.shownAltitude
    val scroll = rememberScrollState()
    var heroHeight by remember { mutableIntStateOf(0) }
    val statusBar = WindowInsets.statusBars.getTop(LocalDensity.current)
    val fieldBehindStatusBar by remember(statusBar) { derivedStateOf { heroHeight == 0 || scroll.value < heroHeight - statusBar } }
    DarkSystemIcons(altitude != null && !dark && fieldBehindStatusBar)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Hero(s, altitude, dark, onDark, onSettings, onPermissions, onRecord, Modifier.onSizeChanged { heroHeight = it.height })
            if (missingPermissions && s.hasLocationPermission) PermissionStrip(onPermissions, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            Alert(s, onOpenSky)
            if (s.hasLocationPermission) {
                Speeds(s)
                Satellites(s, onOpenSky)
                Facts(s)
            }
            FlightPanel(s, onReset)
            CabinPanel(s)
            NavBarSpacer()
        }
        // Below the field the readings must not run under the clock
        if (!fieldBehindStatusBar) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(BgDeep))
    }
}

@Composable
private fun Alert(s: FlightUiState, onOpenSky: () -> Unit) {
    val spoof = s.spoof
    val (text, colour) = when {
        spoof != null && spoof.level >= 2u -> spoof.summary to AccentCrimson
        s.cn0Drop?.active == true -> "Calo improvviso del segnale dei satelliti" to AccentCrimson
        spoof != null && spoof.level == 1u -> spoof.summary to AccentAmber
        else -> return
    }
    Strip(text, colour, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), onOpenSky)
}

@Composable
private fun Hero(
    s: FlightUiState, altitude: Double?, dark: Boolean,
    onDark: () -> Unit, onSettings: () -> Unit, onPermissions: () -> Unit, onRecord: () -> Unit, modifier: Modifier,
) {
    val colour by animateColorAsState(altitude?.let(AltitudeScale::colour) ?: Surface2, tween(600), label = "colour")
    val field = when {
        altitude == null -> Surface2
        dark -> Color(0xFF0D0D11)
        else -> colour
    }
    val ink = when {
        altitude == null -> Color.White
        dark -> colour
        else -> Night
    }
    val soft = if (dark || altitude == null) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.13f)
    val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val allowed = s.hasLocationPermission

    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(
            modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 52.dp, bottomEnd = 52.dp)).background(field)
                .statusBarsPadding().heightIn(min = if (allowed) max(400.dp, screen * 0.54f) else 0.dp).padding(bottom = if (allowed) 0.dp else 32.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(start = 24.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        when {
                            !allowed -> "Volo"
                            altitude == null && s.fixAgeMs != null -> "Posizione persa"
                            altitude == null -> "Cerco il segnale"
                            else -> (s.phaseSnapshot?.phase ?: FlightPhase.FERMO).label
                        },
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, autoSize = fit(26),
                    )
                    if (allowed) RecPill(s.recording, s.recordedRows, soft, ink, onRecord)
                    if (allowed) RoundAction(
                        VoloIcons.Moon, if (dark) "Cabina buia: attiva" else "Cabina buia: spenta", if (dark) ink else soft, if (dark) Night else ink, onDark,
                    )
                    RoundAction(VoloIcons.Settings, "Impostazioni", soft, ink, onSettings)
                }
                Column(Modifier.padding(horizontal = 24.dp)) {
                    when {
                        !allowed -> NoPermission(onPermissions)
                        altitude == null -> Searching(s)
                        else -> Altitude(s, altitude)
                    }
                }
            }
            if (allowed) Profile(s, soft, field)
        }
    }
}

@Composable
private fun NoPermission(onRequest: () -> Unit) {
    Text("Dai il permesso della posizione, quella precisa, per vedere quota, velocità e satelliti.", Modifier.padding(top = 4.dp, bottom = 20.dp), style = MaterialTheme.typography.bodyLarge)
    BigButton("Dai il permesso", onClick = onRequest)
}

@Composable
private fun Searching(s: FlightUiState) {
    val inView = (s.sky?.satsInView ?: 0u).toInt()
    val count by animateIntAsState(inView, label = "count")
    Text("$count", style = MaterialTheme.typography.displayLarge, maxLines = 1, autoSize = fit(112))
    Text(
        if (inView == 0) "satelliti in vista: avvicinati al finestrino" else "satelliti in vista, manca ancora la posizione",
        style = MaterialTheme.typography.bodyLarge,
    )
    s.fixAgeMs?.let { Text("Ultima posizione ${duration(it / 1000)} fa", color = InkSecondary, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Altitude(s: FlightUiState, altitude: Double) {
    val metres by animateIntAsState(altitude.roundToInt(), label = "altitude")
    val feet = altitude * FEET
    Text(number(metres), style = MaterialTheme.typography.displayLarge, maxLines = 1, autoSize = fit(112))
    val level = if (feet >= 5_000) " · FL%03d".format((feet / 100).roundToInt()) else ""
    Text("metri · ${number(feet.roundToInt())} ft$level", Modifier.padding(top = 2.dp), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    val place = place(s.overflight, s.phaseSnapshot?.airborne == true)
    Text(
        place?.first ?: if (s.geoReady) "Cerco dove sei…" else "Carico le città…",
        Modifier.padding(top = 4.dp), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
    )
    place?.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1) }
    s.deadReckoning?.let {
        Text(
            "Stimata da ${duration(it.ageS)}, ±${metres(it.accuracyM.roundToInt())}" + if (it.isMoving) ": stessa velocità e rotta" else "",
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** What is below: the nearest city or the sea, then its region and country. */
/** The first line of [place] alone, for the notification. */
internal fun placeName(o: OverflightInfo?, flying: Boolean): String? = place(o, flying)?.first

private fun place(o: OverflightInfo?, flying: Boolean): Pair<String, String?>? {
    if (o == null) return null
    val city = o.nearestCity
    val km = o.cityDistKm
    // The bearing goes from the city to here
    val near = when {
        city == null || km == null -> null
        km < 3 -> if (flying) "Sopra $city" else "A $city"
        else -> "${km.roundToInt()} km" + (o.cityBearingDeg?.let { " a ${compassWords(it)}" } ?: "") + " di $city"
    }
    val area = o.country?.ifBlank { null } ?: o.sea?.ifBlank { null } ?: "Acque internazionali"
    if (near == null) return area to null
    return near to listOfNotNull(o.cityRegion?.ifBlank { null }.takeIf { o.country != null }, area).joinToString(", ")
}

/** The altitude from the takeoff (or from the start) to now; the flat stretch after the dot is only the page going on. */
@Composable
private fun Profile(s: FlightUiState, soft: Color, field: Color) {
    val f = s.phaseSnapshot
    val takeoff = f?.takeoffUtcMs
    val landing = f?.landingUtcMs
    val flying = f?.airborne == true && takeoff != null
    val points = remember(s.profile.lastOrNull(), flying, takeoff) {
        if (flying) s.profile.filter { it.utcMs >= takeoff!! - 120_000L } else s.profile
    }
    val ink = LocalContentColor.current
    Box(Modifier.fillMaxWidth().height(176.dp)) {
        if (points.size >= 2) {
            Canvas(Modifier.fillMaxSize()) {
                val low = points.minOf { it.altM }
                // At least 300 m from top to bottom: on the ground the noise must not look like a climb
                val span = maxOf(points.maxOf { it.altM } - low, 300.0)
                val t0 = points.first().utcMs
                val time = (points.last().utcMs - t0).coerceAtLeast(1L)
                val end = size.width * 0.86f
                fun x(p: AltitudePoint) = (p.utcMs - t0).toFloat() / time * end
                fun y(p: AltitudePoint) = size.height * 0.68f - ((p.altM - low) / span).toFloat() * size.height * 0.56f
                val line = Path()
                points.forEachIndexed { i, p -> if (i == 0) line.moveTo(x(p), y(p)) else line.lineTo(x(p), y(p)) }
                val last = Offset(end, y(points.last()))
                val area = Path().apply {
                    addPath(line)
                    lineTo(size.width, last.y); lineTo(size.width, size.height); lineTo(0f, size.height); close()
                }
                drawPath(area, soft)
                drawPath(line, ink, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawCircle(ink, 14.dp.toPx(), last)
                drawCircle(field, 5.5.dp.toPx(), last)
            }
        } else {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp).background(soft))
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            // With large text only the time of flight fits
            val narrow = LocalDensity.current.fontScale > 1.15f
            val label = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    takeoff != null -> "Decollo ${hhmm(takeoff)}"
                    points.size >= 2 -> "Ultimi ${duration((points.last().utcMs - points.first().utcMs) / 1000)}"
                    else -> "Il profilo parte dalla prima posizione"
                },
                style = label,
            )
            when {
                landing != null -> Text("Atterraggio ${hhmm(landing)}", style = label)
                flying -> Text(duration(f.airborneS) + if (narrow) "" else " · ${number(f.distanceKm.roundToInt())} km", style = label)
            }
        }
    }
}

@Composable
private fun Speeds(s: FlightUiState) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 22.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
        Column {
            Text(
                s.speedKmh?.roundToInt()?.toString() ?: "—", color = if (s.hasLiveFix) Color.White else InkDim,
                style = MaterialTheme.typography.displayMedium,
            )
            Text("km/h" + (s.speedKt?.let { " · ${it.roundToInt()} kt" } ?: ""), color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp), horizontalAlignment = Alignment.End) {
            val fpm = s.gnssVsFpm
            Text(fpm?.let { signed(it * 0.00508f) } ?: "—", color = vsColor(fpm), style = MaterialTheme.typography.displaySmall)
            Text(
                "m/s in verticale" + (fpm?.let { (if (LocalDensity.current.fontScale > 1.15f) "\n" else " · ") + signed(it, 0) + " fpm" } ?: ""), color = InkSecondary, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Satellites(s: FlightUiState, onOpenSky: () -> Unit) {
    val used = (s.sky?.satsUsed ?: 0u).toInt()
    val colour by animateColorAsState(satColor(used), label = "satellites")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp).clip(RoundedCornerShape(36.dp))
            .clickable(role = Role.Button, onClickLabel = "Apri il cielo", onClick = onOpenSky).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(84.dp).background(colour, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
            Text("$used", color = Night, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, style = CockpitTokens.TabularStyle)
        }
        Column(Modifier.weight(1f)) {
            Text("satelliti in uso su ${s.sky?.satsInView ?: 0u}", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    s.hasLiveFix -> s.spoof?.summary ?: "Controllo i segnali…"
                    (s.sky?.satsUsed ?: 0u) < 4u -> "Ne servono almeno 4 per la posizione"
                    else -> "Aspetto la posizione…"
                },
                color = InkSecondary, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Icon(VoloIcons.Chevron, null, Modifier.size(20.dp), tint = InkDim)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(s: FlightUiState) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Fact("Rotta", s.headingDeg?.let { "${it.roundToInt()}° ${compass(it)}" }) {
                s.headingDeg?.let { Icon(VoloIcons.Heading, null, Modifier.padding(end = 6.dp).size(20.dp).rotate(it)) }
            }
            Fact("Precisione", s.hAccM?.let { "±${metres(it.roundToInt())}" }, accColor(s.hAccM))
            Fact("In altezza", s.vAccM?.let { "±${metres(it.roundToInt())}" }, accColor(s.vAccM))
        }
        if (s.lat != null && s.lon != null) {
            Text(latLon(s.lat, s.lon), color = if (s.hasLiveFix) Color.White else InkSecondary, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun Fact(label: String, value: String?, colour: Color = Color.White, before: @Composable () -> Unit = {}) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            before()
            Text(value ?: "—", color = if (value == null) InkDim else colour, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(label, color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}

private val PHASES = listOf(
    FlightPhase.RULLAGGIO, FlightPhase.DECOLLO, FlightPhase.SALITA, FlightPhase.CROCIERA, FlightPhase.DISCESA, FlightPhase.ATTERRATO,
)

/** The phases, the totals of the flight and when each phase began. */
@Composable
private fun FlightPanel(s: FlightUiState, onReset: () -> Unit) {
    val f = s.phaseSnapshot
    val phase = f?.phase ?: FlightPhase.FERMO
    val events = f?.events.orEmpty()
    SurfacePanel("Fasi del volo", trailing = if (f?.airborne == true) "In volo" else "A terra") {
        val active = PHASES.indexOf(phase)
        val seen = events.map { it.phase }.toSet()
        Canvas(Modifier.fillMaxWidth().height(30.dp)) {
            val y = size.height / 2
            val cell = size.width / PHASES.size
            fun x(i: Int) = cell * (i + 0.5f)
            drawLine(Hairline, Offset(x(0), y), Offset(x(PHASES.lastIndex), y), 4.dp.toPx(), StrokeCap.Round)
            if (active > 0) drawLine(Color.White, Offset(x(0), y), Offset(x(active), y), 4.dp.toPx(), StrokeCap.Round)
            PHASES.forEachIndexed { i, p ->
                val at = Offset(x(i), y)
                when {
                    i == active -> {
                        drawCircle(Color.White, 11.dp.toPx(), at)
                        drawCircle(BgDeep, 4.dp.toPx(), at)
                    }
                    p in seen || i < active -> drawCircle(Color.White, 5.dp.toPx(), at)
                    else -> drawCircle(Hairline, 5.dp.toPx(), at)
                }
            }
        }
        // One size for all the names, small enough for the longest
        val size = with(LocalDensity.current) { minOf(13.sp.toPx(), (LocalWindowInfo.current.containerSize.width - 48.dp.toPx()) / PHASES.size / 5.3f).toSp() }
        Row(Modifier.fillMaxWidth()) {
            PHASES.forEachIndexed { i, p ->
                Box(Modifier.weight(1f).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
                    Text(
                        p.label, color = if (i == active || p in seen) Color.White else InkDim, maxLines = 1,
                        fontWeight = if (i == active) FontWeight.Bold else FontWeight.Medium, fontSize = size, softWrap = false,
                    )
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Figures {
            val airborne = f?.airborneS ?: 0L
            MetricCell("In volo", if (airborne > 0) duration(airborne) else "—")
            MetricCell("Percorsi", f?.distanceKm?.takeIf { it > 0.05 }?.let { "${decimal(it, if (it < 100) 1 else 0)} km" } ?: "—")
            MetricCell("Massima", f?.maxAltM?.takeIf { it > 0 }?.let { "${number(it.roundToInt())} m" } ?: "—")
            MetricCell("Più veloce", f?.maxSpeedKmh?.takeIf { it > 0 }?.let { "${it.roundToInt()} km/h" } ?: "—")
        }
        if (events.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            events.takeLast(6).reversed().forEach { e ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(e.phase.label, style = MaterialTheme.typography.bodyLarge)
                    Text(hhmmss(e.utcMs), color = InkSecondary, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        // In the air a touch by mistake would lose the totals of the flight
        var sure by remember { mutableStateOf(false) }
        if (sure) LaunchedEffect(Unit) { delay(4_000); sure = false }
        BigButton(if (sure) "Sei in volo: tocca ancora" else "Azzera il volo", container = Surface2, ink = Color.White, icon = VoloIcons.Reset) {
            if (f?.airborne == true && !sure) sure = true else { sure = false; onReset() }
        }
    }
}

@Composable
private fun CabinPanel(s: FlightUiState) {
    SurfacePanel("Cabina", trailing = s.pressureHpa?.let { "${decimal(it)} hPa" }) {
        if (s.cabinAltFt == null) {
            Text(
                if (s.hasBarometer || !s.isRunning) "Aspetto il barometro…" else "Questo telefono non ha il barometro.",
                color = InkSecondary, style = MaterialTheme.typography.bodyMedium,
            )
            return@SurfacePanel
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            Column {
                Text(number((s.cabinAltFt / FEET).roundToInt()), color = cabinColor(s.cabinAltFt), style = MaterialTheme.typography.displaySmall)
                Text("metri · ${number(s.cabinAltFt.roundToInt())} ft", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(s.cabinVsFpm?.let { signed(it, 0) } ?: "—", color = vsColor(s.cabinVsFpm), style = MaterialTheme.typography.displaySmall)
                Text("fpm in cabina", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        }
        s.cabinDeltaPsi?.let {
            Text(
                "Differenza con l'esterno ${decimal(it, 2)} psi", Modifier.padding(top = 10.dp),
                color = if (it > 8.5f) AccentAmber else Color.White, style = MaterialTheme.typography.bodyLarge,
            )
        }
        Spacer(Modifier.height(14.dp))
        // On the ground the pressure moves by a few feet only: at least 200 ft from top to bottom
        LineChart(listOf(s.cabinAltHistoryFt to AccentEmerald), "ft", minSpan = 200f)
    }
}
