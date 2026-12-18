package com.aegis.bastion.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.jsonPrimitive

/**
 * Accepts an id that the gateway may emit as either a JSON number (1234) or a
 * JSON string ("1234"), and always hands the app a String. Slurm job ids and
 * D-Link port ids are the two places this bites in practice.
 */
object LenientIdSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("LenientId", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val json = decoder as? JsonDecoder ?: return decoder.decodeString()
        return json.decodeJsonElement().jsonPrimitive.content
    }

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

// ---------------------------------------------------------------------------
// GET /api/v1/dashboard
// ---------------------------------------------------------------------------

@Serializable
data class DashboardResponse(
    val head: HeadNode? = null,
    val nodes: List<ComputeNode> = emptyList(),
    val jobs: List<SlurmJob> = emptyList(),
    @SerialName("switch") val switchFabric: SwitchFabric? = null,
    @SerialName("generated_at") val generatedAt: String? = null,
)

@Serializable
data class HeadNode(
    val name: String = "mgmt01",
    @SerialName("cpu_pct") val cpuPct: Double? = null,
    @SerialName("ram_pct") val ramPct: Double? = null,
    @SerialName("load_1m") val load1m: Double? = null,
    @SerialName("disk_root_pct") val diskRootPct: Double? = null,
    val uptime: String? = null,
)

@Serializable
data class NodeHardware(
    @SerialName("temp_c") val tempC: Double? = null,
    @SerialName("cpu_pct") val cpuPct: Double? = null,
)

@Serializable
data class ComputeNode(
    val name: String,
    val state: String = "UNKNOWN",
    val partition: String? = null,
    /** Slurm "A/I/O/T" string straight from sinfo, e.g. "0/32/0/32". */
    val cpus: String? = null,
    @SerialName("cpus_alloc") val cpusAlloc: Int? = null,
    @SerialName("cpus_idle") val cpusIdle: Int? = null,
    @SerialName("cpus_other") val cpusOther: Int? = null,
    @SerialName("cpus_total") val cpusTotal: Int? = null,
    @SerialName("memory_mb") val memoryMb: Long? = null,
    @SerialName("alloc_mem_mb") val allocMemMb: Long? = null,
    @SerialName("free_mem_mb") val freeMemMb: Long? = null,
    val load: Double? = null,
    val reason: String? = null,
    val hw: NodeHardware? = null,
) {
    /** A/I/O/T parsed from either the sinfo string or the discrete fields. */
    val alloc: Int? get() = cpusAlloc ?: aiot(0)
    val idle: Int? get() = cpusIdle ?: aiot(1)
    val other: Int? get() = cpusOther ?: aiot(2)
    val total: Int? get() = cpusTotal ?: aiot(3)

    private fun aiot(index: Int): Int? =
        cpus?.split('/')?.getOrNull(index)?.trim()?.toIntOrNull()

    val cpuAllocationLabel: String
        get() {
            val a = alloc; val i = idle; val o = other; val t = total
            return if (a != null && i != null && o != null && t != null) "$a/$i/$o/$t"
                else cpus ?: "—"
        }

    val allocationFraction: Float?
        get() {
            val a = alloc ?: return null
            val t = total ?: return null
            return if (t <= 0) null else (a.toFloat() / t).coerceIn(0f, 1f)
        }

    val nodeState: NodeState get() = NodeState.from(state)

    /** Slurm marks an unreachable node with a trailing '*'. */
    val notResponding: Boolean get() = state.trimEnd().endsWith("*")

    /** Trailing '~' means powered down - the node WoL can wake. */
    val poweredDown: Boolean get() = state.trimEnd().endsWith("~")
}

enum class NodeState { IDLE, ALLOCATED, MIXED, DRAIN, DOWN, UNKNOWN;

    companion object {
        fun from(raw: String?): NodeState {
            val s = raw?.trim()?.trimEnd('*', '~', '#', '$', '@')?.uppercase().orEmpty()
            return when {
                s.isEmpty() -> UNKNOWN
                s.startsWith("DRAIN") || s.startsWith("DRNG") || s.startsWith("DRND") -> DRAIN
                s.startsWith("DOWN") || s.startsWith("FAIL") || s.startsWith("UNK") ||
                    s.startsWith("POWER_DOWN") || s.startsWith("POWERED_DOWN") -> DOWN
                s.startsWith("ALLOC") || s.startsWith("COMP") -> ALLOCATED
                s.startsWith("MIX") -> MIXED
                s.startsWith("IDLE") || s.startsWith("RESV") || s.startsWith("PLANNED") -> IDLE
                s == "ONLINE" -> IDLE // gateway's state for hosts Slurm doesn't schedule (login nodes)
                else -> UNKNOWN
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Slurm queue
// ---------------------------------------------------------------------------

@Serializable
data class SlurmJob(
    @SerialName("job_id") @Serializable(with = LenientIdSerializer::class) val jobId: String,
    val name: String? = null,
    val user: String? = null,
    val partition: String? = null,
    val state: String = "UNKNOWN",
    val runtime: String? = null,
    @SerialName("time_limit") val timeLimit: String? = null,
    val nodes: String? = null,
    @SerialName("node_count") val nodeCount: Int? = null,
    val reason: String? = null,
) {
    val jobState: JobState get() = JobState.from(state)
}

enum class JobState { RUNNING, PENDING, COMPLETING, SUSPENDED, OTHER;

    companion object {
        fun from(raw: String?): JobState = when (raw?.trim()?.uppercase()) {
            "R", "RUNNING" -> RUNNING
            "PD", "PENDING" -> PENDING
            "CG", "COMPLETING" -> COMPLETING
            "S", "SUSPENDED" -> SUSPENDED
            else -> OTHER
        }
    }
}

// ---------------------------------------------------------------------------
// D-Link DGS-1250-52X fabric
// ---------------------------------------------------------------------------

@Serializable
data class SwitchFabric(
    val reachable: Boolean = false,
    val model: String? = null,
    val host: String? = null,
    val error: String? = null,
    val ports: List<SwitchPort> = emptyList(),
)

@Serializable
data class SwitchPort(
    @Serializable(with = LenientIdSerializer::class) val port: String,
    /** Mapped cluster host on the far end: mgmt01, login01, node03, ... */
    val label: String? = null,
    @SerialName("link_up") val linkUp: Boolean? = null,
    @SerialName("speed_mbps") val speedMbps: Int? = null,
    /** What the link should negotiate; 10000 for the SFP+ compute uplinks. */
    @SerialName("expected_mbps") val expectedMbps: Int? = null,
    val media: String? = null,
    val description: String? = null,
) {
    val isUp: Boolean get() = linkUp == true

    /** True when a link is up but negotiated below what the port should do. */
    val isUnderSpeed: Boolean
        get() {
            val want = expectedMbps ?: return false
            val got = speedMbps ?: return false
            return isUp && got in 1 until want
        }

    val speedLabel: String
        get() = when (val s = speedMbps) {
            null -> "—"
            0 -> "—"
            in 1000..Int.MAX_VALUE -> "${s / 1000}G"
            else -> "${s}M"
        }
}

// ---------------------------------------------------------------------------
// Action payloads
// ---------------------------------------------------------------------------

@Serializable
data class DrainRequest(val reason: String)

@Serializable
data class ActionResponse(
    val ok: Boolean? = null,
    val message: String? = null,
    val detail: String? = null,
    val node: String? = null,
    val state: String? = null,
) {
    fun humanMessage(fallback: String): String =
        message?.takeIf { it.isNotBlank() } ?: detail?.takeIf { it.isNotBlank() } ?: fallback
}
