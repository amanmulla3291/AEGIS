package com.aegis.bastion

import com.aegis.bastion.model.ComputeNode
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.NodeState
import com.aegis.bastion.model.SwitchPort
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the two things most likely to break silently against a live gateway:
 * sinfo state/allocation parsing, and tolerance of partial telemetry.
 */
class ClusterModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Test
    fun `parses A I O T from the sinfo string`() {
        val node = ComputeNode(name = "node01", cpus = "4/28/0/32")
        assertEquals(4, node.alloc)
        assertEquals(28, node.idle)
        assertEquals(0, node.other)
        assertEquals(32, node.total)
        assertEquals("4/28/0/32", node.cpuAllocationLabel)
        assertEquals(0.125f, node.allocationFraction!!, 0.0001f)
    }

    @Test
    fun `discrete cpu fields win over the string`() {
        val node = ComputeNode(
            name = "node02", cpus = "0/0/0/0",
            cpusAlloc = 16, cpusIdle = 16, cpusOther = 0, cpusTotal = 32,
        )
        assertEquals("16/16/0/32", node.cpuAllocationLabel)
    }

    @Test
    fun `slurm state suffixes map to the right pill and chips`() {
        assertEquals(NodeState.IDLE, NodeState.from("idle"))
        assertEquals(NodeState.DOWN, NodeState.from("down*"))
        assertEquals(NodeState.DRAIN, NodeState.from("draining"))
        assertEquals(NodeState.ALLOCATED, NodeState.from("ALLOCATED"))
        assertEquals(NodeState.MIXED, NodeState.from("mix"))
        assertEquals(NodeState.UNKNOWN, NodeState.from(null))
        assertEquals(NodeState.IDLE, NodeState.from("ONLINE"))

        assertTrue(ComputeNode(name = "n", state = "idle*").notResponding)
        assertTrue(ComputeNode(name = "n", state = "idle~").poweredDown)
        assertFalse(ComputeNode(name = "n", state = "idle").notResponding)
    }

    @Test
    fun `missing telemetry and unknown fields never fail the payload`() {
        val payload = """
            {
              "head": {"name": "mgmt01", "cpu_pct": 11.2, "something_new": 7},
              "nodes": [
                {"name": "node04", "state": "IDLE~", "cpus": "0/32/0/32",
                 "hw": {"temp_c": null, "cpu_pct": null}},
                {"name": "node05", "state": "IDLE"}
              ],
              "jobs": [{"job_id": 48217, "state": "R", "name": "md"}],
              "switch": {"reachable": false, "error": "SNMP timeout", "ports": []}
            }
        """.trimIndent()

        val dashboard = json.decodeFromString<DashboardResponse>(payload)

        assertEquals(2, dashboard.nodes.size)
        assertNull(dashboard.nodes[0].hw?.tempC)
        assertNull(dashboard.nodes[1].hw)
        assertNull(dashboard.nodes[1].load)
        // job_id arrives as a number and must still read back as a String
        assertEquals("48217", dashboard.jobs.first().jobId)
        assertFalse(dashboard.switchFabric!!.reachable)
        assertEquals(11.2, dashboard.head!!.cpuPct!!, 0.0001)
    }

    @Test
    fun `a 10G port negotiated at 1G is flagged under-speed`() {
        val degraded = SwitchPort(port = "1/0/50", linkUp = true, speedMbps = 1000, expectedMbps = 10000)
        assertTrue(degraded.isUnderSpeed)
        assertEquals("1G", degraded.speedLabel)

        val healthy = SwitchPort(port = "1/0/49", linkUp = true, speedMbps = 10000, expectedMbps = 10000)
        assertFalse(healthy.isUnderSpeed)
        assertEquals("10G", healthy.speedLabel)

        val down = SwitchPort(port = "1/0/52", linkUp = false, speedMbps = 0, expectedMbps = 10000)
        assertFalse(down.isUnderSpeed)   // a dead link is a link problem, not a speed one
        assertEquals("—", down.speedLabel)
    }
}
