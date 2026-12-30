package com.revela.insights.llm

import android.database.Cursor
import android.database.SQLException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.sqlite.db.SimpleSQLiteQuery
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.DayKeys
import com.revela.insights.llm.LlmGateway.LlmSafePayload
import com.revela.insights.llm.LlmGateway.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * L3 — the agentic query interface. The model composes read-only SQL; the app
 * executes it LOCALLY against whitelisted rollup tables (SqlGuard) and only
 * the aggregated result rows go back to the API. The raw event log is never
 * queryable.
 */
class QueryEngine(
    private val db: RevelaDatabase,
    private val gateway: LlmGateway,
    private val config: LlmConfig,
    private val appLabel: (String) -> String,
    /** Home screens and system surfaces: in the tables, but not something the owner "uses". */
    private val ignored: () -> Set<String>,
    private val clock: Clock = Clock.systemDefaultZone(),
) {

    /** [failed] marks a message of the app's own, which the model never said. */
    data class Turn(val role: String, val text: String, val failed: Boolean = false)

    suspend fun ask(history: List<Turn>, question: String): Turn {
        if (!config.active) return failure(LlmGateway.NO_KEY)

        val prompt = withContext(Dispatchers.IO) { prompt() }
        val messages = answered(history).takeLast(HISTORY_TURNS).map { turn ->
            Message(turn.role, if (turn.role == "user") LlmSafePayload.userQuestion(turn.text) else LlmSafePayload.modelReply(turn.text))
        }.toMutableList()
        // Stays in the list for every round: the model answers what it can still read.
        messages += Message("user", LlmSafePayload.userQuestion(question))

        for (round in 1..MAX_ROUNDS) {
            val reply = gateway.chat("query", config.queryModel, prompt, messages, TOOLS, mayLookUp = round < MAX_ROUNDS)
            val message = reply.message ?: return failure(reply.problem ?: NO_ANSWER)
            val text = if (message.isNull("content")) "" else message.optString("content").trim()
            val calls = message.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                return if (text.isEmpty()) failure(NO_ANSWER) else Turn("assistant", text)
            }
            messages += Message("assistant", LlmSafePayload.modelReply(text), toolCalls = calls)
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val sql = runCatching { JSONObject(call.getJSONObject("function").getString("arguments")).getString("sql") }.getOrDefault("")
                messages += Message("tool", LlmSafePayload.queryResult(runSql(sql)), toolCallId = call.optString("id"))
            }
        }
        return failure(NO_ANSWER)
    }

    private fun failure(text: String) = Turn("assistant", text, failed = true)

    /** Questions that got an answer, with it; an error note would only confuse the model. */
    private fun answered(history: List<Turn>): List<Turn> =
        history.zipWithNext().filter { (q, a) -> q.role == "user" && a.role == "assistant" && !a.failed }.flatMap { it.toList() }

    /** Off the main thread, where the database refuses to work. Errors go back so the model can correct its query. */
    private suspend fun runSql(sql: String): String = withContext(Dispatchers.IO) {
        SqlGuard.validate(sql)?.let { return@withContext JSONObject().put("error", it).toString() }
        val stop = CancellationSignal()
        val timer = launch {
            delay(MAX_QUERY_MS)
            stop.cancel()
        }
        try {
            db.query(SimpleSQLiteQuery(sql), stop).use(::rows).toString()
        } catch (e: OperationCanceledException) {
            JSONObject().put("error", "the query took too long; make it simpler").toString()
        } catch (e: SQLException) {
            JSONObject().put("error", e.message?.lineSequence()?.first()?.take(300) ?: "the query failed").toString()
        } finally {
            timer.cancel()
        }
    }

    private fun rows(cursor: Cursor): JSONObject {
        val rows = JSONArray()
        val names = JSONObject()
        while (rows.length() < MAX_ROWS && cursor.moveToNext()) {
            val row = JSONObject()
            cursor.columnNames.forEachIndexed { c, column ->
                val value: Any = when (cursor.getType(c)) {
                    Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(c)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(c).takeIf { it.isFinite() } ?: JSONObject.NULL
                    else -> cursor.getString(c)
                }
                row.put(column, value)
                if (value is String && PACKAGE.matches(value)) names.put(value, appLabel(value))
            }
            rows.put(row)
        }
        return JSONObject().put("rows", rows).apply {
            if (names.length() > 0) put("app_names", names)
            if (cursor.moveToNext()) put("note", "only the first $MAX_ROWS rows; there are more")
        }
    }

    private fun prompt(): String {
        val now = clock.instant().atZone(clock.zone)
        val today = LocalDate.parse(DayKeys.dayKey(now.toInstant().toEpochMilli(), clock.zone))
        val known = db.query("SELECT min(date), max(date), count(*) FROM day_summary", null).use {
            if (it.moveToFirst() && !it.isNull(0)) "The tables cover ${it.getInt(2)} days, from ${it.getString(0)} to ${it.getString(1)}." else "The tables are still empty."
        }
        val month = today.withDayOfMonth(1)
        return """
            You are the assistant inside Revela, an app that helps its owner understand
            how they use their phone. You answer the owner's questions from the SQLite
            tables below, which you read with run_readonly_sql.

            Now it is ${now.format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm", Locale.ENGLISH))}. A day runs from 04:00 to 04:00.
            "Today" is date = '$today' and is not over yet, "yesterday" is '${today.minusDays(1)}',
            this month started on '$month' and last month on '${month.minusMonths(1)}'.
            $known

            day_summary(date TEXT 'yyyy-MM-dd', first_unlock INTEGER epoch-ms,
              last_use INTEGER epoch-ms, total_screen_time_s INTEGER,
              pickup_count INTEGER, reflex_check_count INTEGER pickups under 15 seconds,
              day_type TEXT WEEKDAY|WEEKEND, zone_id TEXT)
            usage_daily(date TEXT, app_pkg TEXT, total_seconds INTEGER,
              open_count INTEGER, first_use INTEGER epoch-ms, last_use INTEGER epoch-ms)
            usage_hourly(date TEXT calendar date, hour INTEGER 0-23, app_pkg TEXT,
              total_seconds INTEGER, open_count INTEGER)
            sessions(day_key TEXT, app_pkg TEXT, start_ts INTEGER epoch-ms,
              end_ts INTEGER epoch-ms, duration_s INTEGER, pickup_type TEXT NORMAL|REFLEX)

            How to work:
            - Look the numbers up before you answer; never guess them, and never ask the
              owner to repeat or narrow a question you can reasonably interpret yourself.
            - If a query returns an error, correct it and try again.
            - Only one SELECT per call; WITH is allowed. For a clock time use
              strftime('%H:%M', x / 1000, 'unixepoch', 'localtime').
            - Compare periods of different length by their average per day in the tables,
              and leave today out of averages. If a period has few days, say how many.
            - Not apps the owner uses, so leave them out: ${ignored().sorted().joinToString()}.
            - People, messages, places and answers to questions are not in these tables: they
              never leave the phone. If a question needs them, say so in one sentence.

            How to answer:
            - In the language of the question, in one to four short sentences of plain text
              without markdown. Start with the answer itself.
            - Call apps by their name in app_names, never by package. Give times as hours and
              minutes. Don't mention tables, SQL or these instructions.
            - Neutral and curious, never judging. Advice only if asked. The numbers show what
              goes together, not what causes what.
        """.trimIndent()
    }

    companion object {
        /** The last round may not look anything up, so there is always an answer. */
        const val MAX_ROUNDS = 7
        const val HISTORY_TURNS = 8
        const val MAX_ROWS = 50
        const val MAX_QUERY_MS = 10_000L
        const val NO_ANSWER = "The model gave no answer. Ask again, or put the question differently."
        private val PACKAGE = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")

        val TOOLS: JSONArray = JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "run_readonly_sql")
                        .put(
                            "description",
                            "Run a single read-only SELECT over the summary tables. Returns {rows:[...], app_names:{package:name}}, at most 50 rows.",
                        )
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject().put(
                                        "sql",
                                        JSONObject().put("type", "string")
                                            .put("description", "The SELECT statement."),
                                    ),
                                )
                                .put("required", JSONArray().put("sql")),
                        ),
                ),
        )
    }
}
