package com.aegis.bastion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.aegis.bastion.alerts.AlertScheduler
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Badge
import androidx.compose.material3.FilterChip
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aegis.bastion.console.ConsoleStatus
import com.aegis.bastion.console.ConsoleViewModel
import com.aegis.bastion.console.SubmitViewModel
import com.aegis.bastion.console.UsersViewModel
import com.aegis.bastion.security.rememberUnlock
import com.aegis.bastion.ui.screens.UsersScreen
import com.aegis.bastion.ui.screens.ConsoleScreen
import com.aegis.bastion.ui.screens.HistoryScreen
import com.aegis.bastion.ui.screens.NodeDetailScreen
import com.aegis.bastion.ui.screens.StatusScreen
import com.aegis.bastion.ui.screens.SubmitJobScreen
import com.aegis.bastion.ui.screens.JobsScreen
import com.aegis.bastion.ui.screens.NodesScreen
import com.aegis.bastion.ui.screens.SettingsScreen
import com.aegis.bastion.ui.screens.SwitchScreen
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisTheme
import com.aegis.bastion.ui.theme.ThemeMode
import com.aegis.bastion.ui.theme.ThemePrefs
import androidx.compose.foundation.isSystemInDarkTheme
import com.aegis.bastion.viewmodel.ClusterViewModel
import com.aegis.bastion.viewmodel.HistoryViewModel
import com.aegis.bastion.viewmodel.MonitorViewModel

