package com.aegis.bastion.ui.screens

import android.content.ClipData
import com.aegis.bastion.security.rememberUnlock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.console.ConsoleStatus
import com.aegis.bastion.console.ConsoleTarget
import com.aegis.bastion.console.ConsoleUiState
import com.aegis.bastion.console.ConsoleViewModel
import com.aegis.bastion.console.ModState
import com.aegis.bastion.console.Snippet
import com.aegis.bastion.console.SnippetScope
import com.aegis.bastion.console.StickyModifiers
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisCyan
import com.aegis.bastion.ui.theme.AegisCyanOnDark
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisOnDark
import com.aegis.bastion.ui.theme.AegisRed
import com.aegis.bastion.ui.theme.AegisSurfaceVariant
import kotlinx.coroutines.launch
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.SelectionMode
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey

/**
 * Interactive SSH console: mgmt01 over Tailscale with the phone's Keystore
 * key, or the D-Link switch through a tunnel inside that connection.
 */
@Composable
fun ConsoleScreen(
    state: ConsoleUiState,
    vm: ConsoleViewModel,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { vm.loadPhoneKey() }

    val emulator = state.emulator
    val showTerminal = emulator != null &&
        (state.status is ConsoleStatus.Connected || state.status is ConsoleStatus.Ended)

    if (showTerminal && emulator != null) {
        TerminalView(state, emulator, vm, modifier)
    } else {
        SetupView(state, vm, modifier)
    }

    state.hostKeyQuestion?.let { q ->
        AlertDialog(
            onDismissRequest = { vm.answerHostKey(false) },
            title = { Text("First connection to ${q.hostLabel}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Check this fingerprint before trusting it. The phone will remember it and refuse a different key later.")
                    Text(q.keyType, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    SelectionContainer {
                        Text(q.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = AegisCyan)
                    }
                    Text(
                        "On mgmt01: ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub (or _ed25519_). " +
                            "On the switch: show ssh server (or compare with your records).",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { vm.answerHostKey(true) }) { Text("Trust") } },
            dismissButton = { TextButton(onClick = { vm.answerHostKey(false) }) { Text("Cancel") } },
        )
    }

    state.passwordFor?.let { who ->
        var password by remember(who) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { vm.answerPassword(null) },
            title = { Text("Switch password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Password for $who. It is used for this login only and not stored.", fontSize = 13.sp)
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.answerPassword(password) }, enabled = password.isNotEmpty()) {
                    Text("Sign in")
                }
            },
            dismissButton = { TextButton(onClick = { vm.answerPassword(null) }) { Text("Cancel") } },
        )
    }
}

// --- setup -------------------------------------------------------------------

@Composable
private fun SetupView(state: ConsoleUiState, vm: ConsoleViewModel, modifier: Modifier) {
    val unlock = rememberUnlock()
    val working = state.status is ConsoleStatus.Working
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConsoleTarget.entries.forEach { t ->
                FilterChip(
                    selected = state.target == t,
                    onClick = { vm.setTarget(t) },
                    label = { Text(t.label, fontSize = 13.sp) },
                    enabled = !working,
                )
            }
        }

        OutlinedTextField(
            value = state.host,
            onValueChange = vm::setHost,
            label = { Text("mgmt01 address (Tailscale)") },
            singleLine = true,
            enabled = !working,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.user,
            onValueChange = vm::setUser,
            label = { Text("mgmt01 user") },
            singleLine = true,
            enabled = !working,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.target == ConsoleTarget.NODE) {
            Text("Node (reached through mgmt01, same user and phone key)", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.nodeChoices.forEach { n ->
                    FilterChip(selected = state.nodeName == n, onClick = { vm.setNode(n) },
                        label = { Text(n, fontSize = 13.sp) }, enabled = !working)
                }
            }
        }
        if (state.target == ConsoleTarget.SWITCH) {
            OutlinedTextField(
                value = state.switchUser,
                onValueChange = vm::setSwitchUser,
                label = { Text("Switch user (${state.switchHost}, via mgmt01)") },
                singleLine = true,
                enabled = !working,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { unlock("Open console") { vm.connect() } }, enabled = !working) {
                Text(
                    when (state.target) {
                        ConsoleTarget.SWITCH -> "Connect to switch"
                        ConsoleTarget.NODE -> "Connect to ${state.nodeName.ifBlank { "node" }}"
                        ConsoleTarget.MGMT01 -> "Connect to mgmt01"
                    }
                )
            }
            if (working) OutlinedButton(onClick = vm::disconnect) { Text("Cancel") }
            if (!working && state.emulator != null) {
                TextButton(onClick = vm::disconnect) { Text("Discard last session") }
            }
        }

        when (val s = state.status) {
            is ConsoleStatus.Working -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(s.step, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is ConsoleStatus.Failed -> Text(s.message, color = AegisRed, fontSize = 13.sp)
            is ConsoleStatus.Ended -> Text(s.message, color = AegisAmber, fontSize = 13.sp)
            else -> Unit
        }
        state.hostKeyChanged?.let { c ->
            Card(colors = CardDefaults.cardColors(containerColor = AegisRed.copy(alpha = 0.15f))) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Host key changed for ${c.hostLabel}", fontWeight = FontWeight.Bold, color = AegisRed)
                    Text("Pinned: ${c.expected}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text("Now:    ${c.got}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text(
                        "The connection was refused. If the server was reinstalled on purpose, clear the app's data " +
                            "for AEGIS to forget pinned keys; otherwise treat this as an attack.",
                        fontSize = 12.sp,
                    )
                }
            }
        }

        PhoneKeyCard(state, highlight = (state.status as? ConsoleStatus.Failed)?.keyHelp == true)
    }
}

