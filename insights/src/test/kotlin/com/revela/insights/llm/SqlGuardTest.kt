package com.revela.insights.llm

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File

class SqlGuardTest {

    @Test
    fun `plain select over a rollup table is allowed`() {
        assertNull(SqlGuard.validate("SELECT date, total_screen_time_s FROM day_summary ORDER BY date"))
        assertNull(SqlGuard.validate("select app_pkg, sum(total_seconds) from usage_daily group by app_pkg;"))
        assertNull(
            SqlGuard.validate(
                "SELECT d.date, u.app_pkg FROM day_summary d JOIN usage_daily u ON d.date = u.date",
            ),
        )
    }

    @Test
    fun `the raw event log is never queryable`() {
        assertNotNull(SqlGuard.validate("SELECT * FROM events"))
        assertNotNull(SqlGuard.validate("SELECT * FROM day_summary JOIN events ON 1=1"))
        assertNotNull(SqlGuard.validate("SELECT (SELECT count(*) FROM events)"))
    }

    @Test
    fun `writes and schema statements are rejected`() {
        assertNotNull(SqlGuard.validate("DELETE FROM day_summary"))
        assertNotNull(SqlGuard.validate("DROP TABLE insights"))
        assertNotNull(SqlGuard.validate("INSERT INTO insights VALUES (1)"))
        assertNotNull(SqlGuard.validate("PRAGMA table_info(day_summary)"))
        assertNotNull(SqlGuard.validate("SELECT 1; DELETE FROM day_summary"))
    }

    @Test
    fun `other internal tables are rejected`() {
        assertNotNull(SqlGuard.validate("SELECT * FROM watermarks"))
        assertNotNull(SqlGuard.validate("SELECT * FROM llm_audit"))
    }

    @Test
    fun `name-bearing tables are never queryable (D4)`() {
        assertNotNull(SqlGuard.validate("SELECT text FROM insights"))
        assertNotNull(SqlGuard.validate("SELECT * FROM comms_daily"))
        assertNotNull(SqlGuard.validate("SELECT * FROM place_daily"))
        assertNotNull(SqlGuard.validate("SELECT * FROM sessions, place_visits"))
        assertNotNull(SqlGuard.validate("SELECT * FROM sessions, day_signals"))
        assertNotNull(SqlGuard.validate("SELECT * FROM sessions, experiments"))
        assertNotNull(SqlGuard.validate("SELECT * FROM day_summary JOIN insights ON 1=1"))
    }

    @Test
    fun `comparing two periods with WITH is allowed`() {
        assertNull(
            SqlGuard.validate(
                "WITH a AS (SELECT app_pkg, avg(total_seconds) s FROM usage_daily WHERE date >= '2026-12-01' GROUP BY app_pkg), " +
                    "b(app_pkg, s) AS (SELECT app_pkg, avg(total_seconds) FROM usage_daily WHERE date < '2026-12-01' GROUP BY 1) " +
                    "SELECT a.app_pkg, a.s - b.s FROM a JOIN b USING (app_pkg) ORDER BY 2 DESC",
            ),
        )
    }

    @Test
    fun `WITH opens no way around the rules`() {
        assertNotNull(SqlGuard.validate("WITH a AS (SELECT * FROM events) SELECT * FROM a, day_summary"))
        assertNotNull(SqlGuard.validate("WITH a AS (SELECT 1 FROM day_summary) SELECT * FROM a JOIN people"))
        assertNotNull(SqlGuard.validate("WITH a AS (SELECT date FROM day_summary) DELETE FROM day_summary"))
        assertNotNull(SqlGuard.validate("WITH RECURSIVE a(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM a) SELECT * FROM a, day_summary"))
        assertNotNull(SqlGuard.validate("SELECT * FROM day_summary, sqlite_master"))
        assertNotNull(SqlGuard.validate("SELECT * FROM day_summary, pragma_table_info('sessions')"))
    }

    @Test
    fun `every table is either allowed or forbidden`() {
        val latest = File("../core/db/schemas/com.revela.core.db.RevelaDatabase").listFiles()!!.maxBy { it.nameWithoutExtension.toInt() }
        val entities = JSONObject(latest.readText()).getJSONObject("database").getJSONArray("entities")
        val tables = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }
        assertTrue(tables.containsAll(SqlGuard.ALLOWED_TABLES))
        // Named after a comma, where only the forbidden words catch it.
        for (table in tables - SqlGuard.ALLOWED_TABLES) assertNotNull(table, SqlGuard.validate("SELECT * FROM sessions, $table"))
    }

    @Test
    fun `tableless selects are rejected`() {
        assertNotNull(SqlGuard.validate("SELECT 1"))
    }
}
