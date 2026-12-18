package com.aegis.bastion.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Job history (sacct via the gateway) - see docs/API_CONTRACT.md
// ---------------------------------------------------------------------------

@Serializable
data class HistoryResponse(
    @SerialName("generated_at") val generatedAt: String? = null,
    val days: Int? = null,
    val truncated: Boolean = false,
    val jobs: List<HistoryJob> = emptyList(),
)

@Serializable
data class HistoryJob(
    @SerialName("job_id") @Serializable(with = LenientIdSerializer::class) val jobId: String,
    val name: String? = null,
    val user: String? = null,
    val account: String? = null,
    val partition: String? = null,
    val state: String = "UNKNOWN",
    @SerialName("state_detail") val stateDetail: String? = null,
    @SerialName("exit_code") val exitCode: String? = null,
    @SerialName("exit_status") val exitStatus: Int? = null,
    @SerialName("exit_signal") val exitSignal: Int? = null,
    val submit: String? = null,
    val start: String? = null,
    val end: String? = null,
    val elapsed: String? = null,
    @SerialName("node_count") val nodeCount: Int? = null,
    val cpus: Int? = null,
    val nodes: String? = null,
) {
    val outcome: JobOutcome get() = JobOutcome.from(state)
}

@Serializable
data class JobStep(
    val step: String? = null,
    val name: String? = null,
    val state: String = "UNKNOWN",
    @SerialName("exit_code") val exitCode: String? = null,
    val elapsed: String? = null,
    val nodes: String? = null,
    val cpus: Int? = null,
    @SerialName("max_rss") val maxRss: String? = null,
    @SerialName("max_rss_mb") val maxRssMb: Double? = null,
    @SerialName("total_cpu") val totalCpu: String? = null,
)

@Serializable
data class JobDetail(
    @SerialName("job_id") @Serializable(with = LenientIdSerializer::class) val jobId: String,
    val name: String? = null,
    val user: String? = null,
    val account: String? = null,
    val partition: String? = null,
    val state: String = "UNKNOWN",
    @SerialName("state_detail") val stateDetail: String? = null,
    @SerialName("exit_code") val exitCode: String? = null,
    @SerialName("derived_exit_code") val derivedExitCode: String? = null,
    val submit: String? = null,
    val start: String? = null,
    val end: String? = null,
    val elapsed: String? = null,
    @SerialName("time_limit") val timeLimit: String? = null,
    @SerialName("node_count") val nodeCount: Int? = null,
    val cpus: Int? = null,
    val nodes: String? = null,
    @SerialName("req_mem") val reqMem: String? = null,
    @SerialName("max_rss_mb") val maxRssMb: Double? = null,
    @SerialName("total_cpu") val totalCpu: String? = null,
    @SerialName("cpu_time") val cpuTime: String? = null,
    @SerialName("work_dir") val workDir: String? = null,
    val reason: String? = null,
    val steps: List<JobStep> = emptyList(),
) {
    val outcome: JobOutcome get() = JobOutcome.from(state)
}

@Serializable
data class JobOutput(
    @SerialName("job_id") @Serializable(with = LenientIdSerializer::class) val jobId: String,
    val stream: String = "out",
    val path: String? = null,
    val size: Long? = null,
    val truncated: Boolean = false,
    val text: String = "",
)

/** How a finished (or live) job ended, for the colour of its badge. */
enum class JobOutcome { OK, FAILED, CANCELLED, ACTIVE, OTHER;

    companion object {
        fun from(raw: String?): JobOutcome = when (raw?.trim()?.uppercase()) {
            "COMPLETED" -> OK
            "FAILED", "TIMEOUT", "OUT_OF_MEMORY", "NODE_FAIL", "BOOT_FAIL", "DEADLINE" -> FAILED
            "CANCELLED", "PREEMPTED", "REVOKED" -> CANCELLED
            "RUNNING", "PENDING", "REQUEUED", "SUSPENDED", "COMPLETING", "CONFIGURING" -> ACTIVE
            else -> OTHER
        }
    }
}

/** State filter chips on the History view; `query` is what the gateway accepts. */
enum class HistoryStateFilter(val label: String, val query: String?) {
    ALL("All", null),
    FAILED("Failed", "FAILED"),
    COMPLETED("Completed", "COMPLETED"),
    CANCELLED("Cancelled", "CANCELLED"),
    TIMEOUT("Timeout", "TIMEOUT"),
    OOM("Out of memory", "OUT_OF_MEMORY"),
}

/**
 * Job output is captured from a terminal-less batch run, but programs still
 * print colour codes and progress bars. Drop ANSI escapes and keep only the
 * last carriage-return segment of each line, as a terminal would show it.
 */
fun cleanJobOutput(raw: String): String {
    val noAnsi = raw.replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), "")
    return noAnsi.split('\n').joinToString("\n") { line ->
        line.trimEnd('\r').substringAfterLast('\r')
    }
}
