package com.aegis.bastion.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.JobState
import com.aegis.bastion.model.SlurmJob
import com.aegis.bastion.ui.components.ConfirmActionDialog
import com.aegis.bastion.ui.components.MetricLine
import com.aegis.bastion.ui.components.StatusBadge
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisBlue
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisSlate
import com.aegis.bastion.viewmodel.JobFilter

@Composable
fun JobsScreen(
    jobs: List<SlurmJob>,
    filter: JobFilter,
    hasLoadedOnce: Boolean,
    busyJobId: String?,
    onFilterChange: (JobFilter) -> Unit,
    onCancelJob: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingCancel by remember { mutableStateOf<SlurmJob?>(null) }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JobFilter.entries.forEach { chip ->
                FilterChip(
                    selected = filter == chip,
                    onClick = { onFilterChange(chip) },
                    label = { Text(chip.label, fontSize = 13.sp) },
                )
            }
        }

        if (jobs.isEmpty()) {
            EmptyHint(
                if (hasLoadedOnce) "Queue is empty for this filter." else "Waiting for squeue…"
            )
            return@Column
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(jobs, key = { it.jobId }) { job ->
                JobCard(
                    job = job,
                    busy = busyJobId == job.jobId,
                    onCancel = { pendingCancel = job },
                )
            }
        }
    }

    pendingCancel?.let { job ->
        ConfirmActionDialog(
            title = "Cancel job ${job.jobId}",
            body = buildString {
                append("scancel ${job.jobId}")
                job.name?.takeIf { it.isNotBlank() }?.let { append(" (\"$it\")") }
                job.user?.takeIf { it.isNotBlank() }?.let { append(", owned by $it") }
                append(". This cannot be undone.")
            },
            confirmLabel = "Cancel job",
            onConfirm = { onCancelJob(job.jobId) },
            onDismiss = { pendingCancel = null },
        )
    }
}

@Composable
private fun JobCard(job: SlurmJob, busy: Boolean, onCancel: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "#${job.jobId}  ${job.name.orEmpty().ifBlank { "(unnamed)" }}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = listOfNotNull(
                            job.user?.takeIf { it.isNotBlank() },
                            job.partition?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "—" },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusBadge(
                    text = job.state.trim().uppercase().ifBlank { "UNKNOWN" },
                    color = when (job.jobState) {
                        JobState.RUNNING -> AegisGreen
                        JobState.PENDING -> AegisAmber
                        JobState.COMPLETING -> AegisBlue
                        JobState.SUSPENDED -> AegisSlate
                        JobState.OTHER -> AegisSlate
                    },
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MetricLine("Runtime", job.runtime?.takeIf { it.isNotBlank() } ?: "—")
                    MetricLine(
                        "Nodes",
                        job.nodes?.takeIf { it.isNotBlank() }
                            ?: job.reason?.takeIf { it.isNotBlank() }?.let { "($it)" }
                            ?: "—",
                    )
                }
                IconButton(onClick = onCancel, enabled = !busy) {
                    Icon(
                        Icons.Outlined.Cancel,
                        contentDescription = "Cancel job ${job.jobId}",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}
