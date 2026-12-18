package com.aegis.bastion.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import com.aegis.bastion.data.ApiResult
import com.aegis.bastion.data.ClusterRepository
import com.aegis.bastion.model.HistoryJob
import com.aegis.bastion.model.HistoryStateFilter
import com.aegis.bastion.model.JobDetail
import com.aegis.bastion.model.JobOutput
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Day ranges offered as chips; the gateway accepts 1-90. */
val HISTORY_DAY_CHOICES = listOf(1, 7, 30)

data class HistoryUiState(
    val days: Int = 7,
    val stateFilter: HistoryStateFilter = HistoryStateFilter.ALL,
    val loading: Boolean = false,
    val loadedOnce: Boolean = false,
    val jobs: List<HistoryJob> = emptyList(),
    val truncated: Boolean = false,
    val error: String? = null,
    // Detail view: non-null selectedJobId means the detail screen is open.
    val selectedJobId: String? = null,
    val detail: JobDetail? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    // Output viewer inside the detail screen: non-null outputStream means open.
    val outputStream: String? = null,
    val output: JobOutput? = null,
    val outputLoading: Boolean = false,
    val outputError: String? = null,
    val outputMaxKb: Int = DEFAULT_OUTPUT_KB,
)

const val DEFAULT_OUTPUT_KB = 64
const val MAX_OUTPUT_KB = 256

/**
 * Job history is on-demand, not polled: sacct is heavier than squeue and the
 * past does not change every few seconds. The repository is the app-wide one,
 * already pointed at mgmt01 by ClusterViewModel.
 */
class HistoryViewModel(private val repository: ClusterRepository) : ViewModel() {

    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    private var listJob: Job? = null
    private var detailJob: Job? = null
    private var outputJob: Job? = null

    fun loadIfNeeded() {
        if (!_state.value.loadedOnce && !_state.value.loading) refresh()
    }

    fun refresh() {
        listJob?.cancel()
        val s = _state.value
        listJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            when (val r = repository.history(s.days, s.stateFilter.query, user = null)) {
                is ApiResult.Success -> _state.update {
                    it.copy(
                        loading = false, loadedOnce = true, jobs = r.value.jobs,
                        truncated = r.value.truncated, error = null,
                    )
                }
                else -> _state.update {
                    it.copy(loading = false, loadedOnce = true, error = r.describe())
                }
            }
        }
    }

    fun setDays(days: Int) {
        if (days == _state.value.days) return
        _state.update { it.copy(days = days) }
        refresh()
    }

    fun setStateFilter(filter: HistoryStateFilter) {
        if (filter == _state.value.stateFilter) return
        _state.update { it.copy(stateFilter = filter) }
        refresh()
    }

    fun openJob(jobId: String) {
        detailJob?.cancel()
        outputJob?.cancel()
        _state.update {
            it.copy(
                selectedJobId = jobId, detail = null, detailLoading = true, detailError = null,
                outputStream = null, output = null, outputError = null, outputLoading = false,
            )
        }
        detailJob = viewModelScope.launch {
            when (val r = repository.jobDetail(jobId)) {
                is ApiResult.Success -> _state.update { it.copy(detail = r.value, detailLoading = false) }
                else -> _state.update { it.copy(detailLoading = false, detailError = r.describe()) }
            }
        }
    }

    fun closeJob() {
        detailJob?.cancel()
        outputJob?.cancel()
        _state.update {
            it.copy(
                selectedJobId = null, detail = null, detailError = null,
                outputStream = null, output = null, outputError = null,
            )
        }
    }

    /** stream is "out" or "err". */
    fun openOutput(stream: String, maxKb: Int = DEFAULT_OUTPUT_KB) {
        val jobId = _state.value.selectedJobId ?: return
        outputJob?.cancel()
        _state.update {
            it.copy(outputStream = stream, outputLoading = true, outputError = null, outputMaxKb = maxKb)
        }
        outputJob = viewModelScope.launch {
            when (val r = repository.jobOutput(jobId, stream, maxKb)) {
                is ApiResult.Success -> _state.update { it.copy(output = r.value, outputLoading = false) }
                else -> _state.update {
                    it.copy(output = null, outputLoading = false, outputError = r.describe())
                }
            }
        }
    }

    fun closeOutput() {
        outputJob?.cancel()
        _state.update { it.copy(outputStream = null, output = null, outputError = null) }
    }

    /** The gateway puts the useful reason (file missing, sacct error) in FastAPI's `detail`. */
    private fun ApiResult<*>.describe(): String {
        if (this is ApiResult.HttpError && !isAuthFailure) {
            val detail = body?.let {
                Regex("\"detail\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(it)?.groupValues?.get(1)
            }
            if (!detail.isNullOrBlank()) return detail.replace("\\\"", "\"").replace("\\n", " ")
        }
        return errorText ?: "Request failed"
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp
                HistoryViewModel(app.repository)
            }
        }
    }
}
