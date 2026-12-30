package com.revela.app

import com.revela.analysis.DayParts
import com.revela.analysis.HourRow
import com.revela.core.db.DaySummaryEntity
import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class AppTime(val pkg: String, val name: String, val seconds: Double)

/** Everything the Today screen shows, computed off the main thread. */
data class TodayState(
    val dayKey: String,
    val screenSeconds: Int,
    val pickups: Int,
    val quickChecks: Int,
    val firstUnlock: Long?,
    /** App time so far relative to a usual day at this hour (1.0 = the same), if known. */
    val versusUsual: Double?,
    /** Last seven days, today last; null where nothing was recorded. */
    val week: List<Pair<LocalDate, Int?>>,
    val apps: List<AppTime>,
) {
    companion object {
        fun build(
            summaries: List<DaySummaryEntity>,
            hours: List<HourRow>,
            now: Long,
            zone: ZoneId,
            label: (String) -> String,
        ): TodayState {
            val todayKey = DayKeys.dayKey(now, zone)
            val today = LocalDate.parse(todayKey)
            val byDay = summaries.associateBy { it.date }
            val summary = byDay[todayKey]
            val appsToday = hours.filter { DayParts.behavioralDay(it) == todayKey }
                .groupBy { it.appPkg }
                .map { (pkg, rows) -> AppTime(pkg, label(pkg), rows.sumOf { it.totalSeconds }.toDouble()) }
                .sortedByDescending { it.seconds }
            val time = Instant.ofEpochMilli(now).atZone(zone)
            val usual = DayParts.usualByNow(hours, todayKey, time.hour, time.minute)
            return TodayState(
                dayKey = todayKey,
                screenSeconds = summary?.totalScreenTimeS ?: 0,
                pickups = summary?.pickupCount ?: 0,
                quickChecks = summary?.reflexCheckCount ?: 0,
                firstUnlock = summary?.firstUnlock,
                // Early in the day the ratio swings wildly and means nothing.
                versusUsual = usual?.takeIf { it >= 20 * 60 }?.let { u -> appsToday.sumOf { it.seconds } / u },
                week = (6L downTo 0L).map { today.minusDays(it) }.map { it to byDay[it.toString()]?.totalScreenTimeS },
                apps = appsToday.filter { it.seconds >= 60 }.take(5),
            )
        }
    }
}

/** A typical weekday and weekend day over the last four weeks. */
data class RhythmState(
    val weekday: List<DayParts.Summary>,
    val weekend: List<DayParts.Summary>,
    /** Average seconds per weekday (Monday first) and clock hour. */
    val heat: List<List<Double>>,
    val names: Map<String, String>,
) {
    val isEmpty get() = weekday.isEmpty() && weekend.isEmpty()

    companion object {
        fun build(hours: List<HourRow>, todayKey: String, label: (String) -> String): RhythmState {
            val past = hours.filter { it.date < todayKey }
            val daysPerWeekday = past.map { it.date }.distinct().groupingBy { LocalDate.parse(it).dayOfWeek }.eachCount()
            val totals = past.groupBy { LocalDate.parse(it.date).dayOfWeek to it.hour }
                .mapValues { (_, rows) -> rows.sumOf { it.totalSeconds }.toDouble() }
            val weekday = DayParts.summarize(hours, DayType.WEEKDAY, todayKey)
            val weekend = DayParts.summarize(hours, DayType.WEEKEND, todayKey)
            return RhythmState(
                weekday = weekday,
                weekend = weekend,
                heat = java.time.DayOfWeek.entries.map { dow ->
                    List(24) { hour -> (totals[dow to hour] ?: 0.0) / (daysPerWeekday[dow] ?: 1) }
                },
                names = (weekday + weekend).flatMap { it.apps.map { a -> a.appPkg } + listOfNotNull(it.signature) }
                    .distinct().associateWith(label),
            )
        }
    }
}
