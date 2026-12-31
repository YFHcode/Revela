package com.revela.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.revela.app.AppContainer
import com.revela.capture.Autostart
import com.revela.capture.BlockAdmin
import com.revela.capture.Permissions
import com.revela.capture.SiteBlock
import com.revela.capture.SiteRepair
import com.revela.core.model.SiteRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the phone allows at the moment. */
data class BlockAccess(
    val canSeeSites: Boolean,
    val protectedFromRemoval: Boolean,
    val otherBrowsers: List<String>,
    /** Whether Revela may repair the blocking by itself. */
    val repairs: Boolean = false,
    val autostart: Autostart = Autostart.NOT_NEEDED,
) {
    enum class Autostart { NOT_NEEDED, ALLOWED, UNKNOWN, OFF }
}

@Composable
fun BlockScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    fun access() = BlockAccess(
        Permissions.hasSiteAccess(context), BlockAdmin.isOn(context),
        SiteBlock.otherBrowsers(context).map(container.appInfo::label).sorted(),
        SiteRepair.isAllowed(context),
        if (!Autostart.exists) BlockAccess.Autostart.NOT_NEEDED else when (Autostart.isAllowed(context)) {
            true -> BlockAccess.Autostart.ALLOWED
            false -> BlockAccess.Autostart.OFF
            null -> BlockAccess.Autostart.UNKNOWN
        },
    )
    var access by remember { mutableStateOf(access()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = access()
        container.blockAlarm.check()
    }
    LaunchedEffect(access.canSeeSites) {
        while (!access.canSeeSites) { // it may come back by itself
            delay(1_500)
            access = access()
        }
    }
    val askForProtection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { access = access() }

    fun openAppInfo() = context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))

    BlockContent(
        block = container.siteBlock,
        access = access,
        onAllow = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } },
        onOpenAppInfo = ::openAppInfo,
        onAutostart = {
            runCatching { context.startActivity(Autostart.settings) }.onFailure { openAppInfo() }
        },
        repairCommand = SiteRepair.command(context),
        onProtect = { runCatching { askForProtection.launch(BlockAdmin.ask(context)) } },
        onTurnedOff = {
            BlockAdmin.turnOff(context)
            container.blockAlarm.cancel()
            access = access.copy(protectedFromRemoval = false)
        },
        onBack = onBack,
    )
}

/** What a code is asked for. */
private sealed interface Task {
    data object Create : Task
    data object Change : Task
    data object TurnOn : Task
    data object TurnOff : Task
    data class Remove(val host: String) : Task
}

