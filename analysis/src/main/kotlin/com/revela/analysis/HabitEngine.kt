package com.revela.analysis

import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** App use in one clock hour; [date] is the calendar date. */
data class HourRow(val date: String, val hour: Int, val appPkg: String, val totalSeconds: Int)

/**
 * The insight feed. Each finding answers one question the owner could check
 * against their own life ("when do I put the phone down?"), names real apps and
 * times, and stays silent when the difference is small or could be chance.
 *
 * Deliberately absent: free-form correlations and "every N days" rhythms. Run
 * over months of data they always find something, and none of it means anything.
 */
class HabitEngine(private val label: (String) -> String) {

    data class Input(
        val days: List<DayRow>,
        val appDays: List<AppDayRow>,
        val hours: List<HourRow>,
        val nights: List<Night>,
        val todayKey: String,
        val now: Long,
    )

    private lateinit var input: Input
    private lateinit var history: List<DayRow>
    private lateinit var appSeconds: Map<String, Map<String, Int>>

    fun generate(input: Input): List<InsightDraft> {
        this.input = input
        history = input.days.filter { it.dayKey < input.todayKey }.sortedBy { it.dayKey }
        if (history.size < MIN_DAYS) return emptyList()
        appSeconds = input.appDays.filter { it.dayKey < input.todayKey }
            .groupBy { it.appPkg }
            .mapValues { (_, rows) -> rows.associate { it.dayKey to it.totalSeconds } }

        return listOfNotNull(
            unusualToday(), weekRecap(), sleepWindow(), sleepShift(), lateNights(),
            topApps(), heavyDay(), peakHours(), quickChecks(),
            nightApp(first = true), nightApp(first = false),
        ) + shifts() + weekendApps()
    }

    private fun recent(days: Int) = history.takeLast(days)

    /** Daily seconds in [pkg] on [days]; a day without a row is a real zero. */
    private fun appSeries(pkg: String, days: List<DayRow>): List<Double> =
        days.map { (appSeconds[pkg]?.get(it.dayKey) ?: 0).toDouble() }

    private fun topPackages(days: List<DayRow>, count: Int): List<Pair<String, Double>> =
        appSeconds.keys.map { it to appSeries(it, days).average() }
            .sortedByDescending { it.second }.take(count)

    // --- Right now ---------------------------------------------------------

    private fun unusualToday(): InsightDraft? {
        val today = input.days.firstOrNull { it.dayKey == input.todayKey } ?: return null
        val type = DayKeys.dayType(input.todayKey)
        val usual = recent(56).filter { DayKeys.dayType(it.dayKey) == type }
            .map { it.screenTimeS.toDouble() }.toDoubleArray()
        // Only HIGH: an unfinished day cannot honestly be called low.
        val d = Deviation.detect(usual, today.screenTimeS.toDouble())
            ?.takeIf { it.direction == Deviation.Direction.HIGH } ?: return null
        return draft(
            InsightTypes.UNUSUAL_DAY, input.todayKey, 1.0, 1,
            headline = "Today is already a heavy day",
            detail = "${dur(d.value)} so far. A full ${if (type == DayType.WEEKEND) "weekend day" else "weekday"} " +
                "is usually about ${dur(d.median)}.",
        )
    }

    private fun weekRecap(): InsightDraft? {
        val week = recent(7)
        val before = history.dropLast(7).takeLast(28)
        if (before.size < 14) return null
        val now = week.map { it.screenTimeS.toDouble() }.average()
        val then = before.map { it.screenTimeS.toDouble() }.average()
        if (then < 60) return null
        val change = (now - then) / then
        val mover = appSeconds.keys
            .map { it to appSeries(it, week).average() - appSeries(it, before).average() }
            .maxByOrNull { abs(it.second) }?.takeIf { abs(it.second) >= 10 * 60 }
        val percent = abs(change * 100).roundToInt()
        return draft(
            InsightTypes.WEEK_RECAP, "", 0.9, 7,
            headline = when {
                change >= 0.1 -> "$percent% more phone time this past week"
                change <= -0.1 -> "$percent% less phone time this past week"
                else -> "A typical week"
            },
            detail = "${dur(now)} a day, against ${dur(then)} over the four weeks before." +
                (mover?.let { (pkg, delta) ->
                    " The biggest change was ${label(pkg)}, ${if (delta > 0) "up" else "down"} ${dur(abs(delta))} a day."
                } ?: ""),
            chart = Chart(listOf("4 weeks before", "Past week"), listOf(then, now), setOf(1)).takeIf { abs(change) >= 0.1 },
        )
    }

