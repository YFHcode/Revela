package com.revela.analysis

import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import com.revela.core.model.Sites
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** A notification as it arrived. [opened] is null when nothing is known about how it ended. */
data class Notice(val ts: Long, val appPkg: String, val contactId: Long?, val opened: Boolean?)

/** One stay at a known place. */
data class Stay(val placeId: Long, val startTs: Long, val endTs: Long)

/**
 * What surrounds the phone: what brings the owner to it, how they felt, where
 * they were, what kind of day it was.
 *
 * Works with any subset of the signals and says nothing about missing ones.
 * Like [MapEngine] it compares with similar moments and claims no causes.
 */
class WhyEngine(private val label: (String) -> String, private val input: Input) {

    data class Input(
        /** Finished days only, oldest first. */
        val episodes: List<Episode>,
        val todayKey: String,
        val now: Long,
        val zone: ZoneId,
        val nights: List<Night> = emptyList(),
        val notices: List<Notice> = emptyList(),
        val contacts: Map<Long, String> = emptyMap(),
        val checkIns: List<CheckIn> = emptyList(),
        val stays: List<Stay> = emptyList(),
        val places: Map<Long, String> = emptyMap(),
        /** By day key. */
        val busyMinutes: Map<String, Double> = emptyMap(),
        val steps: Map<String, Double> = emptyMap(),
    )

    private class Arrival(val notice: Notice, val moment: Int)

    private val timeline = Timeline(input.episodes, input.zone)
    private val days = input.episodes.map { it.dayKey }.distinct()
    private val firstRecent = days.takeLast(MapEngine.RECENT_DAYS).firstOrNull() ?: input.todayKey
    private val recent = input.episodes.filter { it.dayKey >= firstRecent }
    private val longS = MapEngine.longThreshold(recent)

    /** Newest answer per question; tapping twice is a correction. */
    private val checkIns = input.checkIns.associateBy { it.kind to it.aboutTs }.values.toList()

    /** Notifications count from the day access was given. */
    private val notices = input.notices.sortedBy { it.ts }.filter { n -> recent.isNotEmpty() && n.ts >= recent.first().startTs && n.ts <= recent.last().endTs }
    private val noticeTimes = LongArray(notices.size) { notices[it].ts }
    private val covered = notices.firstOrNull()?.ts?.let { first -> recent.filter { it.startTs >= first } }.orEmpty()
    private val coveredDays = covered.map { it.dayKey }.distinct().size

    /** Every ten minutes at which the phone lay idle: what "nothing happened" looks like. */
    private val idle: List<Long> by lazy {
        val first = covered.firstOrNull()?.startTs ?: return@lazy emptyList()
        generateSequence(first) { it + 10 * MINUTE }.takeWhile { it < covered.last().endTs }
            .filter { timeline.idleFor(it) != null }.toList()
    }
    private val quiet: List<Long> by lazy { idle.filter { !noticeIn(it - SOON_MS, it + SOON_MS) } }

    private fun noticeIn(from: Long, to: Long): Boolean = lastNoticeIn(from, to) != null

    private fun lastNoticeIn(from: Long, to: Long): Notice? {
        val i = noticeTimes.binarySearch(to).let { if (it >= 0) it else -it - 2 }
        return notices.getOrNull(i)?.takeIf { it.ts >= from }
    }

    fun generate(): List<InsightDraft> {
        if (days.size < MapEngine.MIN_DAYS) return emptyList()
        return listOfNotNull(leading()) + messageTriggers() + people() + listOfNotNull(ignored(), reasons()) + moods() +
            listOfNotNull(energy()) + placeEffects() + listOfNotNull(arriving(), dayLoad(), movement()) + decisions()
    }

    // --- Notifications -------------------------------------------------------

    /** Notifications that found the phone idle; a burst from one app counts once. */
    private fun arrivals(of: List<Notice>): List<Arrival> {
        val out = mutableListOf<Arrival>()
        for (n in of) {
            if (out.lastOrNull()?.let { n.ts - it.notice.ts < SOON_MS } == true) continue
            if (timeline.idleFor(n.ts) != null) out += Arrival(n, timeline.idleMoment(n.ts))
        }
        return out
    }

