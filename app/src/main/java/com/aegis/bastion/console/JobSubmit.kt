package com.aegis.bastion.console

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The Submit job form. Every field that lands in an #SBATCH line is validated. */
data class JobForm(
    val name: String = "aegis-job",
    val partition: String = "compute",
    val nodes: String = "1",
    val tasksPerNode: String = "1",
    val cpusPerTask: String = "1",
    val timeLimit: String = "00:10:00",
    val memory: String = "",
    val workDir: String = "",
    val script: String = "hostname\ndate\n",
)

object JobScript {
    private val NAME = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val NUMBER = Regex("^[1-9][0-9]{0,3}$")
    private val TIME = Regex("^([0-9]+-)?[0-9]{1,3}(:[0-9]{2}){0,2}$")
    private val MEMORY = Regex("^[0-9]{1,7}[KMGT]?$")
    private val PATH = Regex("^[A-Za-z0-9._/~+-]{1,255}$")

    /** Problems with the form, by field; empty when it can be submitted. */
    fun validate(f: JobForm): Map<String, String> = buildMap {
        if (!NAME.matches(f.name)) put("name", "letters, digits, . _ - (max 64)")
        if (!NAME.matches(f.partition)) put("partition", "a partition name, e.g. compute")
        if (!NUMBER.matches(f.nodes)) put("nodes", "1-9999")
        if (!NUMBER.matches(f.tasksPerNode)) put("tasksPerNode", "1-9999")
        if (!NUMBER.matches(f.cpusPerTask)) put("cpusPerTask", "1-9999")
        if (!TIME.matches(f.timeLimit)) put("timeLimit", "MM, HH:MM:SS or D-HH:MM:SS")
        if (f.memory.isNotBlank() && !MEMORY.matches(f.memory)) put("memory", "e.g. 4G or 2000M")
        if (f.workDir.isNotBlank() && !PATH.matches(f.workDir)) put("workDir", "a path without spaces")
        if (f.script.isBlank()) put("script", "what should the job run?")
    }

    fun build(f: JobForm): String = buildString {
        appendLine("#!/bin/bash")
        appendLine("#SBATCH --job-name=${f.name}")
        appendLine("#SBATCH --partition=${f.partition}")
        appendLine("#SBATCH --nodes=${f.nodes}")
        appendLine("#SBATCH --ntasks-per-node=${f.tasksPerNode}")
        appendLine("#SBATCH --cpus-per-task=${f.cpusPerTask}")
        appendLine("#SBATCH --time=${f.timeLimit}")
        if (f.memory.isNotBlank()) appendLine("#SBATCH --mem=${f.memory}")
        if (f.workDir.isNotBlank()) appendLine("#SBATCH --chdir=${f.workDir}")
        appendLine("#SBATCH --output=%x-%j.out")
        appendLine("# submitted from AEGIS")
        appendLine()
        append(f.script.replace("\r\n", "\n").trimEnd())
        appendLine()
    }
}

data class SubmitUiState(
    val form: JobForm = JobForm(),
    val errors: Map<String, String> = emptyMap(),
    val submitting: Boolean = false,
    val result: String? = null,
    val resultOk: Boolean = false,
    val jobId: String? = null,
    val runAs: String = "",
)

/**
 * Submits over SSH as the Console's user (phone key): the script goes to
 * `sbatch --parsable` on stdin, so nothing is written to disk first.
 */
class SubmitViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("aegis_submit", Context.MODE_PRIVATE)
    private val runner = SshRunner(app)

    private val _state = MutableStateFlow(
        SubmitUiState(
            form = JobForm(
                partition = prefs.getString("partition", "compute") ?: "compute",
                timeLimit = prefs.getString("time", "00:10:00") ?: "00:10:00",
                workDir = prefs.getString("workdir", "") ?: "",
            ),
            runAs = "${runner.user}@mgmt01",
        )
    )
    val state: StateFlow<SubmitUiState> = _state.asStateFlow()

    fun update(transform: (JobForm) -> JobForm) =
        _state.update { it.copy(form = transform(it.form), errors = emptyMap(), result = null) }

    fun submit() {
        val f = _state.value.form
        val errors = JobScript.validate(f)
        if (errors.isNotEmpty()) {
            _state.update { it.copy(errors = errors) }
            return
        }
        prefs.edit().putString("partition", f.partition).putString("time", f.timeLimit)
            .putString("workdir", f.workDir).apply()
        _state.update { it.copy(submitting = true, result = null, jobId = null, runAs = "${runner.user}@mgmt01") }
        viewModelScope.launch {
            val r = runner.run("sbatch --parsable", JobScript.build(f).toByteArray(Charsets.UTF_8))
            val id = r.stdout.trim().substringBefore(';').takeIf { it.matches(Regex("^[0-9]+(_[0-9]+)?$")) }
            _state.update {
                when {
                    !r.ok -> it.copy(submitting = false, resultOk = false, result = r.error)
                    id != null -> it.copy(submitting = false, resultOk = true, jobId = id,
                        result = "Submitted job $id. Output: ${f.name}-$id.out in ${f.workDir.ifBlank { "your home directory" }}")
                    else -> it.copy(submitting = false, resultOk = false,
                        result = (r.stderr.ifBlank { r.stdout }).trim().ifBlank { "sbatch gave no job id" })
                }
            }
        }
    }

    fun clearResult() = _state.update { it.copy(result = null, jobId = null) }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SubmitViewModel(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp)
            }
        }
    }
}
