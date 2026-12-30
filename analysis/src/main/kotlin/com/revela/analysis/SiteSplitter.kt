package com.revela.analysis

import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One stretch on a site. An empty [host] means the browser was seen without a site to name. */
data class SiteVisit(val host: String, val isPrivate: Boolean, val browser: String, val startTs: Long, val endTs: Long)

/**
 * Puts websites where the browser was. When the browser was open is known from
 * Android's own log; visits only say what was in it, so time on a site never
 * exceeds time in the browser.
 */
class SiteSplitter(visits: List<SiteVisit>, private val name: (SiteVisit) -> String = ::openName) {

    private val byBrowser = visits.sortedBy { it.startTs }.groupBy { it.browser }

    /** What was on screen from [startTs] to [endTs]; null [visit] means unknown. */
    private class Slice(val visit: SiteVisit?, val startTs: Long, val endTs: Long) {
        val length get() = endTs - startTs
        val hasSite get() = !visit?.host.isNullOrEmpty()
    }

    fun split(sessions: List<SessionRow>): List<SessionRow> = sessions.flatMap { s ->
        if (s.appPkg !in byBrowser) return@flatMap listOf(s)
        val out = mutableListOf<SessionRow>()
        for (slice in tidy(slices(s))) {
            val key = slice.visit?.takeIf { it.host.isNotEmpty() }?.let(name) ?: s.appPkg
            val last = out.lastOrNull()
            if (last?.appPkg == key) out[out.lastIndex] = last.copy(endTs = slice.endTs) else out += SessionRow(key, slice.startTs, slice.endTs)
        }
        out
    }

    private fun slices(s: SessionRow): List<Slice> {
        val visits = byBrowser.getValue(s.appPkg)
        val out = mutableListOf<Slice>()
        var at = s.startTs
        var i = visits.binarySearchBy(s.startTs) { it.startTs }.let { if (it >= 0) it else maxOf(-it - 2, 0) }
        while (i < visits.size && visits[i].startTs < s.endTs) {
            val visit = visits[i++]
            val start = maxOf(visit.startTs, at)
            // Reading without touching the phone leaves no sign, so a page stays on for a while after the last one.
            val end = minOf(visit.endTs + STAYS_MS, visits.getOrNull(i)?.startTs ?: Long.MAX_VALUE, s.endTs)
            if (end <= start) continue
            if (start > at) out += Slice(null, at, start)
            out += Slice(visit, start, end)
            at = end
        }
        if (at < s.endTs) out += Slice(null, at, s.endTs)
        return out
    }

    /** Opening the browser, typing an address and being passed along are part of getting to a site, not stops of their own. */
    private fun tidy(slices: List<Slice>): List<Slice> {
        val out = mutableListOf<Slice>()
        var from: Long? = null
        for ((i, slice) in slices.withIndex()) {
            val start = from ?: slice.startTs
            val onTheWay = slices.drop(i + 1).any { it.hasSite && it.length >= PASSING_MS } &&
                slice.length < if (slice.hasSite) PASSING_MS else TYPING_MS
            if (onTheWay) {
                from = start
                continue
            }
            from = null
            val last = out.lastOrNull()
            if (last != null && slice.length < PASSING_MS) out[out.lastIndex] = Slice(last.visit, last.startTs, slice.endTs)
            else out += Slice(slice.visit, start, slice.endTs)
        }
        return out
    }

    /**
     * Days on which the browser was used but mostly unseen: before recording began, or while it was off.
     * A site missing on such a day says nothing about the owner.
     */
    fun unseenDays(sessions: List<SessionRow>, zone: ZoneId): Set<String> {
        val total = HashMap<String, Long>()
        val seen = HashMap<String, Long>()
        for (s in sessions) {
            if (s.appPkg !in AppPackages.READABLE_BROWSERS) continue
            val day = DayKeys.dayKey(s.startTs, zone)
            total.merge(day, s.endTs - s.startTs, Long::plus)
            if (s.appPkg in byBrowser) seen.merge(day, slices(s).filter { it.visit != null }.sumOf { it.length }, Long::plus)
        }
        return total.filter { (day, ms) -> ms >= 60_000 && (seen[day] ?: 0) * 2 < ms }.keys
    }