    private fun pulledIn(ts: Long) = timeline.nextWithin(ts, SOON_MS) != null

    private val byApp: Map<String, List<Arrival>> by lazy { notices.groupBy { it.appPkg }.mapValues { arrivals(it.value) } }

    private val baseline: List<Arrival> by lazy {
        quiet.map { Arrival(Notice(it, "", null, null), timeline.idleMoment(it)) }
    }

    private fun messageTriggers(): List<InsightDraft> {
        if (coveredDays < MapEngine.MIN_DAYS) return emptyList()
        return byApp.mapNotNull { (app, arrivals) ->
            if (arrivals.size < 30) return@mapNotNull null
            val excess = Stats.excess(arrivals, baseline, { it.moment }) { pulledIn(it.notice.ts) }
            if (excess.z < MIN_Z || excess.lift < 1.4) return@mapNotNull null
            val rate = arrivals.count { pulledIn(it.notice.ts) }.toDouble() / arrivals.size
            val what = if (AppPackages.isMessaging(app)) "message" else "notification"
            (excess.observed - excess.expected) to draft(
                InsightTypes.MESSAGE_TRIGGER, app, 0.9,
                "${label(app)} ${what}s bring you to the phone",
                "After one arrives you pick up the phone within 2 minutes ${percent(rate)} of the time. " +
                    "At similar moments without one: ${percent(rate / excess.lift)}." + outcome(notices.filter { it.appPkg == app }),
                Chart(listOf("No $what", "After a $what"), listOf(rate / excess.lift * 100, rate * 100), setOf(1), "percent"),
            )
        }.sortedByDescending { it.first }.take(3).map { it.second }
    }

    private fun outcome(of: List<Notice>): String {
        val known = of.mapNotNull { it.opened }
        return if (known.size < 20) "" else " You open ${percent(known.count { it }.toDouble() / known.size)} of them and swipe the rest away."
    }

    private fun ignored(): InsightDraft? = notices.groupBy { it.appPkg }.mapNotNull { (app, all) ->
        val known = all.mapNotNull { it.opened }
        val opened = known.count { it }
        if (known.size < 40 || opened > known.size * 0.05) return@mapNotNull null
        known.size to draft(
            InsightTypes.IGNORED, app, 0.4,
            "You ignore ${label(app)}'s notifications",
            "You swiped away ${known.size - opened} of them in the last weeks and opened ${if (opened == 0) "none" else opened}.",
        )
    }.maxByOrNull { it.first }?.second

    private fun people(): List<InsightDraft> {
        if (coveredDays < MapEngine.MIN_DAYS) return emptyList()
        val messages = notices.filter { it.contactId in input.contacts && AppPackages.isMessaging(it.appPkg) }
        val byPerson = messages.groupBy { it.contactId!! }.mapValues { arrivals(it.value) }
        val known = messages.filter { it.opened != null }
        val opened = known.groupBy { it.contactId!! }.mapNotNull { (id, theirs) ->
            if (theirs.size < 20) return@mapNotNull null
            val contrast = Stats.compare(theirs, known.filter { it.contactId != id }, { timeline.moment(it.ts) }) { it.opened == true }
            if (contrast.z < MIN_Z || contrast.ratio < 1.3) return@mapNotNull null
            val rate = theirs.count { it.opened == true }.toDouble() / theirs.size
            contrast.z to draft(
                InsightTypes.PERSON_OPENED, "$id", 0.84,
                "You go to ${input.contacts.getValue(id)} first",
                "You open ${percent(rate)} of the notifications from ${input.contacts.getValue(id)}, against " +
                    "${percent(rate / contrast.ratio)} from other people at similar moments. Chats you open without a notification aren't visible to Revela.",
                entityIds = ",$id,",
            )
        }.maxByOrNull { it.first }?.second
        return listOfNotNull(opened) + byPerson.mapNotNull { (id, arrivals) ->
            if (arrivals.size < 20) return@mapNotNull null
            val others = byPerson.filterKeys { it != id }.values.flatten()
            val excess = Stats.excess(arrivals, others, { it.moment }) { pulledIn(it.notice.ts) }
            if (excess.z < 3.5 || excess.lift < 1.3) return@mapNotNull null
            val rate = arrivals.count { pulledIn(it.notice.ts) }.toDouble() / arrivals.size
            excess.z to draft(
                InsightTypes.PERSON_TRIGGER, "$id", 0.85,
                "${input.contacts.getValue(id)} pulls you in more than others do",
                "You pick up the phone within 2 minutes of ${percent(rate)} of their messages. " +
                    "For other people's messages at similar moments: ${percent(rate / excess.lift)}." +
                    outcome(messages.filter { it.contactId == id }),
                entityIds = ",$id,",
            )
        }.sortedByDescending { it.first }.take(2).map { it.second }
    }

