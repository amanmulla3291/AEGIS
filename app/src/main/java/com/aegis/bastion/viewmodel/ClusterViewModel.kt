package com.aegis.bastion.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import com.aegis.bastion.data.ApiResult
import com.aegis.bastion.data.ClusterRepository
import com.aegis.bastion.data.ConnectionSettings
import com.aegis.bastion.data.PollInterval
import com.aegis.bastion.data.TokenStore
import com.aegis.bastion.model.ComputeNode
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.JobState
import com.aegis.bastion.model.SlurmJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Quick-filter chips on the Queue tab. */
enum class JobFilter(val label: String) { ALL("All"), RUNNING("RUNNING"), PENDING("PENDING") }

data class DashboardUiState(
    val snapshot: DashboardResponse? = null,
    val isRefreshing: Boolean = false,
    val lastPollOk: Boolean = false,
    val lastErrorText: String? = null,
    val lastUpdatedAtMs: Long? = null,
    val actionInFlight: String? = null,
    val hasLoadedOnce: Boolean = false,
) {
    val nodes: List<ComputeNode> get() = snapshot?.nodes.orEmpty()
    val jobs: List<SlurmJob> get() = snapshot?.jobs.orEmpty()
    val activeJobCount: Int
        get() = jobs.count { it.jobState == JobState.RUNNING || it.jobState == JobState.PENDING }
}

/** One-shot messages for the Snackbar. */
data class UiMessage(val text: String, val isError: Boolean)

class ClusterViewModel(
    app: Application,
    private val repository: ClusterRepository,
    private val tokenStore: TokenStore,
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    private val _jobFilter = MutableStateFlow(JobFilter.ALL)
    val jobFilter: StateFlow<JobFilter> = _jobFilter.asStateFlow()

    private val messages = Channel<UiMessage>(Channel.BUFFERED)
    val messageFlow = messages.receiveAsFlow()

    val settings: StateFlow<ConnectionSettings?> = tokenStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        // Keep the transport wired to whatever is stored, as soon as it changes.
        viewModelScope.launch {
            tokenStore.settings.collectLatest { repository.configure(it) }
        }
    }

    // -----------------------------------------------------------------------
    // Polling
    // -----------------------------------------------------------------------

    /**
     * Driven from repeatOnLifecycle(STARTED) in MainActivity, so it is cancelled
     * when the app backgrounds and restarted (with an immediate poll) on return.
     * Re-collects whenever the interval or connection changes.
     */
    suspend fun runPollingLoop() {
        tokenStore.settings.collectLatest { connection ->
            repository.configure(connection)
            refreshOnce()
            if (connection.pollInterval == PollInterval.PAUSED) return@collectLatest
            while (currentCoroutineContext().isActive) {
                delay(connection.pollInterval.seconds * 1000L)
                refreshOnce()
            }
        }
    }

    fun refreshNow() {
        viewModelScope.launch { refreshOnce() }
    }

    private suspend fun refreshOnce() {
        _state.update { it.copy(isRefreshing = true) }
        when (val result = repository.dashboard()) {
            is ApiResult.Success -> _state.update {
                it.copy(
                    snapshot = result.value,
                    isRefreshing = false,
                    lastPollOk = true,
                    lastErrorText = null,
                    lastUpdatedAtMs = System.currentTimeMillis(),
                    hasLoadedOnce = true,
                )
            }
            else -> _state.update {
                // Keep the last good snapshot on screen; just mark the link down.
                it.copy(
                    isRefreshing = false,
                    lastPollOk = false,
                    lastErrorText = result.errorText,
                    hasLoadedOnce = true,
                )
            }
        }
    }

    fun setPollInterval(interval: PollInterval) {
        viewModelScope.launch { tokenStore.setPollInterval(interval) }
    }

    fun setJobFilter(filter: JobFilter) {
        _jobFilter.value = filter
    }

    /** Recomposes on either a new snapshot or a new chip selection. */
    val filteredJobs: StateFlow<List<SlurmJob>> =
        combine(_state, _jobFilter) { state, filter ->
            when (filter) {
                JobFilter.ALL -> state.jobs
                JobFilter.RUNNING -> state.jobs.filter { it.jobState == JobState.RUNNING }
                JobFilter.PENDING -> state.jobs.filter { it.jobState == JobState.PENDING }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // -----------------------------------------------------------------------
    // Admin actions - every one refreshes immediately and reports its outcome
    // -----------------------------------------------------------------------

    fun drain(node: String, reason: String) =
        runAction("drain:$node", "$node drained") { repository.drain(node, reason) }

    fun resume(node: String) =
        runAction("resume:$node", "$node resumed") { repository.resume(node) }

    fun reboot(node: String) =
        runAction("reboot:$node", "Reboot sent to $node") { repository.reboot(node) }

    fun wake(node: String) =
        runAction("wol:$node", "Magic packet sent to $node") { repository.wake(node) }

    fun cancelJob(jobId: String) =
        runAction("cancel:$jobId", "Job $jobId cancelled") { repository.cancelJob(jobId) }

    private fun runAction(
        key: String,
        successFallback: String,
        block: suspend () -> ApiResult<com.aegis.bastion.model.ActionResponse>,
    ) {
        if (_state.value.actionInFlight != null) return
        viewModelScope.launch {
            _state.update { it.copy(actionInFlight = key) }
            val result = block()
            _state.update { it.copy(actionInFlight = null) }
            when (result) {
                is ApiResult.Success ->
                    messages.send(UiMessage(result.value.humanMessage(successFallback), false))
                else ->
                    messages.send(UiMessage(result.errorText ?: "Action failed", true))
            }
            // Post-action refresh so Slurm/switch state updates without waiting.
            refreshOnce()
        }
    }

    // -----------------------------------------------------------------------
    // Settings
    // -----------------------------------------------------------------------

    fun saveSettings(baseUrl: String, token: String, interval: PollInterval) {
        viewModelScope.launch {
            tokenStore.save(baseUrl, token, interval)
            messages.send(UiMessage("Connection saved", false))
            refreshOnce()
        }
    }

    /** Runs a single request against the values currently typed in Settings. */
    fun testConnection(baseUrl: String, token: String, onResult: (String, Boolean) -> Unit) {
        viewModelScope.launch {
            val candidate = ConnectionSettings(
                baseUrl = baseUrl,
                token = token,
                pollInterval = settings.value?.pollInterval ?: PollInterval.THREE,
            )
            when (val result = repository.testConnection(candidate)) {
                is ApiResult.Success -> {
                    val n = result.value.nodes.size
                    onResult("HTTP ${result.code} OK - $n node(s), ${result.value.jobs.size} job(s)", true)
                }
                else -> onResult(result.errorText ?: "Request failed", false)
            }
            // Put the transport back on whatever is actually saved.
            settings.value?.let { repository.configure(it) }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp
                ClusterViewModel(app, app.repository, app.tokenStore)
            }
        }
    }
}
