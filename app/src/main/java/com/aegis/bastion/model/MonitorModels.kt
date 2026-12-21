package com.aegis.bastion.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Alerts, health, audit, node history and switch counters - docs/API_CONTRACT.md
// ---------------------------------------------------------------------------

@Serializable
data class AlertCounts(val critical: Int = 0, val warning: Int = 0, val info: Int = 0)

@Serializable
data class ClusterAlert(
    val id: String,
    val severity: String = "info",
    val kind: String = "",
    val title: String = "",
    val detail: String? = null,
    val target: String? = null,
    val since: String? = null,
) {
    val level: AlertLevel get() = AlertLevel.from(severity)
}

enum class AlertLevel { CRITICAL, WARNING, INFO;
    companion object {
        fun from(raw: String?) = when (raw?.lowercase()) {
            "critical" -> CRITICAL
            "warning" -> WARNING
            else -> INFO
        }
    }
}

@Serializable
data class AlertsResponse(
    @SerialName("generated_at") val generatedAt: String? = null,
    val counts: AlertCounts = AlertCounts(),
    val alerts: List<ClusterAlert> = emptyList(),
)

@Serializable
data class HealthCheck(
    val id: String,
    val group: String = "",
    val label: String = "",
    /** true = fine, false = failing, null = could not tell. */
    val ok: Boolean? = null,
    val detail: String? = null,
)

@Serializable
data class HealthResponse(
    @SerialName("generated_at") val generatedAt: String? = null,
    val ok: Boolean = true,
    val failing: Int = 0,
    val checks: List<HealthCheck> = emptyList(),
)

@Serializable
data class AuditEntry(
    val ts: String = "",
    val who: String = "",
    val action: String = "",
    val target: String = "",
    val ok: Boolean = true,
    val detail: String? = null,
)

@Serializable
data class AuditResponse(val entries: List<AuditEntry> = emptyList())

@Serializable
data class NodeAlarm(
    val host: String = "",
    val name: String = "",
    val chart: String? = null,
    val status: String = "",
    val summary: String? = null,
    val value: String? = null,
)

@Serializable
data class SmartReading(
    val chart: String = "",
    val context: String = "",
    val family: String? = null,
    val units: String? = null,
    val values: Map<String, Double> = emptyMap(),
)

@Serializable
data class NodeDetail(
    val name: String,
    val minutes: Int = 60,
    val telemetry: Boolean = false,
    /** Series name -> [[unixSeconds, value], ...], oldest first. */
    val series: Map<String, List<List<Double>>> = emptyMap(),
    val smart: List<SmartReading> = emptyList(),
    val alarms: List<NodeAlarm> = emptyList(),
)

@Serializable
data class PortCounters(
    val port: String,
    val label: String? = null,
    @SerialName("in_octets") val inOctets: Long? = null,
    @SerialName("out_octets") val outOctets: Long? = null,
    @SerialName("in_errors") val inErrors: Long? = null,
    @SerialName("out_errors") val outErrors: Long? = null,
    @SerialName("in_discards") val inDiscards: Long? = null,
    @SerialName("out_discards") val outDiscards: Long? = null,
    @SerialName("in_mbps") val inMbps: Double? = null,
    @SerialName("out_mbps") val outMbps: Double? = null,
    @SerialName("new_errors") val newErrors: Long? = null,
) {
    val totalErrors: Long
        get() = (inErrors ?: 0) + (outErrors ?: 0) + (inDiscards ?: 0) + (outDiscards ?: 0)
}

@Serializable
data class SwitchCounters(
    val enabled: Boolean = false,
    val reachable: Boolean = false,
    val error: String? = null,
    @SerialName("interval_s") val intervalS: Double? = null,
    val ports: List<PortCounters> = emptyList(),
)
