package com.revela.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.revela.core.model.CollectorSource
import com.revela.core.model.EventType
import kotlinx.coroutines.flow.Flow

@Dao
interface EventDao {
    @Insert
    suspend fun insertAll(events: List<EventEntity>)

    @Query("SELECT * FROM events ORDER BY ts DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<EventEntity>>

    @Query("SELECT MIN(ts) FROM events WHERE type = :type")
    suspend fun oldestTs(type: EventType): Long?

    @Query("SELECT MAX(ts) FROM events WHERE type = :type")
    suspend fun newestTs(type: EventType): Long?

    @Query("SELECT * FROM events WHERE ts >= :fromTs AND ts < :toTs AND type NOT IN (:excluded) ORDER BY ts, id")
    suspend fun between(fromTs: Long, toTs: Long, excluded: List<EventType>): List<EventEntity>

    @Query("SELECT * FROM events WHERE ts BETWEEN :fromTs AND :toTs AND source = :source")
    suspend fun from(source: CollectorSource, fromTs: Long, toTs: Long): List<EventEntity>

    @Query("SELECT * FROM events WHERE type = :type ORDER BY ts")
    suspend fun ofType(type: EventType): List<EventEntity>

    @Query("SELECT * FROM events WHERE type = :type AND ts >= :fromTs ORDER BY ts")
    suspend fun ofTypeSince(type: EventType, fromTs: Long): List<EventEntity>

    @Query("DELETE FROM events WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)
}

@Dao
interface SessionDao {
    @Insert
    suspend fun insertAll(sessions: List<SessionEntity>)

    @Query("DELETE FROM sessions WHERE day_key >= :from AND day_key < :until")
    suspend fun clear(from: String, until: String)

    @Query("SELECT * FROM sessions WHERE day_key >= :from ORDER BY start_ts")
    suspend fun since(from: String): List<SessionEntity>
}

@Dao
interface UsageHourlyDao {
    @Insert
    suspend fun insertAll(rows: List<UsageHourlyEntity>)

    @Query("DELETE FROM usage_hourly WHERE date >= :from AND date < :until")
    suspend fun clear(from: String, until: String)

    @Query("SELECT * FROM usage_hourly WHERE date >= :minDate")
    fun since(minDate: String): Flow<List<UsageHourlyEntity>>
}

@Dao
interface UsageDailyDao {
    @Insert
    suspend fun insertAll(rows: List<UsageDailyEntity>)

    @Query("DELETE FROM usage_daily WHERE date >= :from AND date < :until")
    suspend fun clear(from: String, until: String)

    @Query("SELECT * FROM usage_daily ORDER BY date")
    suspend fun all(): List<UsageDailyEntity>
}

@Dao
interface DaySummaryDao {
    @Insert
    suspend fun insertAll(rows: List<DaySummaryEntity>)

    @Query("DELETE FROM day_summary WHERE date >= :from AND date < :until")
    suspend fun clear(from: String, until: String)

    @Query("SELECT * FROM day_summary ORDER BY date DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<DaySummaryEntity>>

    @Query("SELECT * FROM day_summary ORDER BY date")
    suspend fun all(): List<DaySummaryEntity>
}

@Dao
interface WatermarkDao {
    @Upsert
    suspend fun upsert(watermark: WatermarkEntity)

    @Query("SELECT value FROM watermarks WHERE `key` = :key")
    suspend fun value(key: String): Long?
}

@Dao
interface TrackedEntityDao {
    @Upsert
    suspend fun upsert(entity: TrackedEntity): Long

    @Query("SELECT * FROM entities WHERE kind = :kind")
    suspend fun byKind(kind: EntityKind): List<TrackedEntity>

    @Query("SELECT * FROM entities WHERE kind = :kind ORDER BY display_name")
    fun byKindFlow(kind: EntityKind): Flow<List<TrackedEntity>>

    @Query("SELECT * FROM entities WHERE id = :id")
    suspend fun byId(id: Long): TrackedEntity?

    @Query("UPDATE entities SET display_name = :name, place_label = :label WHERE id = :id")
    suspend fun relabelPlace(id: Long, name: String, label: String)

    /** Refresh a place's centroid without touching its (possibly user-set) name/label. */
    @Query("UPDATE entities SET place_lat = :lat, place_lon = :lon WHERE id = :id")
    suspend fun updatePlaceCentroid(id: Long, lat: Double, lon: Double)

    /** Full removal of one entity's history (D6): raw events, rollups, insights. */
    @Query("DELETE FROM events WHERE entity_id = :id")
    suspend fun deleteEvents(id: Long)

    @Query("DELETE FROM comms_daily WHERE contact_id = :id")
    suspend fun deleteComms(id: Long)

    @Query("DELETE FROM place_daily WHERE place_id = :id")
    suspend fun deletePlaceDaily(id: Long)

    @Query("DELETE FROM place_visits WHERE place_id = :id")
    suspend fun deletePlaceVisits(id: Long)

    /** entity_ids uses a ",id,id," sentinel form so LIKE matches whole ids only. */
    @Query("DELETE FROM insights WHERE entity_ids LIKE '%,' || :id || ',%'")
    suspend fun deleteInsightsFor(id: Long)

    @Query("DELETE FROM modes WHERE member_ids LIKE '%,' || :id || ',%'")
    suspend fun deleteModesFor(id: Long)

    @Query("DELETE FROM entities WHERE id = :id")
    suspend fun deleteEntity(id: Long)
}

@Dao
interface CommsDailyDao {
    @Insert
    suspend fun insertAll(rows: List<CommsDailyEntity>)

    @Query("DELETE FROM comms_daily WHERE date >= :from AND date < :until")
    suspend fun clear(from: String, until: String)

    @Query("SELECT * FROM comms_daily ORDER BY date")
    suspend fun all(): List<CommsDailyEntity>
}

@Dao
interface PlaceDailyDao {
    @Insert
    suspend fun insertAll(rows: List<PlaceDailyEntity>)

    @Query("DELETE FROM place_daily")
    suspend fun clear()

    @Query("SELECT * FROM place_daily ORDER BY date")
    suspend fun all(): List<PlaceDailyEntity>
}

@Dao
interface PlaceVisitDao {
    @Insert
    suspend fun insertAll(rows: List<PlaceVisitEntity>)

    @Query("DELETE FROM place_visits")
    suspend fun clear()

    @Query("SELECT * FROM place_visits WHERE end_ts >= :fromTs ORDER BY start_ts")
    suspend fun since(fromTs: Long): List<PlaceVisitEntity>
}

@Dao
interface DaySignalDao {
    @Upsert
    suspend fun upsert(rows: List<DaySignalEntity>)

    @Query("SELECT * FROM day_signals WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<DaySignalEntity>
}

@Dao
interface SiteDao {
    @Insert
    suspend fun insert(visit: SiteVisitEntity): Long

    @Query("UPDATE site_visits SET end_ts = :endTs WHERE id = :id")
    suspend fun extend(id: Long, endTs: Long)

    @Query("SELECT * FROM site_visits WHERE end_ts >= :from ORDER BY start_ts")
    suspend fun since(from: Long): List<SiteVisitEntity>

    /** Changes whenever anything is recorded or deleted. */
    @Query("SELECT COUNT(*) + TOTAL(end_ts) FROM site_visits")
    fun changes(): Flow<Double>

    @Query("SELECT MIN(start_ts) FROM site_visits")
    fun firstTs(): Flow<Long?>

    @Query("DELETE FROM site_visits")
    suspend fun deleteAll()

    /** The time stays known as spent in the browser; the site does not. */
    @Query("UPDATE site_visits SET host = '', is_private = 0 WHERE host = :host")
    suspend fun forget(host: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun ignore(site: IgnoredSiteEntity)

    @Query("DELETE FROM ignored_sites WHERE host = :host")
    suspend fun stopIgnoring(host: String)

    @Query("SELECT host FROM ignored_sites ORDER BY host")
    fun ignored(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM ignored_sites WHERE host = :host)")
    suspend fun isIgnored(host: String): Boolean
}

@Dao
interface InsightDao {
    @Insert
    suspend fun insert(insight: InsightEntity): Long

    @Query("SELECT * FROM insights WHERE dedupe_key = :key LIMIT 1")
    suspend fun byDedupeKey(key: String): InsightEntity?

    /**
     * Refresh numbers/text of an existing insight, preserving created_ts and
     * pin/dismiss state.
     */
    @Query(
        "UPDATE insights SET stat_payload = :payload, text = :text, confidence = :confidence, " +
            "window_start = :windowStart, window_end = :windowEnd, llm_text = NULL WHERE id = :id",
    )
    suspend fun refresh(
        id: Long,
        payload: String,
        text: String,
        confidence: Double,
        windowStart: Long,
        windowEnd: Long,
    )

    /** Drop insights the latest analysis no longer supports; the user's pins and dismissals stay. */
    @Query("DELETE FROM insights WHERE dismissed = 0 AND pinned = 0 AND dedupe_key NOT IN (:current)")
    suspend fun deleteStale(current: List<String>)

    /** Everything that names [text], pinned or not. */
    @Query("DELETE FROM insights WHERE instr(dedupe_key, :text) OR instr(stat_payload, :text) OR instr(text, :text)")
    suspend fun deleteNaming(text: String)

    @Query("SELECT * FROM insights WHERE dismissed = 0 ORDER BY pinned DESC, confidence DESC")
    fun feed(): Flow<List<InsightEntity>>

    @Query("SELECT * FROM insights WHERE verdict = 'WRONG' ORDER BY id")
    fun markedWrong(): Flow<List<InsightEntity>>

    @Query("SELECT dedupe_key FROM insights WHERE verdict = :verdict")
    suspend fun keysWith(verdict: Verdict): List<String>

    @Query("UPDATE insights SET dismissed = 1 WHERE id = :id")
    suspend fun dismiss(id: Long)

    /** Null takes an earlier verdict back; the finding then shows again. */
    @Query("UPDATE insights SET verdict = :verdict, dismissed = COALESCE(:verdict = 'WRONG', 0) WHERE id = :id")
    suspend fun judge(id: Long, verdict: Verdict?)

    @Query("UPDATE insights SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)
}

@Dao
interface LlmAuditDao {
    @Insert
    suspend fun insert(row: LlmAuditEntity)

    @Query("SELECT * FROM llm_audit ORDER BY ts DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<LlmAuditEntity>>

    @Query("DELETE FROM llm_audit")
    suspend fun clear()
}

@Dao
interface ExperimentDao {
    @Insert
    suspend fun insert(experiment: ExperimentEntity): Long

    @Update
    suspend fun update(experiment: ExperimentEntity)

    @Query("DELETE FROM experiments WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM experiments WHERE app_pkg LIKE :key OR target_pkg LIKE :key")
    suspend fun deleteAbout(key: String)

    @Query("SELECT * FROM experiments ORDER BY id")
    fun all(): Flow<List<ExperimentEntity>>
}