    /** Who starts it: pickups that notifications add beyond those that would have happened anyway. */
    private fun leading(): InsightDraft? {
        if (coveredDays < MapEngine.MIN_DAYS || covered.size < 200) return null
        val all = arrivals(notices)
        val excess = Stats.excess(all, baseline, { it.moment }) { pulledIn(it.notice.ts) }
        val phone = ((excess.observed - excess.expected) / covered.size).coerceIn(0.0, 1.0)
        val you = 1 - phone
        return draft(
            InsightTypes.LEADING, "", 0.95,
            if (phone >= 0.5) "Your phone starts it more often than you do" else "You start ${percent(you)} of your sessions, your phone ${percent(phone)}",
            "The phone's share is the pickups that follow a notification within 2 minutes, beyond those that would have " +
                "happened at that moment anyway. Starting it yourself includes habit and boredom.",
            Chart(listOf("You", "Your phone"), listOf(you * 100, phone * 100), setOf(1), "percent"),
        )
    }

    /**
     * What usually sets [episodes] off, for the left side of the map: a message, the
     * owner's own reason when asked, or nothing visible. Null when unknown.
     */
    fun triggerOf(episodes: List<Episode>): Map<String, Any?>? {
        val seen = notices.firstOrNull()?.let { first -> episodes.filter { it.startTs >= first.ts } }.orEmpty()
        if (coveredDays >= MapEngine.MIN_DAYS && seen.size >= 12) {
            fun follows(ts: Long) = noticeIn(ts - SOON_MS, ts)
            val moments = idle.map { it to timeline.idleMoment(it) }
            val excess = Stats.excess(seen.map { it.startTs to timeline.idleMoment(it.startTs - 1) }, moments, { it.second }) { follows(it.first) }
            val before = seen.mapNotNull { lastNoticeIn(it.startTs - SOON_MS, it.startTs) }
            val share = before.size.toDouble() / seen.size
            if (excess.z >= 3 && share >= 0.25) {
                val app = before.groupingBy { it.appPkg }.eachCount().maxBy { it.value }.key
                return mapOf("kind" to "message", "app" to app, "share" to share)
            }
        }
        val starts = episodes.map { it.startTs }.toSet()
        val answers = checkIns.filter { it.kind == CheckInKind.WHY && it.aboutTs in starts }.map { it.answer }
        val top = answers.groupingBy { it }.eachCount().maxByOrNull { it.value }
        if (top != null && answers.size >= 4 && top.value * 2 >= answers.size) {
            return mapOf("kind" to "reason", "answer" to top.key.name, "count" to top.value, "asked" to answers.size)
        }
        return if (coveredDays >= MapEngine.MIN_DAYS && seen.size >= 12) mapOf("kind" to "self") else null
    }

    // --- Answers ---------------------------------------------------------------

