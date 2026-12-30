package com.revela.insights.llm

import com.revela.core.db.LlmAuditEntity
import com.revela.core.db.RevelaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The single network chokepoint of the entire app (§3.3). Everything sent is
 * audit-logged BEFORE the request, so the "what left the device" screen is
 * complete by construction. Callers build message content exclusively from
 * [LlmSafePayload] values — aggregates, never raw events or content.
 */
class LlmGateway(
    private val config: LlmConfig,
    private val db: RevelaDatabase,
    private val post: (key: String, body: String) -> Response = ::postToOpenAi,
) {

    data class Response(val code: Int, val body: String)

    /** What came back: a [message], or the [problem] in words the owner can act on. */
    data class Reply(val message: JSONObject? = null, val problem: String? = null)

    /** One cleared unit of outbound content. Constructible only from aggregates. */
    class LlmSafePayload private constructor(val content: String) {
        companion object {
            /** The user's own typed question. */
            fun userQuestion(question: String) = LlmSafePayload(question)

            /** Something the model itself said earlier in the conversation. */
            fun modelReply(text: String) = LlmSafePayload(text)

            /** Rows from a whitelisted read-only query over rollup tables. */
            fun queryResult(rowsJson: String) = LlmSafePayload(rowsJson)
        }
    }

    /** One turn, in the order the API reads them. [toolCalls] and [toolCallId] tie a lookup to its result. */
    data class Message(
        val role: String,
        val payload: LlmSafePayload,
        val toolCalls: JSONArray? = null,
        val toolCallId: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().put("role", role).put("content", payload.content).apply {
            toolCalls?.let { put("tool_calls", it) }
            toolCallId?.let { put("tool_call_id", it) }
        }
    }

    /** POST /v1/chat/completions. With [mayLookUp] off the model has to answer from what it has. */
    suspend fun chat(
        purpose: String,
        model: String,
        systemPrompt: String,
        messages: List<Message>,
        tools: JSONArray,
        mayLookUp: Boolean = true,
    ): Reply {
        val key = config.apiKey
        if (!config.enabled || key.isNullOrBlank()) return Reply(problem = NO_KEY)

        val messageArray = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        messages.forEach { messageArray.put(it.toJson()) }
        val body = JSONObject().put("model", model).put("messages", messageArray).put("tools", tools)
        if (!mayLookUp) body.put("tool_choice", "none")

        // Audit BEFORE sending: the log can never miss a payload (D4).
        db.llmAuditDao().insert(
            LlmAuditEntity(ts = System.currentTimeMillis(), purpose = purpose, payload = body.toString()),
        )

        return withContext(Dispatchers.IO) {
            try {
                val response = post(key, body.toString())
                if (response.code in 200..299) {
                    Reply(JSONObject(response.body).getJSONArray("choices").getJSONObject(0).getJSONObject("message"))
                } else {
                    Reply(problem = problem(response, model))
                }
            } catch (e: IOException) {
                Reply(problem = "OpenAI could not be reached. Check your internet connection and ask again.")
            } catch (e: JSONException) {
                Reply(problem = "OpenAI sent an answer Revela could not read. Ask again.")
            }
        }
    }

    private fun problem(response: Response, model: String): String {
        val code = runCatching { JSONObject(response.body).getJSONObject("error").optString("code") }.getOrDefault("")
        return when {
            response.code == 401 -> "OpenAI did not accept your key. Check it in Settings, under AI chat."
            code == "insufficient_quota" -> "Your OpenAI account has no credit left. Add some on OpenAI's site, then ask again."
            response.code == 429 -> "OpenAI is limiting how fast you can ask. Wait a minute and ask again."
            response.code in 400..499 -> "The model $model can't answer here (error ${response.code}). Choose another one in Settings, under AI chat."
            else -> "OpenAI has a problem right now (error ${response.code}). Ask again later."
        }
    }

    /**
     * GET /v1/models — the chat-capable models this key can access. Doubles as
     * the key test: null means the key (or network) doesn't work. Sends no
     * user data; still audit-logged for completeness.
     */
    suspend fun listModels(): List<String>? {
        val key = config.apiKey
        if (key.isNullOrBlank()) return null

        db.llmAuditDao().insert(
            LlmAuditEntity(
                ts = System.currentTimeMillis(),
                purpose = "list_models",
                payload = """{"request":"GET /v1/models","body":"none"}""",
            ),
        )

        return withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(MODELS_ENDPOINT).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.setRequestProperty("Authorization", "Bearer $key")
                    if (connection.responseCode !in 200..299) return@runCatching null
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val data = JSONObject(response).getJSONArray("data")
                    buildList {
                        for (i in 0 until data.length()) {
                            val id = data.getJSONObject(i).optString("id")
                            if (isChatModel(id)) add(id)
                        }
                    }.sorted()
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }

    private fun isChatModel(id: String): Boolean =
        (id.startsWith("gpt-") || id.startsWith("chatgpt") || Regex("^o\\d").containsMatchIn(id)) &&
            listOf("audio", "realtime", "transcribe", "tts", "search", "image", "instruct")
                .none { id.contains(it) }

    companion object {
        /** api.openai.com is the only remote host in the codebase — CI enforces this. */
        const val ENDPOINT = "https://api.openai.com/v1/chat/completions"
        const val MODELS_ENDPOINT = "https://api.openai.com/v1/models"
        const val NO_KEY = "The chat needs an OpenAI key. Add it in Settings, under AI chat."

        private fun postToOpenAi(key: String, body: String): Response {
            val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 20_000
                connection.readTimeout = 90_000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $key")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                return Response(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                connection.disconnect()
            }
        }
    }
}
