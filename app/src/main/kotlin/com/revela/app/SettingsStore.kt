package com.revela.app

import android.content.Context
import com.revela.analysis.CheckInKind
import com.revela.analysis.CheckInQuestion

/** App-level preferences: onboarding state and baseline-age bookkeeping. */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("revela_prefs", Context.MODE_PRIVATE)

    var onboardingComplete: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETE, value).apply()

    /** Epoch millis when observation started (set once, at onboarding finish). */
    var observationStart: Long
        get() = prefs.getLong(KEY_OBSERVATION_START, 0L)
        set(value) = prefs.edit().putLong(KEY_OBSERVATION_START, value).commit().let {}

    /** Days of observation so far — drives the baseline-maturity indicator. */
    fun observedDays(now: Long = System.currentTimeMillis()): Int {
        if (observationStart == 0L) return 0
        return ((now - observationStart) / DAY_MS).toInt()
    }

    /** Capture pause switch (D6). Scheduling reacts to this in the UI layer. */
    var captureEnabled: Boolean
        get() = prefs.getBoolean(KEY_CAPTURE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_CAPTURE_ENABLED, value).apply()

    /** Off until the owner asks for it; Android's own permission is needed as well. */
    var sitesEnabled: Boolean
        get() = prefs.getBoolean(KEY_SITES_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_SITES_ENABLED, value).apply()

    var questionsEnabled: Boolean
        get() = prefs.getBoolean(KEY_QUESTIONS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_QUESTIONS_ENABLED, value).apply()

    /** Today's questions so far, so that they stay few. */
    var askedQuestions: List<CheckInQuestion>
        get() = prefs.getString(KEY_ASKED, null).orEmpty().lines().mapNotNull(::parseQuestion)
        set(value) = prefs.edit().putString(KEY_ASKED, value.joinToString("\n", transform = ::format)).apply()

    /** Asked and not answered yet. */
    var openQuestion: CheckInQuestion?
        get() = prefs.getString(KEY_OPEN, null)?.let(::parseQuestion)
        set(value) = prefs.edit().putString(KEY_OPEN, value?.let(::format)).apply()

    /** Day key of the latest daily plan the owner was shown. */
    var planShownFor: String?
        get() = prefs.getString(KEY_PLAN_SHOWN, null)
        set(value) = prefs.edit().putString(KEY_PLAN_SHOWN, value).apply()

    private fun format(q: CheckInQuestion) = "${q.kind} ${q.aboutTs} ${q.app} ${q.seconds} ${q.askedTs}"

    private fun parseQuestion(line: String): CheckInQuestion? = runCatching {
        val (kind, about, app, seconds, asked) = line.split(' ')
        CheckInQuestion(CheckInKind.valueOf(kind), about.toLong(), app, seconds.toInt(), asked.toLong())
    }.getOrNull()

    fun wipe() {
        prefs.edit().clear().commit() // the process ends right after
    }

    companion object {
        /** After this many days the baseline is considered mature (3 weekly cycles). */
        const val BASELINE_TARGET_DAYS = 21
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val KEY_ONBOARDING_COMPLETE = "onboarding_complete"
        private const val KEY_OBSERVATION_START = "observation_start"
        private const val KEY_QUESTIONS_ENABLED = "questions_enabled"
        private const val KEY_SITES_ENABLED = "sites_enabled"
        private const val KEY_ASKED = "questions_asked"
        private const val KEY_OPEN = "question_open"
        private const val KEY_PLAN_SHOWN = "plan_shown_for"
        private const val KEY_CAPTURE_ENABLED = "capture_enabled"
    }
}
