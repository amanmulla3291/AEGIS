package com.aegis.bastion.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.model.HistoryJob
import com.aegis.bastion.model.HistoryStateFilter
import com.aegis.bastion.model.JobDetail
import com.aegis.bastion.model.JobOutcome
import com.aegis.bastion.model.JobOutput
import com.aegis.bastion.model.JobStep
import com.aegis.bastion.model.cleanJobOutput
import com.aegis.bastion.ui.components.MetricLine
import com.aegis.bastion.ui.components.StatusBadge
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisBlue
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisSlate
import com.aegis.bastion.viewmodel.HISTORY_DAY_CHOICES
import com.aegis.bastion.viewmodel.HistoryUiState
import com.aegis.bastion.viewmodel.MAX_OUTPUT_KB

/**
 * Finished jobs from Slurm accounting. Three levels, each closed by Back:
 * list -> job detail -> output/error file.
 */
@Composable
fun HistoryScreen(
    state: HistoryUiState,
    onRefresh: () -> Unit,
    onDays: (Int) -> Unit,
    onStateFilter: (HistoryStateFilter) -> Unit,
    onOpenJob: (String) -> Unit,
    onCloseJob: () -> Unit,
    onOpenOutput: (stream: String, maxKb: Int) -> Unit,
    onCloseOutput: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        state.outputStream != null -> {
            BackHandler(onBack = onCloseOutput)
            OutputView(state, onBack = onCloseOutput, onOpenOutput = onOpenOutput, modifier = modifier)
        }
        state.selectedJobId != null -> {
            BackHandler(onBack = onCloseJob)
            DetailView(state, onBack = onCloseJob, onOpenOutput = onOpenOutput, modifier = modifier)
        }
        else -> HistoryList(state, onRefresh, onDays, onStateFilter, onOpenJob, modifier)
    }
}

// --- list ------------------------------------------------------------------

