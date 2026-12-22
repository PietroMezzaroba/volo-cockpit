package com.pietro.cockpit.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pietro.cockpit.sensors.CellularSensorBridge
import com.pietro.cockpit.sensors.CellularUiState
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentAmber
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentCrimson
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentEmerald
import com.pietro.cockpit.ui.theme.CockpitTokens.InkDim
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Night
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface1
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface2
import com.pietro.cockpit.ui.theme.HairlineDivider
import com.pietro.cockpit.ui.theme.MetricCell
import com.pietro.cockpit.ui.theme.SurfacePanel
import com.pietro.cockpit.ui.theme.VoloIcons
import uniffi.cockpit_core.CellSnapshot
import uniffi.cockpit_core.CheckStatus
import uniffi.cockpit_core.cellTechLabel
import kotlin.math.roundToInt

private enum class NetworkTab(val label: String) { RADIO("Radio"), CELLS("Celle"), IMSI("IMSI"), MAP("Mappa") }

private fun threatColour(score: Int): Color = when {
    score >= 55 -> AccentCrimson
    score >= 25 -> AccentAmber
    else -> AccentEmerald
}

private fun threatLabel(level: UInt?) = when (level) {
    null -> "In attesa"
    0u -> "Normale"
    1u -> "Attenzione"
    else -> "Allerta"
}

/** "−92", with a real minus sign */
private fun dbm(v: Int?): String = v?.toString()?.replace('-', '−') ?: "—"

private fun mhz(v: Double): String = "${decimal(v)} MHz"

/** The 4G and 5G network. */
@Composable
fun NetworkPage(bridge: CellularSensorBridge, onSettings: () -> Unit) {
    val s by bridge.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(NetworkTab.RADIO) }
    val context = LocalContext.current
    val score = s.assessment?.score ?: 0
    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.NETWORK.title) {
            RecPill(s.recording, s.recordedRows) { bridge.toggleRecording() }
            RoundAction(VoloIcons.Settings, "Impostazioni", click = onSettings)
        }
        Choices(
            NetworkTab.entries, tab, { it.label }, Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp),
            mark = { if (it == NetworkTab.IMSI && score >= 25) threatColour(score) else null },
        ) { tab = it }
        if (!s.hasLocationPermission) Strip(
            "Senza il permesso della posizione precisa il telefono non dice le celle", AccentAmber, Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp),
        )
        if (tab == NetworkTab.MAP) {
            CellularMapView(s, bridge::clearTrail, Modifier.weight(1f))
        } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (tab) {
                NetworkTab.RADIO -> Radio(s, { bridge.shareLastLog(context) }) { tab = NetworkTab.IMSI }
                NetworkTab.CELLS -> Cells(s)
                else -> Imsi(s, { bridge.toggleRecording() }, { bridge.shareLastLog(context) }, bridge::resetDetector)
            }
            NavBarSpacer()
        }
    }
}

