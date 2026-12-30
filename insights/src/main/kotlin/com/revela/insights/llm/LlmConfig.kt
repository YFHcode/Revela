package com.revela.insights.llm

import android.content.Context

/** LLM-layer settings (Q2/Q3): user-supplied OpenAI key, kill switch, models. */
class LlmConfig(
    context: Context,
    private val secret: Secret = SecretStore(context, "revela_openai_key", "revela_llm_secret"),
) {

    private val prefs = context.getSharedPreferences("revela_llm", Context.MODE_PRIVATE)

    var apiKey: String?
        get() = secret.get()
        set(value) = secret.set(value)

    /** Master switch for the chat, the only feature that uses the network. */
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    /** User-selected model for the chat. */
    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL)!!
        set(value) = prefs.edit().putString("model", value).apply()

    val queryModel: String get() = model

    val active: Boolean
        get() = enabled && !apiKey.isNullOrBlank()

    fun clear() {
        secret.set(null)
        prefs.edit().clear().apply()
    }

    companion object {
        const val DEFAULT_MODEL = "gpt-4o-mini"
    }
}
