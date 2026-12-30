package com.revela.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.revela.analysis.InsightTypes
import com.revela.app.AppContainer
import com.revela.app.CheckIns
import com.revela.app.Experiments
import com.revela.app.Manual
import com.revela.app.R
import kotlinx.coroutines.launch

/** [back] is where the system back button leads; null leaves the app. */
enum class Screen(val back: Screen?, val tab: String? = null, val icon: Int = 0) {
    Onboarding(null),
    Map(null, "Map", R.drawable.ic_map),
    Loop(Map),
    Manual(Map),
    Experiments(Map),
    Result(Experiments),
    Today(Map, "Today", R.drawable.ic_today),
    Sites(Today),
    Insights(Map, "Insights", R.drawable.ic_insights),
    Rhythm(Map, "Rhythm", R.drawable.ic_rhythm),
    Ask(Map, "Ask", R.drawable.ic_ask),
    Settings(Map),
    Block(Settings),
    Sources(Settings),
    ManageData(Settings),
    Audit(Settings),
    RawLog(Settings),
}

@Composable
fun RevelaRoot(container: AppContainer) {
    var screen by rememberSaveable {
        mutableStateOf(if (container.settings.onboardingComplete) Screen.Map else Screen.Onboarding)
    }
    var loopId by rememberSaveable { mutableLongStateOf(0L) }
    var testId by rememberSaveable { mutableLongStateOf(0L) }
    var sitesFrom by rememberSaveable { mutableStateOf(Screen.Today) }
    val context = LocalContext.current
    val openNotifications = { pkg: String -> Experiments.openNotificationSettings(context, pkg) }
    val saved = rememberSaveableStateHolder() // keeps each tab's scroll position
    val scope = rememberCoroutineScope()
    val chat = remember { ChatSession(container.queryEngine, scope) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (screen != Screen.Onboarding) container.refresh()
    }
    val goBack = { screen = if (screen == Screen.Sites) sitesFrom else screen.back ?: Screen.Map }
    BackHandler(enabled = screen.back != null, onBack = goBack)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { if (screen.tab != null) TabBar(screen) { screen = it } },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            saved.SaveableStateProvider(screen) {
                when (screen) {
                    Screen.Onboarding -> OnboardingScreen(container) {
                        screen = Screen.Map
                        container.refresh()
                    }
                    Screen.Map -> {
                        val map by container.map.collectAsStateWithLifecycle()
                        val refreshing by container.refreshing.collectAsStateWithLifecycle()
                        val tests by container.experimentsState.collectAsStateWithLifecycle()
                        val question by container.checkIns.pending.collectAsStateWithLifecycle()
                        MapScreen(
                            state = map,
                            refreshing = refreshing,
                            icon = container.appInfo::icon,
                            onOpenLoop = { loopId = it.id; screen = Screen.Loop },
                            onOpenSettings = { screen = Screen.Settings },
                            onVerdict = container::judge,
                            plan = tests?.progress?.let { p ->
                                { PlanCard(p, container.experimentText, { screen = Screen.Experiments }, openNotifications) }
                            },
                            text = container.experimentText,
                            ideas = tests?.takeIf { it.daysToGo == 0 }?.ideas?.size ?: 0,
                            onOpenManual = { screen = Screen.Manual },
                            onOpenExperiments = { screen = Screen.Experiments },
                            question = question?.let { q ->
                                {
                                    QuestionCard(
                                        text = container.checkIns.text(q),
                                        answers = q.kind.answers.map { a -> CheckIns.label(a) to { container.answer(q, a) } },
                                        onSkip = { container.answer(q, null) },
                                    )
                                }
                            },
                        )
                    }
                    Screen.Loop -> {
                        val map by container.map.collectAsStateWithLifecycle()
                        val tests by container.experimentsState.collectAsStateWithLifecycle()
                        LoopScreen(
                            map?.loop(loopId), map, container.appInfo::icon, goBack, container::judge,
                            container.experimentText, tests?.ideas.orEmpty(), { screen = Screen.Experiments },
                        )
                    }
                    Screen.Manual -> {
                        val map by container.map.collectAsStateWithLifecycle()
                        val manual = remember(map) { map?.let { Manual.build(it, container.experimentText) } }
                        ManualScreen(manual, goBack) { screen = Screen.Experiments }
                    }
                    Screen.Experiments -> {
                        val tests by container.experimentsState.collectAsStateWithLifecycle()
                        ExperimentsScreen(
                            state = tests,
                            text = container.experimentText,
                            onBack = goBack,
                            onStart = container::startExperiment,
                            onStop = container::stopExperiment,
                            onOpenResult = { testId = it.id; screen = Screen.Result },
                            onOpenNotifications = openNotifications,
                        )
                    }
                    Screen.Result -> {
                        val tests by container.experimentsState.collectAsStateWithLifecycle()
                        ResultScreen(
                            test = tests?.finished?.firstOrNull { it.id == testId },
                            text = container.experimentText,
                            onBack = goBack,
                            onGoOn = { id: Long -> container.goOnWithExperiment(id); screen = Screen.Experiments }.takeIf { tests?.progress == null },
                            onOpenNotifications = openNotifications,
                        )
                    }
                    Screen.Today -> {
                        val today by container.today.collectAsStateWithLifecycle()
                        val insights by container.insights.collectAsStateWithLifecycle()
                        val refreshing by container.refreshing.collectAsStateWithLifecycle()
                        val sites by container.sites.collectAsStateWithLifecycle()
                        TodayScreen(
                            state = today,
                            topInsight = insights?.let(::topInsight),
                            refreshing = refreshing,
                            paused = !container.settings.captureEnabled,
                            icon = container.appInfo::icon,
                            onOpenSettings = { screen = Screen.Settings },
                            onOpenInsights = { screen = Screen.Insights },
                            sites = sites?.today.orEmpty().takeIf { sites?.isEmpty == false },
                            onOpenSites = { sitesFrom = Screen.Today; screen = Screen.Sites },
                        )
                    }
                    Screen.Insights -> {
                        val insights by container.insights.collectAsStateWithLifecycle()
                        val wrong by container.markedWrong.collectAsStateWithLifecycle()
                        val dao = container.database.insightDao()
                        InsightsScreen(
                            insights = insights,
                            onDismiss = { scope.launch { dao.dismiss(it.id) } },
                            onTogglePin = { scope.launch { dao.setPinned(it.id, !it.pinned) } },
                            onVerdict = container::judge,
                            wrong = wrong.orEmpty().filter { it.type !in InsightTypes.MAP },
                        )
                    }
                    Screen.Rhythm -> {
                        val rhythm by container.rhythm.collectAsStateWithLifecycle()
                        RhythmScreen(rhythm, container.appInfo::icon)
                    }
                    Screen.Ask -> ChatScreen(chat, container.llmConfig.active) { screen = Screen.Settings }
                    Screen.Settings -> SettingsScreen(
                        container = container,
                        onBack = goBack,
                        onOpen = { screen = it },
                    )
                    Screen.Sites -> SitesScreen(container, goBack)
                    Screen.Block -> BlockScreen(container, goBack)
                    Screen.Sources -> SourcesScreen(container, goBack) { sitesFrom = Screen.Sources; screen = Screen.Sites }
                    Screen.ManageData -> ManageDataScreen(container, goBack)
                    Screen.Audit -> AuditScreen(container, goBack)
                    Screen.RawLog -> DebugLogScreen(container, goBack)
                }
            }
        }
    }
}

@Composable
fun TabBar(current: Screen, onSelect: (Screen) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Screen.entries.forEach { target ->
            val title = target.tab ?: return@forEach
            NavigationBarItem(
                selected = target == current,
                onClick = { onSelect(target) },
                icon = { Icon(painterResource(target.icon), contentDescription = null) },
                label = { Text(title) },
            )
        }
    }
}
