package com.aegis.bastion.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.R
import com.aegis.bastion.model.ComputeNode
import com.aegis.bastion.model.HeadNode
import com.aegis.bastion.model.NodeState
import com.aegis.bastion.ui.components.ConfirmActionDialog
import com.aegis.bastion.ui.components.DrainReasonDialog
import com.aegis.bastion.ui.components.MetricLine
import com.aegis.bastion.ui.components.NodeStatePill
import com.aegis.bastion.ui.components.StatusBadge
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisCyan
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisSlate
import com.aegis.bastion.viewmodel.DashboardUiState

private sealed interface PendingNodeAction {
    val node: String
    data class Drain(override val node: String) : PendingNodeAction
    data class Resume(override val node: String) : PendingNodeAction
    data class Reboot(override val node: String) : PendingNodeAction
    data class Wake(override val node: String) : PendingNodeAction
}

@Composable
fun NodesScreen(
    state: DashboardUiState,
    onDrain: (String, String) -> Unit,
    onResume: (String) -> Unit,
    onReboot: (String) -> Unit,
    onWake: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenNode: (String) -> Unit = {},
) {
    var pending by remember { mutableStateOf<PendingNodeAction?>(null) }
    val defaultReason = stringResource(R.string.drain_default_reason)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            HeadNodeCard(
                head = state.snapshot?.head,
                linkUp = state.lastPollOk,
                errorText = state.lastErrorText,
            )
        }

        if (state.nodes.isEmpty() && state.hasLoadedOnce) {
            item { EmptyHint("No nodes reported by mgmt01 yet.") }
        }

        items(state.nodes, key = { it.name }) { node ->
            NodeCard(
                node = node,
                busy = state.actionInFlight?.endsWith(":${node.name}") == true,
                onDrain = { pending = PendingNodeAction.Drain(node.name) },
                onResume = { pending = PendingNodeAction.Resume(node.name) },
                onReboot = { pending = PendingNodeAction.Reboot(node.name) },
                onWake = { pending = PendingNodeAction.Wake(node.name) },
                onOpen = { onOpenNode(node.name) },
            )
        }
    }

    when (val action = pending) {
        null -> Unit
        is PendingNodeAction.Drain -> DrainReasonDialog(
            nodeName = action.node,
            defaultReason = defaultReason,
            onConfirm = { reason -> onDrain(action.node, reason) },
            onDismiss = { pending = null },
        )
        is PendingNodeAction.Resume -> ConfirmActionDialog(
            title = "Resume ${action.node}",
            body = "Return ${action.node} to the Slurm scheduling pool?",
            confirmLabel = "Resume",
            confirmColor = AegisGreen,
            onConfirm = { onResume(action.node) },
            onDismiss = { pending = null },
        )
        is PendingNodeAction.Reboot -> ConfirmActionDialog(
            title = "Reboot ${action.node}",
            body = "This reboots ${action.node} now. Any job still running on it will be lost. " +
                "Drain it first if you want running work to finish.",
            confirmLabel = "Reboot",
            onConfirm = { onReboot(action.node) },
            onDismiss = { pending = null },
        )
        is PendingNodeAction.Wake -> ConfirmActionDialog(
            title = "Wake ${action.node}",
            body = "Send a Wake-on-LAN magic packet to ${action.node}?",
            confirmLabel = "Send packet",
            confirmColor = AegisCyan,
            onConfirm = { onWake(action.node) },
            onDismiss = { pending = null },
        )
    }
}

// ---------------------------------------------------------------------------

@Composable
private fun HeadNodeCard(head: HeadNode?, linkUp: Boolean, errorText: String?) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = head?.name ?: "mgmt01",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Head node",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusBadge(
                    text = if (linkUp) "LINK UP" else "LINK DOWN",
                    color = if (linkUp) AegisGreen else AegisRed,
                )
            }

            if (!linkUp && errorText != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(12.dp))
            Gauge("CPU", head?.cpuPct)
            Spacer(Modifier.height(8.dp))
            Gauge("RAM", head?.ramPct)
            Spacer(Modifier.height(8.dp))
            Gauge("Root disk", head?.diskRootPct)
            Spacer(Modifier.height(10.dp))
            MetricLine("Load 1m", head?.load1m?.let { fmt(it, 2) } ?: "N/A")
        }
    }
}

