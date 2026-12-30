package com.revela.pipeline

import androidx.room.Room
import com.revela.core.db.EntityEraser
import com.revela.core.db.EventEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.CollectorSource
import com.revela.core.model.EventType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RollupRunnerTest {

    private val zone = ZoneId.of("Africa/Casablanca")
    private val start = LocalDateTime.parse("2026-10-01T09:00")
    private val databases = mutableListOf<RevelaDatabase>()

    @After
    fun close() = databases.forEach { it.close() }

    private fun database() = Room.inMemoryDatabaseBuilder(
        RuntimeEnvironment.getApplication(), RevelaDatabase::class.java,
    ).build().also { databases += it }

    private fun ts(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    /** Random pickups around the clock, including across midnight and 04:00. */
    private fun events(days: Int): List<EventEntity> {
        val random = Random(7)
        var t = ts(start)
        val end = ts(start.plusDays(days.toLong()))
        val out = mutableListOf<EventEntity>()
        fun add(type: EventType, pkg: String? = null) {
            out += EventEntity(ts = t, type = type, appPkg = pkg, entityId = null, payload = null, source = CollectorSource.USAGE_STATS)
        }
        while (t < end) {
            add(EventType.UNLOCK)
            repeat(random.nextInt(1, 4)) {
                add(EventType.APP_FOREGROUND, listOf("chat", "video", "home").random(random))
                t += random.nextLong(5_000, 1_500_000)
            }
            add(EventType.SCREEN_OFF)
            out += EventEntity(
                ts = t, type = EventType.NOTIFICATION, appPkg = "chat", entityId = 1, payload = null,
                source = CollectorSource.NOTIFICATION_LISTENER,
            )
            t += random.nextLong(60_000, 9_000_000)
        }
        return out
    }

    private suspend fun RevelaDatabase.rows() = listOf(
        sessionDao().since("").map { it.copy(id = 0) },
        usageDailyDao().all(),
        usageHourlyDao().since("").first(),
        daySummaryDao().all(),
        commsDailyDao().all(),
    )

    private fun runner(db: RevelaDatabase, now: Long) =
        RollupRunner(db, ignoredPackages = { setOf("home") }, clock = { now }, zone = { zone })

    @Test
    fun `daily incremental runs end up identical to one full rebuild`() = runBlocking {
        val all = events(days = 40)
        val incremental = database()
        // Odd-sized steps, so runs land in the middle of nights and sessions.
        for (batch in all.chunked(97)) {
            incremental.eventDao().insertAll(batch)
            runner(incremental, batch.last().ts).runOnce()
        }
        val full = database()
        full.eventDao().insertAll(all)
        runner(full, all.last().ts).runOnce()

        assertEquals(full.rows(), incremental.rows())
        assertTrue(full.daySummaryDao().all().size >= 40)
        assertTrue(full.usageDailyDao().all().none { it.appPkg == "home" })
    }

    @Test
    fun `stays survive a sleeping phone, and deleting a place forgets where it was`() = runBlocking {
        val db = database()
        fun fix(minute: Int, lat: Double) = EventEntity(
            ts = ts(start.plusMinutes(minute.toLong())), type = EventType.LOCATION_FIX, appPkg = null, entityId = null,
            payload = """{"lat":$lat,"lon":-7.6,"acc":10}""", source = CollectorSource.LOCATION,
        )
        // Home, three silent hours at home, then somewhere else, twenty minutes apart.
        val home = (0..14).map { fix(it * 20, 33.57) } + (0..14).map { fix(460 + it * 20, 33.57) }
        val away = (0..29).map { fix(780 + it * 20, 33.60) }
        db.eventDao().insertAll(home + away)
        val now = ts(start.plusDays(3))
        runner(db, now).runPlaces()

        val visits = db.placeVisitDao().since(0)
        assertEquals(2, visits.size)
        assertEquals(home.first().ts to home.last().ts, visits[0].startTs to visits[0].endTs)

        EntityEraser(db).erase(visits[0].placeId)
        assertEquals(listOf(visits[1].placeId), db.placeVisitDao().since(0).map { it.placeId })
        assertEquals("only its own fixes go", away.size, db.eventDao().ofType(EventType.LOCATION_FIX).size)
    }

    @Test
    fun `events logged twice count once`() = runBlocking {
        val all = events(days = 5)
        val once = database().also { it.eventDao().insertAll(all) }
        val twice = database().also { it.eventDao().insertAll(all.flatMap { e -> listOf(e, e) }) }
        runner(once, all.last().ts).runOnce()
        runner(twice, all.last().ts).runOnce()
        assertEquals(once.rows(), twice.rows())
    }
}
