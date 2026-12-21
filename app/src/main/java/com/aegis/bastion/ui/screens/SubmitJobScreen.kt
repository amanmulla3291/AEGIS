package com.aegis.bastion.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegis.bastion.console.JobForm
import com.aegis.bastion.console.JobScript
import com.aegis.bastion.console.SubmitUiState
import com.aegis.bastion.ui.theme.AegisGreen
import com.aegis.bastion.ui.theme.AegisRed

/** sbatch form; runs over SSH as the Console user, so the gateway never submits jobs. */
@Composable
fun SubmitJobScreen(
    state: SubmitUiState,
    onBack: () -> Unit,
    onChange: ((JobForm) -> JobForm) -> Unit,
    onSubmit: () -> Unit,
    onShowQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val f = state.form
    Column(modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Text("Submit job", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface)
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Runs sbatch over SSH as ${state.runAs}, with the phone key.", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field("Job name", f.name, state.errors["name"]) { v -> onChange { it.copy(name = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Partition", f.partition, state.errors["partition"], Modifier.weight(1f)) { v -> onChange { it.copy(partition = v) } }
                Field("Time limit", f.timeLimit, state.errors["timeLimit"], Modifier.weight(1f)) { v -> onChange { it.copy(timeLimit = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Nodes", f.nodes, state.errors["nodes"], Modifier.weight(1f), number = true) { v -> onChange { it.copy(nodes = v) } }
                Field("Tasks/node", f.tasksPerNode, state.errors["tasksPerNode"], Modifier.weight(1f), number = true) { v -> onChange { it.copy(tasksPerNode = v) } }
                Field("CPUs/task", f.cpusPerTask, state.errors["cpusPerTask"], Modifier.weight(1f), number = true) { v -> onChange { it.copy(cpusPerTask = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Memory (opt.)", f.memory, state.errors["memory"], Modifier.weight(1f)) { v -> onChange { it.copy(memory = v) } }
                Field("Work dir (opt.)", f.workDir, state.errors["workDir"], Modifier.weight(2f)) { v -> onChange { it.copy(workDir = v) } }
            }
            OutlinedTextField(
                value = f.script,
                onValueChange = { v -> onChange { it.copy(script = v) } },
                label = { Text("Commands") },
                isError = state.errors["script"] != null,
                supportingText = state.errors["script"]?.let { { Text(it) } },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
            )
            Text("Script preview", style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(JobScript.build(f), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (state.submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.result?.let {
                Text(it, color = if (state.resultOk) AegisGreen else AegisRed, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onSubmit, enabled = !state.submitting) { Text("Submit") }
                if (state.jobId != null) TextButton(onClick = onShowQueue) { Text("Show in queue") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    error: String?,
    modifier: Modifier = Modifier.fillMaxWidth(),
    number: Boolean = false,
    onValue: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it, fontSize = 11.sp) } },
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = modifier,
    )
}
