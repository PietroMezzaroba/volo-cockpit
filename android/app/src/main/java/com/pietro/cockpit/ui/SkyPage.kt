package com.pietro.cockpit.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pietro.cockpit.sensors.FlightUiState
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentAmber
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentCrimson
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentEmerald
import com.pietro.cockpit.ui.theme.CockpitTokens.Hairline
import com.pietro.cockpit.ui.theme.CockpitTokens.InkDim
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Night
import com.pietro.cockpit.ui.theme.CockpitTokens.PlotBg
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface1
import com.pietro.cockpit.ui.theme.HairlineDivider
import com.pietro.cockpit.ui.theme.MetricCell
import com.pietro.cockpit.ui.theme.StatusChip
import com.pietro.cockpit.ui.theme.SurfacePanel
import com.pietro.cockpit.ui.theme.VoloIcons
import uniffi.cockpit_core.SatSample
import uniffi.cockpit_core.SpoofCheck
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The satellites: where they are, how strong, which ones, and whether they can be trusted. */
@Composable
fun SkyPage(s: FlightUiState, onSettings: () -> Unit, onRecord: () -> Unit) {
    Column {
        PageHeader(Page.SKY.title) {
            if (s.recording) RecPill(true, s.recordedRows, onClick = onRecord)
            RoundAction(VoloIcons.Settings, "Impostazioni", click = onSettings)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SkyPanel(s)
            SignalPanel(s)
            SatellitePanel(s.satellites)
            TrustPanel(s)
            NavBarSpacer()
        }
    }
}

/** A satellite with all its bands together. */
private data class Dot(val letter: String, val azimuth: Float, val elevation: Float, val cn0: Float, val used: Boolean, val l5: Boolean)

@Composable
private fun SkyPanel(s: FlightUiState) {
    val heading = s.headingDeg
    val dots = remember(s.satellites) {
        s.satellites.groupBy { it.gnssType to it.svid }.values.map { bands ->
            val b = bands.first()
            Dot(
                constellation(b.gnssType).first, b.azimDeg, b.elevDeg, bands.maxOf { it.cn0Dbhz }, bands.any { it.used },
                bands.any { band(it.gnssType, it.carrierFreqMhz).second },
            )
        }.sortedBy { it.cn0 }
    }
    SurfacePanel("Dal finestrino", trailing = if (heading != null) "Muso in alto · ${heading.roundToInt()}°" else "Nord in alto") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            SkyPlot(dots, heading, Modifier.widthIn(max = 340.dp).fillMaxWidth().aspectRatio(1f))
        }
        Spacer(Modifier.height(14.dp))
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Legend("Usato") { Box(Modifier.size(12.dp).background(AccentEmerald, CircleShape)) }
            Legend("Solo visto") { Box(Modifier.size(12.dp).border(2.dp, AccentEmerald, CircleShape)) }
            Legend("Con L5") { Box(Modifier.size(14.dp).border(2.dp, Color.White, CircleShape).padding(4.dp).background(AccentEmerald, CircleShape)) }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                // Without a course the comparison between the two sides makes no sense
                heading == null -> "Appena ti muovi ti dico da che lato si vede meglio il cielo."
                s.sky?.windowSide == "Destra" -> "Si riceve meglio dal finestrino di destra"
                s.sky?.windowSide == "Sinistra" -> "Si riceve meglio dal finestrino di sinistra"
                else -> "I due lati ricevono uguale"
            },
            color = if (heading == null) InkSecondary else Color.White, style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun Legend(text: String, mark: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        mark()
        Text(text, color = InkSecondary, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SkyPlot(dots: List<Dot>, heading: Float?, modifier: Modifier) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true } }
    Canvas(modifier) {
        val c = center
        val r = min(size.width, size.height) / 2 - 22.dp.toPx()
        val turn = heading ?: 0f
        fun radius(el: Float) = r * (90f - el.coerceIn(-20f, 90f)) / 90f
        fun point(az: Float, el: Float): Offset {
            val a = Math.toRadians((az - turn).toDouble())
            return Offset(c.x + radius(el) * sin(a).toFloat(), c.y - radius(el) * cos(a).toFloat())
        }
        drawCircle(PlotBg, r, c)
        if (heading != null) {
            // What a passenger sees from each side, between 5° and 60° above the horizon
            val outer = radius(5f)
            val inner = radius(60f)
            val middle = (outer + inner) / 2
            for (start in listOf(-75f, 105f)) drawArc(
                Color.White.copy(alpha = 0.07f), start, 150f, false, Offset(c.x - middle, c.y - middle), Size(middle * 2, middle * 2), style = Stroke(outer - inner),
            )
        }
        for (el in listOf(0f, 30f, 60f)) drawCircle(Hairline, radius(el), c, style = Stroke(1.5.dp.toPx()))
        for ((az, name) in listOf(0f to "N", 90f to "E", 180f to "S", 270f to "O")) {
            val p = point(az, -10f)
            text(name, Offset(p.x, p.y + 4.dp.toPx()), 13.sp, if (name == "N") Color.White else InkSecondary, paint)
        }
        if (heading != null) aircraft(c, 15.dp.toPx(), Color.White) else drawCircle(InkDim, 3.dp.toPx(), c)
        val size = 10.dp.toPx()
        for (d in dots) {
            val p = point(d.azimuth, d.elevation)
            val colour = cn0Color(d.cn0)
            if (d.l5) drawCircle(Color.White, size + 3.5.dp.toPx(), p, style = Stroke(1.8.dp.toPx()))
            drawCircle(if (d.used) colour else PlotBg, size, p)
            if (!d.used) drawCircle(colour, size, p, style = Stroke(2.dp.toPx()))
            text(d.letter.take(1), Offset(p.x, p.y + 4.dp.toPx()), 11.sp, if (d.used) Night else colour, paint)
        }
    }
}