    // --- What changed ------------------------------------------------------

    private fun shifts(): List<InsightDraft> {
        val candidates = listOf<Pair<String?, List<Double>>>(null to history.map { it.screenTimeS.toDouble() }) +
            topPackages(history, 15).map { it.first to appSeries(it.first, history) }
        return candidates.mapNotNull { (pkg, values) -> shift(pkg, values) }
            .sortedByDescending { it.confidence }.take(4)
    }

    private fun shift(pkg: String?, values: List<Double>): InsightDraft? {
        val c = ChangePoint.detect(values.toDoubleArray(), minSegment = 14) ?: return null
        val diff = c.afterMean - c.beforeMean
        val low = min(c.beforeMean, c.afterMean)
        if (abs(diff) < (if (pkg == null) 30 else 15) * 60) return null
        if (max(c.beforeMean, c.afterMean) < low * 1.5) return null
        // Still true today, not something that has since reverted.
        val lately = values.takeLast(14).average()
        if (abs(lately - c.afterMean) > abs(lately - c.beforeMean)) return null

        val since = history[c.index].dayKey
        val name = pkg?.let(label)
        val headline = when {
            name == null -> if (diff > 0) "You're on your phone more than you used to be" else "You're on your phone less than you used to be"
            c.afterMean < 60 -> "You've stopped using $name"
            c.beforeMean < 60 -> "$name became part of your day"
            diff > 0 -> "You use $name more than you used to"
            else -> "You use $name less than you used to"
        }
        val weeks = values.indices.groupBy { (it - c.index).floorDiv(7) }.toSortedMap().entries.toList().takeLast(24)
        val firstAfter = weeks.indexOfFirst { it.key >= 0 }
        return draft(
            // Month, not day: the estimated date can move a little as days arrive.
            InsightTypes.HABIT_SHIFT, "${pkg ?: "screen"}:${since.take(7)}", (abs(diff) / 7200).coerceIn(0.1, 1.0), history.size,
            headline = headline,
            detail = "Since about ${InsightFormat.date(since)}: ${dur(c.afterMean)} a day, " +
                "${if (diff > 0) "up" else "down"} from ${dur(c.beforeMean)}.",
            chart = Chart(
                labels = weeks.indices.map { i ->
                    if (i == firstAfter || (i == 0 && firstAfter >= 5)) InsightFormat.date(history[weeks[i].value.first()].dayKey).let(::shortDate) else ""
                },
                values = weeks.map { w -> w.value.map { values[it] }.average() },
                highlight = (firstAfter until weeks.size).toSet(),
            ),
        )
    }

    // --- Nights ------------------------------------------------------------

    private fun nightsBetween(daysAgoFrom: Long, daysAgoUntil: Long): List<Night> {
        val today = LocalDate.parse(input.todayKey)
        return input.nights.filter {
            it.morning > today.minusDays(daysAgoFrom) && it.morning <= today.minusDays(daysAgoUntil)
        }
    }

    private fun sleepWindow(): InsightDraft? {
        val nights = nightsBetween(28, 0)
        if (nights.size < 14) return null
        val (weekend, weekday) = nights.partition { isWeekend(it.morning) }
        if (weekday.size < 7) return null
        val down = weekday.map { it.downMinute }.median()
        val up = weekday.map { it.upMinute }.median()
        val shift = if (weekend.size >= 4) weekend.map { it.upMinute }.median() - up else 0.0
        return draft(
            InsightTypes.SLEEP_WINDOW, "", 0.9, 28,
            headline = "Your phone rests from ${nightClock(down)} to ${clock(up)}",
            detail = "That's the usual weekday night: ${dur(weekday.map { it.restMinutes }.median() * 60)} without opening an app." +
                if (abs(shift) >= 20) {
                    " On weekends you're back on it ${dur(abs(shift) * 60)} ${if (shift > 0) "later" else "earlier"}."
                } else {
                    ""
                },
        )
    }

    private fun sleepShift(): InsightDraft? {
        val lately = nightsBetween(14, 0).map { it.downMinute }
        val before = nightsBetween(56, 14).map { it.downMinute }
        if (lately.size < 9 || before.size < 20) return null
        val diff = lately.median() - before.median()
        if (abs(diff) < 30 || abs(Stats.mannWhitneyZ(lately, before)) < 2.6) return null
        return draft(
            InsightTypes.SLEEP_SHIFT, "", 0.8, 56,
            headline = "Your nights now start ${dur(abs(diff) * 60)} ${if (diff > 0) "later" else "earlier"}",
            detail = "Over the past two weeks you've put the phone down around ${nightClock(lately.median())}. " +
                "In the six weeks before, it was around ${nightClock(before.median())}.",
        )
    }

