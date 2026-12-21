package com.aegis.bastion.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One line on a chart: points are [unixSeconds, value], oldest first. */
data class ChartLine(val label: String, val points: List<List<Double>>, val color: Color)

/**
 * Small time-series card: title, latest value(s), the lines, and the min/max of
 * the visible range. [fixedMax] pins the top (e.g. 100 for percentages).
 */
@Composable
fun LineChartCard(
    title: String,
    unit: String,
    lines: List<ChartLine>,
    modifier: Modifier = Modifier,
    fixedMax: Double? = null,
    decimals: Int = 1,
) {
    val all = lines.flatMap { l -> l.points.mapNotNull { it.getOrNull(1) } }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface)
                lines.forEach { l ->
                    val last = l.points.lastOrNull()?.getOrNull(1)
                    Text(
                        (if (lines.size > 1) "${l.label} " else "") +
                            (last?.let { "${format(it, decimals)}$unit" } ?: "—"),
                        color = l.color,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (all.isEmpty()) {
                Text("No data", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            val lo = minOf(0.0, all.min())
            val hi = maxOf(fixedMax ?: 0.0, all.max()).let { if (it <= lo) lo + 1.0 else it }
            val t0 = lines.mapNotNull { it.points.firstOrNull()?.getOrNull(0) }.minOrNull() ?: 0.0
            val t1 = lines.mapNotNull { it.points.lastOrNull()?.getOrNull(0) }.maxOrNull() ?: 1.0
            val span = (t1 - t0).takeIf { it > 0 } ?: 1.0
            val grid = MaterialTheme.colorScheme.outlineVariant
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(110.dp)
            ) {
                for (i in 0..2) {
                    val y = size.height * i / 2f
                    drawLine(grid.copy(alpha = 0.4f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
                lines.forEach { l ->
                    val path = Path()
                    var started = false
                    l.points.forEach { p ->
                        val t = p.getOrNull(0) ?: return@forEach
                        val v = p.getOrNull(1) ?: return@forEach
                        val x = ((t - t0) / span * size.width).toFloat()
                        val y = (size.height - (v - lo) / (hi - lo) * size.height).toFloat()
                        if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
                    }
                    drawPath(path, l.color, style = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                Text("min ${format(all.min(), decimals)}$unit", fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text("max ${format(all.max(), decimals)}$unit", fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun format(v: Double, decimals: Int): String = "%.${decimals}f".format(v)