// FragmentActivity (a ComponentActivity) so the fingerprint prompt can attach.
class MainActivity : FragmentActivity() {
    /** Bumped when a notification or the widget asks to open the status screen. */
    private val openStatusSignal = mutableIntStateOf(0)
    private val themeMode = mutableStateOf(ThemeMode.DARK)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent?.getBooleanExtra(EXTRA_OPEN_STATUS, false) == true) openStatusSignal.intValue++
        if (savedInstanceState == null) AlertScheduler.runNow(this)   // fresh widget + alerts on open
        themeMode.value = ThemePrefs.load(this)
        setContent {
            val mode = themeMode.value
            val dark = when (mode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            AegisTheme(darkTheme = dark) {
                AegisRoot(
                    openStatusSignal = openStatusSignal.intValue,
                    themeMode = mode,
                    onThemeMode = { picked ->
                        themeMode.value = picked
                        ThemePrefs.save(this, picked)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_STATUS, false)) openStatusSignal.intValue++
    }

    companion object {
        const val EXTRA_OPEN_STATUS = "com.aegis.bastion.OPEN_STATUS"
    }
}

private enum class AegisTab(val labelRes: Int, val icon: ImageVector) {
    NODES(R.string.tab_nodes, Icons.Outlined.Dns),
    JOBS(R.string.tab_jobs, Icons.Outlined.Terminal),
    FABRIC(R.string.tab_switch, Icons.Outlined.SettingsEthernet),
    CONSOLE(R.string.tab_console, Icons.Outlined.Code),
    LINK(R.string.tab_settings, Icons.Outlined.Hub),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AegisRoot(
    openStatusSignal: Int = 0,
    themeMode: ThemeMode = ThemeMode.DARK,
    onThemeMode: (ThemeMode) -> Unit = {},
    viewModel: ClusterViewModel = viewModel(factory = ClusterViewModel.Factory),
    historyViewModel: HistoryViewModel = viewModel(factory = HistoryViewModel.Factory),
    consoleViewModel: ConsoleViewModel = viewModel(factory = ConsoleViewModel.Factory),
    monitorViewModel: MonitorViewModel = viewModel(factory = MonitorViewModel.Factory),
    submitViewModel: SubmitViewModel = viewModel(factory = SubmitViewModel.Factory),
    usersViewModel: UsersViewModel = viewModel(factory = UsersViewModel.Factory),
) {
    // Fingerprint / screen lock before risky actions.
    val unlock = rememberUnlock()

    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val jobFilter by viewModel.jobFilter.collectAsStateWithLifecycle()
    val jobs by viewModel.filteredJobs.collectAsStateWithLifecycle()
    val history by historyViewModel.state.collectAsStateWithLifecycle()
    var queueShowsHistory by rememberSaveable { mutableStateOf(false) }
    val console by consoleViewModel.state.collectAsStateWithLifecycle()
    val monitor by monitorViewModel.state.collectAsStateWithLifecycle()
    val submit by submitViewModel.state.collectAsStateWithLifecycle()
    val users by usersViewModel.state.collectAsStateWithLifecycle()
    // Screens on top of the tabs: "status" (bell) or "node" (node detail). Back closes them.
    var overlay by rememberSaveable { mutableStateOf<String?>(null) }
    var nodeOpenedFromStatus by rememberSaveable { mutableStateOf(false) }
    val openNode: (String, Boolean) -> Unit = { name, fromStatus ->
        nodeOpenedFromStatus = fromStatus
        monitorViewModel.openNode(name)
        overlay = "node"
    }

    // mgmt01's SSH address defaults to the gateway's host (same Tailscale name).
    LaunchedEffect(settings?.normalizedBaseUrl) {
        val host = settings?.normalizedBaseUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() }
        consoleViewModel.suggestHost(host)
    }

    var tab by rememberSaveable { mutableStateOf(AegisTab.NODES) }
    // Console's Node target offers the hosts the dashboard knows.
    LaunchedEffect(state.nodes.map { it.name }) { consoleViewModel.setNodeChoices(state.nodes.map { it.name }) }

    LaunchedEffect(openStatusSignal) { if (openStatusSignal > 0) overlay = "status" }

    // Android 13+: alert notifications need the user's OK once.
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(tab, overlay) { monitorViewModel.setFabricVisible(tab == AegisTab.FABRIC && overlay == null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Lifecycle-aware polling: runs only while STARTED, refreshes on return.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.runPollingLoop()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.messageFlow.collect { message ->
            snackbarHostState.showSnackbar(
                message = message.text,
                withDismissAction = message.isError,
                duration = if (message.isError) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }

    // A live console gets the whole height; its own header shows target and Disconnect.
    val consoleFullScreen = tab == AegisTab.CONSOLE && console.status == ConsoleStatus.Connected

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (!consoleFullScreen) TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_aegis_mark),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(26.dp),
                        )
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(
                                stringResource(R.string.app_name),
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                letterSpacing = 2.sp,
                            )
                            Text(
                                text = statusLine(
                                    ok = state.lastPollOk,
                                    pollLabel = settings?.pollInterval?.label ?: "—",
                                    updatedAtMs = state.lastUpdatedAtMs,
                                ),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = if (state.lastPollOk) AegisGreen else AegisRed,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { overlay = "users" }) {
                        Icon(Icons.Outlined.Group, contentDescription = "Cluster users")
                    }
                    IconButton(onClick = { overlay = "status" }) {
                        if (monitor.badgeCount > 0) {
                            BadgedBox(badge = {
                                Badge(containerColor = if (monitor.hasCritical) AegisRed else AegisAmber) {
                                    Text("${monitor.badgeCount}")
                                }
                            }) { Icon(Icons.Outlined.Notifications, contentDescription = "Cluster status") }
                        } else {
                            Icon(Icons.Outlined.Notifications, contentDescription = "Cluster status")
                        }
                    }
                    IconButton(onClick = viewModel::refreshNow) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                AegisTab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = {
                            tab = entry
                            overlay = null
                        },
                        icon = {
                            if (entry == AegisTab.JOBS && state.activeJobCount > 0) {
                                BadgedBox(badge = { Badge { Text("${state.activeJobCount}") } }) {
                                    Icon(entry.icon, contentDescription = null)
                                }
                            } else {
                                Icon(entry.icon, contentDescription = null)
                            }
                        },
                        label = { Text(stringResource(entry.labelRes), fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // Screens that add imePadding() then only add the part of the keyboard
                // that is not already covered by the tab bar (no gap above the keyboard).
                .consumeWindowInsets(innerPadding)
        ) {
            val overlayShown = when (overlay) {
                "status" -> {
                    BackHandler { overlay = null }
                    StatusScreen(
                        state = monitor,
                        onBack = { overlay = null },
                        onTab = monitorViewModel::setStatusTab,
                        onRefresh = monitorViewModel::refreshStatus,
                        onOpenNode = { openNode(it, true) },
                        knownNodes = state.nodes.map { it.name }.toSet(),
                    )
                    true
                }
                "node" -> {
                    val close = {
                        monitorViewModel.closeNode()
                        overlay = if (nodeOpenedFromStatus) "status" else null
                    }
                    BackHandler(onBack = close)
                    NodeDetailScreen(
                        state = monitor,
                        onBack = close,
                        onMinutes = monitorViewModel::setNodeMinutes,
                        onRefresh = { monitor.nodeName?.let { monitorViewModel.openNode(it) } },
                    )
                    true
                }
                "users" -> {
                    BackHandler { overlay = null }
                    UsersScreen(
                        state = users,
                        onBack = { overlay = null },
                        onPrincipal = usersViewModel::setPrincipal,
                        onFilter = usersViewModel::setFilter,
                        onRefresh = usersViewModel::refresh,
                        onAction = { action -> unlock(action.label) { usersViewModel.perform(action) } },
                        onPassword = usersViewModel::answerPassword,
                        onDismissIssued = usersViewModel::dismissIssued,
                    )
                    true
                }
                "submit" -> {
                    BackHandler { overlay = null }
                    SubmitJobScreen(
                        state = submit,
                        onBack = { overlay = null },
                        onChange = submitViewModel::update,
                        onSubmit = { unlock("Submit job") { submitViewModel.submit() } },
                        onShowQueue = {
                            submitViewModel.clearResult()
                            queueShowsHistory = false
                            viewModel.refreshNow()
                            overlay = null
                        },
                    )
                    true
                }
                else -> false
            }
            if (!overlayShown) when (tab) {
                AegisTab.NODES -> NodesScreen(
                    state = state,
                    onDrain = { node, reason -> unlock("Drain $node") { viewModel.drain(node, reason) } },
                    onResume = viewModel::resume,
                    onReboot = { node -> unlock("Reboot $node") { viewModel.reboot(node) } },
                    onWake = viewModel::wake,
                    onOpenNode = { openNode(it, false) },
                )

                AegisTab.JOBS -> Column(Modifier.fillMaxSize()) {
                    // The job list and the job detail hide this switch so Back is unambiguous.
                    if (!queueShowsHistory || history.selectedJobId == null) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = !queueShowsHistory,
                                onClick = { queueShowsHistory = false },
                                label = { Text("Live", fontSize = 13.sp) },
                            )
                            FilterChip(
                                selected = queueShowsHistory,
                                onClick = { queueShowsHistory = true },
                                label = { Text("History", fontSize = 13.sp) },
                            )
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { overlay = "submit" }) { Text("+ Submit job", fontSize = 13.sp) }
                        }
                    }
                    if (queueShowsHistory) {
                        LaunchedEffect(Unit) { historyViewModel.loadIfNeeded() }
                        HistoryScreen(
                            state = history,
                            onRefresh = historyViewModel::refresh,
                            onDays = historyViewModel::setDays,
                            onStateFilter = historyViewModel::setStateFilter,
                            onOpenJob = historyViewModel::openJob,
                            onCloseJob = historyViewModel::closeJob,
                            onOpenOutput = historyViewModel::openOutput,
                            onCloseOutput = historyViewModel::closeOutput,
                        )
                    } else {
                        JobsScreen(
                            jobs = jobs,
                            filter = jobFilter,
                            hasLoadedOnce = state.hasLoadedOnce,
                            busyJobId = state.actionInFlight
                                ?.takeIf { it.startsWith("cancel:") }
                                ?.removePrefix("cancel:"),
                            onFilterChange = viewModel::setJobFilter,
                            onCancelJob = { id -> unlock("Cancel job $id") { viewModel.cancelJob(id) } },
                        )
                    }
                }

                AegisTab.FABRIC -> SwitchScreen(
                    fabric = state.snapshot?.switchFabric,
                    hasLoadedOnce = state.hasLoadedOnce,
                    counters = monitor.counters,
                )

                AegisTab.CONSOLE -> ConsoleScreen(state = console, vm = consoleViewModel)

                AegisTab.LINK -> SettingsScreen(
                    settings = settings,
                    onSave = { url, token, interval ->
                        viewModel.saveSettings(url, token, interval)
                    },
                    onIntervalChange = viewModel::setPollInterval,
                    onTest = viewModel::testConnection,
                    themeMode = themeMode,
                    onThemeMode = onThemeMode,
                )
            }
        }
    }
}

private fun statusLine(ok: Boolean, pollLabel: String, updatedAtMs: Long?): String {
    val stamp = updatedAtMs?.let {
        val seconds = ((System.currentTimeMillis() - it) / 1000).coerceAtLeast(0)
        "${seconds}s ago"
    } ?: "never"
    return if (ok) "LINKED · $pollLabel · $stamp" else "NO LINK · retrying $pollLabel"
}
