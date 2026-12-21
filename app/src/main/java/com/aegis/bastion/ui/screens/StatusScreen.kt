package com.aegis.bastion.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.AlertLevel
import com.aegis.bastion.model.AuditEntry
import com.aegis.bastion.model.ClusterAlert
import com.aegis.bastion.model.HealthCheck
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisBlue
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisSlate
import com.aegis.bastion.viewmodel.MonitorUiState
import com.aegis.bastion.viewmodel.StatusTab

/** Alerts | Health | Audit, opened from the bell in the title bar. */
@Composable
fun StatusScreen(
    state: MonitorUiState,
    onBack: () -> Unit,
    onTab: (StatusTab) -> Unit,
    onRefresh: () -> Unit,
    onOpenNode: (String) -> Unit,
    knownNodes: Set<String>,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onRefresh() }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Text("Cluster status", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface)
            IconButton(onClick = onRefresh, enabled = !state.statusLoading) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload")
            }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusTab.entries.forEach { t ->
                val label = when (t) {
                    StatusTab.ALERTS -> state.badgeCount.takeIf { it > 0 }?.let { "Alerts ($it)" } ?: "Alerts"
                    StatusTab.HEALTH -> state.health?.failing?.takeIf { it > 0 }?.let { "Health ($it)" } ?: "Health"
                    else -> t.label
                }
                FilterChip(selected = state.statusTab == t, onClick = { onTab(t) }, label = { Text(label, fontSize = 13.sp) })
            }
        }
        if (state.statusLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        }
        when (state.statusTab) {
            StatusTab.ALERTS -> AlertsList(state, onOpenNode, knownNodes)
            StatusTab.HEALTH -> HealthList(state)
            StatusTab.AUDIT -> AuditList(state)
        }
    }
}

@Composable
private fun AlertsList(state: MonitorUiState, onOpenNode: (String) -> Unit, knownNodes: Set<String>) {
    state.alertsError?.let { ErrorText(it) }
    val alerts = state.alerts?.alerts
    if (alerts == null) return
    if (alerts.isEmpty()) {
        EmptyHint("No active alerts. Nodes, switch, Netdata, jobs and health checks all look fine.")
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(alerts, key = { it.id }) { a ->
            val tappable = a.target != null && a.target in knownNodes
            AlertRow(a, if (tappable) ({ onOpenNode(a.target!!) }) else null)
        }
    }
}

@Composable
private fun AlertRow(a: ClusterAlert, onClick: (() -> Unit)?) {
    val color = levelColor(a.level)
    InfoCardClickable(onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(color)
            Spacer(Modifier.width(8.dp))
            Text(a.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface)
            Text(a.severity.uppercase(), color = color, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        if (!a.detail.isNullOrBlank()) {
            Text(a.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(listOfNotNull(a.kind, a.since?.let { "since ${shortStamp(it)}" }).joinToString("  ·  "),
            fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HealthList(state: MonitorUiState) {
    state.healthError?.let { ErrorText(it) }
    val checks = state.health?.checks ?: return
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        checks.groupBy { it.group }.forEach { (group, list) ->
            item(key = "g:$group") {
                Text(group.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            items(list, key = { it.id }) { c -> HealthRow(c) }
        }
    }
}

@Composable
private fun HealthRow(c: HealthCheck) {
    val (color, word) = when (c.ok) {
        true -> AegisGreen to "OK"
        false -> AegisRed to "FAIL"
        null -> AegisSlate to "?"
    }
    InfoCardClickable(null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(color)
            Spacer(Modifier.width(8.dp))
            Text(c.label, fontSize = 14.sp, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
            Text(word, color = color, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
        if (!c.detail.isNullOrBlank()) {
            Text(c.detail, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AuditList(state: MonitorUiState) {
    state.auditError?.let { ErrorText(it) }
    val entries = state.audit ?: return
    if (entries.isEmpty()) {
        EmptyHint("No actions recorded yet.")
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(entries) { e -> AuditRow(e) }   // no key: two actions can share a timestamp
    }
}

@Composable
private fun AuditRow(e: AuditEntry) {
    InfoCardClickable(null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (e.ok) AegisGreen else AegisRed)
            Spacer(Modifier.width(8.dp))
            Text("${e.action} ${e.target}", fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
            Text(shortStamp(e.ts), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(e.who, fontSize = 12.sp, color = AegisBlue)
        if (!e.detail.isNullOrBlank()) {
            Text(e.detail, fontSize = 12.sp, color = if (e.ok) MaterialTheme.colorScheme.onSurfaceVariant else AegisRed)
        }
    }
}

@Composable
private fun InfoCardClickable(onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    androidx.compose.material3.Card(
        onClick = onClick ?: {},
        enabled = onClick != null,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(9.dp).background(color, CircleShape))
}

@Composable
private fun ErrorText(text: String) {
    Text(text, color = AegisRed, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
}

internal fun levelColor(level: AlertLevel): Color = when (level) {
    AlertLevel.CRITICAL -> AegisRed
    AlertLevel.WARNING -> AegisAmber
    AlertLevel.INFO -> AegisBlue
}

/** "2026-12-21T13:31:02+0530" -> "12-21 13:31". */
internal fun shortStamp(iso: String): String {
    val t = iso.replace('T', ' ')
    return if (t.length >= 16 && t[4] == '-') t.substring(5, 16) else t
}
