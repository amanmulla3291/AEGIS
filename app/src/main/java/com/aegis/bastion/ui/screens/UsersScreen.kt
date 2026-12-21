package com.aegis.bastion.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.console.IpaAction
import com.aegis.bastion.console.IpaScript
import com.aegis.bastion.console.IpaUser
import com.aegis.bastion.console.UsersUiState
import com.aegis.bastion.ui.theme.AegisAmber
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed

/** FreeIPA users via `ipa` over SSH; the admin password is typed here and kept in memory for 5 minutes. */
@Composable
fun UsersScreen(
    state: UsersUiState,
    onBack: () -> Unit,
    onPrincipal: (String) -> Unit,
    onFilter: (String) -> Unit,
    onRefresh: () -> Unit,
    onAction: (IpaAction) -> Unit,
    onPassword: (String?) -> Unit,
    onDismissIssued: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pending by remember { mutableStateOf<IpaAction?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editPrincipal by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text("Cluster users", fontWeight = FontWeight.Bold, fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface)
                Text("FreeIPA as ${state.principal} · tap to change", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp))
            }
            TextButton(onClick = { editPrincipal = true }) { Text("Admin", fontSize = 12.sp) }
            IconButton(onClick = {
                creating = true
                if (state.users == null && !state.loading) onRefresh()   // loads the groups too
            }) { Icon(Icons.Outlined.PersonAdd, contentDescription = "Create user") }
            IconButton(onClick = onRefresh, enabled = !state.loading) { Icon(Icons.Outlined.Refresh, contentDescription = "Refresh") }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            state.error?.let { Text(it, color = AegisRed, fontSize = 13.sp) }
            state.message?.let { Text(it, color = AegisGreen, fontSize = 13.sp) }
            if (state.users != null) {
                OutlinedTextField(
                    value = state.filter, onValueChange = onFilter, singleLine = true,
                    label = { Text("Search") }, modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        val users = state.users
        if (users == null) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Lists, creates, disables and resets FreeIPA accounts by running `ipa` on mgmt01 over your " +
                    "Console SSH login. Each change asks for your fingerprint, and the admin password you type " +
                    "is never saved.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onRefresh, enabled = !state.loading) { Text("Load users") }
            }
        } else {
            val q = state.filter.trim().lowercase()
            val shown = if (q.isEmpty()) users else users.filter {
                q in it.uid.lowercase() || q in "${it.first} ${it.last}".lowercase() || q in it.email.lowercase()
            }
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Text("${shown.size} of ${users.size} users", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown, key = { it.uid }) { u -> UserCard(u, enabled = !state.loading, onAction = { pending = it }) }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    pending?.let { action ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(action.label + "?") },
            text = {
                Text(when (action) {
                    is IpaAction.Disable -> "${action.uid} can no longer log in anywhere on the cluster. Running jobs keep running."
                    is IpaAction.Enable -> "${action.uid} can log in again."
                    is IpaAction.ResetPassword -> "Sets a new one-time password, shown once. ${action.uid} must change it at next login."
                    is IpaAction.ClearLockout -> "Clears failed-login lockout so ${action.uid} can try again."
                    is IpaAction.Create -> "Creates the account with a one-time password, shown once."
                })
            },
            confirmButton = { TextButton(onClick = { pending = null; onAction(action) }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }

    if (creating) CreateUserDialog(
        groups = state.groups,
        loadingGroups = state.loading,
        onDismiss = { creating = false },
        onCreate = { creating = false; onAction(it) },
    )

    if (editPrincipal) {
        var p by remember { mutableStateOf(state.principal) }
        AlertDialog(
            onDismissRequest = { editPrincipal = false },
            title = { Text("FreeIPA admin principal") },
            text = {
                OutlinedTextField(value = p, onValueChange = { p = it }, singleLine = true,
                    isError = !IpaScript.PRINCIPAL.matches(p.trim()), label = { Text("e.g. admin") })
            },
            confirmButton = {
                TextButton(enabled = IpaScript.PRINCIPAL.matches(p.trim()),
                    onClick = { editPrincipal = false; onPrincipal(p) }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editPrincipal = false }) { Text("Cancel") } },
        )
    }

    state.passwordNeededFor?.let { what ->
        var pw by remember(what) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onPassword(null) },
            title = { Text("Password for ${state.principal}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("For: $what. Kept in memory for 5 minutes, never saved.", fontSize = 12.sp)
                    OutlinedTextField(
                        value = pw, onValueChange = { pw = it }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text("Kerberos password") },
                    )
                }
            },
            confirmButton = { TextButton(enabled = pw.isNotEmpty(), onClick = { onPassword(pw) }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { onPassword(null) }) { Text("Cancel") } },
        )
    }

    state.issuedPassword?.let { (uid, pw) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("One-time password for $uid") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pw, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Give it to $uid privately. It is shown only now; they must change it at first login.",
                        fontSize = 12.sp, color = AegisAmber)
                }
            },
            confirmButton = { TextButton(onClick = onDismissIssued) { Text("Done") } },
        )
        // Deliberately not copied to the clipboard: other apps can read it.
    }
}

