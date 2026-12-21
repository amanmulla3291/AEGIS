package com.aegis.bastion.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import com.aegis.bastion.data.ApiResult
import com.aegis.bastion.data.ClusterRepository
import com.aegis.bastion.model.AlertsResponse
import com.aegis.bastion.model.AuditEntry
import com.aegis.bastion.model.HealthResponse
import com.aegis.bastion.model.NodeDetail
import com.aegis.bastion.model.PortCounters
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class StatusTab(val label: String) { ALERTS("Alerts"), HEALTH("Health"), AUDIT("Audit") }

/** Time ranges for node charts, in minutes. */
val NODE_RANGES = listOf(15 to "15m", 60 to "1h", 360 to "6h", 1440 to "24h")

data class MonitorUiState(
    // Status screen
    val statusTab: StatusTab = StatusTab.ALERTS,
    val alerts: AlertsResponse? = null,
    val alertsError: String? = null,
    val health: HealthResponse? = null,
    val healthError: String? = null,
    val audit: List<AuditEntry>? = null,
    val auditError: String? = null,
    val statusLoading: Boolean = false,
    // Node detail
    val nodeName: String? = null,
    val nodeMinutes: Int = 60,
    val node: NodeDetail? = null,
    val nodeLoading: Boolean = false,
    val nodeError: String? = null,
    // Fabric counters, by port
    val counters: Map<String, PortCounters> = emptyMap(),
    val countersError: String? = null,
) {
    /** Badge on the bell: problems that need a look (info-level failed jobs excluded). */
    val badgeCount: Int get() = alerts?.counts?.let { it.critical + it.warning } ?: 0
    val hasCritical: Boolean get() = (alerts?.counts?.critical ?: 0) > 0
}

class MonitorViewModel(private val repository: ClusterRepository) : ViewModel() {

    private val _state = MutableStateFlow(MonitorUiState())
    val state: StateFlow<MonitorUiState> = _state.asStateFlow()

    private var nodeJob: Job? = null
    private var countersJob: Job? = null

    init {
        // Keep the bell's count fresh while the app is open; background checks come later.
        viewModelScope.launch {
            while (isActive) {
                refreshAlerts()
                delay(60_000)
            }
        }
    }

    // --- status screen ----------------------------------------------------------

    fun setStatusTab(tab: StatusTab) {
        _state.update { it.copy(statusTab = tab) }
        refreshStatus()
    }

    fun refreshStatus() {
        viewModelScope.launch {
            _state.update { it.copy(statusLoading = true) }
            when (_state.value.statusTab) {
                StatusTab.ALERTS -> refreshAlerts()
                StatusTab.HEALTH -> when (val r = repository.health()) {
                    is ApiResult.Success -> _state.update { it.copy(health = r.value, healthError = null) }
                    else -> _state.update { it.copy(healthError = r.errorText ?: "Request failed") }
                }
                StatusTab.AUDIT -> when (val r = repository.audit(300)) {
                    is ApiResult.Success -> _state.update { it.copy(audit = r.value.entries, auditError = null) }
                    else -> _state.update { it.copy(auditError = r.errorText ?: "Request failed") }
                }
            }
            _state.update { it.copy(statusLoading = false) }
        }
    }

    private suspend fun refreshAlerts() {
        when (val r = repository.alerts()) {
            is ApiResult.Success -> _state.update { it.copy(alerts = r.value, alertsError = null) }
            is ApiResult.ConfigError -> Unit   // not linked yet: no badge, no error
            else -> _state.update { it.copy(alertsError = r.errorText ?: "Request failed") }
        }
    }

    // --- node detail ------------------------------------------------------------

    fun openNode(name: String, minutes: Int = _state.value.nodeMinutes) {
        nodeJob?.cancel()
        _state.update {
            it.copy(nodeName = name, nodeMinutes = minutes, nodeLoading = true, nodeError = null,
                node = if (it.node?.name == name) it.node else null)
        }
        nodeJob = viewModelScope.launch {
            when (val r = repository.nodeDetail(name, minutes)) {
                is ApiResult.Success -> _state.update { it.copy(node = r.value, nodeLoading = false) }
                else -> _state.update { it.copy(nodeLoading = false, nodeError = r.errorText ?: "Request failed") }
            }
        }
    }

    fun setNodeMinutes(minutes: Int) {
        val name = _state.value.nodeName ?: return
        openNode(name, minutes)
    }

    fun closeNode() {
        nodeJob?.cancel()
        _state.update { it.copy(nodeName = null, node = null, nodeError = null) }
    }

    // --- switch counters --------------------------------------------------------

    /** Poll counters every 5 s while the Fabric tab is on screen. */
    fun setFabricVisible(visible: Boolean) {
        countersJob?.cancel()
        countersJob = null
        if (!visible) return
        countersJob = viewModelScope.launch {
            while (isActive) {
                when (val r = repository.switchCounters()) {
                    is ApiResult.Success -> _state.update {
                        it.copy(
                            counters = r.value.ports.associateBy { p -> p.port },
                            countersError = r.value.error,
                        )
                    }
                    else -> _state.update { it.copy(countersError = r.errorText) }
                }
                delay(5_000)
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp
                MonitorViewModel(app.repository)
            }
        }
    }
}
