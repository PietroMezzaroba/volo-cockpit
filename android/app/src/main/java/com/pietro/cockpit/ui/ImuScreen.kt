package com.pietro.cockpit.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pietro.cockpit.sensors.ImuSensorBridge
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.Hairline
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Night
import com.pietro.cockpit.ui.theme.CockpitTokens.PlotBg
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface2
import com.pietro.cockpit.ui.theme.MetricCell
import com.pietro.cockpit.ui.theme.MicroLabel
import com.pietro.cockpit.ui.theme.SurfacePanel
import com.pietro.cockpit.ui.theme.VoloIcons
import uniffi.cockpit_core.ImuAxis
import uniffi.cockpit_core.ImuSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Load, vibrations and rotation of the phone. The field at the top takes the colour of the turbulence. */
@Composable
fun MotionPage(bridge: ImuSensorBridge, onSettings: () -> Unit) {
    val s by bridge.state.collectAsStateWithLifecycle()
    Column {
        PageHeader(Page.MOTION.title) {
            RoundAction(VoloIcons.Reset, "Azzera i picchi") { bridge.reset() }
            RoundAction(VoloIcons.Settings, "Impostazioni", click = onSettings)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Load(s)
            Figures(Modifier.padding(horizontal = 24.dp, vertical = 20.dp)) {
                MetricCell("Minimo", "${decimal(s.minG, 2)} g")
                MetricCell("Picco", "${decimal(s.peakG, 2)} g")
                MetricCell("Scossa più forte", "${decimal(s.maxLinearG, 2)} g")
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Axis("Asse X", s.accXG, Modifier.weight(1f))
                Axis("Asse Y", s.accYG, Modifier.weight(1f))
                Axis("Asse Z", s.accZG, Modifier.weight(1f))
            }
            SpectrumPanel(s, bridge::setAxis)
            WaveformPanel(s)
            if (s.hasGyro) SurfacePanel("Rotazione", trailing = "gradi al secondo") {
                Figures {
                    MetricCell("Rollio", signed(s.gyroRollDps))
                    MetricCell("Beccheggio", signed(s.gyroPitchDps))
                    MetricCell("Imbardata", signed(s.gyroYawDps))
                }
            }
            NavBarSpacer()
        }
    }
}

/** Orange and not red for the worst: red is for emergencies only. */
private fun turbulenceColour(level: String) = AltitudeScale.quality(
    when (level) {
        "Forte" -> 0f
        "Moderata" -> 1 / 3f
        "Leggera" -> 2 / 3f
        else -> 1f
    }
)

@Composable
private fun Load(s: ImuSnapshot) {
    val live = s.sampleRateHz > 0f
    val field by animateColorAsState(if (live) turbulenceColour(s.turbulenceLevel) else Surface2, label = "turbulence")
    val ink = if (live) Night else Color.White
    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(44.dp)).background(field).padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(when {
                    !live -> "Avvio i sensori…"
                    s.turbulenceLevel == "Calmo" -> "Tutto calmo"
                    else -> "Turbolenza ${s.turbulenceLevel.lowercase()}"
                }, style = MaterialTheme.typography.titleMedium)
                if (live) Text("${s.sampleRateHz.roundToInt()} Hz", style = MaterialTheme.typography.titleMedium)
            }
            Text(if (live) decimal(s.totalG, 2) else "—", style = MaterialTheme.typography.displayLarge, maxLines = 1)
            Text("g · vibrazione ${decimal(s.rmsG, 3)} g", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(14.dp))
            // From 0 to 2 g: the thick stretch goes from the minimum to the peak
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val r = 14.dp.toPx()
                val y = size.height / 2
                fun x(g: Float) = r + (g / 2f).coerceIn(0f, 1f) * (size.width - 2 * r)
                drawLine(ink.copy(alpha = 0.18f), Offset(4f, y), Offset(size.width - 4f, y), 8.dp.toPx(), StrokeCap.Round)
                if (live) {
                    drawLine(ink, Offset(x(s.minG), y), Offset(x(s.peakG), y), 8.dp.toPx(), StrokeCap.Round)
                    drawCircle(ink, r, Offset(x(s.totalG), y))
                    drawCircle(field, 5.dp.toPx(), Offset(x(s.totalG), y))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("0", "0,5", "1 g", "1,5", "2").forEach { Text(it, fontSize = 15.sp) }
            }
        }
    }
}

