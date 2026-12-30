package com.revela.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.revela.app.AppContainer
import com.revela.capture.CaptureScheduler
import com.revela.capture.Permissions
import com.revela.capture.Phase2Scheduler
import com.revela.insights.InsightsScheduler
import com.revela.pipeline.RollupScheduler
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) {
    val context = LocalContext.current
    val settings = container.settings
    var captureEnabled by remember { mutableStateOf(settings.captureEnabled) }
    var showWipeDialog by remember { mutableStateOf(false) }
    var llmEnabled by remember { mutableStateOf(container.llmConfig.enabled) }
    var hasKey by remember { mutableStateOf(!container.llmConfig.apiKey.isNullOrBlank()) }
    var keyInput by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var currentModel by remember { mutableStateOf(container.llmConfig.model) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val block by container.siteBlock.state.collectAsStateWithLifecycle()

    fun testKeyAndLoadModels() {
        testing = true
        testResult = null
        scope.launch {
            val found = container.llmGateway.listModels()
            testResult = if (found != null) {
                models = found
                "Key works. ${found.size} usable models available."
            } else {
                "Couldn't verify the key. Check it (and your connection) and try again."
            }
            testing = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BackHeader("Settings", onBack)

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingSwitch(
                    title = "Observation",
                    description = "${settings.observedDays()} days so far. Nothing is recorded while paused.",
                    checked = captureEnabled,
                    onCheckedChange = { enabled ->
                        captureEnabled = enabled
                        settings.captureEnabled = enabled
                        if (enabled) {
                            CaptureScheduler.ensureScheduled(context)
                            RollupScheduler.ensureScheduled(context)
                            InsightsScheduler.ensureScheduled(context)
                            if (Permissions.hasAnySampled(context)) Phase2Scheduler.ensureScheduled(context)
                        } else {
                            CaptureScheduler.cancel(context)
                            RollupScheduler.cancel(context)
                            InsightsScheduler.cancel(context)
                            Phase2Scheduler.cancel(context)
                        }
                    },
                )
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Signals", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Notifications, places, calendar, steps and quick questions show what sets your " +
                        "phone use off and what it changes. All optional.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { onOpen(Screen.Sources) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Choose signals")
                }
                OutlinedButton(onClick = { onOpen(Screen.ManageData) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Places & contacts")
                }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked sites", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (block.on) "On. Betting and porn sites are blocked, and turning this off takes your code."
                    else "Block betting and porn sites on Wi-Fi, mobile data and VPN, locked with a code.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { onOpen(Screen.Block) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (block.on) "Open" else "Set up")
                }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("AI chat", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Optional. With your own OpenAI key you can ask questions about " +
                        "your data. Your questions, app names and summary numbers are sent; raw " +
                        "events, contacts and places are not. Everything else in Revela " +
                        "works on this phone alone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (hasKey) {
                    SettingSwitch(
                        title = "Use AI chat",
                        description = "Off stops all network use.",
                        checked = llmEnabled,
                        onCheckedChange = {
                            llmEnabled = it
                            container.llmConfig.enabled = it
                        },
                    )
                    Button(
                        onClick = ::testKeyAndLoadModels,
                        enabled = !testing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (testing) "Testing…" else "Test key & load models")
                    }
                    testResult?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        OutlinedButton(
                            onClick = {
                                if (models.isEmpty()) testKeyAndLoadModels()
                                modelMenuOpen = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Model: $currentModel")
                        }
                        DropdownMenu(
                            expanded = modelMenuOpen && models.isNotEmpty(),
                            onDismissRequest = { modelMenuOpen = false },
                        ) {
                            models.forEach { model ->
                                DropdownMenuItem(
                                    text = { Text(model) },
                                    onClick = {
                                        currentModel = model
                                        container.llmConfig.model = model
                                        modelMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            container.llmConfig.apiKey = null
                            hasKey = false
                            models = emptyList()
                            testResult = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Remove API key")
                    }
                } else {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("OpenAI API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            container.llmConfig.apiKey = keyInput.trim()
                            keyInput = ""
                            hasKey = true
                            testKeyAndLoadModels()
                        },
                        enabled = keyInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Save key")
                    }
                }
                TextButton(onClick = { onOpen(Screen.Audit) }) {
                    Text("What left the device")
                }
            }
        }

        OutlinedButton(onClick = { onOpen(Screen.RawLog) }, modifier = Modifier.fillMaxWidth()) {
            Text("Raw event log")
        }

        Card(Modifier.padding(bottom = 24.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text("Delete everything", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Erases the entire event history, all derived data, and the " +
                        "encryption key, then restarts the app as a fresh install. " +
                        "This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                if (block.on) {
                    Text(
                        "Turn off blocked sites with your code first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedButton(
                    onClick = { showWipeDialog = true },
                    enabled = !block.on,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Wipe all data", color = if (block.on) Color.Unspecified else MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showWipeDialog) {
        AlertDialog(
            onDismissRequest = { showWipeDialog = false },
            title = { Text("Wipe all data?") },
            text = {
                Text(
                    "Every observed event and everything derived from it will be " +
                        "permanently deleted from this device.",
                )
            },
            confirmButton = {
                Button(onClick = { container.fullWipeAndRestart() }) {
                    Text("Delete everything")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun SettingSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
