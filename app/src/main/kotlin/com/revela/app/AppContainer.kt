package com.revela.app

import android.content.Context
import android.content.Intent
import com.revela.analysis.CheckInAnswer
import com.revela.analysis.CheckInQuestion
import com.revela.analysis.HourRow
import com.revela.analysis.ExperimentEngine
import com.revela.analysis.InsightTypes
import com.revela.analysis.SessionRow
import com.revela.analysis.TestDesign
import com.revela.capture.AndroidUsageEventSource
import com.revela.capture.CalendarCollector
import com.revela.capture.CaptureGraph
import com.revela.capture.CaptureScheduler
import com.revela.capture.ContactResolver
import com.revela.capture.LocationCollector
import com.revela.capture.Permissions
import com.revela.capture.Phase2Graph
import com.revela.capture.Phase2Scheduler
import com.revela.capture.SiteBlock
import com.revela.capture.SiteService
import com.revela.capture.SiteTracker
import com.revela.capture.StepsCollector
import com.revela.capture.UsageStatsCollector
import com.revela.core.db.DatabaseFactory
import com.revela.core.db.DbKeyManager
import com.revela.core.db.HistoryImport
import com.revela.core.db.InsightEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.RoomEventLog
import com.revela.core.db.SiteEraser
import com.revela.core.db.Verdict
import com.revela.core.model.DayKeys
import com.revela.insights.AnalysisRunner
import com.revela.insights.Experiment
import com.revela.insights.ExperimentRunner
import com.revela.insights.InsightsGraph
import com.revela.insights.InsightsScheduler
import com.revela.insights.llm.LlmConfig
import com.revela.insights.llm.LlmGateway
import com.revela.insights.llm.QueryEngine
import com.revela.insights.toVisit
import com.revela.pipeline.PipelineGraph
import com.revela.pipeline.RollupRunner
import com.revela.pipeline.RollupScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import kotlin.system.exitProcess

