package com.aegis.bastion.ui.screens

import com.aegis.bastion.ui.theme.ThemeMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.BuildConfig
import com.aegis.bastion.R
import com.aegis.bastion.data.ConnectionSettings
import com.aegis.bastion.data.PollInterval
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: ConnectionSettings?,
    onSave: (String, String, PollInterval) -> Unit,
    onIntervalChange: (PollInterval) -> Unit,
    onTest: (String, String, (String, Boolean) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    themeMode: ThemeMode = ThemeMode.DARK,
    onThemeMode: (ThemeMode) -> Unit = {},
) {
    var baseUrl by remember(settings?.baseUrl) { mutableStateOf(settings?.baseUrl.orEmpty()) }
    var token by remember(settings?.token) { mutableStateOf(settings?.token.orEmpty()) }
    var interval by remember(settings?.pollInterval) {
        mutableStateOf(settings?.pollInterval ?: PollInterval.THREE)
    }
    var tokenVisible by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    // Settings arriving from DataStore after first composition.
    LaunchedEffect(settings) {
        if (settings != null && baseUrl.isBlank()) baseUrl = settings.baseUrl
    }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(
                Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_aegis_mark),
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.Unspecified,
                    modifier = Modifier.size(40.dp),
                )
                Column {
                    Text(
                        stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "${stringResource(R.string.app_subtitle)} · v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it; testResult = null },
            label = { Text(stringResource(R.string.base_url_label)) },
            placeholder = { Text("http://100.64.0.1:8000/") },
            supportingText = {
                Text("Tailscale IP or MagicDNS name. A trailing slash is added for you.")
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = token,
            onValueChange = { token = it; testResult = null },
            label = { Text(stringResource(R.string.token_label)) },
            singleLine = true,
            visualTransformation = if (tokenVisible) VisualTransformation.None
                else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            trailingIcon = {
                IconButton(onClick = { tokenVisible = !tokenVisible }) {
                    Icon(
                        imageVector = if (tokenVisible) Icons.Outlined.VisibilityOff
                            else Icons.Outlined.Visibility,
                        contentDescription = if (tokenVisible) "Hide token" else "Show token",
                    )
                }
            },
            supportingText = { Text("Stored encrypted (Tink AES-256-GCM, Keystore-wrapped).") },
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            stringResource(R.string.poll_interval_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PollInterval.entries.forEach { option ->
                FilterChip(
                    selected = interval == option,
                    onClick = { interval = option; onIntervalChange(option) },
                    label = { Text(option.label) },
                )
            }
        }

        Spacer(Modifier.height(2.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                enabled = !testing && baseUrl.isNotBlank(),
                onClick = {
                    testing = true
                    testResult = null
                    onTest(baseUrl, token) { message, ok ->
                        testing = false
                        testResult = message to ok
                    }
                },
            ) { Text(if (testing) "Testing…" else stringResource(R.string.test_connection)) }

            Button(
                enabled = baseUrl.isNotBlank(),
                onClick = { onSave(baseUrl, token, interval) },
            ) { Text("Save") }
        }

        testResult?.let { (message, ok) ->
            Text(
                text = message,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = if (ok) AegisGreen else AegisRed,
            )
        }

        Text(
            "Theme",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onThemeMode(mode) },
                    label = { Text(mode.label) },
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "Cleartext HTTP is permitted only for 100.64.0.0/10 and *.ts.net. " +
                "Anything else must be HTTPS - run `tailscale cert` on mgmt01 to get there.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