@Composable
private fun UserCard(u: IpaUser, enabled: Boolean, onAction: (IpaAction) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(u.uid, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.weight(1f))
                when {
                    u.disabled -> Text("DISABLED", color = AegisRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    u.failedLogins > 0 -> Text("${u.failedLogins} FAILED LOGINS", color = AegisAmber, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold)
                    else -> Text("ACTIVE", color = AegisGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            val name = "${u.first} ${u.last}".trim()
            if (name.isNotEmpty() || u.email.isNotEmpty()) {
                Text(listOf(name, u.email).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 13.sp)
            }
            if (u.groups.isNotEmpty()) {
                Text(u.groups.joinToString(", "), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            u.passwordExpires?.let {
                Text("Password expires $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row {
                if (u.disabled) TextButton(enabled = enabled, onClick = { onAction(IpaAction.Enable(u.uid)) }) { Text("Enable") }
                else TextButton(enabled = enabled, onClick = { onAction(IpaAction.Disable(u.uid)) }) { Text("Disable", color = AegisRed) }
                TextButton(enabled = enabled, onClick = { onAction(IpaAction.ResetPassword(u.uid)) }) { Text("Reset password") }
                if (u.failedLogins > 0) {
                    TextButton(enabled = enabled, onClick = { onAction(IpaAction.ClearLockout(u.uid)) }) { Text("Unlock") }
                }
            }
        }
    }
}

@Composable
private fun CreateUserDialog(
    groups: List<String>,
    loadingGroups: Boolean,
    onDismiss: () -> Unit,
    onCreate: (IpaAction.Create) -> Unit,
) {
    var uid by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }
    var last by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val action = IpaAction.Create(uid.trim(), first.trim(), last.trim(), email.trim(), group.trim())
    val errors = if (tried) IpaScript.validateCreate(action) else emptyMap()

    @Composable
    fun field(label: String, value: String, key: String, set: (String) -> Unit) = OutlinedTextField(
        value = value, onValueChange = set, singleLine = true, label = { Text(label) },
        isError = errors[key] != null, supportingText = errors[key]?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create user") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                field("Username", uid, "uid") { uid = it }
                field("First name", first, "first") { first = it }
                field("Last name", last, "last") { last = it }
                field("Email (optional)", email, "email") { email = it }
                GroupDropdown(groups, loadingGroups, group, errors["group"]) { group = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                tried = true
                if (IpaScript.validateCreate(action).isEmpty()) onCreate(action)
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Read-only field that opens a menu of the cluster's FreeIPA groups. */
@Composable
private fun GroupDropdown(
    groups: List<String>,
    loading: Boolean,
    selected: String,
    error: String?,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val hint = when {
        error != null -> error
        groups.isEmpty() && loading -> "Loading groups…"
        groups.isEmpty() -> "No groups found"
        else -> null
    }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected.ifEmpty { "(none)" },
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Add to group (optional)") },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null) },
            isError = error != null,
            supportingText = hint?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        // Covers the field so a tap opens the menu instead of the keyboard.
        Box(Modifier.matchParentSize().clickable(enabled = groups.isNotEmpty()) { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("(none)") }, onClick = { onSelect(""); expanded = false })
            groups.forEach { g ->
                DropdownMenuItem(
                    text = { Text(g, fontFamily = FontFamily.Monospace) },
                    onClick = { onSelect(g); expanded = false },
                )
            }
        }
    }
}
