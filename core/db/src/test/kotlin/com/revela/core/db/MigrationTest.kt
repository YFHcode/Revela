package com.revela.core.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Opens a populated database of every past version through the production
 * builder. Room runs the migrations and validates the resulting schema on open.
 * Uses plain SQLite: SQLCipher's native library does not load on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val schemaDir = File("schemas/${RevelaDatabase::class.java.name}")
    private val versions = schemaDir.listFiles().orEmpty()
        .map { it.nameWithoutExtension.toInt() }.sorted()

    @Test
    fun `every version has an exported schema`() {
        assertTrue(versions.isNotEmpty())
        assertEquals((1..versions.last()).toList(), versions)
    }

    @Test
    fun `every version upgrades without losing data`() = versions.forEach { version ->
        val name = "from-$version.db"
        createDatabase(name, version)

        val db = DatabaseFactory.builder(context, name).build()
        try {
            runBlocking {
                val label = "from v$version"
                assertEquals(label, versions.last(), db.openHelper.writableDatabase.version)
                assertEquals(label, listOf(1000L, 2000L), db.eventDao().between(0, Long.MAX_VALUE, emptyList()).map { it.ts })
                assertEquals(label, 2000L, db.watermarkDao().value("usage"))
                assertEquals(label, "Ada", db.trackedEntityDao().byId(7)?.displayName)

                val insights = db.insightDao().feed().first()
                assertEquals(label, setOf("one", "two"), insights.map { it.text }.toSet())
                assertEquals(label, 2, insights.map { it.dedupeKey }.toSet().size)
                assertNotNull(label, insights.single { it.pinned && it.text == "one" })
            }
        } finally {
            db.close()
        }
    }

    /** Builds a database exactly as [version] of the app would have, plus user data. */
    private fun createDatabase(name: String, version: Int) {
        val schema = JSONObject(File(schemaDir, "$version.json").readText()).getJSONObject("database")
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val table = tables.getJSONObject(i)
                fun run(sql: String) =
                    db.execSQL(sql.replace("\${TABLE_NAME}", table.getString("tableName")))
                run(table.getString("createSql"))
                val indices = table.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) run(indices.getJSONObject(j).getString("createSql"))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))

            for (ts in listOf(1000, 2000)) {
                db.execSQL("INSERT INTO events (ts, type, source) VALUES ($ts, 'SCREEN_ON', 'USAGE_STATS')")
            }
            db.execSQL("INSERT INTO watermarks (`key`, value) VALUES ('usage', 2000)")
            db.execSQL("INSERT INTO entities (id, kind, display_name) VALUES (7, 'CONTACT', 'Ada')")
            // dedupe_key arrived in v3.
            val (column, one, two) =
                if (version >= 3) Triple(", dedupe_key", ", 'k1'", ", 'k2'") else Triple("", "", "")
            val columns = "created_ts, type, confidence, window_start, window_end, stat_payload, " +
                "text, dismissed, pinned$column"
            db.execSQL("INSERT INTO insights ($columns) VALUES (1, 't', 0.9, 0, 1, '{}', 'one', 0, 1$one)")
            db.execSQL("INSERT INTO insights ($columns) VALUES (2, 't', 0.9, 0, 1, '{}', 'two', 0, 0$two)")
            db.version = version
        }
    }
}
