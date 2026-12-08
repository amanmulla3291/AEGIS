package com.aegis.bastion.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.SwitchFabric
import com.aegis.bastion.model.SwitchPort
import com.aegis.bastion.ui.components.LinkBadge
import com.aegis.bastion.ui.components.StatusBadge
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed

@Composable
fun SwitchScreen(
    fabric: SwitchFabric?,
    hasLoadedOnce: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {

        // Unreachable switch is a banner, never a dead screen: the mapped ports
        // from the last good poll stay visible underneath.
        if (fabric != null && !fabric.reachable) {
            UnreachableBanner(fabric)
        }

        val ports = fabric?.ports.orEmpty()
        if (ports.isEmpty()) {
            EmptyHint(
                if (hasLoadedOnce) "No switch ports mapped by the gateway."
                else "Polling the DGS-1250-52X…"
            )
            return@Column
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = fabric?.model ?: "D-Link DGS-1250-52X",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            items(ports, key = { it.port }) { port -> PortRow(port) }
        }
    }
}

@Composable
private fun UnreachableBanner(fabric: SwitchFabric) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(12.dp)
            .background(
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                RoundedCornerShape(12.dp),
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Outlined.Warning,
            contentDescription = null,
            tint = AegisAmber,
            modifier = Modifier.size(20.dp),
        )
        Column {
            Text(
                "Switch unreachable",
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = fabric.error?.takeIf { it.isNotBlank() }
                    ?: "mgmt01 could not poll ${fabric.host ?: "the switch"}. Port data below is from the last successful read.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun PortRow(port: SwitchPort) {
    val accent = when {
        !port.isUp -> AegisRed
        port.isUnderSpeed -> AegisAmber
        else -> AegisGreen
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Accent rail doubles as the at-a-glance health strip.
            Spacer(
                Modifier
                    .width(4.dp)
                    .height(34.dp)
                    .background(accent, RoundedCornerShape(2.dp))
            )

            Column(Modifier.weight(1f)) {
                Text(
                    text = port.label?.takeIf { it.isNotBlank() } ?: "unmapped",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = listOfNotNull(
                        "Port ${port.port}",
                        port.media?.takeIf { it.isNotBlank() },
                        port.description?.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = port.speedLabel,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (port.isUnderSpeed) AegisAmber else MaterialTheme.colorScheme.onSurface,
            )

            if (port.isUnderSpeed) {
                StatusBadge(
                    text = "↓ ${port.expectedMbps?.div(1000) ?: "?"}G",
                    color = AegisAmber,
                    showDot = false,
                )
            } else {
                LinkBadge(port.linkUp)
            }
        }
    }
}
