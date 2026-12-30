package com.revela.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.revela.analysis.SiteStat
import com.revela.app.AppContainer
import com.revela.app.SitesState
import com.revela.capture.Permissions
import com.revela.capture.SiteService
import com.revela.core.model.Sites

@Composable
fun SitesScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by container.sites.collectAsStateWithLifecycle()
    var wanted by remember { mutableStateOf(container.settings.sitesEnabled) }
    var allowed by remember { mutableStateOf(Permissions.hasSiteAccess(context)) }
    var canTell by remember { mutableStateOf(SiteService.canTellPrivate(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = Permissions.hasSiteAccess(context)
        canTell = SiteService.canTellPrivate(context)
    }

    SitesContent(
        state = state,
        on = wanted && allowed,
        canTellPrivate = canTell,
        onTurnOn = {
            container.settings.sitesEnabled = true
            wanted = true
            if (!allowed) runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        },
        onOpenAppInfo = {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        },
        onTurnOff = {
            container.turnOffSites()
            wanted = false
        },
        onIgnore = container::ignoreSite,
        onStopIgnoring = container::stopIgnoringSite,
        onDeleteAll = container::deleteSites,
        onBack = onBack,
    )
}

@Composable
fun SitesContent(
    state: SitesState?,
    on: Boolean,
    onTurnOn: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onTurnOff: () -> Unit,
    onIgnore: (String) -> Unit,
    onStopIgnoring: (String) -> Unit,
    onDeleteAll: () -> Unit,
    onBack: () -> Unit,
    canTellPrivate: Boolean = true,
) {
    // Not saved: private names are hidden again as soon as the owner leaves.
    var showPrivate by remember { mutableStateOf(false) }
    var ignoring by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { showPrivate = false }
    if (showPrivate) KeepOutOfScreenshots()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { BackHeader("Websites", onBack) }
        if (!on) item { SetUp(onTurnOn, onOpenAppInfo) }
        if (state == null) return@LazyColumn

        if (on && !canTellPrivate) item {
            SectionCard("Every site counts as private for now") {
                Text(
                    "Your version of Chrome only shows in a notification that private tabs are open, and Revela can't see it. " +
                        "Allow notifications for Chrome in Android's settings, and Notifications for Revela under Settings, Choose signals. " +
                        "If both are on, close all incognito tabs, then open and close one, without swiping the notification away.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (state.open.isNotEmpty()) item {
            SectionCard("Last four weeks") { SiteList(state.open, state, showPrivate = false) { ignoring = it } }
        } else if (on) item {
            SectionCard {
                Text(
                    if (state.isEmpty) "Recording is on. Open a site in Chrome and it will show up here within a minute or two."
                    else "No sites in the last four weeks.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (state.hidden.isNotEmpty()) item {
            SectionCard("Private browsing") {
                Text(
                    "${formatDuration(state.hidden.sumOf { it.seconds }.toDouble())} in the last four weeks. On your map it only shows as \"Private browsing\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (showPrivate) SiteList(state.hidden, state, showPrivate = true) { ignoring = it }
                TextButton(onClick = { showPrivate = !showPrivate }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (showPrivate) "Hide sites" else "Show sites")
                }
            }
        }
        if (state.ignored.isNotEmpty()) item {
            SectionCard("Not recorded") {
                state.ignored.forEach { host ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(host, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onStopIgnoring(host) }) { Text("Record again") }
                    }
                }
            }
        }
        if (on || !state.isEmpty) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (on) OutlinedButton(onClick = onTurnOff, modifier = Modifier.fillMaxWidth()) { Text("Stop recording websites") }
                if (!state.isEmpty) OutlinedButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete all site history", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    ignoring?.let { host ->
        Confirm(
            title = "Stop recording $host?",
            text = "Its past visits, and any findings and experiments about it, are deleted. The time still counts as time in the browser.",
            confirm = "Stop recording",
            onDismiss = { ignoring = null },
        ) { onIgnore(host) }
    }
    if (deleting) {
        Confirm(
            title = "Delete all site history?",
            text = "Every site, and any findings and experiments about sites, are permanently deleted from this phone. Your app history stays.",
            confirm = "Delete",
            onDismiss = { deleting = false },
            onConfirm = onDeleteAll,
        )
    }
}

@Composable
private fun SetUp(onTurnOn: () -> Unit, onOpenAppInfo: () -> Unit) {
    SectionCard("See sites, not just \"Chrome\"") {
        @Composable
        fun line(text: String) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }
        line("Revela reads the name of the site from Chrome's address bar, private tabs included, and notes how long it stays open.")
        line("It never saves the full address, your searches, what is on the page or anything you type. Site names stay on this phone, encrypted, and the AI chat can't see them.")
        line("Android calls this permission Accessibility and warns that such an app can see your screen. Revela asks Android for browsers only, so it hears nothing from other apps. If you also use Blocked sites, it watches Android's settings too, so that blocking can't be switched off there.")
        line("1. Tap Turn on\n2. Open Downloaded apps (or Installed apps)\n3. Choose Revela websites and switch it on")
        Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth()) { Text("Turn on") }
        Spacer(Modifier.height(12.dp))
        Text(
            "If Android says \"Restricted setting\": open Revela's app info, tap the menu at the top right, choose Allow restricted settings, then try again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onOpenAppInfo, contentPadding = PaddingValues(0.dp)) { Text("Open app info") }
    }
}

@Composable
private fun SiteList(sites: List<SiteStat>, state: SitesState, showPrivate: Boolean, onIgnore: (String) -> Unit) {
    var opened by remember { mutableStateOf<String?>(null) }
    var all by remember { mutableStateOf(false) }
    Column {
        for (site in if (all) sites else sites.take(SHOWN)) {
            val host = Sites.host(site.key)
            Column(Modifier.fillMaxWidth().clickable { opened = if (opened == site.key) null else site.key }.padding(vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(site.key, host, { null })
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(host, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${count(site.visits, "visit")} on ${count(site.days, "day")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(formatDuration(site.seconds.toDouble()), style = MaterialTheme.typography.bodyMedium)
                }
                if (opened == site.key) Details(site, state, showPrivate) { onIgnore(host) }
            }
        }
        if (sites.size > SHOWN) TextButton(onClick = { all = !all }, contentPadding = PaddingValues(0.dp)) {
            Text(if (all) "Show fewer" else "Show all ${sites.size}")
        }
    }
}

@Composable
private fun Details(site: SiteStat, state: SitesState, showPrivate: Boolean, onIgnore: () -> Unit) {
    fun list(steps: List<Pair<String?, Int>>, nothing: String): String {
        val total = steps.sumOf { it.second }
        // Several private sites read the same, so they are counted together.
        return steps.groupBy({ it.first?.let { key -> state.name(key, showPrivate) } ?: nothing }, { it.second })
            .map { it.key to it.value.sum() }.sortedByDescending { it.second }.take(3)
            .joinToString("\n") { (name, n) -> "$name, ${n * 100 / total}%" }
    }
    Column(Modifier.padding(top = 12.dp)) {
        BarChart(
            labels = List(24) { if (it % 6 == 0) formatHour(it) else "" },
            values = site.hours.map { it.toDouble() },
            highlight = setOf(site.hours.indices.maxBy { site.hours[it] }),
            format = ::formatDuration,
            describe = { "${formatHour(it)} to ${formatHour(it + 1)}" },
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Side("Just before", list(site.before, "Picking up the phone"), Modifier.weight(1f))
            Side("Right after", list(site.after, "Phone put down"), Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Text("Last visit: ${formatDayTime(site.lastTs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onIgnore, contentPadding = PaddingValues(0.dp)) { Text("Don't record this site") }
    }
}

@Composable
private fun Side(title: String, text: String, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Confirm(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Private names appear neither in screenshots nor in the list of recent apps. */
@Composable
private fun KeepOutOfScreenshots() {
    val window = LocalContext.current.window()
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private tailrec fun Context.window(): Window? = when (this) {
    is ComponentActivity -> window
    is ContextWrapper -> baseContext.window()
    else -> null
}

private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

private const val SHOWN = 8