@Composable
private fun Radio(s: CellularUiState, onShare: () -> Unit, onOpenImsi: () -> Unit) {
    val cell = s.serving
    SignalField(s)
    Figures(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        MetricCell("RSRQ", cell?.rsrqDb?.let { "${dbm(it)} dB" } ?: "—", color = rsrqColor(cell?.rsrqDb))
        MetricCell("SINR", cell?.sinrDb?.let { "${signed(it, 0)} dB" } ?: "—", color = sinrColor(cell?.sinrDb))
        MetricCell("CQI", cell?.cqi?.toString() ?: "—")
        MetricCell("Vicine", "${s.neighbors.size}")
    }
    if (s.recording || s.lastExportedPath != null) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(s.lastExportedPath ?: "In registrazione", Modifier.weight(1f), color = InkSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (s.lastLogFile != null) RoundAction(VoloIcons.Share, "Condividi il CSV", click = onShare)
        }
    }

    SurfacePanel("Antenna", trailing = if (s.servingTower?.isSisterSector == true) "Settore gemello" else null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) {
                Text(cell?.taDistanceM?.let { "~${metres(it)}" } ?: "—", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
                Text("Misurata dal modem", style = MaterialTheme.typography.labelMedium)
                Text(
                    if (cell?.timingAdvance != null && cell.taUncertaintyM != null) "TA ${cell.timingAdvance}, ±${cell.taUncertaintyM} m" else "Il modem non la dice ora",
                    color = InkSecondary, style = MaterialTheme.typography.bodyMedium,
                )
            }
            Column(Modifier.weight(1f)) {
                val bearing = s.towerBearingDeg
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.towerDistanceM?.let { metres(it) } ?: "—", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
                    if (bearing != null) Icon(VoloIcons.Heading, null, Modifier.size(22.dp).rotate(bearing.toFloat()))
                }
                Text("Secondo BeaconDB", style = MaterialTheme.typography.labelMedium)
                Text(
                    when {
                        bearing != null -> "${bearing.roundToInt()}°, verso ${compassWords(bearing)}"
                        s.servingTower != null -> "Aspetto la posizione"
                        else -> "Antenna non trovata"
                    },
                    color = InkSecondary, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    val score = s.assessment?.score ?: 0
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(28.dp)).background(Surface1)
            .clickable(role = Role.Button, onClickLabel = "Apri il controllo IMSI", onClick = onOpenImsi).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("$score", color = if (s.assessment == null) InkDim else threatColour(score), style = MaterialTheme.typography.headlineMedium)
        Column(Modifier.weight(1f)) {
            Text("Antenne false: ${threatLabel(s.assessment?.level).lowercase()}", style = MaterialTheme.typography.labelLarge)
            Text(s.assessment?.summary ?: "Aspetto i primi dati della rete", color = InkSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(VoloIcons.Chevron, null, Modifier.size(18.dp), tint = InkDim)
    }

    SurfacePanel("Ultimi campioni", trailing = "${s.history.size}") {
        LineChart(listOf(s.history.map { it.rsrpDbm.toFloat() } to rsrpColor(cell?.rsrpDbm)), "dBm", range = -125f..-60f)
        Spacer(Modifier.height(10.dp))
        LineChart(listOf(s.history.map { it.sinrDb?.toFloat() } to Color.White), "dB di SINR", range = -10f..30f)
    }

    SurfacePanel("Parametri della cella", trailing = cell?.let { cellTechLabel(it.tech) }) {
        Fact("eNB o gNB, settore", cell?.nodeId?.let { "$it" + (cell.sectorId?.let { n -> " / $n" } ?: "") })
        Fact("PCI", cell?.pci?.toString())
        Fact("TAC o LAC", cell?.tac?.toString())
        Fact("ARFCN", cell?.arfcn?.toString())
        Fact("Frequenza", cell?.freqMhz?.let { "${decimal(it, 2)} MHz" })
        Fact("Larghezza di banda", cell?.bandwidthKhz?.let { if (it >= 1000) "${decimal(it / 1000.0, if (it % 1000 == 0) 0 else 1)} MHz" else "$it kHz" })
        Fact("Cell ID", cell?.cellId?.toString())
        Fact("PLMN", if (cell?.mcc != null && cell.mnc != null) "${cell.mcc}-${cell.mnc}" else null)
    }
}

/** The field with the colour of the signal. */
@Composable
private fun SignalField(s: CellularUiState) {
    val cell = s.serving
    val rsrp = cell?.rsrpDbm
    val field by animateColorAsState(if (rsrp == null) Surface2 else rsrpColor(rsrp), label = "signal")
    val ink = if (rsrp == null) Color.White else Night
    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(44.dp)).background(field).padding(horizontal = 24.dp, vertical = 22.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    s.operatorName.ifBlank { "Cerco la rete…" } + if (s.isRoaming) " · roaming" else "", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(cellTechLabel(s.displayTech), style = MaterialTheme.typography.titleMedium)
            }
            Text(dbm(rsrp), style = MaterialTheme.typography.displayLarge, maxLines = 1)
            Text(
                "dBm · " + when {
                    rsrp == null -> "nessun segnale"
                    rsrp >= -85 -> "segnale ottimo"
                    rsrp >= -98 -> "segnale buono"
                    rsrp >= -110 -> "segnale discreto"
                    else -> "segnale debole"
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(listOfNotNull(cell?.band?.let { "Banda $it" }, cell?.freqMhz?.let { mhz(it) }).joinToString(" · ").ifEmpty { "Banda —" }, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(14.dp))
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val r = 14.dp.toPx()
                val y = size.height / 2
                drawLine(ink.copy(alpha = 0.18f), Offset(4f, y), Offset(size.width - 4f, y), 8.dp.toPx(), StrokeCap.Round)
                if (rsrp != null) {
                    val x = r + ((rsrp + 125) / 65f).coerceIn(0f, 1f) * (size.width - 2 * r)
                    drawLine(ink, Offset(4f, y), Offset(x, y), 8.dp.toPx(), StrokeCap.Round)
                    drawCircle(ink, r, Offset(x, y))
                    drawCircle(field, 5.dp.toPx(), Offset(x, y))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("−125", fontSize = 15.sp)
                Text("−60 dBm", fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = InkSecondary, style = MaterialTheme.typography.bodyLarge)
        Text(value ?: "—", color = if (value == null) InkDim else Color.White, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Cells(s: CellularUiState) {
    SurfacePanel("In uso") {
        s.serving?.let { CellRow(it) } ?: Text("Nessuna cella in uso.", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        s.secondaryNr?.let {
            Spacer(Modifier.height(18.dp))
            Text("5G in aggiunta (EN-DC)", Modifier.padding(bottom = 6.dp), color = InkSecondary, style = MaterialTheme.typography.labelMedium)
            CellRow(it)
        }
    }
    SurfacePanel("Vicine", trailing = "${s.neighbors.size}") {
        if (s.neighbors.isEmpty()) Text("Nessuna cella vicina in questo momento.", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        s.neighbors.forEach { CellRow(it, Modifier.padding(bottom = 18.dp)) }
    }
}

@Composable
private fun CellRow(c: CellSnapshot, modifier: Modifier = Modifier) {
    val colour = rsrpColor(c.rsrpDbm)
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(c.band ?: "—", Modifier.width(64.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
            Column(Modifier.weight(1f)) {
                Text("${cellTechLabel(c.tech)} · PCI ${c.pci ?: "—"}", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Text(
                    listOfNotNull(c.freqMhz?.let { mhz(it) }, c.arfcn?.let { "ARFCN $it" }).joinToString(" · ").ifEmpty { "Frequenza ignota" },
                    color = InkSecondary, fontSize = 13.sp, maxLines = 1,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(c.rsrpDbm?.let { "${dbm(it)} dBm" } ?: "—", color = colour, style = MaterialTheme.typography.titleMedium)
                val quality = listOfNotNull(c.rsrqDb?.let { "RSRQ ${dbm(it)}" }, c.sinrDb?.let { "SINR ${dbm(it)}" })
                if (quality.isNotEmpty()) Text(quality.joinToString(" · "), color = InkSecondary, fontSize = 13.sp, maxLines = 1)
            }
        }
        Bar(c.rsrpDbm?.let { ((it + 125) / 65f).coerceIn(0.04f, 1f) } ?: 0f, colour, Modifier.padding(top = 10.dp))
    }
}

private fun statusColour(s: CheckStatus) = when (s) {
    CheckStatus.OK -> AccentEmerald
    CheckStatus.WARN -> AccentAmber
    CheckStatus.ALERT -> AccentCrimson
    CheckStatus.INFO -> InkSecondary
}

@Composable
private fun Imsi(s: CellularUiState, onRecord: () -> Unit, onShare: () -> Unit, onReset: () -> Unit) {
    val a = s.assessment
    val score = a?.score ?: 0
    val colour = if (a == null) InkDim else threatColour(score)
    SurfacePanel("Ricerca di antenne false", trailing = threatLabel(a?.level)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$score", color = colour, style = MaterialTheme.typography.displayMedium)
            Text("su 100", Modifier.padding(bottom = 9.dp), color = InkSecondary, style = MaterialTheme.typography.bodyLarge)
        }
        Bar(score / 100f, colour, Modifier.padding(vertical = 12.dp))
        Text(a?.summary ?: "Aspetto i primi dati della rete.", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        Figures {
            MetricCell("Celle viste", "${a?.uniqueCells ?: 0u}")
            MetricCell("TAC visti", "${a?.uniqueTacs ?: 0u}")
            MetricCell("Cambi di cella", "${a?.handoverCount ?: 0u}")
        }
    }
    SurfacePanel("Controlli") {
        val checks = a?.checks.orEmpty()
        if (checks.isEmpty()) Text("Ancora nessuno.", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        checks.forEachIndexed { i, c ->
            if (i > 0) HairlineDivider()
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CheckMark(when (c.status) { CheckStatus.OK -> true; CheckStatus.INFO -> null; else -> false }, statusColour(c.status))
                Column(Modifier.weight(1f)) {
                    Text(c.title, style = MaterialTheme.typography.labelLarge)
                    Text(c.detail, color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
                }
                if (c.points > 0) Text("+${c.points}", color = statusColour(c.status), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    SurfacePanel("Registrazione", trailing = if (s.recording) "${number(s.recordedRows)} righe" else null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton(if (s.recording) "Ferma" else "Registra la rete", Modifier.weight(1f), if (s.recording) AccentCrimson else Color.White, onClick = onRecord)
            if (s.lastLogFile != null) BigButton("Condividi", container = Surface2, ink = Color.White, icon = VoloIcons.Share, onClick = onShare)
        }
        s.lastLogFile?.let { Text(it.name, Modifier.padding(top = 12.dp), color = InkSecondary, style = MaterialTheme.typography.bodyMedium) }
    }
    SurfacePanel("Cronologia", trailing = "Ultimi 30") {
        val events = s.events.take(30)
        if (events.isEmpty()) Text("Nessun cambio e nessuna anomalia finora.", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        events.forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(hhmmss(e.epochMs), color = statusColour(e.severity), style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.weight(1f)) {
                    Text(e.title, style = MaterialTheme.typography.labelLarge)
                    Text(e.detail, color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        BigButton("Azzera il rilevatore", container = Surface2, ink = Color.White, icon = VoloIcons.Reset, onClick = onReset)
    }
}
