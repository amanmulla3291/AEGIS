package com.aegis.bastion

import com.aegis.bastion.model.AlertLevel
import com.aegis.bastion.model.AlertsResponse
import com.aegis.bastion.model.AuditResponse
import com.aegis.bastion.model.HealthResponse
import com.aegis.bastion.model.NodeDetail
import com.aegis.bastion.model.SwitchCounters
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Payloads in the shapes the gateway's e2e suite returns (docs/API_CONTRACT.md). */
class MonitorModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Test
    fun `alerts decode with severities and counts`() {
        val a = json.decodeFromString<AlertsResponse>(
            """{"generated_at":"2026-12-21T13:40:00+0530","counts":{"critical":1,"warning":1,"info":0},
               "alerts":[{"id":"port-down:1/0/7","severity":"critical","kind":"switch",
                 "title":"Switch port 1/0/7 (node04) link down","detail":"","target":"node04",
                 "since":"2026-12-21T13:31:02+0530"},
                {"id":"temp:node01","severity":"warning","kind":"temperature","title":"node01 CPU at 81 °C",
                 "detail":"warning threshold 80 °C","target":"node01","since":"2026-12-21T13:35:00+0530",
                 "future":true}]}"""
        )
        assertEquals(1, a.counts.critical)
        assertEquals(AlertLevel.CRITICAL, a.alerts[0].level)
        assertEquals("node04", a.alerts[0].target)
        assertEquals(AlertLevel.WARNING, a.alerts[1].level)
    }

    @Test
    fun `health keeps null ok as unknown`() {
        val h = json.decodeFromString<HealthResponse>(
            """{"ok":false,"failing":1,"checks":[
                {"id":"service:slurmdbd","group":"services","label":"slurmdbd","ok":false,"detail":"inactive"},
                {"id":"nfs:exports","group":"storage","label":"NFS exports","ok":null,"detail":"showmount not installed"}]}"""
        )
        assertEquals(false, h.checks[0].ok)
        assertNull(h.checks[1].ok)
    }

    @Test
    fun `audit decodes`() {
        val a = json.decodeFromString<AuditResponse>(
            """{"entries":[{"ts":"2026-12-21T13:02:11+0530","who":"aman@github (100.82.232.119)",
               "action":"drain","target":"node02","ok":true,"detail":"Fan noise"}]}"""
        )
        assertEquals("drain", a.entries[0].action)
    }

    @Test
    fun `node detail series and integer SMART values decode`() {
        val d = json.decodeFromString<NodeDetail>(
            """{"name":"node01","minutes":30,"telemetry":true,
               "series":{"cpu_pct":[[1766300000,91.5],[1766300030,91.6]],"temp_c":[]},
               "smart":[{"chart":"smartctl.device_sda_type_sat_smart_status","context":"smartctl.device_smart_status",
                         "family":"sda","units":"status","values":{"passed":1,"failed":0}}],
               "alarms":[{"host":"node01","name":"disk_space_usage","chart":"disk_space._","status":"CRITICAL",
                          "summary":"Disk / space usage","value":"97%","since":1766000100}]}"""
        )
        assertEquals(2, d.series["cpu_pct"]!!.size)
        assertEquals(91.5, d.series["cpu_pct"]!![0][1], 0.001)
        assertEquals(1.0, d.smart[0].values["passed"]!!, 0.0)
        assertEquals("CRITICAL", d.alarms[0].status)
    }

    @Test
    fun `switch counters decode, first read has null rates`() {
        val c = json.decodeFromString<SwitchCounters>(
            """{"enabled":true,"reachable":true,"error":null,"interval_s":null,"ports":[
               {"port":"1/0/4","label":"node01","in_octets":81234567890,"out_octets":4123456789,
                "in_errors":3,"out_errors":0,"in_discards":1,"out_discards":0,
                "in_mbps":null,"out_mbps":null,"new_errors":null}]}"""
        )
        assertTrue(c.reachable)
        assertEquals(81234567890L, c.ports[0].inOctets)
        assertEquals(4L, c.ports[0].totalErrors)
        assertNull(c.ports[0].inMbps)
    }
}