    /** Weekday mornings only: free mornings would make any late night look harmless. */
    private fun lateNights(): InsightDraft? {
        val nights = nightsBetween(120, 0).filterNot { isWeekend(it.morning) }.sortedBy { it.downMinute }
        if (nights.size < 24) return null
        val third = nights.size / 3
        val early = nights.take(third)
        val late = nights.takeLast(third)
        val downDiff = late.map { it.downMinute }.median() - early.map { it.downMinute }.median()
        val upDiff = late.map { it.upMinute }.median() - early.map { it.upMinute }.median()
        if (downDiff < 60) return null
        val nightsText = "After your latest weekday nights (phone down around " +
            "${nightClock(late.map { it.downMinute }.median())}) you're back on it at " +
            "${clock(late.map { it.upMinute }.median())}. After the earliest ones " +
            "(${nightClock(early.map { it.downMinute }.median())}), at ${clock(early.map { it.upMinute }.median())}."
        val restLost = dur((downDiff - upDiff) * 60)
        return when {
            upDiff < downDiff * 0.4 && downDiff - upDiff >= 45 -> draft(
                InsightTypes.LATE_NIGHTS, "", 0.7, 120,
                headline = "You don't sleep in after late nights",
                detail = "$nightsText The phone-free stretch is $restLost shorter.",
            )
            upDiff >= 30 && Stats.spearmanZ(nights.map { it.downMinute }, nights.map { it.upMinute }) >= 2.6 -> draft(
                InsightTypes.LATE_NIGHTS, "", 0.7, 120,
                headline = "Late nights push your mornings back",
                detail = nightsText,
            )
            else -> null
        }
    }

    private fun nightApp(first: Boolean): InsightDraft? {
        val apps = nightsBetween(28, 0).map { if (first) it.firstApp else it.lastApp }
        if (apps.size < 14) return null
        val (pkg, count) = apps.groupingBy { it }.eachCount().maxBy { it.value }
        if (count <= apps.size / 2) return null
        val name = label(pkg)
        return draft(
            if (first) InsightTypes.FIRST_APP else InsightTypes.LAST_APP, "", 0.5 + count * 0.3 / apps.size, 28,
            headline = if (first) "Mornings start with $name" else "$name is the last thing you look at",
            detail = if (first) {
                "It was the first app you opened on $count of the last ${apps.size} mornings."
            } else {
                "It was the final app before the phone went down on $count of the last ${apps.size} nights."
            },
        )
    }

    // --- Habits ------------------------------------------------------------

    private fun topApps(): InsightDraft? {
        val days = recent(28)
        val total = appSeconds.keys.sumOf { appSeries(it, days).average() }
        val top = topPackages(days, 5).filter { it.second >= 60 }
        if (top.size < 3) return null
        val share = (top[0].second / total * 100).roundToInt()
        return draft(
            InsightTypes.TOP_APPS, "", 0.9, 28,
            headline = "$share% of your app time is ${label(top[0].first)}",
            detail = "${dur(top[0].second)} a day over the last four weeks, ahead of " +
                "${label(top[1].first)} (${dur(top[1].second)}) and ${label(top[2].first)} (${dur(top[2].second)}).",
            chart = Chart(top.map { label(it.first) }, top.map { it.second }, setOf(0)),
        )
    }

