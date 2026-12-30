package com.revela.core.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Hand-written migrations, for changes Room cannot derive. Purely additive
 * steps are `autoMigrations` on [RevelaDatabase].
 */
internal object Migrations {

    /** v3 added a required, unique `insights.dedupe_key`; old rows get one from their id. */
    private val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `insights` ADD COLUMN `dedupe_key` TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE `insights` SET `dedupe_key` = 'legacy:' || `id`")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_insights_dedupe_key` " +
                    "ON `insights` (`dedupe_key`)",
            )
        }
    }

    val ALL = arrayOf<Migration>(MIGRATION_2_3)
}