@Composable
private fun HistoryList(
    state: HistoryUiState,
    onRefresh: () -> Unit,
    onDays: (Int) -> Unit,
    onStateFilter: (HistoryStateFilter) -> Unit,
    onOpenJob: (String) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HISTORY_DAY_CHOICES.forEach { d ->
                FilterChip(
                    selected = state.days == d,
                    onClick = { onDays(d) },
                    label = { Text(if (d == 1) "24h" else "${d}d", fontSize = 13.sp) },
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = !state.loading) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload history")
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryStateFilter.entries.forEach { f ->
                FilterChip(
                    selected = state.stateFilter == f,
                    onClick = { onStateFilter(f) },
                    label = { Text(f.label, fontSize = 13.sp) },
                )
            }
        }

        if (state.loading) {
            LinearProgressIndicator(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
        state.error?.let { ErrorLine(it) }

        if (state.jobs.isEmpty()) {
            if (!state.loading && state.error == null) {
                EmptyHint(if (state.loadedOnce) "No jobs in this range." else "Loading job history…")
            }
            return@Column
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.jobs) { job ->   // no key: sacct can list a requeued job id twice
                HistoryCard(job, onClick = { onOpenJob(job.jobId) })
            }
            if (state.truncated) {
                item {
                    Text(
                        "Showing the newest ${state.jobs.size}. Narrow the range or filter to see older jobs.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(job: HistoryJob, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "#${job.jobId}  ${job.name.orEmpty().ifBlank { "(unnamed)" }}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        listOfNotNull(job.user, job.partition, job.nodes).joinToString(" · ").ifBlank { "—" },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusBadge(text = job.state.ifBlank { "UNKNOWN" }, color = outcomeColor(job.outcome))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                listOfNotNull(
                    shortTime(job.end ?: job.start ?: job.submit),
                    job.elapsed?.let { "ran $it" },
                    job.exitCode?.takeIf { it != "0:0" }?.let { "exit $it" },
                    job.stateDetail,
                ).joinToString("  ·  "),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// --- detail ----------------------------------------------------------------

@Composable
private fun DetailView(
    state: HistoryUiState,
    onBack: () -> Unit,
    onOpenOutput: (String, Int) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxSize()) {
        BackHeader("Job ${state.selectedJobId}", onBack)
        when {
            state.detailLoading -> CenteredSpinner()
            state.detailError != null -> ErrorLine(state.detailError)
            state.detail != null -> DetailBody(state.detail, onOpenOutput)
        }
    }
}

@Composable
private fun DetailBody(d: JobDetail, onOpenOutput: (String, Int) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d.name.orEmpty().ifBlank { "(unnamed)" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    StatusBadge(text = d.state, color = outcomeColor(d.outcome))
                }
                d.stateDetail?.let { MetricLine("State", "${d.state} $it") }
                MetricLine("User", listOfNotNull(d.user, d.account?.let { "($it)" }).joinToString(" ").ifBlank { "—" })
                MetricLine("Partition", d.partition ?: "—")
                MetricLine("Nodes", listOfNotNull(d.nodes, d.nodeCount?.let { "×$it" }).joinToString(" ").ifBlank { "—" })
                MetricLine("CPUs", d.cpus?.toString() ?: "—")
                MetricLine("Exit code", listOfNotNull(d.exitCode, d.derivedExitCode?.takeIf { it != d.exitCode }?.let { "derived $it" }).joinToString("  ").ifBlank { "—" })
                MetricLine("Submitted", shortTime(d.submit) ?: "—")
                MetricLine("Started", shortTime(d.start) ?: "—")
                MetricLine("Ended", shortTime(d.end) ?: "—")
                MetricLine("Elapsed", listOfNotNull(d.elapsed, d.timeLimit?.let { "of $it" }).joinToString(" ").ifBlank { "—" })
                MetricLine("CPU used", listOfNotNull(d.totalCpu, d.cpuTime?.let { "of $it allocated" }).joinToString(" ").ifBlank { "—" })
                MetricLine("Memory peak", listOfNotNull(d.maxRssMb?.let { mb(it) }, d.reqMem?.let { "of $it requested" }).joinToString(" ").ifBlank { "—" })
                d.reason?.let { MetricLine("Reason", it) }
                d.workDir?.let {
                    Text(
                        it,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { onOpenOutput("out", com.aegis.bastion.viewmodel.DEFAULT_OUTPUT_KB) }) {
                Text("Output (.out)")
            }
            OutlinedButton(onClick = { onOpenOutput("err", com.aegis.bastion.viewmodel.DEFAULT_OUTPUT_KB) }) {
                Text("Errors (.err)")
            }
        }

        if (d.steps.isNotEmpty()) {
            Text(
                "Steps",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            d.steps.forEach { StepRow(it) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StepRow(s: JobStep) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${s.step ?: "?"}  ${s.name.orEmpty()}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    s.state,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = outcomeColor(com.aegis.bastion.model.JobOutcome.from(s.state)),
                )
            }
            Text(
                listOfNotNull(
                    s.elapsed,
                    s.maxRssMb?.let { "peak ${mb(it)}" },
                    s.totalCpu?.let { "cpu $it" },
                    s.exitCode?.takeIf { it != "0:0" }?.let { "exit $it" },
                    s.nodes,
                ).joinToString("  ·  "),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// --- output viewer ---------------------------------------------------------

@Composable
private fun OutputView(
    state: HistoryUiState,
    onBack: () -> Unit,
    onOpenOutput: (String, Int) -> Unit,
    modifier: Modifier,
) {
    val stream = state.outputStream ?: "out"
    Column(modifier.fillMaxSize()) {
        BackHeader("Job ${state.selectedJobId} · ${if (stream == "err") "errors" else "output"}", onBack)
        val out = state.output
        when {
            state.outputLoading -> CenteredSpinner()
            state.outputError != null -> ErrorLine(state.outputError)
            out != null -> OutputBody(out, state.outputMaxKb, onMore = { onOpenOutput(stream, MAX_OUTPUT_KB) })
        }
    }
}

@Composable
private fun OutputBody(out: JobOutput, shownKb: Int, onMore: () -> Unit) {
    val text = remember(out) { cleanJobOutput(out.text) }
    Column(Modifier.fillMaxSize()) {
        Text(
            listOfNotNull(out.path, out.size?.let { bytes(it) }).joinToString("  ·  "),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        if (out.truncated) {
            Row(
                Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Showing the last $shownKb KB.",
                    fontSize = 12.sp,
                    color = AegisAmber,
                )
                if (shownKb < MAX_OUTPUT_KB) {
                    TextButton(onClick = onMore) { Text("Load last $MAX_OUTPUT_KB KB") }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (text.isBlank()) {
            EmptyHint("The file is empty.")
            return@Column
        }
        Box(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()),
        ) {
            SelectionContainer {
                Text(
                    text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(4.dp),
                )
            }
        }
    }
}

// --- shared bits -----------------------------------------------------------

@Composable
private fun BackHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
        }
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun CenteredSpinner() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) { CircularProgressIndicator(Modifier.size(28.dp)) }
}

@Composable
private fun ErrorLine(text: String) {
    Text(
        text,
        color = AegisRed,
        fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private fun outcomeColor(o: JobOutcome): Color = when (o) {
    JobOutcome.OK -> AegisGreen
    JobOutcome.FAILED -> AegisRed
    JobOutcome.CANCELLED -> AegisAmber
    JobOutcome.ACTIVE -> AegisBlue
    JobOutcome.OTHER -> AegisSlate
}

/** "2026-12-19T00:08:07" -> "12-19 00:08". */
private fun shortTime(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    val t = iso.replace('T', ' ')
    return if (t.length >= 16 && t[4] == '-') t.substring(5, 16) else t
}

private fun mb(v: Double): String =
    if (v >= 1024) "${fmt(v / 1024, 1)} GB" else "${fmt(v, if (v < 10) 1 else 0)} MB"

private fun bytes(n: Long): String = when {
    n >= 1024 * 1024 -> "${fmt(n / 1048576.0, 1)} MB"
    n >= 1024 -> "${fmt(n / 1024.0, 1)} KB"
    else -> "$n B"
}
