package com.revela.pipeline

import com.revela.analysis.GeoFix
import com.revela.core.db.CommsDailyEntity
import com.revela.core.db.PlaceDailyEntity
import com.revela.core.db.PlaceVisitEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.RollupWriter
import com.revela.core.db.WatermarkEntity
import com.revela.core.db.toRaw
import com.revela.core.model.DayKeys
import com.revela.core.model.EventType
import com.revela.core.model.RollupResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * Folds the raw log into the rollup tables.
 *
 * Incremental: a normal run re-reads only the last couple of days, so opening
 * the app costs the same after a year as after a week. Bumping [RULES_VERSION]
 * rebuilds the whole history once, in chunks so memory stays bounded.
 */
class RollupRunner(
    private val db: RevelaDatabase,
    private val ignoredPackages: () -> Set<String> = { emptySet() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {

    private val mutex = Mutex()

    suspend fun runOnce() = mutex.withLock {
        // Usage events arrive in order behind a cursor, so everything up to the
        // newest one seen is final except the day still in progress.
        val newest = db.eventDao().newestTs(EventType.APP_FOREGROUND) ?: return@withLock
        val zoneId = zone()
        val through = db.watermarkDao().value(THROUGH_KEY)
            ?.takeIf { db.watermarkDao().value(VERSION_KEY) == RULES_VERSION }

        var from = if (through != null) {
            LocalDate.parse(DayKeys.dayKey(through, zoneId)).minusDays(1)
        } else {
            val oldest = listOfNotNull(
                db.eventDao().oldestTs(EventType.APP_FOREGROUND),
                db.eventDao().oldestTs(EventType.UNLOCK),
                db.eventDao().oldestTs(EventType.NOTIFICATION),
            ).min()
            LocalDate.parse(DayKeys.dayKey(oldest, zoneId))
        }
        val end = LocalDate.parse(DayKeys.calendarDate(clock(), zoneId)).plusDays(1)

        val processor = RollupProcessor(zoneId, ignoredPackages())
        while (from < end) {
            val until = minOf(from.plusDays(CHUNK_DAYS), end)
            rollUp(processor, from, until, zoneId)
            from = until
        }
        db.watermarkDao().upsert(WatermarkEntity(THROUGH_KEY, newest))
        db.watermarkDao().upsert(WatermarkEntity(VERSION_KEY, RULES_VERSION))
    }

    private suspend fun rollUp(
        processor: RollupProcessor,
        from: LocalDate,
        until: LocalDate,
        zoneId: ZoneId,
    ) {
        // Read past both edges so sessions crossing them are reconstructed
        // whole, then keep only the rows that belong to this range.
        val events = db.eventDao().between(
            fromTs = from.atStartOfDay(zoneId).minusHours(EDGE_HOURS).toInstant().toEpochMilli(),
            toTs = until.atStartOfDay(zoneId).plusHours(DayKeys.DAY_BOUNDARY_HOUR + EDGE_HOURS)
                .toInstant().toEpochMilli(),
            excluded = listOf(
                EventType.LOCATION_FIX, EventType.CALENDAR_EVENT, EventType.NOTIFICATION_REMOVED, EventType.CHECK_IN,
            ),
        ).map { it.toRaw() }.distinct() // older versions could log the same event twice

        val days = from.toString()..<until.toString()
        val all = processor.process(events)
        val notifications = events
            .filter { it.type == EventType.NOTIFICATION && it.entityId != null && it.appPkg != null }
            .map { CommsRollup.NotifRow(it.ts, it.appPkg!!, it.entityId!!) }

        RollupWriter(db).replaceRange(
            from = from.toString(),
            until = until.toString(),
            result = RollupResult(
                sessions = all.sessions.filter { it.dayKey in days },
                hourly = all.hourly.filter { it.date in days },
                daily = all.daily.filter { it.dayKey in days },
                days = all.days.filter { it.dayKey in days },
            ),
            comms = CommsRollup.build(notifications, zoneId).filter { it.date in days }.map {
                CommsDailyEntity(it.date, it.contactId, it.appPkg, it.msgCount, it.byHourJson)
            },
        )
    }

    /** Re-clusters all location fixes. Background only: nothing on screen waits for it. */
    suspend fun runPlaces() = mutex.withLock {
        val zoneId = zone()
        val fixes = db.eventDao().ofType(EventType.LOCATION_FIX).mapNotNull { event ->
            event.payload?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.takeIf { it.has("lat") && it.has("lon") }
                ?.let { GeoFix(it.getDouble("lat"), it.getDouble("lon"), event.ts) }
        }
        if (fixes.isEmpty()) return@withLock
        val placed = PlaceResolver(db).assignFixes(fixes, zoneId)
        RollupWriter(db).replacePlaces(
            PlaceRollup.build(placed, zoneId).map {
                PlaceDailyEntity(it.date, it.placeId, it.arrivalTs, it.departTs, it.dwellSeconds)
            },
            PlaceRollup.visits(placed).map { PlaceVisitEntity(placeId = it.placeId, startTs = it.startTs, endTs = it.endTs) },
        )
    }

    companion object {
        /** Bump when rollup rules change; the next run rebuilds the full history. */
        const val RULES_VERSION = 2L
        private const val VERSION_KEY = "rollup.rules_version"
        private const val THROUGH_KEY = "rollup.through"
        private const val CHUNK_DAYS = 14L
        private const val EDGE_HOURS = 6L
    }
}
