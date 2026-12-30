package com.revela.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import com.revela.analysis.CheckIn
import com.revela.analysis.CheckInAnswer
import com.revela.analysis.CheckInKind
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.RoomEventLog
import com.revela.core.db.SessionEntity
import com.revela.core.model.PickupType
import com.revela.core.model.DayKeys
import com.revela.insights.SignalReader
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInsTest {

    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, RevelaDatabase::class.java).allowMainThreadQueries().build()
    private val settings = SettingsStore(app)
    private fun checkIns() = CheckIns(app, settings, { db }, { RoomEventLog(db) }, { "YouTube" })
    private val zone: ZoneId = ZoneId.systemDefault()
    private val start = LocalDate.parse("2026-12-30").atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
    private val asked = start + 21 * 60_000L

    @After
    fun close() = db.close()

    private fun watch() = runBlocking {
        db.sessionDao().insertAll(listOf(SessionEntity(dayKey = DayKeys.dayKey(start, zone), appPkg = "video", startTs = start, endTs = start + 20 * 60_000L, durationS = 1200, pickupType = PickupType.entries.first())))
    }

    private val shown get() = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications

    @Test
    fun `a long session is asked about once, and the answer is kept`() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        watch()
        val checkIns = checkIns()
        checkIns.maybeAsk(asked, chance = 1.0)
        val question = checkIns.pending.value!!
        assertEquals("How do you feel after 20 minutes in YouTube?", checkIns.text(question))
        assertEquals(listOf("Better", "Same", "Worse"), shown.single().actions.map { it.title.toString() })
        assertEquals("survives a restart", question, settings.openQuestion)

        checkIns.answer(question, CheckInAnswer.WORSE, asked + 1000)
        assertNull(checkIns.pending.value)
        assertTrue("answered questions leave the shade", shown.isEmpty())
        assertEquals(listOf(CheckIn(CheckInKind.MOOD, start, "video", CheckInAnswer.WORSE)), SignalReader(db).checkIns())

        checkIns.maybeAsk(asked + 2000, chance = 0.0)
        assertNull("not asked again right away", checkIns.pending.value)
    }

    @Test
    fun `nothing is asked when switched off, and old questions expire`() = runBlocking {
        watch()
        val checkIns = checkIns()
        settings.questionsEnabled = false
        checkIns.maybeAsk(asked, chance = 0.0)
        assertNull(checkIns.pending.value)
        settings.questionsEnabled = true
        checkIns.maybeAsk(asked, chance = 0.0)
        assertNotNull("works without the notification permission", checkIns.pending.value)
        assertTrue(shown.isEmpty())
        checkIns.refresh(asked + 2 * 3_600_000L)
        assertNull(checkIns.pending.value)
        assertTrue(SignalReader(db).checkIns().isEmpty())
    }
}
