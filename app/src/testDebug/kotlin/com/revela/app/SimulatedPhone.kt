package com.revela.app

import com.revela.analysis.CheckInAnswer
import com.revela.analysis.CheckInKind
import com.revela.analysis.TestAction
import com.revela.core.db.EntityKind
import com.revela.core.db.EventEntity
import com.revela.core.db.PlaceVisitEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.TrackedEntity
import com.revela.core.model.CollectorSource
import com.revela.core.model.EventType
import com.revela.insights.SignalReader
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** Months of plausible raw events, including the duplicates older versions logged. */
class SimulatedPhone(private val zone: ZoneId, private val now: LocalDateTime, private val days: Int, /** Where the long evenings go. */ private val slidesInto: String = "com.google.android.youtube", /** What the owner leaves out on a day, for an experiment. */ private val without: (LocalDate) -> Set<TestAction> = { emptySet() }) {

    private val random = Random(3)
    private val launcher = "com.miui.home"

    suspend fun fill(db: RevelaDatabase) {
        val home = db.trackedEntityDao().upsert(TrackedEntity(kind = EntityKind.PLACE, displayName = "Home", placeLabel = "HOME"))
        db.trackedEntityDao().upsert(TrackedEntity(kind = EntityKind.CONTACT, displayName = "Karim"))
        db.placeVisitDao().insertAll((1..days).map { d ->
            val day = now.toLocalDate().minusDays(d.toLong())
            PlaceVisitEntity(placeId = home, startTs = ts(day.atTime(18, 10)), endTs = ts(day.plusDays(1).atTime(8, 0)))
        })
        val contact = db.trackedEntityDao().upsert(TrackedEntity(kind = EntityKind.CONTACT, displayName = "Samira"))
        val from = now.toLocalDate().minusDays(days.toLong())
        for (d in 0..days) {
            val events = day(from.plusDays(d.toLong()), d, contact).filter { it.ts <= ts(now) }
            db.eventDao().insertAll(events.flatMap { listOf(it, it) })
        }
    }

