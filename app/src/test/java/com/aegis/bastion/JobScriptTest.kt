package com.aegis.bastion

import com.aegis.bastion.console.JobForm
import com.aegis.bastion.console.JobScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobScriptTest {

    @Test
    fun `default form is valid and builds a batch script`() {
        val f = JobForm()
        assertTrue(JobScript.validate(f).isEmpty())
        val s = JobScript.build(f)
        assertTrue(s.startsWith("#!/bin/bash\n#SBATCH --job-name=aegis-job\n"))
        assertTrue(s.contains("#SBATCH --time=00:10:00\n"))
        assertTrue(s.contains("#SBATCH --output=%x-%j.out\n"))
        assertFalse(s.contains("--mem="))          // optional fields left out when blank
        assertTrue(s.trimEnd().endsWith("hostname\ndate"))
    }

    @Test
    fun `newlines and shell characters cannot reach the SBATCH header`() {
        val bad = JobForm(
            name = "x\n#SBATCH --uid=0",
            partition = "compute;rm -rf ~",
            nodes = "0",
            timeLimit = "10 min",
            memory = "4 GB",
            workDir = "/tmp/a b",
        )
        val errors = JobScript.validate(bad)
        assertEquals(setOf("name", "partition", "nodes", "timeLimit", "memory", "workDir"), errors.keys)
    }

    @Test
    fun `accepted time and memory forms`() {
        listOf("30", "00:30", "01:00:00", "2-00:00:00").forEach {
            assertTrue(it, JobScript.validate(JobForm(timeLimit = it)).isEmpty())
        }
        listOf("4G", "2000M", "512").forEach {
            assertTrue(it, JobScript.validate(JobForm(memory = it)).isEmpty())
        }
    }

    @Test
    fun `optional fields appear when set`() {
        val s = JobScript.build(JobForm(memory = "4G", workDir = "/projects/demo", script = "srun hostname\r\n"))
        assertTrue(s.contains("#SBATCH --mem=4G\n"))
        assertTrue(s.contains("#SBATCH --chdir=/projects/demo\n"))
        assertFalse(s.contains("\r"))
    }
}
