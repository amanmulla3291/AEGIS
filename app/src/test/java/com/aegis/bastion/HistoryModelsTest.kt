package com.aegis.bastion

import com.aegis.bastion.model.HistoryResponse
import com.aegis.bastion.model.JobDetail
import com.aegis.bastion.model.JobOutcome
import com.aegis.bastion.model.JobOutput
import com.aegis.bastion.model.cleanJobOutput
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Payloads below are what mgmt01's gateway returned for a real test job. */
class HistoryModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Test
    fun `history list decodes and keeps unknown fields harmless`() {
        val payload = """
            {"generated_at":"2026-12-19T00:10:08+0530","days":2,"truncated":false,"jobs":[
             {"job_id":"2828","job_id_raw":"2828","name":"wrap","user":"hpcadmin","account":"staff",
              "partition":"compute","state":"COMPLETED","state_detail":null,"exit_code":"0:0",
              "exit_status":0,"exit_signal":0,"submit":"2026-12-19T00:08:07","start":"2026-12-19T00:08:07",
              "end":"2026-12-19T00:08:08","elapsed":"00:00:01","node_count":1,"cpus":2,"nodes":"node01"},
             {"job_id":48160,"name":"scan","state":"CANCELLED","state_detail":"by 1001","exit_code":"0:15",
              "end":null,"future_field":[1,2,3]}]}
        """.trimIndent()
        val h = json.decodeFromString<HistoryResponse>(payload)
        assertEquals(2, h.jobs.size)
        assertFalse(h.truncated)
        assertEquals("2828", h.jobs[0].jobId)
        assertEquals(JobOutcome.OK, h.jobs[0].outcome)
        assertEquals("48160", h.jobs[1].jobId)            // numeric id still a String
        assertEquals(JobOutcome.CANCELLED, h.jobs[1].outcome)
        assertNull(h.jobs[1].end)
    }

    @Test
    fun `job detail decodes steps and memory peak`() {
        val payload = """
            {"job_id":"2828","job_id_raw":"2828","name":"wrap","user":"hpcadmin","account":"staff",
             "partition":"compute","state":"COMPLETED","state_detail":null,"exit_code":"0:0",
             "exit_status":0,"exit_signal":0,"submit":"2026-12-19T00:08:07","start":"2026-12-19T00:08:07",
             "end":"2026-12-19T00:08:08","elapsed":"00:00:01","node_count":1,"cpus":2,"nodes":"node01",
             "derived_exit_code":"0:0","time_limit":"01:00:00","req_mem":"1800M","total_cpu":"00:00.005",
             "cpu_time":"00:00:02","work_dir":"/home/hpcadmin/AEGIS/aegis-gateway","reason":null,
             "max_rss_mb":1.2,"steps":[{"job_id":"2828.batch","job_id_raw":"2828.batch","name":"batch",
             "user":null,"account":"staff","partition":null,"state":"COMPLETED","state_detail":null,
             "exit_code":"0:0","exit_status":0,"exit_signal":0,"submit":"2026-12-19T00:08:07",
             "start":"2026-12-19T00:08:07","end":"2026-12-19T00:08:08","elapsed":"00:00:01","node_count":1,
             "cpus":2,"nodes":"node01","step":"batch","max_rss":"1240K","max_rss_mb":1.2,
             "total_cpu":"00:00.005","cpu_time":"00:00:02"}]}
        """.trimIndent()
        val d = json.decodeFromString<JobDetail>(payload)
        assertEquals("1800M", d.reqMem)
        assertEquals(1.2, d.maxRssMb!!, 0.0001)
        assertEquals(1, d.steps.size)
        assertEquals("batch", d.steps[0].step)
        assertEquals("/home/hpcadmin/AEGIS/aegis-gateway", d.workDir)
    }

    @Test
    fun `job output decodes`() {
        val payload = """
            {"job_id":"2828","stream":"out","path":"/home/hpcadmin/aegis-test-2828.out","size":51,
             "truncated":false,"text":"node01.bastion.lan\nSat Dec 19 12:08:07 AM IST 2026\n"}
        """.trimIndent()
        val o = json.decodeFromString<JobOutput>(payload)
        assertEquals(51L, o.size)
        assertEquals("node01.bastion.lan\nSat Dec 19 12:08:07 AM IST 2026\n", o.text)
    }

    @Test
    fun `colour codes and progress bars are cleaned like a terminal would show them`() {
        val raw = "\u001B[32mOK\u001B[0m done\n10%\r50%\r100%\r\nlast"
        assertEquals("OK done\n100%\nlast", cleanJobOutput(raw))
    }
}
