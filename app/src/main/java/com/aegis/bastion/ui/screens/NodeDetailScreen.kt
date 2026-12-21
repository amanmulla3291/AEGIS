package com.aegis.bastion.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.NodeDetail
import com.aegis.bastion.model.SmartReading
import com.aegis.bastion.ui.components.ChartLine
import com.aegis.bastion.ui.components.LineChartCard
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisBlue
import com.aegis.bastion.ui.theme.AegisCyan
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.viewmodel.MonitorUiState
import com.aegis.bastion.viewmodel.NODE_RANGES

/** One node's history (Netdata), raised alarms and disk SMART. */
@Composable
fun NodeDetailScreen(
    state: MonitorUiState,
    onBack: () -> Unit,
    onMinutes: (Int) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Text(state.nodeName ?: "", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface)
            IconButton(onClick = onRefresh, enabled = !state.nodeLoading) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload")
            }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NODE_RANGES.forEach { (minutes, label) ->
                FilterChip(selected = state.nodeMinutes == minutes, onClick = { onMinutes(minutes) },
                    label = { Text(label, fontSize = 13.sp) })
            }
        }
        if (state.nodeLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        state.nodeError?.let {
            Text(it, color = AegisRed, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        }
        state.node?.let { DetailBody(it) }
    }
}

@Composable
private fun DetailBody(d: NodeDetail) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!d.telemetry) {
            EmptyHint("No Netdata answers for ${d.name}, so there is no history. Check that its Netdata child streams to mgmt01.")
            return@Column
        }
        if (d.alarms.isNotEmpty()) {
            SectionTitle("Raised alarms")
            d.alarms.forEach { a ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(a.summary ?: a.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                            modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        Text(a.status, color = if (a.status == "CRITICAL") AegisRed else AegisAmber,
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    Text(listOfNotNull(a.value, a.chart).joinToString("  ·  "), fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        val s = d.series
        LineChartCard("CPU", "%", listOf(ChartLine("cpu", s["cpu_pct"].orEmpty(), AegisCyan)), fixedMax = 100.0)
        LineChartCard("Memory", "%", listOf(ChartLine("ram", s["ram_pct"].orEmpty(), AegisBlue)), fixedMax = 100.0)
        LineChartCard("CPU temperature", " °C", listOf(ChartLine("temp", s["temp_c"].orEmpty(), AegisAmber)))
        LineChartCard("Load (1 min)", "", listOf(ChartLine("load", s["load"].orEmpty(), AegisGreen)), decimals = 2)
        LineChartCard(
            "Network", " Mb/s",
            listOf(
                ChartLine("in", s["net_in_kbps"].orEmpty().map { listOf(it[0], it[1] / 1000.0) }, AegisCyan),
                ChartLine("out", s["net_out_kbps"].orEmpty().map { listOf(it[0], it[1] / 1000.0) }, AegisAmber),
            ),
            decimals = 2,
        )

        SectionTitle("Disks (SMART)")
        if (d.smart.isEmpty()) {
            Text("No smartctl data from Netdata for this node.", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            d.smart.groupBy { it.family ?: diskOf(it) }.forEach { (disk, readings) ->
                InfoCard {
                    Text(disk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    readings.forEach { r -> SmartLine(r) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SmartLine(r: SmartReading) {
    val what = r.context.removePrefix("smartctl.").removePrefix("device_").replace('_', ' ')
    val failed = r.context.endsWith("smart_status") && (r.values["failed"] ?: 0.0) > 0
    val passed = r.context.endsWith("smart_status") && (r.values["passed"] ?: 0.0) > 0
    val text = when {
        failed -> "FAILED"
        passed -> "passed"
        else -> r.values.entries.joinToString("  ") { (k, v) ->
            (if (r.values.size > 1) "$k " else "") + fmt(v, if (v % 1.0 == 0.0) 0 else 1) + (r.units?.let { " $it" } ?: "")
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(what, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(text, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
            color = when { failed -> AegisRed; passed -> AegisGreen; else -> MaterialTheme.colorScheme.onSurface })
    }
}

private fun diskOf(r: SmartReading): String =
    Regex("smartctl\\.device_([a-z0-9]+)").find(r.chart)?.groupValues?.get(1) ?: "disk"

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun InfoCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}