    private fun reasons(): InsightDraft? {
        val answers = checkIns.filter { it.kind == CheckInKind.WHY }
        if (answers.size < 12) return null
        val counts = CheckInKind.WHY.answers.associateWith { a -> answers.count { it.answer == a } }
        val top = counts.maxBy { it.value }
        val byStart = input.episodes.associateBy { it.startTs }
        val (bored, others) = answers.mapNotNull { a -> byStart[a.aboutTs]?.let { a.answer to it.seconds.toDouble() } }
            .partition { it.first == CheckInAnswer.BORED }.let { (b, o) -> b.map { it.second } to o.map { it.second } }
        val length = if (bored.size >= 6 && others.size >= 6 && abs(Stats.mannWhitneyZ(bored, others)) >= 2.5) {
            " Bored, you stay ${InsightFormat.duration(bored.median())}; otherwise ${InsightFormat.duration(others.median())}."
        } else ""
        return draft(
            InsightTypes.REASONS, "", 0.88,
            (if (top.value * 2 > answers.size) "You mostly pick up the phone " else "Your most common reason to pick up the phone: ") +
                when (top.key) {
                    CheckInAnswer.REPLY -> "to reply"
                    CheckInAnswer.NEED -> "because you need something"
                    CheckInAnswer.BORED -> "out of boredom"
                    else -> "without knowing why"
                },
            "That was your answer ${top.value} of the ${answers.size} times Revela asked.$length",
            Chart(listOf("Reply", "Need", "Bored", "Don't know"), counts.values.map { it.toDouble() }, setOf(counts.keys.indexOf(top.key)), "count"),
        )
    }

    private fun moods(): List<InsightDraft> =
        checkIns.filter { it.kind == CheckInKind.MOOD }.groupBy { it.app }.mapNotNull { (app, answers) ->
            val better = answers.count { it.answer == CheckInAnswer.BETTER }
            val worse = answers.count { it.answer == CheckInAnswer.WORSE }
            val top = maxOf(better, worse)
            if (answers.size < 5 || top < answers.size * 0.6) return@mapNotNull null
            answers.size to draft(
                InsightTypes.MOOD, app, 0.87,
                "Long stays ${Sites.inside(app, label(app))} leave you ${if (worse > better) "worse" else "better"}",
                "That's what you answered after $top of ${answers.size} of them.",
                facts = mapOf("app" to app, "feeling" to if (worse > better) "worse" else "better"),
            )
        }.sortedByDescending { it.first }.take(2).map { it.second }

    private fun energy(): InsightDraft? {
        val byDay = checkIns.filter { it.kind == CheckInKind.ENERGY }
            .associate { DayKeys.calendarDate(it.aboutTs, input.zone) to it.answer }
        if (byDay.size < 10) return null
        val counts = CheckInKind.ENERGY.answers.map { a -> byDay.values.count { it == a } }
        val nights = input.nights.associateBy { it.morning.toString() }
        val (low, other) = byDay.mapNotNull { (day, answer) -> nights[day]?.let { answer to it.restMinutes } }
            .partition { it.first == CheckInAnswer.LOW }.let { (l, o) -> l.map { it.second } to o.map { it.second } }
        val chart = Chart(listOf("Low", "Okay", "High"), counts.map { it.toDouble() }, setOf(counts.indices.maxBy { counts[it] }), "count")
        if (low.size >= 5 && other.size >= 5 && low.median() < other.median() - 20 && Stats.mannWhitneyZ(low, other) <= -2.5) {
            return draft(
                InsightTypes.ENERGY, "", 0.86,
                "Your low-energy mornings follow shorter nights",
                "The phone rested ${InsightFormat.duration(low.median() * 60)} before them, " +
                    "${InsightFormat.duration(other.median() * 60)} before the others. That's from ${low.size + other.size} mornings.",
                chart,
            )
        }
        val top = CheckInKind.ENERGY.answers[counts.indices.maxBy { counts[it] }]
        return draft(
            InsightTypes.ENERGY, "", 0.5,
            "Your most common morning energy: ${top.name.lowercase()}",
            "That was your answer on ${counts.max()} of ${byDay.size} mornings. No link with your nights so far.",
            chart,
        )
    }

    // --- Places ------------------------------------------------------------------

    private val stays = input.stays.filter { it.placeId in input.places }.sortedBy { it.startTs }

