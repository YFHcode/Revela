package com.revela.app

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.revela.app.ui.BlockAccess
import com.revela.app.ui.BlockContent
import com.revela.app.ui.theme.RevelaTheme
import com.revela.capture.R
import com.revela.capture.SiteBlock
import com.revela.capture.SiteBlock.Answer
import com.revela.capture.SiteRepair
import com.revela.capture.WayOut
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

/** The code that guards blocked sites, and the screen around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h1500dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlockTest {

    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs = context.getSharedPreferences("block_test", Context.MODE_PRIVATE)
    private var now = 1_800_000_000_000L
    private val block = SiteBlock(prefs) { now }

    @Test
    fun `turning on and off both take the code`() = runBlocking {
        assertEquals("without a code there is nothing to turn on", Answer.Wrong, block.turnOn("1234"))
        block.createCode("2580")
        assertEquals(Answer.Wrong, block.turnOn("1234"))
        assertFalse(block.state.value.on)
        assertEquals(Answer.Right, block.turnOn("2580"))
        assertTrue(block.state.value.on)
        assertEquals(Answer.Wrong, block.turnOff("0000"))
        assertTrue("it survives a restart", SiteBlock(prefs) { now }.state.value.on)

        assertThrows(IllegalStateException::class.java) { runBlocking { block.createCode("1111") } }
        assertThrows(IllegalStateException::class.java) { block.wipe() }
        block.addSite("reddit.com")
        assertEquals(Answer.Wrong, block.removeSite("reddit.com", "1111"))
        assertEquals(setOf("reddit.com"), block.state.value.own)
        assertEquals(Answer.Right, block.removeSite("reddit.com", "2580"))
        assertEquals(Answer.Wrong, block.changeCode("1111", "4321"))
        assertEquals(Answer.Right, block.changeCode("2580", "4321"))
        assertEquals(Answer.Wrong, block.turnOff("2580"))
        assertEquals(Answer.Right, block.turnOff("4321"))
        assertFalse(block.state.value.on)
        assertTrue("the code itself is not stored", prefs.all.values.none { "4321" == it.toString() })
    }

    @Test
    fun `guessing gets slower and slower`() = runBlocking {
        block.createCode("2580")
        block.turnOn("2580")
        repeat(4) { assertEquals(Answer.Wrong, block.turnOff("000$it")) }
        assertEquals(Answer.Wait(now + 30_000), block.turnOff("0004"))
        val until = now + 30_000
        assertEquals("not even the right one", Answer.Wait(until), SiteBlock(prefs) { now }.turnOff("2580"))
        now = until
        assertEquals(Answer.Wait(now + 60_000), block.turnOff("0005"))
        repeat(20) {
            now += 3_600_000
            block.turnOff("0006")
        }
        assertEquals(Answer.Wait(now + 3_600_000), block.turnOff("2580"))
        now += 3_600_000
        assertEquals(Answer.Right, block.turnOff("2580"))
        assertEquals("the count starts again", Answer.Wrong, block.turnOff("0000"))
    }

    @Test
    fun `a page that keeps coming back is left another way`() {
        val way = WayOut()
        assertEquals(listOf(WayOut.Step.BACK, WayOut.Step.BACK, WayOut.Step.OTHER_PAGE, WayOut.Step.HOME, WayOut.Step.HOME), List(5) { way.next(it * 800L) })
        assertEquals(WayOut.Step.BACK, way.next(20_000))
    }

    @Test
    fun `the service can recognise its own page in the settings`() {
        assertTrue(context.getString(R.string.site_service_description).startsWith(context.getString(R.string.site_service_own_page)))
    }

    @Test
    fun `a stopped service is repaired if allowed, else reported`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val list = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val own = ComponentName(app, "com.revela.capture.SiteService").flattenToString()
        val other = "com.other/com.other.Reader"
        fun enabled() = Settings.Secure.getString(app.contentResolver, list)
        fun warned() = shadowOf(manager).size() > 0
        Settings.Secure.putString(app.contentResolver, list, "$own:$other")
        block.createCode("2580")

        var works = false
        val seen = mutableListOf<String>()
        val alarm = BlockAlarm(app, block, backgroundScope) {
            enabled().let { if (seen.lastOrNull() != it) seen += it }
            // As Android does it: gone from the list once, the service is no longer taken for a crashed one.
            works = works || seen.any { own !in it } && own in enabled()
            works
        }
        alarm.checkNow()
        assertFalse("nothing is blocked, so nothing is missing", warned())

        block.turnOn("2580")
        alarm.checkNow()
        assertTrue("not allowed to repair", warned())
        assertEquals("$own:$other", enabled())

        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        backgroundScope.launch { while (true) { enabled().let { if (seen.lastOrNull() != it) seen += it }; delay(500) } }
        alarm.checkNow()
        assertFalse(warned())
        assertEquals("the other app's service stays", setOf(own, other), enabled().split(':').toSet())
        assertTrue(seen.toString(), other in seen)

        works = false
        seen.clear()
        launch { delay(2_000); works = true }
        alarm.checkNow()
        assertFalse("Android was quicker", warned())
        assertTrue(own in seen.single())

        works = false
        seen.clear()
        launch { delay(2_000); block.turnOff("2580") }
        alarm.checkNow()
        assertFalse("turned off with the code", warned())
    }

    @Test
    fun `from setting up to turning off`() {
        var access by mutableStateOf(BlockAccess(canSeeSites = false, protectedFromRemoval = false, otherBrowsers = listOf("Firefox", "Mi Browser")))
        var dark by mutableStateOf(false)
        var turnedOff = 0
        compose.setContent {
            RevelaTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    BlockContent(block, access, {}, {}, { access = access.copy(protectedFromRemoval = true) }, { turnedOff++ }, {}, repairCommand = SiteRepair.command(context))
                }
            }
        }
        fun tap(text: String) = compose.onNodeWithText(text).performClick()
        fun type(label: String, text: String) = compose.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(text)
        fun waitFor(text: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }

        draw("block-1-setup")
        access = access.copy(canSeeSites = true)
        draw("block-2-off")
        tap("Choose a code and turn on")
        type("New code, 4 to 12 digits", "2580")
        tap("Turn on")
        waitFor("The two codes are not the same.")
        draw("block-5-code")
        assertFalse(block.state.value.on)
        type("The same code again", "2580")
        tap("Turn on")
        waitFor("Blocking is on")
        tap("Protect")
        waitFor("On. Revela can't be uninstalled, stopped or emptied until you turn blocking off with your code.")
        compose.onNodeWithText("Block this site").performScrollTo().assertIsNotEnabled()
        type("Site, such as reddit.com", "www.reddit.com/r/all")
        tap("Block this site")
        waitFor("reddit.com")
        draw("block-3-on")
        access = access.copy(canSeeSites = false, autostart = BlockAccess.Autostart.OFF)
        draw("block-6-stopped")
        access = access.copy(canSeeSites = true, autostart = BlockAccess.Autostart.ALLOWED, repairs = true)
        dark = true
        draw("block-4-on-dark")
        dark = false

        tap("Turn off with code")
        type("Code", "1111")
        tap("Turn off")
        waitFor("Wrong code.")
        assertEquals(0, turnedOff)
        type("Code", "2580")
        tap("Turn off")
        waitFor("Blocking is off")
        assertEquals(1, turnedOff)
        assertEquals(setOf("reddit.com"), block.state.value.own)
    }

    private fun draw(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
