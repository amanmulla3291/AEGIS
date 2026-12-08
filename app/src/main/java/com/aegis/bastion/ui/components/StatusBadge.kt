package com.aegis.bastion.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.NodeState
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisSlate
import com.aegis.bastion.ui.theme.colorForState

/** Colour-coded pill used for node state, job state and link state. */
@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = true,
) {
    Row(
        modifier = modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDot) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(color, CircleShape)
            )
        }
        Text(
            text = text,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/**
 * Node state pill. Slurm's trailing markers are preserved in the label so the
 * operator can tell `idle` from `idle*` (not responding) and `idle~` (powered off).
 */
@Composable
fun NodeStatePill(rawState: String, modifier: Modifier = Modifier) {
    val state = NodeState.from(rawState)
    StatusBadge(
        text = rawState.trim().uppercase().ifBlank { "UNKNOWN" },
        color = colorForState(state),
        modifier = modifier,
    )
}

@Composable
fun LinkBadge(isUp: Boolean?, modifier: Modifier = Modifier) {
    val (label, color) = when (isUp) {
        true -> "UP" to AegisGreen
        false -> "DOWN" to AegisRed
        null -> "—" to AegisSlate
    }
    StatusBadge(text = label, color = color, modifier = modifier)
}

/** Small dimmed key/value line used across the metric cards. */
@Composable
fun MetricLine(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
