package com.aegis.bastion.console

import android.app.Application
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.connectbot.sshlib.AuthHandler
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.KeyboardInteractiveCallback
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig
import org.connectbot.sshlib.SshSession
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

enum class ConsoleTarget(val label: String) { MGMT01("mgmt01"), NODE("Node"), SWITCH("Switch") }

sealed interface ConsoleStatus {
    data object Idle : ConsoleStatus
    data class Working(val step: String) : ConsoleStatus
    data object Connected : ConsoleStatus
    /** [keyHelp] = mgmt01 refused the phone key; show the authorized_keys line. */
    data class Failed(val message: String, val keyHelp: Boolean = false) : ConsoleStatus
    data class Ended(val message: String) : ConsoleStatus
}

data class ConsoleUiState(
    val target: ConsoleTarget = ConsoleTarget.MGMT01,
    val host: String = "",
    val user: String = "hpcadmin",
    val switchHost: String = SWITCH_IP,
    val switchUser: String = "admin",
    val status: ConsoleStatus = ConsoleStatus.Idle,
    val hostKeyQuestion: HostKeyQuestion? = null,
    val hostKeyChanged: HostKeyChanged? = null,
    /** Non-null while the switch password dialog is open: "admin@10.10.10.254". */
    val passwordFor: String? = null,
    val emulator: TerminalEmulator? = null,
    val title: String? = null,
    val keyLine: String? = null,
    val keyFingerprint: String? = null,
    val fontSizeSp: Float = DEFAULT_FONT_SP,
    /** For ConsoleTarget.NODE: which host, reached through mgmt01. */
    val nodeName: String = "",
    /** Hosts offered for NODE (from the dashboard). */
    val nodeChoices: List<String> = emptyList(),
    val snippets: List<Snippet> = emptyList(),
    /** Kind of the open session, for filtering saved commands. */
    val sessionScope: SnippetScope = SnippetScope.LINUX,
)

const val DEFAULT_FONT_SP = 12f
const val MIN_FONT_SP = 6f
const val MAX_FONT_SP = 30f

/** The switch only accepts SSH from 10.10.10.1 (ACL MGMT-ONLY), so it is reached through mgmt01. */
const val SWITCH_IP = "10.10.10.254"

/**
 * One interactive SSH session at a time, kept here (not in the screen) so it
 * survives tab switches and rotation. Phone -> mgmt01 runs over Tailscale with
 * the Keystore key; phone -> switch is a second SSH connection tunnelled inside
 * the mgmt01 one, with SHA-1 algorithms enabled for that connection only.
 */
class ConsoleViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("aegis_console", Context.MODE_PRIVATE)
    private val hostKeys = PinnedHostKeys(app)
    val modifiers = StickyModifiers()

    private val _state = MutableStateFlow(
        ConsoleUiState(
            host = prefs.getString("host", "").orEmpty(),
            user = prefs.getString("user", "hpcadmin").orEmpty(),
            switchUser = prefs.getString("switch_user", "admin").orEmpty(),
            fontSizeSp = prefs.getFloat("font_sp", DEFAULT_FONT_SP),
            nodeName = prefs.getString("node", "").orEmpty(),
            snippets = SnippetStore(app).load(),
        )
    )
    val state: StateFlow<ConsoleUiState> = _state.asStateFlow()

    private var mgmtClient: SshClient? = null
    private var switchClient: SshClient? = null
    private var session: SshSession? = null
    private var ioJobs: List<Job> = emptyList()
    private var connectJob: Job? = null
    private var outgoing = Channel<ByteArray>(Channel.UNLIMITED)
    @Volatile private var lastSize = intArrayOf(80, 24, 0, 0)   // cols, rows, px w, px h

    private var hostKeyAnswer: CompletableDeferred<Boolean>? = null
    private var passwordAnswer: CompletableDeferred<String?>? = null

    // --- setup fields ---------------------------------------------------------

    /** Prefill mgmt01's tailnet name from the gateway URL the first time. */
    fun suggestHost(host: String?) {
        if (_state.value.host.isBlank() && !host.isNullOrBlank()) setHost(host)
    }

    fun setTarget(t: ConsoleTarget) = _state.update { it.copy(target = t) }
    fun setNode(name: String) { _state.update { it.copy(nodeName = name) }; prefs.edit().putString("node", name).apply() }

    /** Node names from the dashboard; the first becomes the default pick. */
    fun setNodeChoices(names: List<String>) {
        if (names == _state.value.nodeChoices) return
        _state.update { it.copy(nodeChoices = names) }
        if (_state.value.nodeName.isBlank() && names.isNotEmpty()) setNode(names.first())
    }

    // --- saved commands -------------------------------------------------------

    private val snippetStore = SnippetStore(app)

    fun runSnippet(sn: Snippet) {
        if (_state.value.status != ConsoleStatus.Connected) return
        outgoing.trySend((sn.command + "\r").toByteArray(Charsets.UTF_8))
    }

    fun saveSnippet(sn: Snippet) {
        val list = _state.value.snippets
        val next = if (list.any { it.id == sn.id }) list.map { if (it.id == sn.id) sn else it } else list + sn
        _state.update { it.copy(snippets = next) }
        snippetStore.save(next)
    }

    fun deleteSnippet(id: String) {
        val next = _state.value.snippets.filterNot { it.id == id }
        _state.update { it.copy(snippets = next) }
        snippetStore.save(next)
    }

    /** Clipboard text into the shell; newlines become Enter like a real paste. */
    fun paste(text: String) {
        if (text.isEmpty() || _state.value.status != ConsoleStatus.Connected) return
        outgoing.trySend(text.replace("\r\n", "\r").replace('\n', '\r').toByteArray(Charsets.UTF_8))
    }
    fun setHost(v: String) { _state.update { it.copy(host = v.trim()) }; prefs.edit().putString("host", v.trim()).apply() }
    fun setUser(v: String) { _state.update { it.copy(user = v.trim()) }; prefs.edit().putString("user", v.trim()).apply() }
    fun setSwitchUser(v: String) { _state.update { it.copy(switchUser = v.trim()) }; prefs.edit().putString("switch_user", v.trim()).apply() }

    /** Pinch (factor) or A-/A+ (step) change the real font size; the terminal re-fits and tells the server. */
    fun scaleFont(factor: Float) = setFont(_state.value.fontSizeSp * factor)
    fun stepFont(deltaSp: Float) = setFont(_state.value.fontSizeSp + deltaSp)

    private fun setFont(sp: Float) {
        val v = (Math.round(sp.coerceIn(MIN_FONT_SP, MAX_FONT_SP) * 2f) / 2f)
        if (v == _state.value.fontSizeSp) return
        _state.update { it.copy(fontSizeSp = v) }
        prefs.edit().putFloat("font_sp", v).apply()
    }

    fun loadPhoneKey() {
        viewModelScope.launch {
            val (line, fp) = withContext(Dispatchers.IO) {
                runCatching { PhoneSshKey.authorizedKeysLine() to PhoneSshKey.fingerprint() }
                    .getOrElse { "Could not create the phone key: ${it.message}" to null }
            }
            _state.update { it.copy(keyLine = line, keyFingerprint = fp) }
        }
    }

    // --- dialogs --------------------------------------------------------------

    fun answerHostKey(trust: Boolean) {
        _state.update { it.copy(hostKeyQuestion = null) }
        hostKeyAnswer?.complete(trust)
    }

    fun answerPassword(password: String?) {
        _state.update { it.copy(passwordFor = null) }
        passwordAnswer?.complete(password)
    }

    private suspend fun askHostKey(q: HostKeyQuestion): Boolean {
        val d = CompletableDeferred<Boolean>()
        hostKeyAnswer = d
        _state.update { it.copy(hostKeyQuestion = q) }
        return d.await()
    }

    private suspend fun askPassword(label: String): String? {
        val d = CompletableDeferred<String?>()
        passwordAnswer = d
        _state.update { it.copy(passwordFor = label) }
        return d.await()
    }

    // --- connect --------------------------------------------------------------

    fun connect() {
        if (connectJob?.isActive == true) return
        val s = _state.value
        if (s.host.isBlank()) {
            fail("Enter mgmt01's Tailscale name or 100.x address first")
            return
        }
        teardown()
        // Take the old terminal off screen first; close it once nothing draws it any more.
        val old = _state.value.emulator
        _state.update { it.copy(emulator = null, hostKeyChanged = null) }
        if (old != null) viewModelScope.launch { delay(1_000); runCatching { old.close() } }
        connectJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { runConnect(s) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                teardown()
                fail(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun runConnect(s: ConsoleUiState) {
        status(ConsoleStatus.Working("Connecting to ${s.host}…"))
        val mgmt = SshClient(SshClientConfig {
            host = s.host
            port = 22
            hostKeyVerifier = verifier("${s.host}:22", "mgmt01 (${s.host})")
            hostKeyAlgorithms = preferAndroidVerifiable(hostKeyAlgorithms)
            keepAliveIntervalMs = 30_000L
        })
        mgmtClient = mgmt
        if (!connected(mgmt.connect(), "mgmt01 (${s.host})")) return

        status(ConsoleStatus.Working("Signing in as ${s.user} with the phone key…"))
        when (val auth = mgmt.authenticate(s.user, phoneKeyAuth)) {
            is AuthResult.Success -> Unit
            is AuthResult.Failure -> {
                teardown()
                fail(
                    "mgmt01 refused the phone key for ${s.user}. Add the key below to " +
                        "~${s.user}/.ssh/authorized_keys on mgmt01, then connect again.",
                    keyHelp = true,
                )
                return
            }
            is AuthResult.Error -> { teardown(); fail("Sign-in failed: ${auth.message}"); return }
        }

        val shellClient: SshClient
        if (s.target == ConsoleTarget.SWITCH) {
            status(ConsoleStatus.Working("Opening a tunnel to the switch (${s.switchHost})…"))
            val tunnel = mgmt.openDirectTcpipTransport(s.switchHost, 22)
                ?: run { teardown(); fail("mgmt01 would not open a tunnel to ${s.switchHost}"); return }
            val sw = SshClient(SshClientConfig {
                transportFactory = tunnel
                hostKeyVerifier = verifier("${s.switchHost}:22", "switch (${s.switchHost})")
                // DGS-1250 firmware speaks only SHA-1-era algorithms; allow them for this hop only.
                kexAlgorithms = "$kexAlgorithms,diffie-hellman-group14-sha1,diffie-hellman-group-exchange-sha1,diffie-hellman-group1-sha1"
                hostKeyAlgorithms = preferAndroidVerifiable(hostKeyAlgorithms) + ",ssh-rsa"
                encryptionAlgorithms = "$encryptionAlgorithms,aes128-cbc,aes256-cbc,3des-cbc"
                macAlgorithms = "$macAlgorithms,hmac-sha1"
            })
            switchClient = sw
            if (!connected(sw.connect(), "switch (${s.switchHost})")) return
            val password = askPassword("${s.switchUser}@${s.switchHost}")
                ?: run { teardown(); status(ConsoleStatus.Idle); return }
            status(ConsoleStatus.Working("Signing in to the switch as ${s.switchUser}…"))
            when (val auth = sw.authenticate(s.switchUser, passwordAuth(password))) {
                is AuthResult.Success -> Unit
                is AuthResult.Failure -> { teardown(); fail("The switch rejected the password for ${s.switchUser}"); return }
                is AuthResult.Error -> { teardown(); fail("Switch sign-in failed: ${auth.message}"); return }
            }
            shellClient = sw
        } else if (s.target == ConsoleTarget.NODE) {
            val node = s.nodeName
            if (node.isBlank()) { teardown(); fail("Pick a node first"); return }
            status(ConsoleStatus.Working("Opening a tunnel to $node through mgmt01…"))
            val tunnel = mgmt.openDirectTcpipTransport(node, 22)
                ?: run { teardown(); fail("mgmt01 would not open a tunnel to $node:22"); return }
            val hop = SshClient(SshClientConfig {
                transportFactory = tunnel
                hostKeyVerifier = verifier("$node:22", node)
                hostKeyAlgorithms = preferAndroidVerifiable(hostKeyAlgorithms)
                keepAliveIntervalMs = 30_000L
            })
            switchClient = hop            // the second hop, torn down like the switch one
            if (!connected(hop.connect(), node)) return
            status(ConsoleStatus.Working("Signing in to $node as ${s.user} with the phone key…"))
            when (val auth = hop.authenticate(s.user, phoneKeyAuth)) {
                is AuthResult.Success -> Unit
                is AuthResult.Failure -> {
                    teardown()
                    fail(
                        "$node refused the phone key for ${s.user}. If home directories are not shared, " +
                            "add the key below to ~${s.user}/.ssh/authorized_keys on $node too.",
                        keyHelp = true,
                    )
                    return
                }
                is AuthResult.Error -> { teardown(); fail("Sign-in to $node failed: ${auth.message}"); return }
            }
            shellClient = hop
        } else {
            shellClient = mgmt
        }

        status(ConsoleStatus.Working("Starting the shell…"))
        val sess = shellClient.openSession()
            ?: run { teardown(); fail("Could not open a session channel"); return }
        session = sess
        val (cols, rows, pw, ph) = lastSize.toList()
        if (!sess.requestPty("xterm-256color", cols, rows, pw, ph)) {
            teardown(); fail("The server refused a terminal (pty)"); return
        }
        if (!sess.requestShell()) { teardown(); fail("The server refused a shell"); return }

        val emu = withContext(Dispatchers.Main) { newEmulator() }
        startIo(sess, emu)
        val title = when (s.target) {
            ConsoleTarget.SWITCH -> "${s.switchUser}@switch"
            ConsoleTarget.NODE -> "${s.user}@${s.nodeName}"
            ConsoleTarget.MGMT01 -> "${s.user}@mgmt01"
        }
        val scope = if (s.target == ConsoleTarget.SWITCH) SnippetScope.SWITCH else SnippetScope.LINUX
        _state.update { it.copy(status = ConsoleStatus.Connected, emulator = emu, title = title, sessionScope = scope) }
    }

    /**
     * Android's platform crypto verifies ECDSA and RSA signatures but not sshlib's
     * Ed25519 keys ("No installed provider supports this key"). Ask servers for
     * those host-key types first; Ed25519 stays last as a fallback.
     */
    private fun preferAndroidVerifiable(defaults: String): String {
        val offered = defaults.split(',').filter { it.isNotBlank() }
        val first = listOf(
            "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521",
            "rsa-sha2-512", "rsa-sha2-256",
        ).filter { it in offered }
        return (first + offered.filterNot { it in first }).joinToString(",")
    }

    private fun verifier(hostPort: String, label: String) = hostKeys.verifier(
        hostPort, label,
        ask = { q -> askHostKey(q) },
        onChanged = { change -> _state.update { it.copy(hostKeyChanged = change) } },
    )

    /** Maps a connect result to a message; true when connected. */
    private fun connected(r: ConnectResult, label: String): Boolean {
        val message = when (r) {
            is ConnectResult.Success -> return true
            is ConnectResult.HostKeyRejected ->
                if (_state.value.hostKeyChanged != null) "Host key changed for $label. Refused."
                else "Host key for $label not trusted"
            is ConnectResult.AlgorithmMismatch -> "No common SSH algorithms with $label: ${r.message}"
            is ConnectResult.TransportError -> "Can't reach $label: ${r.cause.message ?: r.cause.javaClass.simpleName}"
            is ConnectResult.ProtocolError -> "SSH error from $label: ${r.message}"
        }
        teardown()
        fail(message)
        return false
    }

    private val phoneKeyAuth = object : AuthHandler {
        override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> = listOf(PhoneSshKey.authPublicKey())
        override suspend fun onSignatureRequest(key: AuthPublicKey, dataToSign: ByteArray): ByteArray? =
            if (key.algorithmName == PhoneSshKey.ALGORITHM) PhoneSshKey.sign(dataToSign) else null
        override suspend fun onKeyboardInteractivePrompt(
            name: String,
            instruction: String,
            prompts: List<KeyboardInteractiveCallback.Prompt>,
        ): List<String>? = null
        override suspend fun onPasswordNeeded(): String? = null
    }

    private fun passwordAuth(password: String) = object : AuthHandler {
        override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> = emptyList()
        override suspend fun onSignatureRequest(key: AuthPublicKey, dataToSign: ByteArray): ByteArray? = null
        override suspend fun onKeyboardInteractivePrompt(
            name: String,
            instruction: String,
            prompts: List<KeyboardInteractiveCallback.Prompt>,
        ): List<String>? = prompts.map { password }
        override suspend fun onPasswordNeeded(): String? = password
    }

    // --- terminal <-> SSH -----------------------------------------------------

    private fun newEmulator(): TerminalEmulator {
        outgoing = Channel(Channel.UNLIMITED)
        val out = outgoing
        return TerminalEmulatorFactory.create(
            initialRows = lastSize[1],
            initialCols = lastSize[0],
            defaultForeground = TERMINAL_FG,
            defaultBackground = TERMINAL_BG,
            onKeyboardInput = { bytes -> out.trySend(bytes) },
            onResize = { d ->
                lastSize = intArrayOf(d.columns, d.rows, d.widthPixels, d.heightPixels)
                val sess = session
                if (sess != null) {
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { sess.resizeTerminal(d.columns, d.rows, d.widthPixels, d.heightPixels) }
                    }
                }
            },
        )
    }

    private fun startIo(sess: SshSession, emu: TerminalEmulator) {
        val out = outgoing
        val writer = viewModelScope.launch(Dispatchers.IO) {
            try {
                for (bytes in out) runCatching { sess.write(bytes) }
            } catch (ignored: Exception) {
            }
        }
        val errReader = viewModelScope.launch(Dispatchers.IO) {
            try {
                for (chunk in sess.stderr) runCatching { emu.writeInput(chunk) }
            } catch (ignored: Exception) {
                // Channel failed with the link; the stdout reader reports it.
            }
        }
        val reader = viewModelScope.launch(Dispatchers.IO) {
            val reason = try {
                for (chunk in sess.stdout) runCatching { emu.writeInput(chunk) }
                "Session closed."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "Connection lost: ${e.message ?: e.javaClass.simpleName}."
            }
            // stdout ended: the remote shell exited or the link dropped.
            errReader.cancel()
            writer.cancel()
            if (session === sess) {
                closeConnections()
                status(ConsoleStatus.Ended("$reason Tap Connect to start a new one."))
            }
        }
        ioJobs = listOf(writer, errReader, reader)
    }

    // --- extra keys -----------------------------------------------------------

    fun sendKey(vtermKey: Int) {
        val emu = _state.value.emulator ?: return
        emu.dispatchKey(modifiers.vtermBits(), vtermKey)
        modifiers.clearTransients()
    }

    fun sendChar(c: Char) {
        val emu = _state.value.emulator ?: return
        emu.dispatchCharacter(modifiers.vtermBits(), c.code)
        modifiers.clearTransients()
    }

    // --- teardown -------------------------------------------------------------

    fun disconnect() {
        connectJob?.cancel()
        hostKeyAnswer?.complete(false)
        passwordAnswer?.complete(null)
        teardown()
        status(ConsoleStatus.Ended("Disconnected."))
    }

    /** Back to the setup form; the last screen of output is kept until the next connect. */
    fun backToSetup() {
        if (_state.value.status == ConsoleStatus.Connected) return
        status(ConsoleStatus.Idle)
    }

    private fun teardown() {
        ioJobs.forEach { it.cancel() }
        ioJobs = emptyList()
        outgoing.close()
        closeConnections()
    }

    private fun closeConnections() {
        val sess = session
        val sw = switchClient
        val mg = mgmtClient
        session = null
        switchClient = null
        mgmtClient = null
        runCatching { sess?.close() }
        if (sw != null || mg != null) {
            cleanupScope.launch {
                runCatching { sw?.disconnect() }
                runCatching { mg?.disconnect() }
            }
        }
    }

    private fun status(s: ConsoleStatus) = _state.update { it.copy(status = s) }
    private fun fail(message: String, keyHelp: Boolean = false) =
        _state.update { it.copy(status = ConsoleStatus.Failed(message, keyHelp)) }

    override fun onCleared() {
        teardown()
        runCatching { _state.value.emulator?.close() }
        super.onCleared()
    }

    companion object {
        /** Outlives the ViewModel so disconnects still go out when the screen is gone. */
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val TERMINAL_BG = Color(0xFF05080F)
        val TERMINAL_FG = Color(0xFFE6EDF7)

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp
                ConsoleViewModel(app)
            }
        }
    }
}
