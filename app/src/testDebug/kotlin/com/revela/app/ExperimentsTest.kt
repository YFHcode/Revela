package com.revela.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import com.revela.analysis.TestAction
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestRound
import com.revela.analysis.TestVerdict
import com.revela.app.ui.ExperimentsScreen
import com.revela.app.ui.LoopScreen
import com.revela.app.ui.ManualScreen
import com.revela.app.ui.MapScreen
import com.revela.app.ui.PlanCard
import com.revela.app.ui.ResultScreen
import com.revela.app.ui.theme.RevelaTheme
import com.revela.core.db.ExperimentState
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.AppPackages
import com.revela.insights.AnalysisRunner
import com.revela.insights.Experiment
import com.revela.insights.ExperimentRunner
import com.revela.pipeline.RollupRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h2300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExperimentsTest {

    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, RevelaDatabase::class.java).allowMainThreadQueries().build()
    private val label = AppPackages::fallbackName
    private val text = ExperimentText(label)
    private fun ts(at: String) = LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli()

    private val youtube = "com.google.android.youtube"
    private val evening = TestDesign(TestAction.EVENING, youtube, TestOutcome.PHONE_DOWN, fromMinute = 21 * 60)
    private val mute = TestDesign(TestAction.MUTE, "com.whatsapp", TestOutcome.PICKUPS)
    private val closed = TestDesign(TestAction.CLOSED, youtube, TestOutcome.PHONE_TIME)

    @After
    fun close() = db.close()

    private fun experiments() = runBlocking { db.experimentDao().all().first().map(Experiment::of) }

    @Test
    fun `from first idea to manual`() = runBlocking {
        // Two rounds of an evening without video, then a round of muted messages, and one that is on its way.
        val starts = listOf("2026-10-05", "2026-10-20", "2026-11-10", "2026-12-21").map(LocalDate::parse)
        val plans = starts.mapIndexed { i, start -> TestRound.random(start, Random(i)) }
        val phone = SimulatedPhone(zone, LocalDateTime.parse("2026-12-30T17:30"), days = 148) { day ->
            setOfNotNull(
                TestAction.EVENING.takeIf { plans[0].isTestDay(day) == true || plans[1].isTestDay(day) == true },
                TestAction.MUTE.takeIf { plans[2].isTestDay(day) == true },
            )
        }
        phone.fill(db)
        val nowTs = ts("2026-12-30T17:30")
        RollupRunner(db, { AppPackages.SYSTEM_UI }, { nowTs }, { zone }).runOnce()
        fun runner(seed: Int) = ExperimentRunner(db, Random(seed)) { zone }

        runner(0).start(evening, ts("2026-10-04T12:00"))
        runner(9).start(mute, ts("2026-10-04T12:01"))
        assertEquals("one at a time", 1, experiments().size)
        assertNull("the last night is not over", runner(0).finishIfDue(ts("2026-10-19T12:00")))
        var first = runner(0).finishIfDue(ts("2026-10-20T03:00")) ?: runner(0).finishIfDue(ts("2026-10-20T12:00"))!!
        if (first.canGoOn) {
            runner(1).goOn(first.id, ts("2026-10-19T12:00"))
            assertEquals(2, experiments().single().rounds.size)
            first = runner(1).finishIfDue(ts("2026-11-04T12:00"))!!
        }
        assertEquals(TestVerdict.CAUSE, first.result!!.verdict)
        assertTrue("${first.result!!.effect}", first.result!!.effect < -15)
        assertEquals(first.result!!.testDays, first.result!!.followedDays)

        runner(2).start(mute, ts("2026-11-09T12:00"))
        val second = runner(2).finishIfDue(ts("2026-11-24T12:00"))!!
        assertTrue("${second.result}", second.result!!.verdict != TestVerdict.CAUSE)
        assertEquals("messages were off on every test day", second.result!!.testDays, second.result!!.followedDays)

        runner(3).start(closed, ts("2026-12-20T12:00"))
        val progress = runner(3).progress(nowTs)!!
        assertEquals(10, progress.days.size)
        assertEquals(LocalDate.parse("2026-12-30"), progress.days.last().date)

        AnalysisRunner(db, label) { zone }.runOnce(nowTs)
        val feed = db.insightDao().feed().first()
        val map = MapState.build(feed, emptyList(), label, experiments())
        val untested = MapState.build(feed, emptyList(), label)
        val ideas = Ideas.from(untested, emptyList())
        File("build/screens").mkdirs()
        File("build/screens/experiments.txt").writeText(
            ideas.joinToString("\n") { "${text.question(it.design)} | ${it.because} | ${text.todo(it.design)} | ${text.measured(it.design)}" } + "\n\n" +
                experiments().joinToString("\n") { "${it.state} ${it.result}\n${text.headline(it.design, it.result)}\n${text.detail(it.design, it.result)}\n" } + "\n" +
                Manual.build(map, text).run { summary + sections.joinToString("") { s -> "\n\n${s.title}\n" + s.lines.joinToString("\n") { "${it.proof} ${it.text}" } } },
        )
        assertTrue("$ideas", ideas.map { it.design.action }.containsAll(TestAction.entries))
        assertTrue(ideas.none { it.design.action == TestAction.CLOSED && AppPackages.isEssential(it.design.app) })
        val open = Ideas.from(map, experiments())
        assertTrue("answered and running questions are not asked again: $open", open.none { it.design.copy(fromMinute = null) in listOf(evening.copy(fromMinute = null), mute, closed) })

        val slide = map.loops.first { it.app == youtube && it.entry == "com.whatsapp" }
        assertEquals(Proof.CAUSE, map.effectProof(youtube, false))
        assertEquals(Proof.SEEN, untested.effectProof(youtube, false))
        assertTrue(map.testsOf(slide).any { it.id == first.id })
        val manual = Manual.build(map, text)
        assertTrue(manual.sections.first { it.title == "What helps" }.lines.any { it.proof == Proof.CAUSE && "YouTube" in it.text })

        val state = ExperimentsState(progress, open, map.tests.reversed(), 0)
        var dark by mutableStateOf(false)
        var page by mutableStateOf("map")
        compose.setContent {
            RevelaTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    when (page) {
                        "map" -> MapScreen(map, false, { null }, {}, {}, { _, _ -> }, plan = { PlanCard(progress, text, {}, {}) }, text = text, ideas = open.size)
                        "loop" -> LoopScreen(slide, map, { null }, {}, { _, _ -> }, text, open)
                        "experiments" -> ExperimentsScreen(state, text, {}, {}, {}, {}, {})
                        "ideas" -> ExperimentsScreen(ExperimentsState(null, ideas, emptyList(), 0), text, {}, {}, {}, {}, {})
                        "result" -> ResultScreen(map.tests.first(), text, {}, null, {})
                        "result-mute" -> ResultScreen(map.tests.last(), text, {}, {}, {})
                        else -> ManualScreen(manual, {}, {})
                    }
                }
            }
        }
        for (mode in listOf(false, true)) for (p in listOf("map", "loop", "experiments", "ideas", "result", "result-mute", "manual")) {
            dark = mode
            page = p
            draw("test-$p-${if (mode) "dark" else "light"}")
            compose.onAllNodesWithText("com.", substring = true).assertCountEquals(0)
        }
    }

    @Test
    fun `an experiment is started, seen and stopped from the screen`() {
        var started: TestDesign? = null
        var stopped = 0L
        val round = TestRound(LocalDate.parse("2026-12-30"), List(14) { it < 7 })
        val running = com.revela.insights.ExperimentProgress(
            Experiment(5, mute, listOf(round), ExperimentState.RUNNING, null), LocalDate.parse("2026-12-30"), true,
            listOf(com.revela.analysis.TestDay(LocalDate.parse("2026-12-30"), true, 10.0, true)), 0,
        )
        var state by mutableStateOf(ExperimentsState(null, listOf(Idea(mute, "WhatsApp messages bring you to the phone")), emptyList(), 3))
        compose.setContent { RevelaTheme { ExperimentsScreen(state, text, {}, { started = it }, { stopped = it }, {}, {}) } }
        compose.onNodeWithText("Test this").assertDoesNotExist() // too little history
        state = state.copy(daysToGo = 0)
        compose.onNodeWithText("Test this").performClick()
        assertTrue(compose.onAllNodes(hasText("keep calls", substring = true)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Start").performClick()
        assertEquals(mute, started)
        state = state.copy(progress = running)
        compose.onNodeWithText("Test this").assertDoesNotExist()
        compose.onNodeWithText("Turn off WhatsApp's notifications today").assertExists()
        compose.onNodeWithText("Stop this experiment").performClick()
        compose.onNodeWithText("Stop").performClick()
        assertEquals(5L, stopped)
    }

    @Test
    fun `each day's plan is announced once, usual days too, and never twice or while open`() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val runner = ExperimentRunner(db, Random(1)) { zone }
        val settings = SettingsStore(app)
        val experiments = Experiments(app, settings, { runner }, text)
        fun titles() = shadowOf(manager).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE)!! }

        experiments.start(mute, ts("2026-12-01T12:00"))
        assertEquals("Starts tomorrow", text.planTitle(experiments.progress.value!!))
        experiments.update(ts("2026-12-01T12:15"), visible = false)
        assertTrue(titles().isEmpty())
        val seen = (2..15).map { d ->
            manager.cancelAll()
            val day = "2026-12-%02d".format(d)
            experiments.update(ts("${day}T04:30"), visible = false)
            assertTrue("not in the night", titles().isEmpty())
            experiments.update(ts("${day}T07:30"), visible = false)
            val title = titles().single()
            manager.cancelAll()
            experiments.update(ts("${day}T07:45"), visible = false)
            assertTrue("once a day", titles().isEmpty())
            title
        }
        assertEquals(7, seen.count { it == "Turn off WhatsApp's notifications today" })
        assertEquals(7, seen.count { it.startsWith("Usual day") })

        experiments.update(ts("2026-12-16T07:30"), visible = false)
        assertTrue(titles().single().startsWith("Your experiment is done"))
        assertNull(experiments.progress.value)
        assertEquals(ExperimentState.DONE, experiments().single().state)
        assertNull("no data, no verdict", experiments().single().result)
        assertTrue(experiments().single().canGoOn)
    }

    @Test
    fun `stopping leaves no trace before the first day and is remembered after it`() = runBlocking {
        val runner = ExperimentRunner(db, Random(1)) { zone }
        runner.start(mute, ts("2026-12-01T12:00"))
        runner.stop(experiments().single().id, ts("2026-12-01T13:00"))
        assertTrue(experiments().isEmpty())

        runner.start(mute, ts("2026-12-01T12:00"))
        runner.stop(experiments().single().id, ts("2026-12-05T13:00"))
        assertEquals(ExperimentState.STOPPED, experiments().single().state)
        assertNull(runner.running())
        assertTrue("it may be tried again", MapState.build(emptyList(), emptyList(), label, experiments()).tests.isEmpty())
        runner.start(closed, ts("2026-12-06T13:00"))
        assertNotNull(runner.running())
    }

    private fun draw(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
