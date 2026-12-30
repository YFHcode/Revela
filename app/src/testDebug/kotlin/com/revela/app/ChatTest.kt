package com.revela.app

import android.os.Looper
import androidx.room.Room
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.AppPackages
import com.revela.insights.llm.LlmConfig
import com.revela.insights.llm.LlmGateway
import com.revela.insights.llm.LlmGateway.Response
import com.revela.insights.llm.QueryEngine
import com.revela.insights.llm.QueryEngine.Turn
import com.revela.insights.llm.Secret
import com.revela.pipeline.RollupRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId

/** The chat against a stand-in for OpenAI: what is sent in each round, and what comes back to the owner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val now = LocalDateTime.parse("2026-12-30T16:06")
    private val app = RuntimeEnvironment.getApplication()

    // Like the real one, this database refuses the main thread.
    private val db = Room.inMemoryDatabaseBuilder(app, RevelaDatabase::class.java).build()
    private val config = LlmConfig(app, object : Secret {
        override fun get() = "test"
        override fun set(value: String?) = Unit
    })
    private val sent = mutableListOf<JSONObject>()

    @Before
    fun fill() = runBlocking {
        withContext(Dispatchers.IO) {
            SimulatedPhone(zone, now, 70).fill(db)
            RollupRunner(db, { AppPackages.SYSTEM_UI + "com.miui.home" }).runOnce()
        }
    }

    @After
    fun close() = db.close()

    private fun engine(vararg answers: Response) = QueryEngine(
        db,
        LlmGateway(config, db) { _, body ->
            sent += JSONObject(body)
            answers[minOf(sent.size, answers.size) - 1]
        },
        config,
        AppPackages::fallbackName,
        { setOf("com.miui.home") },
        Clock.fixed(now.atZone(zone).toInstant(), zone),
    )

    private fun message(json: JSONObject) = Response(200, JSONObject().put("choices", JSONArray().put(JSONObject().put("message", json))).toString())
    private fun says(text: String) = message(JSONObject().put("role", "assistant").put("content", text))
    private fun looksUp(vararg sql: String) = message(
        JSONObject().put("role", "assistant").put("content", JSONObject.NULL).put(
            "tool_calls",
            JSONArray(sql.mapIndexed { i, q ->
                JSONObject().put("id", "call$i").put("type", "function")
                    .put("function", JSONObject().put("name", "run_readonly_sql").put("arguments", JSONObject().put("sql", q).toString()))
            }),
        ),
    )

    private fun messages(round: Int) = sent[round].getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun result(round: Int) = JSONObject(messages(round).last { it.getString("role") == "tool" }.getString("content"))

    /** The screen asks from the main thread. */
    private fun ask(engine: QueryEngine, question: String, history: List<Turn> = emptyList()): Turn {
        assertEquals(Looper.getMainLooper().thread, Thread.currentThread())
        return runBlocking { engine.ask(history, question) }
    }

    @Test
    fun `the question is still there when the numbers come back`() {
        val history = listOf(Turn("user", "Which app grew the most this month?"), Turn("assistant", "YouTube."))
        val answer = ask(
            engine(looksUp("SELECT total_screen_time_s FROM day_summary WHERE date = '2026-12-30'"), says("5 hours.")),
            "how much time I used my phone today", history,
        )
        assertEquals(Turn("assistant", "5 hours."), answer)
        assertEquals(2, sent.size)
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "tool"), messages(1).map { it.getString("role") })
        assertEquals("how much time I used my phone today", messages(1).last { it.getString("role") == "user" }.getString("content"))
        assertEquals("call0", messages(1).last().getString("tool_call_id"))
    }

    @Test
    fun `the numbers really arrive`() {
        ask(engine(looksUp("SELECT total_screen_time_s FROM day_summary WHERE date = '2026-12-30'"), says("ok")), "today?")
        assertTrue(result(1).getJSONArray("rows").getJSONObject(0).getLong("total_screen_time_s") > 0)
    }

    @Test
    fun `months can be compared, and apps have their names`() {
        ask(
            engine(
                looksUp(
                    "WITH a AS (SELECT app_pkg, sum(total_seconds) / 29.0 s FROM usage_daily WHERE date BETWEEN '2026-12-01' AND '2026-12-29' GROUP BY 1), " +
                        "b AS (SELECT app_pkg, sum(total_seconds) / 30.0 s FROM usage_daily WHERE date BETWEEN '2026-11-01' AND '2026-11-30' GROUP BY 1) " +
                        "SELECT a.app_pkg, a.s - b.s AS more FROM a JOIN b USING (app_pkg) ORDER BY more DESC",
                    "SELECT strftime('%H:%M', first_unlock / 1000, 'unixepoch', 'localtime') t FROM day_summary WHERE date = '2026-12-29'",
                ),
                says("ok"),
            ),
            "Which app grew the most this month?",
        )
        val tools = messages(1).filter { it.getString("role") == "tool" }.map { JSONObject(it.getString("content")) }
        assertTrue(tools[0].getJSONArray("rows").length() > 1)
        assertEquals("YouTube", tools[0].getJSONObject("app_names").getString("com.google.android.youtube"))
        assertTrue(Regex("0[4-9]:\\d\\d").matches(tools[1].getJSONArray("rows").getJSONObject(0).getString("t")))
    }

    @Test
    fun `the model is told the date and what the tables cover`() {
        ask(engine(says("ok")), "hello")
        val prompt = messages(0).first().getString("content")
        for (part in listOf("Wednesday 2026-12-30 16:06", "'2026-12-30'", "'2026-12-29'", "'2026-12-01'", "'2026-11-01'", "to 2026-12-30.", "com.miui.home")) {
            assertTrue(part, part in prompt)
        }
    }

    @Test
    fun `a wrong query comes back with its reason, a forbidden one unread`() {
        ask(engine(looksUp("SELECT minutes FROM day_summary"), looksUp("SELECT * FROM events"), says("ok")), "q")
        assertTrue("no such column: minutes" in result(1).getString("error"))
        assertEquals("'events' is not allowed", result(2).getString("error"))
    }

    @Test
    fun `it ends with an answer even if the model keeps looking things up`() {
        val lookUp = looksUp("SELECT count(*) FROM day_summary")
        ask(engine(lookUp, lookUp, lookUp, lookUp, lookUp, lookUp, says("70 days.")), "q").let { assertEquals("70 days.", it.text) }
        assertEquals("none", sent.last().getString("tool_choice"))
        assertFalse(sent.dropLast(1).any { it.has("tool_choice") })
    }

    @Test
    fun `problems are named and not repeated to the model`() {
        fun problem(code: Int, error: String = "") = ask(engine(Response(code, """{"error":{"code":"$error"}}""")), "q")
        assertTrue("key" in problem(401).text)
        assertTrue("credit" in problem(429, "insufficient_quota").text)
        assertTrue("Wait" in problem(429, "rate_limit_exceeded").text)
        assertTrue("model" in problem(404, "model_not_found").text)
        val offline = QueryEngine(db, LlmGateway(config, db) { _, _ -> throw IOException() }, config, { it }, { emptySet() })
        val failed = ask(offline, "q")
        assertTrue("internet" in failed.text)

        sent.clear()
        ask(engine(says("ok")), "again", listOf(Turn("user", "q"), failed))
        assertEquals(listOf("system", "user"), messages(0).map { it.getString("role") })
    }
}