    private fun placeEffects(): List<InsightDraft> {
        if (stays.isEmpty()) return emptyList()
        val starts = stays.map { it.startTs }
        fun placeAt(ts: Long): Long? {
            // A fix every 20 minutes at best, so allow that much on either side.
            val i = starts.binarySearch(ts + 15 * MINUTE).let { if (it >= 0) it else -it - 2 }
            return stays.getOrNull(i)?.takeIf { ts <= it.endTs + 15 * MINUTE }?.placeId
        }
        val placed = recent.mapNotNull { e -> placeAt(e.startTs)?.let { it to e } }
        return placed.groupBy({ it.first }, { it.second }).mapNotNull { (place, here) ->
            if (here.size < 60 || here.distinctBy { it.dayKey }.size < 8) return@mapNotNull null
            val elsewhere = placed.filter { it.first != place }.map { it.second }
            val contrast = Stats.compare(here, elsewhere, { it.moment }) { it.seconds >= longS }
            val more = contrast.z >= MIN_Z && contrast.ratio >= 1.4
            val less = contrast.z <= -MIN_Z && contrast.ratio <= 0.7
            if (!more && !less) return@mapNotNull null
            val name = input.places.getValue(place)
            val rate = here.count { it.seconds >= longS }.toDouble() / here.size
            abs(contrast.z) to draft(
                InsightTypes.PLACE_EFFECT, "$place", 0.8,
                "$name: you get pulled in ${if (more) "more" else "less"} easily there",
                "${percent(rate)} of the times you pick up the phone there, you stay ${longS / 60} minutes or more. " +
                    "At the same hours in other places it's about ${percent(rate / contrast.ratio)}.",
                entityIds = ",$place,",
            )
        }.sortedByDescending { it.first }.take(2).map { it.second }
    }

    private fun arriving(): InsightDraft? {
        val from = recent.first().startTs
        val arrivals = stays.zipWithNext()
            .filter { (a, b) -> b.placeId != a.placeId && b.startTs - a.endTs <= 120 * MINUTE && b.startTs >= from }.map { it.second }
        if (arrivals.size < 10) return null
        val times = arrivals.map { it.startTs }
        val ordinary = generateSequence(times.first()) { it + 30 * MINUTE }.takeWhile { it < times.last() }
            .filter { t -> times.none { abs(it - t) < 60 * MINUTE } }.map { it to timeline.use(it, it + AFTER_ARRIVAL_MS) }.toList()
        return arrivals.groupBy { it.placeId }.flatMap { (place, there) ->
            if (there.size < 10) return@flatMap emptyList()
            val after = there.map { it.startTs to timeline.use(it.startTs, it.startTs + AFTER_ARRIVAL_MS) }
            after.flatMap { it.second.keys }.distinct().mapNotNull { app ->
                fun uses(slot: Pair<Long, Map<String, Int>>) = (slot.second[app] ?: 0) >= 5 * 60
                val hits = after.count(::uses)
                if (hits < 8) return@mapNotNull null
                val excess = Stats.excess(after, ordinary, { timeline.moment(it.first) }, ::uses)
                if (excess.z < MIN_Z || excess.lift < 1.5) return@mapNotNull null
                val rate = hits.toDouble() / after.size
                excess.z to draft(
                    InsightTypes.ARRIVAL, "$place:$app", 0.78,
                    "Arriving at ${input.places.getValue(place)} sets off ${label(app)}",
                    "On ${percent(rate)} of arrivals you spend 5 minutes or more in it within 45 minutes. " +
                        "At the same hours without arriving anywhere: ${percent(rate / excess.lift)}.",
                    entityIds = ",$place,",
                )
            }
        }.maxByOrNull { it.first }?.second
    }

    // --- Kinds of days ---------------------------------------------------------------

    private class Contrast(val low: Double, val high: Double, val difference: Double)

    /** Phone time on the days with most of a signal against those with least, weekdays and weekends each with their own usual. */
    private fun contrast(signal: Map<String, Double>, weekdaysOnly: Boolean): Contrast? {
        val seconds = input.episodes.groupBy { it.dayKey }.mapValues { (_, e) -> e.sumOf { it.seconds }.toDouble() }
        val type = { day: String -> DayKeys.dayType(day) }
        val rows = seconds.keys.filter { it in signal && (!weekdaysOnly || type(it) == DayType.WEEKDAY) }
        if (rows.size < 24) return null
        val usual = rows.groupBy(type).mapValues { (_, d) -> d.map { seconds.getValue(it) }.median() }
        val sorted = rows.map { signal.getValue(it) }.sorted()
        val low = sorted[sorted.size / 3]
        val high = sorted[sorted.size * 2 / 3]
        if (high <= low) return null
        fun phone(test: (Double) -> Boolean) =
            rows.filter { test(signal.getValue(it)) }.map { seconds.getValue(it) - usual.getValue(type(it)) }
        val calm = phone { it <= low }
        val full = phone { it >= high }
        val difference = full.median() - calm.median()
        if (minOf(calm.size, full.size) < 8 || abs(Stats.mannWhitneyZ(full, calm)) < 3.2 || abs(difference) < 15 * 60) return null
        return Contrast(low, high, difference)
    }

