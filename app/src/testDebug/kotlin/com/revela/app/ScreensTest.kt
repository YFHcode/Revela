package com.revela.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.revela.app.ui.RevelaRoot
import androidx.room.Room
import com.revela.analysis.HourRow
import com.revela.app.ui.InsightsScreen
import com.revela.app.ui.RhythmScreen
import com.revela.app.ui.Screen
import com.revela.app.ui.TabBar
import com.revela.app.ui.TodayScreen
import com.revela.app.ui.theme.RevelaTheme
import com.revela.app.ui.topInsight
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.insights.AnalysisRunner
import com.revela.pipeline.RollupRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.system.measureTimeMillis

/**
 * Raw events to finished screens: runs months of simulated history through the
 * real pipeline, checks what comes out, and draws it to build/screens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h2300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {

    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val now = LocalDateTime.parse("2026-12-30T17:30")
    private val nowTs = now.atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `simulated history produces readable screens`() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RevelaDatabase::class.java)
            .allowMainThreadQueries().build()
        val label = AppPackages::fallbackName
        val rollup = RollupRunner(db, { AppPackages.SYSTEM_UI }, { nowTs }, { zone })
        val analysis = AnalysisRunner(db, label) { zone }
        val times = StringBuilder()
        fun time(name: String, block: suspend () -> Unit) {
            times.append("$name: ${measureTimeMillis { runBlocking { block() } }} ms\n")
        }
        time("fill") { SimulatedPhone(zone, now, days = 148).fill(db) }
        time("first rollup") { rollup.runOnce() }
        time("next rollup") { rollup.runOnce() }
        time("analysis") { analysis.runOnce(nowTs) }

        val todayKey = DayKeys.dayKey(nowTs, zone)
        lateinit var today: TodayState
        lateinit var rhythm: RhythmState
        time("screen state") {
            val hours = db.usageHourlyDao().since("2026-12-02").first()
                .map { HourRow(it.date, it.hour, it.appPkg, it.totalSeconds) }
            today = TodayState.build(db.daySummaryDao().recent(8).first(), hours, nowTs, zone, label)
            rhythm = RhythmState.build(hours, todayKey, label)
        }
        val insights = runBlocking { db.insightDao().feed().first() }
        times.append("raw events: ${runBlocking { db.eventDao().between(0, Long.MAX_VALUE, emptyList()).size }}\n")
        File("build/screens").mkdirs()
        File("build/screens/report.txt").writeText(
            "$times\n" + insights.joinToString("\n\n") { "[${it.type}]\n${it.text}" },
        )

        assertTrue("events doubled in the log must not double the day", today.screenSeconds in 1..(10 * 3600))
        assertTrue(insights.any { it.text.startsWith("You've stopped using Instagram") })
        assertTrue("a readable number of cards, was ${insights.size}", insights.size in 5..18)
        for (junk in listOf("com.", "Home", "launcher", "null", "NaN")) {
            assertEquals(emptyList<String>(), insights.map { it.text }.filter { junk in it })
        }

        var dark by mutableStateOf(false)
        var screen by mutableStateOf(Screen.Today)
        compose.setContent {
            RevelaTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Shell(screen) {
                        when (screen) {
                            Screen.Today -> TodayScreen(today, topInsight(insights), false, false, { null }, {}, {})
                            Screen.Insights -> InsightsScreen(insights, {}, {})
                            else -> RhythmScreen(rhythm) { null }
                        }
                    }
                }
            }
        }
        for (mode in listOf(false, true)) for (s in listOf(Screen.Today, Screen.Insights, Screen.Rhythm)) {
            dark = mode
            screen = s
            compose.waitForIdle()
            draw("${s.name.lowercase()}-${if (mode) "dark" else "light"}")
        }
        compose.onAllNodesWithText("com.", substring = true).assertCountEquals(0)
        db.close()
    }

    @Test
    fun `tabs, settings and the system back button lead where expected`() {
        val context = RuntimeEnvironment.getApplication()
        val container = AppContainer(context) {
            Room.inMemoryDatabaseBuilder(it, RevelaDatabase::class.java).build()
        }
        container.settings.onboardingComplete = true
        compose.setContent { RevelaTheme { RevelaRoot(container) } }
        fun back() {
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
        }
        fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

        compose.onNodeWithText("Ask").performClick()
        draw("ask-empty")
        compose.onNodeWithText("Set up in settings").performClick()
        draw("settings")
        tap("What left the device")
        compose.onNodeWithText("Nothing has been sent.").assertExists()
        back()
        tap("Raw event log")
        back()
        tap("Wipe all data") // reachable: the screen scrolls
        compose.onNodeWithText("Cancel").performClick()
        back()
        compose.onNodeWithContentDescription("Settings").assertExists()
        compose.onNodeWithText("Typical day").performClick()
        compose.onNodeWithText("Your typical day").assertExists()
        back()
        compose.onNodeWithContentDescription("Settings").assertExists()
        assertFalse(compose.activity.isFinishing)
        back()
        assertTrue("back on Today leaves the app", compose.activity.isFinishing)
    }

    @Composable
    private fun Shell(screen: Screen, content: @Composable () -> Unit) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { content() }
            TabBar(screen) {}
        }
    }

    private fun draw(name: String) {
        compose.waitForIdle()
        File("build/screens").mkdirs()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
