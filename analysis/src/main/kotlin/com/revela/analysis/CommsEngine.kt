package com.revela.analysis

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Phase-2 relationship insights (§9). Communication-timing per contact and
 * relationship drift over months. Statistics only — contacts are referenced
 * by opaque ids here; the app substitutes display names when rendering, and
 * pseudonymizes before anything reaches the LLM (§3.3).
 */

/** Per-day messaging with one contact. by_hour is a 24-slot local-hour count. */
data class ContactDay(
    val dayKey: String,
    val contactId: Long,
    val msgCount: Int,
    val byHour: IntArray,
)

/** Resolved contact for text; label is display-only and never sent to the LLM raw. */
data class ContactRef(val contactId: Long, val label: String)

class CommsEngine(
    private val minDaysActive: Int = 8,
    private val minTotalMessages: Int = 25,
) {

    fun generate(
        contactDays: List<ContactDay>,
        contacts: Map<Long, ContactRef>,
        todayKey: String,
        now: Long,
        /** Days on which an experiment turned messages off; silence then says nothing about people. */
        muted: Set<String> = emptySet(),
    ): List<InsightDraft> {
        val drafts = mutableListOf<InsightDraft>()
        val byContact = contactDays.filter { it.dayKey < todayKey }.groupBy { it.contactId }

        // Silence only means something while messages from others still arrive.
        val firstDay = LocalDate.parse(contactDays.minOfOrNull { it.dayKey } ?: return emptyList())
        val lastDay = LocalDate.parse(byContact.values.flatten().maxOfOrNull { it.dayKey } ?: return emptyList())

        for ((contactId, days) in byContact.entries.sortedByDescending { (_, d) -> d.sumOf { it.msgCount } }) {
            val ref = contacts[contactId] ?: continue
            timingDraft(ref, days, now)?.let { drafts += it }
            driftDraft(ref, days, firstDay, lastDay, now, muted)?.let { drafts += it }
        }
        // The people heard from most; a card per contact would bury everything else.
        return drafts.groupBy { it.type }.values.flatMap { it.take(MAX_PER_TYPE) }
    }

    /** Communication timing: the hour band where most messages with a contact land. */
    private fun timingDraft(ref: ContactRef, days: List<ContactDay>, now: Long): InsightDraft? {
        val total = days.sumOf { it.msgCount }
        if (days.size < minDaysActive || total < minTotalMessages) return null

        val hist = IntArray(24)
        for (d in days) for (h in 0..23) hist[h] += d.byHour[h]

        val (band, bandShare) = peakBand(hist, total)
        if (bandShare < 0.5) return null // no clear timing → stay quiet
        val bandStart = band.first()
        val bandEnd = (band.last() + 1) % 24

        return InsightDraft(
            type = InsightTypes.COMMS_TIMING,
            dedupeKey = "comms_timing:${ref.contactId}",
            confidence = bandShare.coerceIn(0.0, 1.0),
            windowStart = now - days.size * DAY_MS,
            windowEnd = now,
            statPayload = """{"contact_id":${ref.contactId},"total_messages":$total,""" +
                """"band_start_hour":$bandStart,"band_share":${bandShare.r2()},""" +
                """"days_active":${days.size}}""",
            text = "${ref.label} mostly writes between ${clock(bandStart)} and ${clock(bandEnd)}\n" +
                "${(bandShare * 100).roundToInt()}% of their messages arrive then, over ${days.size} days you heard from them.",
            entityIds = ",${ref.contactId},",
        )
    }

    /**
     * Drift: the last four weeks against the two to three months before. Weeks
     * without a message count as zero, up to [lastDay], so silence is seen too.
     * Whole weeks, because people write in bursts: neighbouring days are one conversation.
     */
    private fun driftDraft(ref: ContactRef, days: List<ContactDay>, firstDay: LocalDate, lastDay: LocalDate, now: Long, muted: Set<String>): InsightDraft? {
        val split = lastDay.minusDays(RECENT_DAYS)
        val before = maxOf(firstDay, split.minusDays(3 * RECENT_DAYS))
        if (before.until(split, ChronoUnit.DAYS) < 2 * RECENT_DAYS) return null

        val counts = days.associate { LocalDate.parse(it.dayKey) to it.msgCount.toDouble() }
        fun daily(from: LocalDate, until: LocalDate) =
            generateSequence(from) { it.plusDays(1) }.takeWhile { it < until }.filter { it.toString() !in muted }.map { counts[it] ?: 0.0 }.toList()
        val earlier = daily(before.plusDays(1), split.plusDays(1))
        val recent = daily(split.plusDays(1), lastDay.plusDays(1))
        if (recent.size < 14 || earlier.size < RECENT_DAYS) return null
        val was = earlier.average() * 7
        val nowPerWeek = recent.average() * 7
        val ratio = (nowPerWeek + 0.5) / (was + 0.5)
        fun weeks(days: List<Double>) = days.reversed().chunked(7).filter { it.size == 7 }.map { it.sum() }
        // Nearly every recent week has to be outside what was usual before.
        if (maxOf(was, nowPerWeek) < 3 || ratio in 0.4..2.5 || abs(Stats.mannWhitneyZ(weeks(recent), weeks(earlier))) < 2.2) return null

        val closer = nowPerWeek > was
        return InsightDraft(
            type = InsightTypes.RELATIONSHIP_DRIFT,
            dedupeKey = "drift:${ref.contactId}",
            confidence = 0.8,
            windowStart = now - (earlier.size + recent.size) * DAY_MS,
            windowEnd = now,
            statPayload = """{"before_per_week":${was.r2()},"after_per_week":${nowPerWeek.r2()}}""",
            text = "You hear ${if (closer) "more" else "less"} from ${ref.label} lately" +
                "\nThey sent about ${count(nowPerWeek)} a week in the last four weeks, against ${count(was).substringBefore(' ')} before. " +
                "Counted from notifications; calls and meeting in person don't show here.",
            entityIds = ",${ref.contactId},",
        )
    }

    private fun count(perWeek: Double): String = perWeek.roundToInt().let { if (it == 1) "1 message" else "$it messages" }

    /** Busiest four hours, minus empty ones at either end. */
    private fun peakBand(hist: IntArray, total: Int): Pair<List<Int>, Double> {
        var bestStart = 0
        var bestCount = -1
        for (start in 0..23) {
            var count = 0
            for (offset in 0..3) count += hist[(start + offset) % 24]
            if (count > bestCount) {
                bestCount = count
                bestStart = start
            }
        }
        val band = (0..3).map { (bestStart + it) % 24 }
            .dropWhile { hist[it] == 0 }.dropLastWhile { hist[it] == 0 }
        return band to bestCount.toDouble() / total
    }

    private fun clock(hour: Int): String = "%02d:00".format(hour)

    private companion object {
        const val MAX_PER_TYPE = 3
        const val RECENT_DAYS = 28L
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
