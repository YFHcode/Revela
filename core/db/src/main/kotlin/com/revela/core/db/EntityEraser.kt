package com.revela.core.db

import androidx.room.withTransaction
import com.revela.core.model.EventType
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Full removal of one contact/place and everything derived from it (D6):
 * raw events, comms/place rollups, insights that mention it, and the entity
 * row — all in one transaction. Lives in :core:db so the room-ktx
 * `withTransaction` extension stays encapsulated here.
 */
class EntityEraser(private val db: RevelaDatabase) {

    suspend fun erase(id: Long) {
        db.withTransaction {
            val dao = db.trackedEntityDao()
            dao.byId(id)?.let { eraseFixes(it) }
            dao.deletePlaceVisits(id)
            dao.deleteEvents(id)
            dao.deleteComms(id)
            dao.deletePlaceDaily(id)
            dao.deleteInsightsFor(id)
            dao.deleteModesFor(id)
            dao.deleteEntity(id)
        }
    }

    /** Location fixes carry no place id, so a place would be found again unless those around it go too. */
    private suspend fun eraseFixes(place: TrackedEntity) {
        val lat = place.placeLat ?: return
        val lon = place.placeLon ?: return
        val nearby = db.eventDao().ofType(EventType.LOCATION_FIX).filter { event ->
            val fix = runCatching { JSONObject(event.payload!!) }.getOrNull() ?: return@filter false
            val north = (fix.optDouble("lat") - lat) * METERS_PER_DEGREE
            val east = (fix.optDouble("lon") - lon) * METERS_PER_DEGREE * cos(Math.toRadians(lat))
            hypot(north, east) <= RADIUS_M
        }
        nearby.map { it.id }.chunked(500).forEach { db.eventDao().delete(it) }
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_320.0
        const val RADIUS_M = 200.0
    }
}