private fun DrawScope.text(t: String, at: Offset, size: TextUnit, colour: Color, paint: Paint) {
    paint.color = colour.toArgb()
    paint.textSize = size.toPx()
    drawContext.canvas.nativeCanvas.drawText(t, at.x, at.y, paint)
}

private fun DrawScope.aircraft(c: Offset, s: Float, colour: Color) {
    val right = listOf(
        0f to -1f, 0.12f to -0.6f, 0.12f to -0.15f, 1f to 0.2f, 1f to 0.35f, 0.12f to 0.15f, 0.1f to 0.7f, 0.4f to 0.9f, 0.4f to 1f, 0f to 0.9f,
    )
    val p = Path()
    (right + right.reversed().map { -it.first to it.second }).forEachIndexed { i, (x, y) ->
        if (i == 0) p.moveTo(c.x + x * s, c.y + y * s) else p.lineTo(c.x + x * s, c.y + y * s)
    }
    p.close()
    drawPath(p, colour)
}

@Composable
private fun SignalPanel(s: FlightUiState) {
    val sky = s.sky
    SurfacePanel("Segnale", trailing = "Media dei 4 più forti") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Band("Banda L1", sky?.cn0Top4L1, sky?.l1Count, Modifier.weight(1f))
            Band("Banda L5", sky?.cn0Top4L5, sky?.l5Count, Modifier.weight(1f))
        }
        Spacer(Modifier.height(18.dp))
        LineChart(
            listOf(s.l1Cn0History to AccentEmerald, s.l5Cn0History to Color.White), "dB-Hz", range = 10f..50f,
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Legend("L1") { Box(Modifier.size(14.dp, 4.dp).background(AccentEmerald, CircleShape)) }
            Legend("L5") { Box(Modifier.size(14.dp, 4.dp).background(Color.White, CircleShape)) }
        }
        Spacer(Modifier.height(16.dp))
        val drop = s.cn0Drop
        val count = (drop?.dropCount ?: 0u).toInt()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        drop?.active == true -> "Calo improvviso in corso"
                        count == 1 -> "Un calo improvviso finora"
                        count > 1 -> "$count cali improvvisi finora"
                        else -> "Nessun calo improvviso"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                val detail = listOfNotNull(
                    drop?.baselineDbhz?.let { "di solito ${decimal(it)} dB-Hz" }, drop?.deltaDbhz?.let { "ora ${signed(it)} dB" },
                )
                if (detail.isNotEmpty()) Text(detail.joinToString(", "), color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
            }
            if (drop?.baselineDbhz != null || count > 0) {
                Box(Modifier.size(14.dp).background(if (drop?.active == true) AccentCrimson else if (count > 0) AccentAmber else AccentEmerald, CircleShape))
            }
        }
    }
}

