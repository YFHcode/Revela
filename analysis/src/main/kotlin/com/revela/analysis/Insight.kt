package com.revela.analysis

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt

/** A generated insight, ready to persist. */
data class InsightDraft(
    val type: String,
    /** Stable identity for UPSERT so the feed never repeats itself. */
    val dedupeKey: String,
    /** 0..1; also the order within a section of the feed. */
    val confidence: Double,
    val windowStart: Long,
    val windowEnd: Long,
    /** The numbers behind the insight, as JSON. May carry a "chart" (see [Chart]). */
    val statPayload: String,
    /** Headline on the first line, supporting detail after it. Neutral: no judgment, no goals. */
    val text: String,
    /** ",id,id," of contacts/places this insight is about, so entity deletion cascades. */
    val entityIds: String? = null,
)

object InsightTypes {
    const val WEEK_RECAP = "week_recap"
    const val UNUSUAL_DAY = "unusual_day"
    const val HABIT_SHIFT = "habit_shift"
    const val SLEEP_WINDOW = "sleep_window"
    const val SLEEP_SHIFT = "sleep_shift"
    const val LATE_NIGHTS = "late_nights"
    const val TOP_APPS = "top_apps"
    const val HEAVY_DAY = "heavy_day"
    const val WEEKEND_APP = "weekend_app"
    const val PEAK_HOURS = "peak_hours"
    const val FIRST_APP = "first_app"
    const val LAST_APP = "last_app"
    const val QUICK_CHECKS = "quick_checks"

    // First two weeks, before the types above have enough history.
    const val BASELINE_SNAPSHOT = "baseline_snapshot"
    const val EARLY_TOP_APPS = "early_top_apps"
    const val EARLY_CHRONOTYPE = "early_chronotype"

    // Communication timing, places.
    const val COMMS_TIMING = "comms_timing"
    const val RELATIONSHIP_DRIFT = "relationship_drift"
    const val PLACE_RHYTHM = "place_rhythm"

    // The map (MapEngine).
    const val LOOP = "loop"
    const val LOOP_GONE = "loop_gone"
    const val DOOR = "door"
    const val CHAIN = "chain"
    const val SESSION_TYPES = "session_types"
    const val WEAK_HOURS = "weak_hours"
    const val WAY_OUT = "way_out"
    const val COMING_BACK = "coming_back"
    const val NIGHT_EFFECT = "night_effect"
    const val FOCUS = "focus"

    // What surrounds it (WhyEngine).
    const val LEADING = "leading"
    const val MESSAGE_TRIGGER = "message_trigger"
    const val PERSON_TRIGGER = "person_trigger"
    const val PERSON_OPENED = "person_opened"
    const val IGNORED = "ignored"
    const val REASONS = "reasons"
    const val MOOD = "mood"
    const val ENERGY = "energy"
    const val PLACE_EFFECT = "place_effect"
    const val ARRIVAL = "arrival"
    const val DAY_LOAD = "day_load"
    const val MOVEMENT = "movement"
    const val DECISION = "decision"

    val MAP = setOf(
        LOOP, LOOP_GONE, DOOR, CHAIN, SESSION_TYPES, WEAK_HOURS, WAY_OUT, COMING_BACK, NIGHT_EFFECT, FOCUS,
        LEADING, MESSAGE_TRIGGER, PERSON_TRIGGER, PERSON_OPENED, IGNORED, REASONS, MOOD, ENERGY, PLACE_EFFECT, ARRIVAL, DAY_LOAD,
        MOVEMENT, DECISION, RELATIONSHIP_DRIFT, COMMS_TIMING, PLACE_RHYTHM,
    )
}

/** A small bar chart that shows an insight's evidence. */
data class Chart(
    val labels: List<String>,
    val values: List<Double>,
    /** Bars the headline is about. */
    val highlight: Set<Int>,
    /** "seconds", "count" or "percent". */
    val unit: String = "seconds",
) {
    fun toJson(): String =
        """{"labels":[${labels.joinToString(",") { it.json() }}],""" +
            """"values":[${values.joinToString(",") { it.r2().toString() }}],""" +
            """"highlight":[${highlight.sorted().joinToString(",")}],"unit":"$unit"}"""
}

internal fun String.json(): String =
    "\"" + replace("\\", "\\\\").replace("\"", "\\\"").replace(Regex("\\p{Cntrl}"), " ") + "\""

/** Maps, lists, numbers, strings, booleans and null as JSON. */
internal fun toJson(value: Any?): String = when (value) {
    null -> "null"
    is Map<*, *> -> value.entries.joinToString(",", "{", "}") { "${it.key.toString().json()}:${toJson(it.value)}" }
    is List<*> -> value.joinToString(",", "[", "]") { toJson(it) }
    is Chart -> value.toJson()
    is Double -> value.r2().toString()
    is Number, is Boolean -> value.toString()
    else -> value.toString().json()
}

/** Shared human formatting for insight text. */
internal object InsightFormat {

    fun value(value: Double, unit: SeriesUnit): String = when (unit) {
        SeriesUnit.SECONDS -> duration(value)
        SeriesUnit.COUNT -> value.roundToInt().toString()
    }

    fun duration(seconds: Double): String {
        val minutes = (seconds / 60).roundToInt()
        return when {
            minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60}h"
            minutes >= 60 -> "${minutes / 60}h ${minutes % 60}m"
            minutes > 0 -> "${minutes}m"
            else -> "under a minute"
        }
    }

    fun clock(minutesOfDay: Double): String {
        val m = Math.floorMod(minutesOfDay.roundToInt(), 24 * 60)
        return "%02d:%02d".format(Locale.US, m / 60, m % 60)
    }

    fun date(dayKey: String): String =
        LocalDate.parse(dayKey).format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH))
}

/** Round to 2 decimals; Double.toString always uses '.', keeping JSON valid in any locale. */
internal fun Double.r2(): Double = round(this * 100) / 100

internal fun List<Double>.median(): Double {
    val s = sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
}
