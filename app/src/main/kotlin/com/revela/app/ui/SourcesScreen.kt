package com.revela.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.revela.app.AppContainer
import com.revela.app.CheckIns
import com.revela.capture.Permissions
import com.revela.capture.Phase2Scheduler
import com.revela.capture.StepsCollector

/**
 * What Revela may look at besides app use. Each is optional; the app works
 * with any subset. Message bodies are never read (D7), and none of this
 * reaches the AI chat (§3.3).
 */
@Composable
fun SourcesScreen(container: AppContainer, onBack: () -> Unit, onOpenSites: () -> Unit) {
    val context = LocalContext.current

    var notif by remember { mutableStateOf(Permissions.hasNotificationAccess(context)) }
    var location by remember { mutableStateOf(Permissions.hasForegroundLocation(context)) }
    var background by remember { mutableStateOf(Permissions.hasBackgroundLocation(context)) }
    var calendar by remember { mutableStateOf(Permissions.hasCalendar(context)) }
    var steps by remember { mutableStateOf(Permissions.hasActivityRecognition(context)) }
    val stepsSupported = remember { StepsCollector.isSupported(context) }
    var sites by remember { mutableStateOf(container.settings.sitesEnabled && Permissions.hasSiteAccess(context)) }
    var questions by remember { mutableStateOf(container.settings.questionsEnabled) }
    var askedToNotify by rememberSaveable { mutableStateOf(false) }
    var canNotify by remember { mutableStateOf(CheckIns.canNotify(context)) }

    fun refresh() {
        notif = Permissions.hasNotificationAccess(context)
        location = Permissions.hasForegroundLocation(context)
        background = Permissions.hasBackgroundLocation(context)
        calendar = Permissions.hasCalendar(context)
        steps = Permissions.hasActivityRecognition(context)
        canNotify = CheckIns.canNotify(context)
        sites = container.settings.sitesEnabled && Permissions.hasSiteAccess(context)
        if (Permissions.hasAnySampled(context) && container.settings.captureEnabled) Phase2Scheduler.ensureScheduled(context)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refresh() }
    val backgroundLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { refresh() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { refresh() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BackHeader("Signals", onBack)
        Text(
            "These show what surrounds your phone use: what sets it off and what it changes. " +
                "Each one is optional and works on its own. Solid findings take about three to four weeks.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SourceCard(
            title = "Notifications",
            granted = notif,
            description = "Which app and who sent it, when it arrived, and whether you opened it or swiped it away. " +
                "Shows what pulls you in, who does, and who you hear from more or less. Messages are never read.",
            actionLabel = "Open notification access",
            onAction = {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
        )

        SourceCard(
            title = "Location",
            granted = location,
            description = "Finds the places you spend time at, and how home, work and arriving somewhere change " +
                "your loops. Your location never leaves this phone.",
            actionLabel = "Allow location",
            onAction = {
                locationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ),
                )
            },
        )
        if (location && !background && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            SourceCard(
                title = "Location in background",
                granted = false,
                description = "Needed to capture places while the app is closed. " +
                    "Choose \"Allow all the time\".",
                actionLabel = "Allow all the time",
                onAction = { backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
            )
        }

        SourceCard(
            title = "Calendar",
            granted = calendar,
            description = "How many hours of each day are planned, to compare full days with quiet ones. " +
                "Titles and people in your calendar are never read.",
            actionLabel = "Allow calendar",
            onAction = { permissionLauncher.launch(Manifest.permission.READ_CALENDAR) },
        )

        if (stepsSupported) {
            SourceCard(
                title = "Steps",
                granted = steps,
                description = "Steps per day, to compare days when you move with days when you don't. " +
                    "Counted on this phone, without an account.",
                actionLabel = "Allow steps",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) permissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                },
            )
        }

        SourceCard(
            title = "Websites",
            granted = sites,
            description = "Which sites you open in Chrome, private tabs included, and for how long, so that your map shows " +
                "sites instead of \"Chrome\". Only site names, kept on this phone and never sent to the AI chat.",
            actionLabel = "See how it works",
            onAction = onOpenSites,
            openLabel = "Open websites",
        )

        Card(Modifier.padding(bottom = 24.dp)) {
            Column(Modifier.padding(16.dp)) {
                SettingSwitch(
                    title = "Quick questions",
                    description = "One tap each, at most five a day: why you picked up the phone, how a long session " +
                        "left you, and your energy in the morning. Ignore any you like.",
                    checked = questions,
                    onCheckedChange = {
                        questions = it
                        container.settings.questionsEnabled = it
                        container.checkIns.refresh()
                    },
                )
                if (questions && !canNotify) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Without notifications you only see a question if you open Revela at the right moment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedToNotify) {
                                askedToNotify = true
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Allow Revela's notifications") }
                }
            }
        }
    }
}

@Composable
private fun SourceCard(
    title: String,
    granted: Boolean,
    description: String,
    actionLabel: String,
    onAction: () -> Unit,
    /** Where to go once it is on. */
    openLabel: String? = null,
) {
    Card {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Text(
                    if (granted) "✓ on" else "off",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!granted) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                    Text(actionLabel)
                }
            } else openLabel?.let {
                TextButton(onClick = onAction, contentPadding = PaddingValues(0.dp)) { Text(it) }
            }
        }
    }
}
