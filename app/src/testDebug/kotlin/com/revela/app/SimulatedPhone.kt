package com.revela.app

import com.revela.core.db.EntityKind
import com.revela.core.db.EventEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.TrackedEntity
import com.revela.core.model.CollectorSource
import com.revela.core.model.EventType
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** Months of plausible raw events, including the duplicates older versions logged. */
class SimulatedPhone(private val zone: ZoneId, private val now: LocalDateTime, private val days: Int) {

    private val random = Random(3)
    private val launcher = "com.miui.home"

    suspend fun fill(db: RevelaDatabase) {
        val contact = db.trackedEntityDao().upsert(TrackedEntity(kind = EntityKind.CONTACT, displayName = "Samira"))
        val from = now.toLocalDate().minusDays(days.toLong())
        for (d in 0..days) {
            val events = day(from.plusDays(d.toLong()), d, contact).filter { it.ts <= ts(now) }
            db.eventDao().insertAll(events.flatMap { listOf(it, it) })
        }
    }

    private fun day(date: LocalDate, index: Int, contact: Long): List<EventEntity> {
        val weekend = date.dayOfWeek.value >= 6
        val out = mutableListOf<EventEntity>()
        fun add(at: LocalDateTime, type: EventType, pkg: String? = null, entity: Long? = null) {
            out += EventEntity(
                ts = ts(at), type = type, appPkg = pkg, entityId = entity, payload = null,
                source = if (entity == null) CollectorSource.USAGE_STATS else CollectorSource.NOTIFICATION_LISTENER,
            )
        }

        var t = date.atTime(if (weekend) 9 else 7, random.nextInt(20, 55))
        var end = date.atTime(23, 0).plusMinutes(random.nextLong(0, 130))
        var first = true
        var lastFirst: String? = null
        val videoNight = random.nextDouble() < 0.5
        while (t < end) {
            add(t, EventType.SCREEN_ON)
            add(t, EventType.UNLOCK)
            // Two planted loops: glancing at WhatsApp again, and evenings that slide from WhatsApp into YouTube.
            val lookAgain = lastFirst == "com.whatsapp" && random.nextDouble() < 0.35
            val slide = !first && !lookAgain && t.hour in 20..22 && videoNight && random.nextDouble() < 0.12
            if (slide || lookAgain) {
                add(t, EventType.APP_FOREGROUND, "com.whatsapp")
                t = t.plusSeconds(random.nextLong(8, 60))
                add(t, EventType.APP_BACKGROUND, "com.whatsapp")
                if (slide) {
                    add(t, EventType.APP_FOREGROUND, "com.google.android.youtube")
                    t = t.plusSeconds(random.nextLong(1300, 3000))
                    add(t, EventType.APP_BACKGROUND, "com.google.android.youtube")
                    end = maxOf(end, date.atTime(23, 50).plusMinutes(random.nextLong(0, 100)))
                }
                add(t, EventType.SCREEN_OFF)
                t = t.plusSeconds(random.nextLong(60, 900))
                lastFirst = null
                continue
            }
            val quick = !first && random.nextDouble() < 0.4
            var opening = true
            repeat(if (quick) 1 else random.nextInt(1, 5)) {
                val pkg = if (first) "com.whatsapp" else pick(t.hour, weekend, index, videoNight)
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
        }
        repeat(random.nextInt(2, 8)) {
            add(date.atTime(random.nextInt(19, 22), random.nextInt(60)), EventType.NOTIFICATION, "com.whatsapp", contact)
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
