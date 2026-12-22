package com.pietro.cockpit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.pietro.cockpit.ui.theme.CockpitTokens
import kotlin.math.max

/**
 * The last samples of one or more series on the same scale, with its ends written on the left. The first series is
 * filled down to the bottom. A null sample breaks the line.
 */
@Composable
fun LineChart(series: List<Pair<List<Float?>, Color>>, unit: String, modifier: Modifier = Modifier, minSpan: Float = 1f, range: ClosedFloatingPointRange<Float>? = null) {
    val values = series.flatMap { it.first }.filterNotNull()
    Box(modifier.fillMaxWidth().height(124.dp).clip(CockpitTokens.InsetShape).background(CockpitTokens.PlotBg)) {
        if (series.none { s -> s.first.count { it != null } >= 2 }) {
            Text("Raccolgo i dati…", Modifier.align(Alignment.Center), color = CockpitTokens.InkDim, style = MaterialTheme.typography.bodyMedium)
            return@Box
        }
        val middle = (values.min() + values.max()) / 2
        val half = max(values.max() - values.min(), minSpan) / 2
        val low = range?.start ?: (middle - half)
        val high = range?.endInclusive ?: (middle + half)
        Canvas(Modifier.fillMaxSize().padding(top = 32.dp, bottom = 12.dp)) {
            series.forEachIndexed { index, (points, colour) ->
                if (points.size < 2) return@forEachIndexed
                val step = size.width / (points.size - 1)
                fun y(v: Float) = size.height * (1f - ((v - low) / (high - low)).coerceIn(0f, 1f))
                val line = Path()
                val area = Path()
                var from = -1
                points.forEachIndexed { i, v ->
                    if (v == null) {
                        if (from >= 0) { area.lineTo((i - 1) * step, size.height); area.lineTo(from * step, size.height); area.close() }
                        from = -1
                    } else {
                        val p = Offset(i * step, y(v))
                        if (from < 0) { from = i; line.moveTo(p.x, p.y); area.moveTo(p.x, p.y) } else { line.lineTo(p.x, p.y); area.lineTo(p.x, p.y) }
                    }
                }
                if (from >= 0) { area.lineTo(size.width, size.height); area.lineTo(from * step, size.height); area.close() }
                if (index == 0) drawPath(area, colour.copy(alpha = 0.16f))
                drawPath(line, colour, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        // Without a fixed scale what matters is between which values it moved
        val (from, to) = if (range == null) values.min() to values.max() else low to high
        Text(
            "da ${decimal(from, 0)} a ${decimal(to, 0)}".replace('-', '−') + " $unit", Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            color = CockpitTokens.InkSecondary, style = MaterialTheme.typography.labelMedium,
        )
    }
}