    private fun heavyDay(): InsightDraft? {
        val byDow = recent(84).groupBy({ LocalDate.parse(it.dayKey).dayOfWeek }, { it.screenTimeS.toDouble() })
        if (byDow.size < 7 || byDow.values.any { it.size < 6 }) return null
        val (dow, values) = byDow.maxBy { it.value.median() }
        val others = byDow.filterKeys { it != dow }.values.flatten()
        // z cutoff allows for having picked the largest of seven days.
        if (values.median() < others.median() * 1.2 || Stats.mannWhitneyZ(values, others) < 2.7) return null
        return draft(
            InsightTypes.HEAVY_DAY, "", 0.8, 84,
            headline = "${dow.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} is your heaviest phone day",
            detail = "About ${dur(values.median())}, against ${dur(others.median())} on other days, over the last ${values.size} weeks.",
            chart = Chart(
                DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) },
                DayOfWeek.entries.map { byDow.getValue(it).median() },
                setOf(dow.ordinal),
            ),
        )
    }

    private fun weekendApps(): List<InsightDraft> {
        val days = recent(84)
        val weekendDays = days.filter { DayKeys.dayType(it.dayKey) == DayType.WEEKEND }
        val weekdays = days - weekendDays.toSet()
        if (weekendDays.size < 8 || weekdays.size < 20) return emptyList()
        return topPackages(days, 12).mapNotNull { (pkg, _) ->
            val off = appSeries(pkg, weekendDays)
            val on = appSeries(pkg, weekdays)
            val z = Stats.mannWhitneyZ(off, on)
            val high = max(off.average(), on.average())
            // z cutoff allows for testing a dozen apps.
            if (high < 10 * 60 || high < min(off.average(), on.average()) * 2 || abs(z) < 3) return@mapNotNull null
            val name = label(pkg)
            val weekend = off.average() > on.average()
            draft(
                InsightTypes.WEEKEND_APP, pkg, (abs(z) / 10).coerceIn(0.3, 0.7), 84,
                headline = if (weekend) "$name is a weekend thing" else "$name is a weekday thing",
                detail = "${dur(off.average())} a day on weekends, ${dur(on.average())} on weekdays.",
                chart = Chart(listOf("Weekday", "Weekend"), listOf(on.average(), off.average()), setOf(if (weekend) 1 else 0)),
            )
        }.sortedByDescending { it.confidence }.take(2)
    }

    private fun peakHours(): InsightDraft? {
        val from = LocalDate.parse(input.todayKey).minusDays(28).toString()
        val rows = input.hours.filter { it.date >= from && it.date < input.todayKey }
        val dates = rows.map { it.date }.distinct().size
        if (dates < 14) return null
        val byHour = DoubleArray(24)
        for (r in rows) byHour[r.hour] += r.totalSeconds.toDouble() / dates
        val start = (0..23).maxBy { h -> (0..2).sumOf { byHour[(h + it) % 24] } }
        val band = (0..2).map { (start + it) % 24 }
        val share = band.sumOf { byHour[it] } / byHour.sum()
        if (share < 0.2) return null // spread evenly: there is no peak to report
        val apps = rows.filter { it.hour in band }.groupBy { it.appPkg }
            .mapValues { (_, r) -> r.sumOf { it.totalSeconds } }
            .entries.sortedByDescending { it.value }.take(2).map { label(it.key) }
        return draft(
            InsightTypes.PEAK_HOURS, "", 0.7, 28,
            headline = "Your busiest stretch is ${hour(start)} to ${hour(start + 3)}",
            detail = "Three hours that hold ${(share * 100).roundToInt()}% of your app time, mostly ${apps.joinToString(" and ")}.",
            chart = Chart((0..23).map { if (it % 6 == 0) hour(it) else "" }, byHour.toList(), band.toSet()),
        )
    }

    private fun quickChecks(): InsightDraft? {
        val days = recent(28)
        val pickups = days.sumOf { it.pickups }
        if (pickups < days.size * 5) return null
        val share = days.sumOf { it.reflexChecks }.toDouble() / pickups
        if (share < 0.25) return null
        return draft(
            InsightTypes.QUICK_CHECKS, "", 0.6, 28,
            headline = "${(share * 10).roundToInt()} in 10 pickups last under 15 seconds",
            detail = "On a typical day you unlock the phone ${days.map { it.pickups.toDouble() }.median().roundToInt()} times, " +
                "and ${days.map { it.reflexChecks.toDouble() }.median().roundToInt()} of those are over almost immediately.",
        )
    }

    // --- Helpers -----------------------------------------------------------

    private fun draft(
        type: String,
        subject: String,
        confidence: Double,
        days: Int,
        headline: String,
        detail: String,
        chart: Chart? = null,
    ) = InsightDraft(
        type = type,
        dedupeKey = if (subject.isEmpty()) type else "$type:$subject",
        confidence = confidence,
        windowStart = input.now - days * DAY_MS,
        windowEnd = input.now,
        statPayload = """{"days":$days${chart?.let { ""","chart":${it.toJson()}""" } ?: ""}}""",
        text = "$headline\n$detail",
    )

    private fun dur(seconds: Double) = InsightFormat.duration(seconds)
    private fun clock(minutes: Double) = InsightFormat.clock(minutes)
    private fun nightClock(minutesAfterMidday: Double) = InsightFormat.clock(minutesAfterMidday + 12 * 60)
    private fun hour(h: Int) = "%02d:00".format(Locale.US, h % 24)
    private fun shortDate(date: String) = date.split(" ").let { "${it[0]} ${it[1].take(3)}" }
    private fun isWeekend(date: LocalDate) = DayKeys.dayType(date.toString()) == DayType.WEEKEND

    companion object {
        /** Below this, [EarlyEngine] speaks instead. */
        const val MIN_DAYS = 14
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