/** A bar from the middle, up to 2 g each way. */
@Composable
private fun Axis(name: String, g: Float, modifier: Modifier) {
    Column(modifier) {
        MicroLabel(name)
        Text("${signed(g, 2)} g", Modifier.padding(top = 2.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Canvas(Modifier.fillMaxWidth().height(6.dp)) {
            val y = size.height / 2
            val middle = size.width / 2
            drawLine(Surface2, Offset(y, y), Offset(size.width - y, y), size.height, StrokeCap.Round)
            drawLine(Color.White, Offset(middle, y), Offset(middle + (g / 2f).coerceIn(-1f, 1f) * (middle - y), y), size.height, StrokeCap.Round)
        }
    }
}

private val ImuAxis.label
    get() = when (this) {
        ImuAxis.TOTAL -> "Totale"
        ImuAxis.X -> "X"
        ImuAxis.Y -> "Y"
        ImuAxis.Z -> "Z"
    }

@Composable
private fun SpectrumPanel(s: ImuSnapshot, onAxis: (ImuAxis) -> Unit) {
    SurfacePanel("Vibrazioni", trailing = if (s.nyquistHz > 0f) "da 0 a ${s.nyquistHz.roundToInt()} Hz" else null) {
        Choices(listOf(ImuAxis.TOTAL, ImuAxis.X, ImuAxis.Y, ImuAxis.Z), s.axis, { it.label }, onSelect = onAxis)
        Spacer(Modifier.height(12.dp))
        val bins = s.spectrum
        Box(Modifier.fillMaxWidth().height(160.dp).clip(CockpitTokens.InsetShape).background(PlotBg).padding(14.dp)) {
            if (bins.isEmpty()) {
                Text("Raccolgo i dati…", Modifier.align(Alignment.Center), color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
            } else Canvas(Modifier.fillMaxSize()) {
                val top = max(0.05f, bins.max())
                val step = size.width / bins.size
                val peak = bins.indices.maxBy { bins[it] }
                bins.forEachIndexed { i, v ->
                    val part = (v / top).coerceIn(0f, 1f)
                    val h = max(part * size.height, 2f)
                    // The colour is how strong it is, and the strongest one is white
                    val colour = if (i == peak && v > 0f) Color.White else AltitudeScale.quality(1f - part)
                    drawRoundRect(colour, Offset(i * step + step * 0.12f, size.height - h), Size(step * 0.76f, h), CornerRadius(step * 0.38f))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Figures {
            MetricCell("Più forte a", if (s.peakFreqHz > 0f) "${decimal(s.peakFreqHz)} Hz" else "—")
            MetricCell("Ampiezza", "${decimal(s.peakAmpG, 3)} g")
            MetricCell("Come un motore a", if (s.peakRpm > 0u) "${number(s.peakRpm.toInt())} giri" else "—")
        }
    }
}

@Composable
private fun WaveformPanel(s: ImuSnapshot) {
    val wave = s.waveform
    val top = max(0.10f, wave.maxOfOrNull { abs(it) } ?: 0f)
    SurfacePanel("Sismografo", trailing = "±${decimal(top, 2)} g · asse ${s.axis.label.lowercase()}") {
        Box(Modifier.fillMaxWidth().height(120.dp).clip(CockpitTokens.InsetShape).background(PlotBg).padding(vertical = 12.dp)) {
            if (wave.size < 2) {
                Text("Raccolgo i dati…", Modifier.align(Alignment.Center), color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
            } else Canvas(Modifier.fillMaxSize()) {
                val middle = size.height / 2
                drawLine(Hairline, Offset(0f, middle), Offset(size.width, middle), 1.5.dp.toPx())
                val line = Path()
                wave.forEachIndexed { i, v ->
                    val x = i * size.width / (wave.size - 1)
                    val y = middle - v / top * middle * 0.94f
                    if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
                }
                drawPath(line, turbulenceColour(s.turbulenceLevel), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
