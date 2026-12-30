package com.revela.analysis

import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import java.time.LocalDate

/** What a typical day looks like, part by part. */
object DayParts {

    enum class Part(val hours: IntRange) { MORNING(4..11), AFTERNOON(12..17), EVENING(18..23), NIGHT(0..3) }

    data class AppUse(val appPkg: String, val secondsPerDay: Double)

    data class Summary(
        val part: Part,
        val secondsPerDay: Double,
        val apps: List<AppUse>,
        /** App that belongs to this part of the day far more than to the rest, if any. */
        val signature: String?,
        /** How many times its usual share of app time [signature] has here. */
        val signatureLift: Double,
    )

    /**
     * Averages over the days of [type] in [hours], excluding [todayKey]. Hours
     * before 04:00 count toward the evening before, like everywhere else.
     */
    fun summarize(hours: List<HourRow>, type: DayType, todayKey: String): List<Summary> {
        val rows = hours.map { it to behavioralDay(it) }
            .filter { (_, day) -> day < todayKey && DayKeys.dayType(day) == type }
        val dayCount = rows.map { it.second }.distinct().size
        if (dayCount < MIN_DAYS) return emptyList()
        val total = rows.sumOf { it.first.totalSeconds }.toDouble().coerceAtLeast(1.0)
        val appTotals = rows.groupBy { it.first.appPkg }.mapValues { (_, r) -> r.sumOf { it.first.totalSeconds } }

        return Part.entries.map { part ->
            val inPart = rows.filter { it.first.hour in part.hours }
            val partTotal = inPart.sumOf { it.first.totalSeconds }.toDouble()
            val byApp = inPart.groupBy { it.first.appPkg }
            val apps = byApp.map { (pkg, r) -> AppUse(pkg, r.sumOf { it.first.totalSeconds }.toDouble() / dayCount) }
                .sortedByDescending { it.secondsPerDay }
            fun lift(app: AppUse) =
                (app.secondsPerDay * dayCount / partTotal) / (appTotals.getValue(app.appPkg) / total)
            val signature = apps
                .filter { it.secondsPerDay >= 180 }
                .filter { a -> byApp.getValue(a.appPkg).map { it.second }.distinct().size >= dayCount * 0.4 }
                .maxByOrNull(::lift)?.takeIf { lift(it) >= 1.5 }
            Summary(part, partTotal / dayCount, apps.take(3), signature?.appPkg, signature?.let(::lift) ?: 0.0)
        }
    }

    /**
     * App seconds a day of today's type has usually reached by [hour]:[minute],
     * or null without enough comparable days.
     */
    fun usualByNow(hours: List<HourRow>, todayKey: String, hour: Int, minute: Int): Double? {
        val type = DayKeys.dayType(todayKey)
        val position = positionInDay(hour)
        val byDay = hours.groupBy(::behavioralDay)
            .filterKeys { it < todayKey && DayKeys.dayType(it) == type }
        if (byDay.size < MIN_DAYS) return null
        return byDay.values.map { rows ->
            rows.sumOf {
                when {
                    positionInDay(it.hour) < position -> it.totalSeconds.toDouble()
                    it.hour == hour -> it.totalSeconds * minute / 60.0
                    else -> 0.0
                }
            }
        }.median()
    }

    fun behavioralDay(row: HourRow): String =
        if (row.hour < DayKeys.DAY_BOUNDARY_HOUR) LocalDate.parse(row.date).minusDays(1).toString() else row.date

    private fun positionInDay(hour: Int) = Math.floorMod(hour - DayKeys.DAY_BOUNDARY_HOUR.toInt(), 24)

    private const val MIN_DAYS = 4
}