@Composable
private fun PhoneKeyCard(state: ConsoleUiState, highlight: Boolean) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val line = state.keyLine
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) AegisAmber.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("This phone's SSH key", fontWeight = FontWeight.Bold)
            Text(
                "Kept in the phone's secure hardware and never leaves it. Add the public key once to " +
                    "~/.ssh/authorized_keys of your mgmt01 user:",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (line == null) {
                Text("Creating key…", fontSize = 12.sp)
            } else {
                SelectionContainer {
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                }
                state.keyFingerprint?.let {
                    Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AegisCyan)
                }
                TextButton(onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("AEGIS SSH key", line)))
                    }
                }) { Text("Copy public key") }
                Text(
                    "Then on mgmt01:  echo '<pasted line>' >> ~/.ssh/authorized_keys",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// --- terminal ----------------------------------------------------------------

@Composable
private fun TerminalView(
    state: ConsoleUiState,
    emulator: TerminalEmulator,
    vm: ConsoleViewModel,
    modifier: Modifier,
) {
    val unlock = rememberUnlock()
    val connected = state.status is ConsoleStatus.Connected
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf<SelectionController?>(null) }
    var editing by remember { mutableStateOf<Snippet?>(null) }
    val pasteClipboard: () -> Unit = {
        scope.launch {
            val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!text.isNullOrEmpty()) vm.paste(text)
        }
    }
    Column(
        modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (connected) "● " else "○ ") + (state.title ?: "console"),
                color = if (connected) AegisGreen else AegisAmber,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            if (connected) {
                IconButton(onClick = { selection?.startSelection(SelectionMode.CHARACTER) }) {
                    Icon(Icons.Outlined.SelectAll, contentDescription = "Select text to copy")
                }
                IconButton(onClick = pasteClipboard) {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste")
                }
            }
            TextButton(onClick = { vm.stepFont(-1f) }) { Text("A−", fontSize = 13.sp) }
            TextButton(onClick = { vm.stepFont(1f) }) { Text("A+", fontSize = 15.sp) }
            if (connected) {
                TextButton(onClick = vm::disconnect) { Text("Disconnect") }
            } else {
                TextButton(onClick = vm::backToSetup) { Text("Back") }
                TextButton(onClick = { unlock("Open console") { vm.connect() } }) { Text("Reconnect") }
            }
        }
        (state.status as? ConsoleStatus.Ended)?.let {
            Text(it.message, color = AegisAmber, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
        }
        Terminal(
            terminalEmulator = emulator,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pinchToResizeFont(onPinchEnd = vm::scaleFont),
            initialFontSize = state.fontSizeSp.sp,
            backgroundColor = ConsoleViewModel.TERMINAL_BG,
            foregroundColor = ConsoleViewModel.TERMINAL_FG,
            keyboardEnabled = connected,
            showSoftKeyboard = connected,
            modifierManager = vm.modifiers,
            onSelectionControllerAvailable = { selection = it },
            onPasteRequest = pasteClipboard,
        )
        if (connected) {
            SnippetBar(
                snippets = state.snippets.filter { it.scope == state.sessionScope },
                onRun = vm::runSnippet,
                onEdit = { editing = it },
                onAdd = {
                    editing = Snippet(id = "u-" + System.currentTimeMillis(), label = "", command = "",
                        scope = state.sessionScope)
                },
            )
            ExtraKeys(vm.modifiers, onKey = vm::sendKey, onChar = vm::sendChar)
        }
    }

    editing?.let { sn ->
        SnippetDialog(
            snippet = sn,
            isNew = state.snippets.none { it.id == sn.id },
            onSave = { vm.saveSnippet(it); editing = null },
            onDelete = { vm.deleteSnippet(sn.id); editing = null },
            onDismiss = { editing = null },
        )
    }
}

