package com.revela.core.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * To change the schema: bump [Database.version], add an [AutoMigration] (or a
 * hand-written one in [Migrations]), build, and commit the new file under
 * `core/db/schemas`. Never edit the schema files of earlier versions.
 */
@Database(
    entities = [
        EventEntity::class,
        WatermarkEntity::class,
        TrackedEntity::class,
        InsightEntity::class,
        SessionEntity::class,
        UsageHourlyEntity::class,
        UsageDailyEntity::class,
        DaySummaryEntity::class,
        LlmAuditEntity::class,
        CommsDailyEntity::class,
        PlaceDailyEntity::class,
        PlaceVisitEntity::class,
        DaySignalEntity::class,
        ModeEntity::class,
        ExperimentEntity::class,
        SiteVisitEntity::class,
        IgnoredSiteEntity::class,
    ],
    version = RevelaDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        // 2 -> 3 is in Migrations.kt
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
    ],
)
abstract class RevelaDatabase : RoomDatabase() {
    abstract fun eventDao(): EventDao
    abstract fun watermarkDao(): WatermarkDao
    abstract fun trackedEntityDao(): TrackedEntityDao
    abstract fun insightDao(): InsightDao
    abstract fun sessionDao(): SessionDao
    abstract fun usageHourlyDao(): UsageHourlyDao
    abstract fun usageDailyDao(): UsageDailyDao
    abstract fun daySummaryDao(): DaySummaryDao
    abstract fun llmAuditDao(): LlmAuditDao
    abstract fun commsDailyDao(): CommsDailyDao
    abstract fun placeDailyDao(): PlaceDailyDao
    abstract fun placeVisitDao(): PlaceVisitDao
    abstract fun daySignalDao(): DaySignalDao
    abstract fun experimentDao(): ExperimentDao
    abstract fun siteDao(): SiteDao

    companion object {
        const val VERSION = 10
    }
}