@Composable
private fun Gauge(label: String, percent: Double?) {
    val fraction = ((percent ?: 0.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
    val tint = when {
        percent == null -> AegisSlate
        percent >= 90 -> AegisRed
        percent >= 75 -> AegisAmber
        else -> AegisCyan
    }
    Column {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = percent?.let { "${fmt(it, 1)}%" } ?: "N/A",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = tint,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
            color = tint,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeCard(
    node: ComputeNode,
    busy: Boolean,
    onDrain: () -> Unit,
    onResume: () -> Unit,
    onReboot: () -> Unit,
    onWake: () -> Unit,
    onOpen: () -> Unit,
) {
    val state = node.nodeState
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),   // tap for history, alarms and SMART
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = node.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                NodeStatePill(node.state)
            }

            if (!node.reason.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = node.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisAmber,
                )
            }

            Spacer(Modifier.height(10.dp))

            // Slurm CPU allocation A/I/O/T
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "CPUs A/I/O/T",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    node.cpuAllocationLabel,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            node.allocationFraction?.let { f ->
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = com.aegis.bastion.ui.theme.colorForState(state),
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }

            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MetricLine("Mem", formatMemory(node.memoryMb))
                MetricLine("Load", node.load?.let { fmt(it, 2) } ?: "N/A")
            }

            Spacer(Modifier.height(8.dp))
            // Netdata hardware telemetry - optional, never fails the card.
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryChip(
                    icon = Icons.Outlined.Thermostat,
                    text = node.hw?.tempC?.let { "${fmt(it, 1)}°C" } ?: "N/A",
                    tint = tempTint(node.hw?.tempC),
                )
                TelemetryChip(
                    icon = Icons.Outlined.Memory,
                    text = node.hw?.cpuPct?.let { "${fmt(it, 0)}%" } ?: "N/A",
                    tint = if (node.hw?.cpuPct == null) AegisSlate else AegisCyan,
                )
                if (node.notResponding) {
                    StatusBadge("NOT RESPONDING", AegisRed, showDot = false)
                } else if (node.poweredDown) {
                    StatusBadge("POWERED OFF", AegisSlate, showDot = false)
                }
            }

            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state == NodeState.DRAIN || state == NodeState.DOWN) {
                    ActionButton(
                        stringResource(R.string.action_resume),
                        Icons.Outlined.PlayArrow, AegisGreen, !busy, onResume,
                    )
                } else {
                    ActionButton(
                        stringResource(R.string.action_drain),
                        Icons.Outlined.WaterDrop, AegisAmber, !busy, onDrain,
                    )
                }
                ActionButton(
                    stringResource(R.string.action_reboot),
                    Icons.Outlined.RestartAlt, AegisRed, !busy, onReboot,
                )
                ActionButton(
                    stringResource(R.string.action_wake),
                    Icons.Outlined.Bolt, AegisCyan, !busy, onWake,
                )
            }
        }
    }
}

@Composable
private fun TelemetryChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = tint)
    }
}

@Composable
private fun ActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 12.dp, vertical = 6.dp,
        ),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.size(6.dp))
        Text(label, fontSize = 13.sp, color = tint)
    }
}

@Composable
internal fun EmptyHint(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// --- formatting helpers ----------------------------------------------------

internal fun fmt(value: Double, decimals: Int): String =
    String.format(java.util.Locale.US, "%.${decimals}f", value)

private fun formatMemory(mb: Long?): String = when {
    mb == null -> "N/A"
    mb >= 1024 -> "${fmt(mb / 1024.0, 1)} GB"
    else -> "$mb MB"
}

private fun tempTint(temp: Double?): Color = when {
    temp == null -> AegisSlate
    temp >= 85 -> AegisRed
    temp >= 70 -> AegisAmber
    else -> AegisGreen
}