@Composable
fun BlockContent(
    block: SiteBlock,
    access: BlockAccess,
    onAllow: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onProtect: () -> Unit,
    onTurnedOff: () -> Unit,
    onBack: () -> Unit,
    onAutostart: () -> Unit = {},
    repairCommand: String = "",
) {
    val state by block.state.collectAsStateWithLifecycle()
    var task by remember { mutableStateOf<Task?>(null) }

    task?.let { t ->
        CodePage(
            task = t,
            submit = { code, new ->
                when (t) {
                    Task.Create -> {
                        block.createCode(new)
                        block.turnOn(new)
                    }
                    Task.Change -> block.changeCode(code, new)
                    Task.TurnOn -> block.turnOn(code)
                    Task.TurnOff -> block.turnOff(code).also { if (it == SiteBlock.Answer.Right) onTurnedOff() }
                    is Task.Remove -> block.removeSite(t.host, code)
                }
            },
            onClose = { task = null },
        )
        return
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        BackHeader("Blocked sites", onBack)

        if (!access.canSeeSites) SectionCard(if (state.on) "Blocking has stopped working" else "Let Revela see the browser") {
            Line(
                if (state.on) "Android has stopped the part of Revela that sees your browser, so nothing is blocked right now."
                else "Revela blocks a site by reading its name in Chrome's address bar and leaving the page. That works on Wi-Fi, mobile data and VPN alike, in incognito too.",
            )
            Line(if (state.on) "Tap Open, then Downloaded apps (or Installed apps), then Revela websites. Switch it on. If it already looks on, switch it off and on again."
                else "Tap Allow, open Downloaded apps (or Installed apps), choose Revela websites and switch it on.",)
            Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) { Text(if (state.on) "Open" else "Allow") }
            Spacer(Modifier.height(12.dp))
            Note("If Android says \"Restricted setting\": open Revela's app info, tap the menu at the top right, choose Allow restricted settings, then try again.")
            TextButton(onClick = onOpenAppInfo, contentPadding = PaddingValues(0.dp)) { Text("Open app info") }
        }

        if (access.canSeeSites || state.on) SectionCard(if (state.on) "Blocking is on" else "Blocking is off") {
            Line(
                if (state.on && !access.canSeeSites) "It starts working again as soon as the step above is done. Turning it off takes your code."
                else if (state.on) "Betting and porn sites close as soon as they open. Turning this off takes your code."
                else "Turn it on to close betting and porn sites as soon as they open.",
            )
            if (state.on) OutlinedButton(onClick = { task = Task.TurnOff }, modifier = Modifier.fillMaxWidth()) { Text("Turn off with code") }
            else Button(onClick = { task = if (state.hasCode) Task.TurnOn else Task.Create }, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.hasCode) "Turn on with code" else "Choose a code and turn on")
            }
            if (state.hasCode) TextButton(onClick = { task = if (state.on) Task.Change else Task.Create }, contentPadding = PaddingValues(0.dp)) {
                Text(if (state.on) "Change code" else "Choose a new code")
            }
        }

        if (state.on) SectionCard("Protect it from being removed") {
            if (access.protectedFromRemoval) Line("On. Revela can't be uninstalled, stopped or emptied until you turn blocking off with your code.")
            else {
                Line("Without this, uninstalling Revela would end the blocking. Android calls it a device admin app. Revela gets no other power over your phone.")
                Button(onClick = onProtect, modifier = Modifier.fillMaxWidth()) { Text("Protect") }
            }
        }

        if (state.on) SectionCard("Keep it running") {
            Line("Android can stop the blocking when Revela is updated or cleaned from memory.")
            when (access.autostart) {
                BlockAccess.Autostart.NOT_NEEDED -> Unit
                BlockAccess.Autostart.ALLOWED -> Line("Autostart is on, so your phone may start it again.")
                else -> {
                    Line("Allow Autostart for Revela, so your phone may start it again. In Revela's app info, set the battery saver to No restrictions too.")
                    Button(onClick = onAutostart, modifier = Modifier.fillMaxWidth()) { Text("Open Autostart") }
                    TextButton(onClick = onOpenAppInfo, contentPadding = PaddingValues(0.dp)) { Text("Open app info") }
                }
            }
            if (access.repairs) Line("Revela also repairs it by itself, within about 15 minutes or as soon as you open it.")
            else {
                Line("Revela can also repair it by itself. Android wants you to allow that once from a computer, with USB debugging on:")
                SelectionContainer { Text(repairCommand, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
        }

        SectionCard("What is blocked") {
            Line("About 1.3 million betting and porn sites, and new ones that carry a telling name. The list is stored in the app, so nothing you visit is sent anywhere.")
            if (access.otherBrowsers.isNotEmpty()) Line(
                "Other browsers can't be checked, so they close as well while blocking is on: ${access.otherBrowsers.joinToString()}.",
            )
            Note("Not covered: browsers built into other apps (such as Telegram or Instagram), betting apps, and adult posts on general sites such as Reddit or X. You can add those sites below.")
        }

        OwnSites(state, onAdd = block::addSite, onRemove = { task = Task.Remove(it) })
    }
}

@Composable
private fun OwnSites(state: SiteBlock.State, onAdd: (String) -> Unit, onRemove: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    val site = SiteRules.ownSite(input)
    SectionCard("Your own sites") {
        Line("Add any other site you want blocked. Removing one takes your code.")
        OutlinedTextField(
            value = input, onValueChange = { input = it }, label = { Text("Site, such as reddit.com") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = { site?.let(onAdd); input = "" }, enabled = site != null && state.hasCode, modifier = Modifier.fillMaxWidth()) { Text("Block this site") }
        if (!state.hasCode) {
            Spacer(Modifier.height(8.dp))
            Note("Choose a code first.")
        }
        state.own.sorted().forEach { host ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(host, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { onRemove(host) }) { Text("Remove") }
            }
        }
    }
}

@Composable
private fun CodePage(task: Task, submit: suspend (code: String, new: String) -> SiteBlock.Answer, onClose: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val asksOld = task != Task.Create
    val asksNew = task == Task.Create || task == Task.Change
    val ready = !busy && (!asksOld || SiteBlock.isCode(code)) && (!asksNew || SiteBlock.isCode(new))
    val first = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { first.requestFocus() }

    fun send() {
        if (!ready) return
        if (asksNew && new != again) {
            message = "The two codes are not the same."
            return
        }
        busy = true
        scope.launch {
            when (val answer = submit(code, new)) {
                SiteBlock.Answer.Right -> onClose()
                SiteBlock.Answer.Wrong -> message = "Wrong code."
                is SiteBlock.Answer.Wait -> message = "Too many wrong codes. Try again after ${formatDayTime(answer.until + 59_999)}."
            }
            busy = false
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        BackHeader(
            when (task) {
                Task.Create -> "Choose a code"
                Task.Change -> "Change code"
                Task.TurnOn -> "Turn blocking on"
                Task.TurnOff -> "Turn blocking off"
                is Task.Remove -> "Unblock ${task.host}"
            },
            onClose,
        )
        if (asksNew) Text(
            "Nobody can recover this code, not even Revela. Write it down away from your phone, or let someone you trust choose and keep it.",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (asksOld) CodeField(if (asksNew) "Current code" else "Code", code, if (asksNew) null else ::send, Modifier.focusRequester(first)) { code = it; message = null }
        if (asksNew) {
            CodeField("New code, 4 to 12 digits", new, null, if (asksOld) Modifier else Modifier.focusRequester(first)) { new = it; message = null }
            CodeField("The same code again", again, ::send) { again = it; message = null }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = ready,
            onClick = ::send,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (busy) "One moment…" else when (task) {
                    Task.Create, Task.TurnOn -> "Turn on"
                    Task.Change -> "Change"
                    Task.TurnOff -> "Turn off"
                    is Task.Remove -> "Unblock"
                },
            )
        }
    }
}

@Composable
private fun CodeField(
    label: String,
    value: String,
    /** Null if another field follows. */
    onDone: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value,
    onValueChange = { text -> onChange(text.filter { it in '0'..'9' }.take(12)) },
    label = { Text(label) },
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.NumberPassword,
        imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
    ),
    keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
    modifier = modifier.fillMaxWidth(),
)

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
