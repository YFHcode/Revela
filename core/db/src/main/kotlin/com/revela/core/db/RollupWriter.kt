package com.revela.core.db

import androidx.room.withTransaction
import com.revela.core.model.RollupResult

/** Atomically replaces rollup rows for a range of days; everything outside it is untouched. */
class RollupWriter(private val db: RevelaDatabase) {

    /** Rows of [result] and [comms] must already be limited to [from] (inclusive) .. [until] (exclusive). */
    suspend fun replaceRange(
        from: String,
        until: String,
        result: RollupResult,
        comms: List<CommsDailyEntity>,
    ) {
        db.withTransaction {
            db.sessionDao().clear(from, until)
            db.usageHourlyDao().clear(from, until)
            db.usageDailyDao().clear(from, until)
            db.daySummaryDao().clear(from, until)
            db.commsDailyDao().clear(from, until)

            db.sessionDao().insertAll(result.sessions.map { it.toEntity() })
            db.usageHourlyDao().insertAll(result.hourly.map { it.toEntity() })
            db.usageDailyDao().insertAll(result.daily.map { it.toEntity() })
            db.daySummaryDao().insertAll(result.days.map { it.toEntity() })
            db.commsDailyDao().insertAll(comms)
        }
    }

    suspend fun replacePlaces(places: List<PlaceDailyEntity>, visits: List<PlaceVisitEntity>) {
        db.withTransaction {
            db.placeVisitDao().clear()
            db.placeVisitDao().insertAll(visits)
            db.placeDailyDao().clear()
            db.placeDailyDao().insertAll(places)
        }
    }
}