/** Saved commands: tap types the command + Enter; long-press edits; + adds. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SnippetBar(
    snippets: List<Snippet>,
    onRun: (Snippet) -> Unit,
    onEdit: (Snippet) -> Unit,
    onAdd: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF0A0F1A))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        snippets.forEach { sn ->
            Box(
                Modifier
                    .background(AegisSurfaceVariant, RoundedCornerShape(14.dp))
                    .combinedClickable(onClick = { onRun(sn) }, onLongClick = { onEdit(sn) })
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) { Text(sn.label, color = AegisCyanOnDark, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
        }
        Box(
            Modifier
                .background(Color.Transparent, RoundedCornerShape(14.dp))
                .combinedClickable(onClick = onAdd)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) { Text("+ add", color = AegisOnDark, fontSize = 12.sp) }
    }
}

@Composable
private fun SnippetDialog(
    snippet: Snippet,
    isNew: Boolean,
    onSave: (Snippet) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var label by remember(snippet.id) { mutableStateOf(snippet.label) }
    var command by remember(snippet.id) { mutableStateOf(snippet.command) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New saved command" else "Edit saved command") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (snippet.scope == SnippetScope.SWITCH) "For switch sessions" else "For mgmt01 and node sessions",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(value = label, onValueChange = { label = it.take(24) }, singleLine = true,
                    label = { Text("Name") })
                OutlinedTextField(value = command, onValueChange = { command = it }, label = { Text("Command") },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(snippet.copy(label = label.trim(), command = command.trim())) },
                enabled = label.isNotBlank() && command.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete", color = AegisRed) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** Termux-style two-row key bar. CTRL/ALT: tap = next key only, long-press = lock. */
@Composable
private fun ExtraKeys(mods: StickyModifiers, onKey: (Int) -> Unit, onChar: (Char) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF0A0F1A))
            .padding(vertical = 2.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            KeyCap("ESC") { onKey(VTermKey.ESCAPE) }
            KeyCap("/") { onChar('/') }
            KeyCap("-") { onChar('-') }
            KeyCap("HOME") { onKey(VTermKey.HOME) }
            KeyCap("↑") { onKey(VTermKey.UP) }
            KeyCap("END") { onKey(VTermKey.END) }
            KeyCap("PGUP") { onKey(VTermKey.PAGEUP) }
        }
        Row(Modifier.fillMaxWidth()) {
            KeyCap("⇥") { onKey(VTermKey.TAB) }
            KeyCap("CTRL", state = mods.ctrl, onLongClick = mods::lockCtrl) { mods.tapCtrl() }
            KeyCap("ALT", state = mods.alt, onLongClick = mods::lockAlt) { mods.tapAlt() }
            KeyCap("←") { onKey(VTermKey.LEFT) }
            KeyCap("↓") { onKey(VTermKey.DOWN) }
            KeyCap("→") { onKey(VTermKey.RIGHT) }
            KeyCap("PGDN") { onKey(VTermKey.PAGEDOWN) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun androidx.compose.foundation.layout.RowScope.KeyCap(
    label: String,
    state: ModState = ModState.OFF,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .weight(1f)
            .height(40.dp)
            .padding(2.dp)
            .background(
                when (state) {
                    ModState.LOCKED -> AegisCyanOnDark.copy(alpha = 0.35f)
                    ModState.ONCE -> AegisSurfaceVariant
                    ModState.OFF -> Color.Transparent
                },
                RoundedCornerShape(6.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when (state) {
                ModState.OFF -> AegisOnDark
                else -> AegisCyanOnDark
            },
            fontSize = 13.sp,
            fontWeight = if (state == ModState.OFF) FontWeight.Normal else FontWeight.Bold,
        )
    }
}

/**
 * termlib's own pinch is a temporary magnifier that snaps back. Like Termux,
 * turn a finished pinch into a real font-size change: the terminal re-fits its
 * rows/columns and the server gets the new window size. Events are observed in
 * the Initial pass and never consumed, so termlib still scrolls and selects.
 */
private fun Modifier.pinchToResizeFont(onPinchEnd: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        var zoom = 1f
        var pinched = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinched = true
                zoom *= event.calculateZoom()
            }
        } while (event.changes.any { it.pressed })
        if (pinched && (zoom < 0.95f || zoom > 1.05f)) onPinchEnd(zoom)
    }
}
