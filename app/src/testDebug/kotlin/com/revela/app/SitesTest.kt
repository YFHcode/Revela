package com.revela.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import com.revela.analysis.InsightTypes
import com.revela.analysis.SessionRow
import com.revela.analysis.TestAction
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestRound
import com.revela.app.ui.LoopScreen
import com.revela.app.ui.MapScreen
import com.revela.app.ui.SitesContent
import com.revela.app.ui.theme.RevelaTheme
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.SiteEraser
import com.revela.core.db.SiteVisitEntity
import com.revela.core.db.Verdict
import com.revela.core.model.AppPackages
import com.revela.core.model.Sites
import com.revela.insights.AnalysisRunner
import com.revela.insights.Experiment
import com.revela.insights.ExperimentRunner
import com.revela.insights.toVisit
import com.revela.pipeline.RollupRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** Websites from recorded visits to the map, the experiments and the Websites screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h2300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitesTest {

    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RevelaDatabase::class.java).allowMainThreadQueries().build()
    private val label = AppPackages::fallbackName
    private val chrome = "com.android.chrome"
    private val now = LocalDateTime.parse("2026-12-30T17:30")
    private fun ts(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()
    private val analysis = AnalysisRunner(db, label) { zone }

    @After
    fun close() = db.close()

    private fun map() = runBlocking {
        MapState.build(db.insightDao().feed().first(), db.insightDao().markedWrong().first(), label, db.experimentDao().all().first().map(Experiment::of))
    }

    /** Evenings slide from WhatsApp into Chrome; from [recordedFrom] on it is known where in Chrome. */
    private fun fill(recordedFrom: LocalDate) = runBlocking {
        SimulatedPhone(zone, now, days = 148, slidesInto = chrome).fill(db)
        RollupRunner(db, { AppPackages.SYSTEM_UI }, { ts(now) }, { zone }).runOnce()
        val random = Random(5)
        for (s in db.sessionDao().since(recordedFrom.toString()).filter { it.appPkg == chrome }) {
            val long = s.endTs - s.startTs > 15 * 60_000
            val host = if (long) "reddit.com" else listOf("hespress.com", "google.com", "secret-site.com", "wikipedia.org").random(random)
            db.siteDao().insert(SiteVisitEntity(host = host, isPrivate = host == "secret-site.com", browser = chrome, startTs = s.startTs + 900, endTs = s.endTs - 500))
        }
    }

    @Test
    fun `sites reach the map and private names stay hidden`() {
        fill(recordedFrom = LocalDate.parse("2026-10-20"))
        val before = runBlocking { db.usageDailyDao().all() }
        runBlocking { analysis.runOnce(ts(now)) }
        val map = map()
        val feed = runBlocking { db.insightDao().feed().first() }
        File("build/screens").mkdirs()
        File("build/screens/sites.txt").writeText(feed.filter { "site:" in it.dedupeKey || "private:" in it.dedupeKey }.joinToString("\n\n") { "[${it.dedupeKey}]\n${it.text}" })

        val slide = map.loops.single { it.entry == "com.whatsapp" && it.app == Sites.key("reddit.com") }
        assertEquals("reddit.com", map.name(slide.app))
        assertTrue("the browser gives way to its sites: ${map.loops.map { it.app }}", map.loops.none { it.app == chrome || it.entry == chrome })
        assertTrue(feed.any { it.type == InsightTypes.MOOD && it.dedupeKey.endsWith("site:reddit.com") })
        assertTrue("sites opened at random have no pattern", feed.none { f -> listOf("hespress", "wikipedia", "google.com", "private:").any { it in f.dedupeKey } })
        assertTrue("sites are not what faded", feed.none { it.type == InsightTypes.LOOP_GONE && "site:" in it.dedupeKey })
        val ideas = Ideas.from(map, emptyList())
        assertTrue("$ideas", ideas.any { it.design.app == Sites.key("reddit.com") })
        assertTrue(Ideas.from(map, emptyList(), sitesKnown = false).none { it.design.target?.let(Sites::isSite) == true })

        // Nothing the chat can read, and nothing that describes a finding, names a private site.
        assertEquals(before, runBlocking { db.usageDailyDao().all() })
        assertTrue(before.none { Sites.isSite(it.appPkg) })
        assertTrue(runBlocking { db.sessionDao().since("2026-01-01") }.none { Sites.isSite(it.appPkg) })
        assertTrue(feed.none { "secret" in it.text + it.statPayload + it.dedupeKey })

        val state = runBlocking {
            SitesState.build(
                db.sessionDao().since("2026-12-02").map { SessionRow(it.appPkg, it.startTs, it.endTs) },
                db.siteDao().since(0).map { it.toVisit() }, listOf("mybank.com"), ts(now), zone, label,
            )
        }
        assertEquals("reddit.com", Sites.host(state.open.first().key))
        assertTrue((state.open.map { it.key } + state.today.map { it.pkg }).none { "secret" in it })

        var dark by mutableStateOf(false)
        var page by mutableStateOf(0)
        val ignored = mutableListOf<String>()
        compose.setContent {
            RevelaTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    when (page) {
                        0 -> SitesContent(state, true, {}, {}, {}, { ignored += it }, {}, {}, {})
                        1 -> SitesContent(null, false, {}, {}, {}, {}, {}, {}, {})
                        2 -> MapScreen(map, false, { null }, {}, {}, { _, _ -> })
                        else -> LoopScreen(slide, map, { null }, {}, { _, _ -> })
                    }
                }
            }
        }
        compose.onAllNodesWithText("secret", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Show sites").performScrollTo().performClick()
        compose.onNodeWithText("secret-site.com").assertExists()
        compose.onNodeWithText("Hide sites").performClick()
        compose.onAllNodesWithText("secret", substring = true).assertCountEquals(0)
        compose.onNodeWithText("reddit.com").performClick()
        for (mode in listOf(false, true)) for (p in 0..3) {
            dark = mode
            page = p
            compose.waitForIdle()
            if (p == 0) compose.onNodeWithText("reddit.com").performClick()
            draw("sites-${listOf("list", "setup", "map", "loop")[p]}-${if (mode) "dark" else "light"}")
        }
        page = 0
        compose.waitForIdle()
        compose.onNodeWithText("reddit.com").performClick()
        compose.onNodeWithText("Don't record this site").performClick()
        compose.onNodeWithText("Stop recording").performClick()
        assertEquals(listOf("reddit.com"), ignored)
    }

    @Test
    fun `one site that holds the owner does not hide the rest of the browser`() = runBlocking {
        SimulatedPhone(zone, now, days = 148, slidesInto = chrome).fill(db)
        RollupRunner(db, { AppPackages.SYSTEM_UI }, { ts(now) }, { zone }).runOnce()
        // One long stay in three is on the same site, the others are each on a different one.
        db.sessionDao().since("2026-10-20").filter { it.appPkg == chrome }.forEachIndexed { i, s ->
            val host = if (i % 3 == 0) "reddit.com" else "site$i.com"
            db.siteDao().insert(SiteVisitEntity(host = host, isPrivate = false, browser = chrome, startTs = s.startTs + 900, endTs = s.endTs - 500))
        }
        analysis.runOnce(ts(now))
        val apps = map().loops.map { it.app }
        assertTrue("$apps", Sites.key("reddit.com") in apps && chrome in apps)
    }

    @Test
    fun `ignoring a site and deleting everything leave no trace`() = runBlocking {
        fill(recordedFrom = LocalDate.parse("2026-10-20"))
        analysis.runOnce(ts(now))
        fun loop() = map().loops.firstOrNull { it.app == Sites.key("reddit.com") }
        db.insightDao().judge(loop()!!.id, Verdict.TRUE)
        db.insightDao().setPinned(loop()!!.id, true)
        val runner = ExperimentRunner(db) { zone }
        runner.start(TestDesign(TestAction.EVENING, Sites.key("reddit.com"), TestOutcome.PHONE_DOWN, fromMinute = 21 * 60), ts(now))
        suspend fun everything() = listOf(
            db.insightDao().feed().first(), db.insightDao().markedWrong().first(), db.experimentDao().all().first(), db.siteDao().since(0),
        ).toString()

        SiteEraser(db).ignore("reddit.com")
        analysis.runOnce(ts(now))
        assertTrue("reddit" !in everything())
        assertTrue("other sites stay", "hespress.com" in everything())
        assertEquals(listOf("reddit.com"), db.siteDao().ignored().first())
        assertTrue("the time is still Chrome's", map().loops.any { it.app == chrome })

        SiteEraser(db).eraseAll()
        analysis.runOnce(ts(now))
        assertTrue(listOf("reddit", "hespress", "secret", "site:", "private:").none { it in everything() })
    }

    @Test
    fun `an experiment on a site is judged by the site`() = runBlocking {
        fill(recordedFrom = LocalDate.parse("2026-09-01"))
        val start = LocalDate.parse("2026-12-01")
        val runner = ExperimentRunner(db, Random(1)) { zone }
        val design = TestDesign(TestAction.CLOSED, "com.whatsapp", TestOutcome.APP_TIME, target = Sites.key("reddit.com"))
        runner.start(design, ts(start.minusDays(1).atTime(12, 0)))
        val progress = runner.progress(ts(start.plusDays(9).atTime(23, 0)))!!
        assertTrue(progress.days.sumOf { it.value ?: 0.0 } > 0)
        assertNotNull(TestRound.parse(db.experimentDao().all().first().single().rounds))
        val result = runner.finishIfDue(ts(start.plusDays(16).atTime(12, 0)))!!.result!!
        assertTrue("${result.usualAverage}", result.usualAverage > 60)
    }

    private fun draw(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