    companion object {
        private const val STAYS_MS = 10 * 60_000L
        private const val PASSING_MS = 3_000L
        private const val TYPING_MS = 60_000L

        /** Private sites count together, without names. */
        fun openName(visit: SiteVisit): String = if (visit.isPrivate) Sites.PRIVATE_BROWSING else Sites.key(visit.host)
    }
}

/** The days on which sites were recorded, as the engines need them. */
class SiteHistory(visits: List<SiteVisit>, sessions: List<SessionRow>, private val zone: ZoneId) {

    private val splitter = SiteSplitter(visits)
    private val unseen = splitter.unseenDays(sessions, zone)

    /**
     * First day of the current stretch of recording; null without one. A long
     * interruption starts a new stretch, so that it cannot look like a change of habit.
     */
    val firstDay: String? = run {
        val first = visits.minOfOrNull { it.startTs }?.let { DayKeys.dayKey(it, zone) } ?: return@run null
        val days = sessions.map { DayKeys.dayKey(it.startTs, zone) }.distinct().sorted().filter { it >= first }
        val lastBreak = days.windowed(BREAK_DAYS).lastOrNull { run -> run.all { it in unseen } }?.last()
        days.firstOrNull { it !in unseen && (lastBreak == null || it > lastBreak) }
    }

    /** Whether [day] can tell anything about sites. */
    fun covers(day: String): Boolean = firstDay != null && day >= firstDay && day !in unseen

    fun split(sessions: List<SessionRow>): List<SessionRow> = splitter.split(sessions)

    private companion object {
        const val BREAK_DAYS = 5
    }
}

/** What Revela knows about one site. */
data class SiteStat(
    /** From [Sites]. */
    val key: String,
    val seconds: Int,
    /** Times it was opened, however often within the same time on the phone. */
    val visits: Int,
    val days: Int,
    /** Seconds per clock hour. */
    val hours: List<Int>,
    val lastTs: Long,
    /** What was on screen just before, most frequent first; null when it was the first thing opened. */
    val before: List<Pair<String?, Int>>,
    /** What came next; null when the phone was put down. */
    val after: List<Pair<String?, Int>>,
)

object SiteReport {

    /** @param sessions with sites in place, oldest first. */
    fun build(sessions: List<SessionRow>, zone: ZoneId): List<SiteStat> {
        class Seen(val visit: Visit, val before: String?, val after: String?, val dayKey: String)
        return Episodes.build(sessions, zone).flatMap { e ->
            e.visits.mapIndexedNotNull { i, v ->
                if (Sites.isSite(v.appPkg)) Seen(v, e.visits.getOrNull(i - 1)?.appPkg, e.visits.getOrNull(i + 1)?.appPkg, e.dayKey) else null
            }
        }.groupBy { it.visit.appPkg }.map { (key, seen) ->
            fun ranked(of: (Seen) -> String?) = seen.groupingBy(of).eachCount().toList().sortedByDescending { it.second }
            val hours = IntArray(24)
            for (s in seen) {
                var at = s.visit.startTs
                val end = at + s.visit.seconds * 1000L
                while (at < end) {
                    val time = Instant.ofEpochMilli(at).atZone(zone)
                    val next = minOf(end, time.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli())
                    hours[time.hour] += ((next - at) / 1000).toInt()
                    at = next
                }
            }
            SiteStat(
                key, seen.sumOf { it.visit.seconds }, seen.size, seen.distinctBy { it.dayKey }.size, hours.toList(),
                seen.maxOf { it.visit.startTs }, ranked { it.before }, ranked { it.after },
            )
        }.sortedByDescending { it.seconds }
    }
}