    private fun day(date: LocalDate, index: Int, contact: Long): List<EventEntity> {
        val weekend = date.dayOfWeek.value >= 6
        val off = without(date)
        val out = mutableListOf<EventEntity>()
        fun add(at: LocalDateTime, type: EventType, pkg: String? = null) {
            out += EventEntity(ts = ts(at), type = type, appPkg = pkg, entityId = null, payload = null, source = CollectorSource.USAGE_STATS)
        }

        /** A message as the listener logs it: its arrival, and how it left the shade. */
        fun message(at: LocalDateTime, removed: LocalDateTime, how: String) {
            if (TestAction.MUTE in off) return
            val key = "m${out.size}-${date}"
            out += EventEntity(ts = ts(at), type = EventType.NOTIFICATION, appPkg = "com.whatsapp", entityId = contact, payload = """{"k":"$key"}""", source = CollectorSource.NOTIFICATION_LISTENER)
            out += EventEntity(ts = ts(removed), type = EventType.NOTIFICATION_REMOVED, appPkg = "com.whatsapp", entityId = null, payload = """{"k":"$key","how":"$how"}""", source = CollectorSource.NOTIFICATION_LISTENER)
        }
        fun answered(kind: CheckInKind, answer: CheckInAnswer, about: LocalDateTime, app: String) {
            out += EventEntity(ts = ts(about) + 900_000, type = EventType.CHECK_IN, appPkg = app, entityId = null, payload = SignalReader.payload(kind, answer, ts(about)), source = CollectorSource.CHECK_IN)
        }

        var t = date.atTime(if (weekend) 9 else 7, random.nextInt(20, 55))
        var end = date.atTime(23, 0).plusMinutes(random.nextLong(0, 130))
        if (TestAction.EVENING in off) end = end.minusMinutes(50) // planted: without video the night starts sooner
        var first = true
        var lastFirst: String? = null
        val videoNight = random.nextDouble() < 0.5 && TestAction.EVENING !in off
        while (t < end) {
            // Two planted loops: glancing at WhatsApp again, and evenings that slide from WhatsApp into YouTube.
            val lookAgain = lastFirst == "com.whatsapp" && random.nextDouble() < 0.35
            val slide = !first && !lookAgain && t.hour in 20..22 && videoNight && random.nextDouble() < 0.12
            // Planted: a message sets most of the slides off, and they leave the owner worse.
            if (slide && random.nextDouble() < 0.8) message(t.minusSeconds(random.nextLong(10, 60)), t.plusSeconds(1), "tapped")
            val opened = t
            add(t, EventType.SCREEN_ON)
            add(t, EventType.UNLOCK)
            if (slide || lookAgain) {
                add(t, EventType.APP_FOREGROUND, "com.whatsapp")
                t = t.plusSeconds(random.nextLong(8, 60))
                add(t, EventType.APP_BACKGROUND, "com.whatsapp")
                if (slide) {
                    add(t, EventType.APP_FOREGROUND, slidesInto)
                    t = t.plusSeconds(random.nextLong(1300, 3000))
                    add(t, EventType.APP_BACKGROUND, slidesInto)
                    if (random.nextDouble() < 0.5) answered(CheckInKind.MOOD, CheckInAnswer.WORSE, opened, slidesInto)
                    end = maxOf(end, date.atTime(23, 50).plusMinutes(random.nextLong(0, 100)))
                }
                add(t, EventType.SCREEN_OFF)
                t = t.plusSeconds(random.nextLong(60, 900))
                lastFirst = null
                continue
            }
            if (random.nextDouble() < 0.04) answered(CheckInKind.WHY, listOf(CheckInAnswer.BORED, CheckInAnswer.BORED, CheckInAnswer.REPLY, CheckInAnswer.UNSURE).random(random), opened, "com.whatsapp")
            val quick = !first && random.nextDouble() < 0.4
            var opening = true
            repeat(if (quick) 1 else random.nextInt(1, 5)) {
                val picked = if (first) "com.whatsapp" else pick(t.hour, weekend, index, videoNight)
                val pkg = if (TestAction.EVENING in off && t.hour >= 21 && "youtube" in picked) "com.facebook.orca" else picked
                first = false
                if (opening) lastFirst = pkg
                opening = false
                add(t, EventType.APP_FOREGROUND, launcher)
                t = t.plusSeconds(2)
                add(t, EventType.APP_BACKGROUND, launcher)
                // Apps switch activities all the time; each one is its own pair of events.
                repeat(if (quick) 1 else random.nextInt(2, 9)) {
                    add(t, EventType.APP_FOREGROUND, pkg)
                    t = t.plusSeconds(if (quick) random.nextLong(3, 10) else random.nextLong(5, 55))
                    add(t, EventType.APP_BACKGROUND, pkg)
                }
            }
            add(t, EventType.SCREEN_OFF)
            t = t.plusSeconds(random.nextLong(60, if (t.hour >= 20) 600 else 1200))
            // Now and then a message that changes nothing.
            if (random.nextDouble() < 0.04) message(t.minusSeconds(random.nextLong(5, 55)), t.plusMinutes(9), "swiped")
        }
        return out.sortedBy { it.ts }
    }

    private fun pick(hour: Int, weekend: Boolean, index: Int, videoNight: Boolean): String {
        val weights = mutableMapOf(
            "com.whatsapp" to 30, "com.android.chrome" to 14, "com.facebook.orca" to 6,
            "com.google.android.youtube" to if (hour >= 21 && videoNight) 40 else 5,
            "com.google.android.gm" to if (hour in 8..11 && !weekend) 20 else 2,
            "com.netflix.mediaclient" to if (weekend && hour >= 15) 30 else 0,
            "com.instagram.android" to if (index < days * 0.6) 30 else 0,
            "com.google.android.apps.maps" to 4,
        )
        var r = random.nextInt(weights.values.sum())
        for ((pkg, w) in weights) { r -= w; if (r < 0) return pkg }
        error("unreachable")
    }

    private fun ts(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()
}