/** Manual DI. Single-user app; a service locator is all we need. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppContainer(
    context: Context,
    openDatabase: (Context) -> RevelaDatabase = DatabaseFactory::create,
) {

    private val appContext = context.applicationContext

    /** Outlives screens, so leaving the app does not abandon a refresh halfway. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings: SettingsStore by lazy { SettingsStore(appContext) }

    val database: RevelaDatabase by lazy { openDatabase(appContext) }

    val appInfo: AppInfo by lazy { AppInfo(appContext) }

    private val eventLog by lazy { RoomEventLog(database) }

    val captureGraph: CaptureGraph by lazy {
        CaptureGraph(
            usageStatsCollector = UsageStatsCollector(
                source = AndroidUsageEventSource(appContext),
                eventLog = eventLog,
            ),
            afterCapture = {
                val testing = experiments.isRunning()
                if (settings.questionsEnabled || testing) pipelineGraph.rollupRunner.runOnce()
                if (testing) experiments.update(visible = false)
                checkIns.maybeAsk()
                blockAlarm.checkNow()
            },
        )
    }

    val checkIns: CheckIns by lazy {
        CheckIns(appContext, settings, { database }, { eventLog }, appInfo::label)
    }

    fun answer(question: CheckInQuestion, answer: CheckInAnswer?) {
        scope.launch { checkIns.answer(question, answer) }
    }

    val siteBlock: SiteBlock by lazy { SiteBlock.of(appContext) }

    val blockAlarm: BlockAlarm by lazy { BlockAlarm(appContext, siteBlock, scope) }

    val experimentText = ExperimentText { appInfo.label(it) }

    val experiments: Experiments by lazy {
        Experiments(appContext, settings, { experimentRunner }, experimentText)
    }

    private val experimentRunner by lazy { ExperimentRunner(database) }

    fun startExperiment(design: TestDesign) {
        scope.launch { experiments.start(design) }
    }

    fun goOnWithExperiment(id: Long) {
        scope.launch { experiments.goOn(id) }
    }

    fun stopExperiment(id: Long) {
        scope.launch { experiments.stop(id) }
    }

    val phase2Graph: Phase2Graph by lazy {
        Phase2Graph(
            isEnabled = { settings.captureEnabled },
            eventLog = eventLog,
            contactResolver = ContactResolver(database),
            locationCollector = LocationCollector(
                context = appContext,
                eventLog = eventLog,
                hasPermission = { Permissions.hasForegroundLocation(appContext) },
            ),
            calendarCollector = CalendarCollector(
                context = appContext,
                signals = { database.daySignalDao() },
                hasPermission = { Permissions.hasCalendar(appContext) },
            ),
            stepsCollector = StepsCollector(
                context = appContext,
                signals = { database.daySignalDao() },
                hasPermission = { Permissions.hasActivityRecognition(appContext) },
            ),
            siteTracker = SiteTracker({ database.siteDao() }) { settings.captureEnabled && settings.sitesEnabled },
            onSiteService = blockAlarm::onService,
        )
    }

    val pipelineGraph: PipelineGraph by lazy {
        PipelineGraph(rollupRunner = RollupRunner(database, appInfo::ignoredPackages))
    }

    val llmConfig: LlmConfig by lazy { LlmConfig(appContext) }

    val llmGateway: LlmGateway by lazy { LlmGateway(llmConfig, database) }

    val queryEngine: QueryEngine by lazy { QueryEngine(database, llmGateway, llmConfig, appInfo::label, appInfo::ignoredPackages) }

    val insightsGraph: InsightsGraph by lazy {
        InsightsGraph(analysisRunner = AnalysisRunner(db = database, appLabel = appInfo::label, canOpen = appInfo::canOpen))
    }

    // --- Screen state ------------------------------------------------------
    // Screens show what is stored right away; refresh() then updates the tables
    // and these flows follow.

    private val now = MutableStateFlow(System.currentTimeMillis())
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing

    private val hours: Flow<List<HourRow>> = now
        .map { LocalDate.parse(DayKeys.dayKey(it, ZoneId.systemDefault())).minusDays(HISTORY_DAYS).toString() }
        .flatMapLatest { database.usageHourlyDao().since(it) }
        .map { rows -> rows.map { HourRow(it.date, it.hour, it.appPkg, it.totalSeconds) } }

    val today: StateFlow<TodayState?> by lazy {
        combine(now, database.daySummaryDao().recent(8), hours) { now, summaries, hours ->
            TodayState.build(summaries, hours, now, ZoneId.systemDefault(), appInfo::label)
        }.shared()
    }

    val rhythm: StateFlow<RhythmState?> by lazy {
        combine(now, hours) { now, hours ->
            RhythmState.build(hours, DayKeys.dayKey(now, ZoneId.systemDefault()), appInfo::label)
        }.shared()
    }

    val insights: StateFlow<List<InsightEntity>?> by lazy { database.insightDao().feed().shared() }

    /** Marked wrong by the owner; shown only to allow undoing it. */
    val markedWrong: StateFlow<List<InsightEntity>?> by lazy { database.insightDao().markedWrong().shared() }

    val map: StateFlow<MapState?> by lazy {
        combine(database.insightDao().feed(), database.insightDao().markedWrong(), database.experimentDao().all()) { feed, wrong, tests ->
            MapState.build(feed, wrong, appInfo::label, tests.map(Experiment::of))
        }.shared()
    }

    val experimentsState: StateFlow<ExperimentsState?> by lazy {
        combine(
            database.experimentDao().all(), map.filterNotNull(), experiments.progress,
            database.daySummaryDao().recent(ExperimentEngine.MIN_HISTORY_DAYS + 1), database.siteDao().firstTs(),
        ) { rows, map, progress, days, sitesFrom ->
            val siteDays = sitesFrom?.let { (System.currentTimeMillis() - it) / DAY_MS } ?: 0
            ExperimentsState(
                progress = progress,
                ideas = Ideas.from(map, rows.map(Experiment::of), sitesKnown = siteDays > ExperimentEngine.MIN_HISTORY_DAYS),
                finished = map.tests.reversed(),
                daysToGo = (ExperimentEngine.MIN_HISTORY_DAYS + 1 - days.size).coerceAtLeast(0),
            )
        }.shared()
    }

    val sites: StateFlow<SitesState?> by lazy {
        combine(now, database.siteDao().changes(), database.siteDao().ignored(), database.daySummaryDao().recent(1)) { now, _, ignored, _ ->
            val zone = ZoneId.systemDefault()
            val from = LocalDate.parse(DayKeys.dayKey(now, zone)).minusDays(HISTORY_DAYS)
            SitesState.build(
                sessions = database.sessionDao().since(from.toString()).map { SessionRow(it.appPkg, it.startTs, it.endTs) },
                visits = database.siteDao().since(from.atStartOfDay(zone).toInstant().toEpochMilli()).map { it.toVisit() },
                ignored = ignored, now = now, zone = zone, label = appInfo::label,
            )
        }.shared()
    }

    fun turnOffSites() {
        settings.sitesEnabled = false
        SiteService.turnOff()
    }

    fun deleteSites() = changeSites { SiteEraser(database).eraseAll() }

    fun ignoreSite(host: String) = changeSites { SiteEraser(database).ignore(host) }

    fun stopIgnoringSite(host: String) = changeSites { database.siteDao().stopIgnoring(host) }

    private fun changeSites(change: suspend () -> Unit) {
        scope.launch {
            change()
            phase2Graph.siteTracker.reset()
            experiments.update(visible = true)
            insightsGraph.analysisRunner.runOnce()
        }
    }

    /** Records the owner's verdict, then lets the map take it into account. */
    fun judge(finding: InsightEntity, verdict: Verdict?) {
        scope.launch {
            database.insightDao().judge(finding.id, verdict)
            if (finding.type in InsightTypes.MAP) insightsGraph.analysisRunner.runOnce()
        }
    }

    private fun <T> Flow<T>.shared(): StateFlow<T?> =
        conflate().stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** Bring everything up to date; called whenever the app comes to the foreground. */
    fun refresh() {
        if (!_refreshing.compareAndSet(expect = false, update = true)) return
        now.value = System.currentTimeMillis()
        checkIns.refresh()
        blockAlarm.check()
        scope.launch {
            try {
                experiments.load()
                if (settings.captureEnabled && Permissions.hasUsageAccess(appContext)) {
                    captureGraph.usageStatsCollector.collectOnce()
                }
                pipelineGraph.rollupRunner.runOnce()
                experiments.update(visible = true)
                insightsGraph.analysisRunner.runIfStale()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Stored data stays on screen; the periodic workers retry.
                android.util.Log.w("Revela", "Refresh failed", t)
            } finally {
                _refreshing.value = false
            }
        }
    }

    /** Full removal of one contact/place (D6): events, rollups, insights, entity. */
    suspend fun deleteEntity(id: Long) {
        com.revela.core.db.EntityEraser(database).erase(id)
    }

    /** Replaces everything with a restored history, then restarts into onboarding for permissions. */
    fun restoreAndRestart(history: HistoryImport.Ready) {
        stopEverything()
        history.install()
        settings.observationStart = history.observationStart
        restart()
    }

    /** The code first: otherwise this would be the way around it. */
    val canWipe: Boolean get() = !siteBlock.state.value.on

    /**
     * Full wipe (D6): stop all work, delete the encrypted database and its
     * key, clear preferences, then restart the process into a fresh install
     * state. Destructive by design — always behind a confirmation dialog.
     */
    fun fullWipeAndRestart() {
        if (!canWipe) return
        siteBlock.wipe()
        stopEverything()
        appContext.deleteDatabase("revela.db")
        DbKeyManager(appContext).destroy()
        settings.wipe()
        SiteService.turnOff()
        restart()
    }

    private fun stopEverything() {
        scope.cancel()
        CaptureScheduler.cancel(appContext)
        Phase2Scheduler.cancel(appContext)
        RollupScheduler.cancel(appContext)
        InsightsScheduler.cancel(appContext)
        runCatching { database.close() }
    }

    private fun restart(): Nothing {
        val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        appContext.startActivity(intent)
        exitProcess(0)
    }

    private companion object {
        const val HISTORY_DAYS = 28L
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