@Composable
private fun Band(name: String, cn0: Float?, count: UInt?, modifier: Modifier) {
    Column(modifier) {
        Text(cn0?.let { decimal(it) } ?: "—", color = cn0Color(cn0), style = MaterialTheme.typography.displaySmall)
        Text("dB-Hz", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        Bar((cn0 ?: 0f) / 50f, cn0Color(cn0))
        Text("$name · ${count ?: 0u} segnali", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** How much of a scale is reached. */
@Composable
internal fun Bar(fraction: Float, colour: Color, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(CockpitTokens.Surface2)) {
        if (fraction > 0f) Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(6.dp).background(colour, CircleShape))
    }
}

/** Short and full name of a constellation. */
private fun constellation(gnssType: UInt): Pair<String, String> = when (gnssType.toInt()) {
    1 -> "G" to "GPS"
    2 -> "S" to "SBAS"
    3 -> "R" to "Glonass"
    4 -> "J" to "QZSS"
    5 -> "C" to "BeiDou"
    6 -> "E" to "Galileo"
    7 -> "I" to "NavIC"
    else -> "?" to "GNSS"
}

/** Name of the band, and whether it is one of the L5 family. */
private fun band(gnssType: UInt, mhz: Float?): Pair<String, Boolean> {
    if (mhz == null || !mhz.isFinite() || mhz <= 0f) return "L1" to false
    val name = when (gnssType.toInt()) {
        6 -> when (mhz) {
            in 1160f..1195f -> "E5a"
            in 1195f..1225f -> "E5b"
            in 1260f..1300f -> "E6"
            else -> "E1"
        }
        3 -> when (mhz) {
            in 1235f..1265f -> "G2"
            in 1185f..1215f -> "G3"
            else -> "G1"
        }
        5 -> when (mhz) {
            in 1160f..1195f -> "B2a"
            in 1195f..1225f -> "B2b"
            in 1255f..1285f -> "B3"
            in 1570f..1585f -> "B1C"
            else -> "B1I"
        }
        else -> when (mhz) {
            in 1155f..1205f -> "L5"
            in 1210f..1250f -> "L2"
            else -> "L1"
        }
    }
    return name to (mhz in 1150f..1230f)
}

@Composable
private fun SatellitePanel(satellites: List<SatSample>) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val used = satellites.count { it.used }
    val l5 = satellites.count { band(it.gnssType, it.carrierFreqMhz).second }
    val families = remember(satellites) {
        satellites.groupBy { it.gnssType }.entries.sortedByDescending { e -> e.value.count { it.used } * 100 + e.value.size }
    }
    val shown = remember(satellites, filter) {
        satellites.filter { filter == 0 || (filter == 1 && it.used) || (filter == 2 && band(it.gnssType, it.carrierFreqMhz).second) }
            .sortedWith(compareByDescending<SatSample> { it.used }.thenByDescending { it.cn0Dbhz }.thenBy { it.gnssType }.thenBy { it.svid })
    }
    SurfacePanel("Segnali ricevuti", trailing = "$used usati su ${satellites.size}") {
        if (families.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                families.take(5).forEach { (type, list) ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(Surface1).padding(horizontal = 4.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val best = list.maxOf { it.cn0Dbhz }
                        Text(constellation(type).second, color = InkSecondary, fontSize = 13.sp, maxLines = 1)
                        Text("${list.count { it.used }}/${list.size}", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(if (best > 0) "${best.roundToInt()} dB" else "—", color = cn0Color(best), fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        Choices(listOf(0, 1, 2), filter, { listOf("Tutti ${satellites.size}", "Usati $used", "L5 $l5")[it] }) { filter = it }
        Spacer(Modifier.height(8.dp))
        if (shown.isEmpty()) {
            Text(
                if (satellites.isEmpty()) "Nessun satellite in vista." else "Nessun segnale di questo tipo.",
                Modifier.padding(vertical = 8.dp), color = InkSecondary, style = MaterialTheme.typography.bodyMedium,
            )
        }
        shown.forEach { SatelliteRow(it) }
    }
}

@Composable
private fun SatelliteRow(s: SatSample) {
    val colour = cn0Color(s.cn0Dbhz)
    val ink = if (s.used) Color.White else InkSecondary
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(112.dp)) {
            Text("${constellation(s.gnssType).second} ${s.svid}", color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Text(
                band(s.gnssType, s.carrierFreqMhz).first + (s.carrierFreqMhz?.let { " · ${it.roundToInt()} MHz" } ?: ""),
                color = InkSecondary, fontSize = 13.sp, maxLines = 1,
            )
        }
        Bar(s.cn0Dbhz / 50f, if (s.used) colour else colour.copy(alpha = 0.45f), Modifier.weight(1f))
        Text(
            if (s.cn0Dbhz > 0) decimal(s.cn0Dbhz) else "—", Modifier.width(52.dp).padding(start = 12.dp),
            color = colour, style = MaterialTheme.typography.labelLarge, maxLines = 1,
        )
        Column(Modifier.width(56.dp), horizontalAlignment = Alignment.End) {
            Text("${s.elevDeg.roundToInt()}° alto", color = InkSecondary, fontSize = 13.sp, maxLines = 1)
            Text("${s.azimDeg.roundToInt()}° ${compass(s.azimDeg)}", color = InkSecondary, fontSize = 13.sp, maxLines = 1)
        }
    }
}

@Composable
private fun TrustPanel(s: FlightUiState) {
    val spoof = s.spoof
    val checks = spoof?.checks.orEmpty()
    // With no reading at all the engine finds nothing wrong, but that is not a good result
    val known = checks.any { it.ok != null }
    SurfacePanel("Ci si può fidare?", trailing = if (known) "Sospetto ${spoof?.score ?: 0}" else null) {
        if (!known) {
            Text("Servono le prime posizioni per controllare i segnali.", color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        } else {
            val (label, colour) = when (spoof?.level ?: 0u) {
                0u -> "Coerente" to AccentEmerald
                1u -> "Sospetto" to AccentAmber
                else -> "Probabile spoofing" to AccentCrimson
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(label, colour)
                Text(spoof?.summary.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (checks.isNotEmpty()) Spacer(Modifier.height(10.dp))
        checks.forEachIndexed { i, c ->
            if (i > 0) HairlineDivider()
            CheckRow(c)
        }
    }
}

@Composable
private fun CheckRow(c: SpoofCheck) {
    val colour = when (c.ok) {
        true -> AccentEmerald
        null -> InkDim
        false -> if (c.weight >= 2) AccentCrimson else AccentAmber
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CheckMark(c.ok, colour)
        Column(Modifier.weight(1f)) {
            Text(c.label, style = MaterialTheme.typography.labelLarge)
            Text(c.detail, color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        if (c.weight > 0) Text("+${c.weight}", color = colour, style = MaterialTheme.typography.labelLarge)
    }
}

/** Tick, exclamation mark or dash: the state is never only a colour. */
@Composable
internal fun CheckMark(ok: Boolean?, colour: Color) {
    Box(Modifier.size(26.dp).background(colour.copy(alpha = if (ok == null) 0.25f else 1f), CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(12.dp)) {
            val stroke = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val w = size.width
            val h = size.height
            when (ok) {
                true -> drawPath(Path().apply { moveTo(w * 0.05f, h * 0.55f); lineTo(w * 0.38f, h * 0.88f); lineTo(w * 0.95f, h * 0.18f) }, Night, style = stroke)
                false -> {
                    drawLine(Night, Offset(w / 2, 0f), Offset(w / 2, h * 0.6f), stroke.width, StrokeCap.Round)
                    drawCircle(Night, stroke.width * 0.6f, Offset(w / 2, h * 0.95f))
                }
                null -> drawLine(Color.White, Offset(w * 0.15f, h / 2), Offset(w * 0.85f, h / 2), stroke.width, StrokeCap.Round)
            }
        }
    }
}
