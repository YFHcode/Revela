package com.revela.core.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

object DatabaseFactory {

    internal const val DB_NAME = "revela.db"

    fun create(context: Context): RevelaDatabase {
        System.loadLibrary("sqlcipher")
        val passphrase = DbKeyManager(context.applicationContext).getOrCreatePassphrase()
        return builder(context.applicationContext, DB_NAME)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .build()
    }

    /**
     * Everything except encryption, so tests exercise the real upgrade path.
     *
     * Never add a destructive fallback here: the raw event log is the user's
     * baseline and cannot be collected again. A missing migration must fail
     * loudly (and in MigrationTest) rather than erase it.
     */
    internal fun builder(context: Context, name: String): RoomDatabase.Builder<RevelaDatabase> =
        Room.databaseBuilder(context, RevelaDatabase::class.java, name)
            .addMigrations(*Migrations.ALL)
}