    private fun dayLoad(): InsightDraft? = contrast(input.busyMinutes, weekdaysOnly = true)?.let { c ->
        val more = c.difference > 0
        draft(
            InsightTypes.DAY_LOAD, "", 0.76,
            "Full days come with ${if (more) "more" else "less"} phone",
            "${InsightFormat.duration(abs(c.difference))} ${if (more) "more" else "less"} on weekdays with " +
                "${InsightFormat.duration(c.high * 60)} or more in your calendar, against those with " +
                (if (c.low < 1) "nothing planned." else "${InsightFormat.duration(c.low * 60)} or less."),
        )
    }

    private fun movement(): InsightDraft? = contrast(input.steps, weekdaysOnly = false)?.let { c ->
        val more = c.difference > 0
        draft(
            InsightTypes.MOVEMENT, "", 0.77,
            "Days with more walking come with ${if (more) "more" else "less"} phone",
            "${InsightFormat.duration(abs(c.difference))} ${if (more) "more" else "less"} on days over ${steps(c.high)} steps than on days " +
                "under ${steps(c.low)}. They go together; that doesn't prove one causes the other.",
        )
    }

    private fun steps(n: Double) = "%,d".format(java.util.Locale.ENGLISH, (n / 100).roundToInt() * 100)

    // --- Decisions ---------------------------------------------------------------------

    private class Step(val from: String, val to: String, val moment: Int, val dayKey: String)

    /** Where the owner was just before ordering, buying or going somewhere. */
    private fun decisions(): List<InsightDraft> {
        val steps = recent.flatMap { e -> e.visits.zipWithNext { a, b -> Step(a.appPkg, b.appPkg, e.moment, e.dayKey) } }
        return steps.filter { AppPackages.decision(it.to) != null }.groupBy { it.to }.flatMap { (app, into) ->
            val action = AppPackages.decision(app)!!
            into.groupBy { it.from }.mapNotNull { (from, hits) ->
                if (hits.size < 8 || hits.distinctBy { it.dayKey }.size < 6) return@mapNotNull null
                // Steps into `from` cannot come from it, so they are no comparison.
                val excess = Stats.excess(into, steps.filter { it.to != app && it.to != from && it.from != app }, { it.moment }) { it.from == from }
                if (excess.z < MIN_Z || excess.lift < 1.5) return@mapNotNull null
                excess.z to draft(
                    InsightTypes.DECISION, "$from>$app", 0.79,
                    "${label(from)} often comes right before ${label(app)}",
                    "When you open ${label(app)} to $action from another app, ${percent(hits.size.toDouble() / into.size)} of the time it's from " +
                        "${label(from)}. For other apps at the same hours: ${percent(hits.size.toDouble() / into.size / excess.lift)}. " +
                        "Revela sees the app being opened, not what you do in it.",
                )
            }
        }.sortedByDescending { it.first }.take(2).map { it.second }
    }

    private fun percent(share: Double) = "${(share.coerceIn(0.0, 1.0) * 100).roundToInt()}%"

    private fun draft(type: String, key: String, confidence: Double, headline: String, detail: String, chart: Chart? = null, entityIds: String? = null, facts: Map<String, Any?> = emptyMap()) =
        InsightDraft(
            type = type,
            dedupeKey = "$type:$key",
            confidence = confidence,
            windowStart = recent.first().startTs,
            windowEnd = input.now,
            statPayload = toJson(facts + listOfNotNull(chart?.let { "chart" to it })),
            text = "$headline\n$detail",
            entityIds = entityIds,
        )

    private companion object {
        const val MINUTE = 60_000L
        const val SOON_MS = 2 * MINUTE
        const val AFTER_ARRIVAL_MS = 45 * MINUTE
        const val MIN_Z = 4.0
    }
}
