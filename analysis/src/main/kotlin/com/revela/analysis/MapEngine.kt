package com.revela.analysis

import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import com.revela.core.model.Sites
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How the owner uses the phone, as a mechanism: which app lets them in, where
 * they get held, how they leave, how soon they return and what their nights
 * look like afterwards.
 *
 * Every link has to beat what the same hours of the same kind of day would
 * produce anyway. Links are associations; the wording never claims a cause.
 */
class MapEngine(private val label: (String) -> String) {

    data class Input(
        val sessions: List<SessionRow>,
        val nights: List<Night>,
        val todayKey: String,
        val now: Long,
        val zone: ZoneId,
        /** Dedupe keys the owner marked "true for me": kept on weaker evidence, and first. */
        val confirmed: Set<String> = emptySet(),
        /** Marked "wrong": left out, so the next strongest takes the place. */
        val rejected: Set<String> = emptySet(),
        /** What usually sets these episodes off, if known; stored with the loop. */
        val trigger: (List<Episode>) -> Map<String, Any?>? = { null },
    )

    private enum class Kind { PULL, CHECK }

    /** [entry] null means it happens whatever was opened first. */
    private data class Route(val kind: Kind, val entry: String?, val app: String) {
        val key get() = "${InsightTypes.LOOP}:${kind.name.lowercase()}:${entry ?: "any"}:$app"
    }

    /** [weight] is what a loop is ranked by, in seconds: for an app's first loop all long stays there, however they began. */
    private class Found(val route: Route, val episodes: List<Episode>, val excess: Excess?, val weight: Int = episodes.sumOf { it.secondsIn(route.app) })

    private class NightEffect(val app: String, val later: Double, val restLess: Double, val draft: InsightDraft)

    private lateinit var input: Input

    /** Finished days, oldest first. */
    private lateinit var all: List<Episode>
    private lateinit var days: List<String>
    private lateinit var recent: List<Episode>
    private lateinit var recentDays: List<String>
    private lateinit var gapAfter: Map<Long, Long>
    private lateinit var before: Map<Long, Episode>

    private lateinit var handovers: Handovers

    /** The sessions with players and viewers still apart from the apps they belong to. */
    private lateinit var separate: List<SessionRow>

    private var longS = 0

    fun generate(whole: Input): List<InsightDraft> {
        val lately = LocalDate.parse(whole.todayKey).minusDays(RECENT_DAYS.toLong()).atStartOfDay(whole.zone).toInstant().toEpochMilli()
        handovers = Handovers.find(whole.sessions.filter { it.startTs >= lately }) { DayKeys.dayKey(it, whole.zone) }
        input = whole.copy(sessions = handovers.join(whole.sessions))
        separate = whole.sessions.sortedBy { it.startTs }
        all = Episodes.build(input.sessions, input.zone).filter { it.dayKey < input.todayKey }
        days = all.map { it.dayKey }.distinct()
        if (days.size < MIN_DAYS) return emptyList()
        recentDays = days.takeLast(RECENT_DAYS)
        recent = all.filter { it.dayKey >= recentDays.first() }
        gapAfter = all.zipWithNext { a, b -> a.startTs to b.startTs - a.endTs }.toMap()
        before = all.zipWithNext { a, b -> b.startTs to a }.toMap()
        longS = longThreshold(recent)

        val nightEffects = nightEffects()
        val loops = strongest(detect(recent))
        val drafts = loops.map { loop(it, nightEffects) } +
            goneLoops(loops) + doors() + chains(loops) + nightEffects.map { it.draft } +
            listOfNotNull(sessionTypes(), weakHours(), wayOut(), comingBack(), focus())
        return drafts.filter { it.dedupeKey !in input.rejected }
    }

    // --- Loops -------------------------------------------------------------

    private fun matches(route: Route, e: Episode): Boolean = when (route.kind) {
        Kind.PULL -> (route.entry == null || e.first == route.entry) && e.secondsIn(route.app) >= longS
        // A short look at an app that was also in the episode just before.
        Kind.CHECK -> e.first == route.app && e.seconds < CHECK_S &&
            justBefore(e)?.let { it.secondsIn(route.app) > 0 } == true
    }

    private fun justBefore(e: Episode): Episode? = before[e.startTs]?.takeIf { e.startTs - it.endTs <= SOON_MS }

    private fun detect(window: List<Episode>): List<Found> {
        val found = mutableListOf<Found>()
        fun enough(route: Route, episodes: List<Episode>, count: Int): Boolean {
            val ease = if (route.key in input.confirmed) 0.5 else 1.0
            return episodes.size >= count * ease && episodes.distinctBy { it.dayKey }.size >= MIN_LOOP_DAYS * ease
        }

        val apps = window.flatMap { e -> e.visits.map { it.appPkg } }.distinct()
        for (app in apps) {
            val held = window.filter { it.secondsIn(app) >= longS }
            val routes = mutableListOf<Found>()
            for ((entry, episodes) in held.groupBy { it.first }) {
                val route = Route(Kind.PULL, entry, app)
                if (!enough(route, episodes, MIN_LOOP_COUNT)) continue
                if (entry == app) {
                    routes += Found(route, episodes, null)
                    continue
                }
                // Among episodes not already started in the app itself: does this door lead there more often?
                val (cases, others) = window.filter { it.first != app }.partition { it.first == entry }
                val excess = Stats.excess(cases, others, { it.moment }) { it.secondsIn(app) >= longS }
                if (excess.z >= MIN_Z && excess.lift >= 1.5) routes += Found(route, episodes, excess)
            }
            val total = held.sumOf { it.secondsIn(app) }
            // Going straight there is the pattern only if that is how most of the time there begins.
            val direct = routes.singleOrNull()?.takeIf { it.route.entry == app && it.route.key !in input.confirmed }
            if (routes.isEmpty() || direct != null && direct.weight * 2 < total) {
                val route = Route(Kind.PULL, null, app)
                if (enough(route, held, MIN_LOOP_COUNT)) {
                    routes.clear()
                    routes += Found(route, held, null)
                }
            }
            found += routes.sortedByDescending { it.episodes.size }.take(2)
                .mapIndexed { i, f -> if (i == 0) Found(f.route, f.episodes, f.excess, total) else f }
        }

        val returns = window.filter { justBefore(it) != null }
        for (app in apps) {
            val route = Route(Kind.CHECK, app, app)
            val (after, others) = returns.partition { justBefore(it)!!.secondsIn(app) > 0 }
            val episodes = after.filter { matches(route, it) }
            if (!enough(route, episodes, MIN_CHECK_COUNT)) continue
            // Opened again more often than it is opened after having been in other apps?
            val excess = Stats.excess(after, others, { it.moment }) { it.first == app && it.seconds < CHECK_S }
            if (excess.z >= MIN_Z && excess.lift >= 1.5) found += Found(route, episodes, excess)
        }
        return found.filter { it.route.key !in input.rejected }
    }

    /** The owner's confirmed loops first, then those that take the most time, with room for checking loops. */
    private fun strongest(found: List<Found>): List<Found> {
        val (checks, pulls) = found.partition { it.route.kind == Kind.CHECK }
        val pullsRanked = pulls.sortedByDescending { it.weight }
        val checksRanked = checks.sortedByDescending { it.episodes.size }
        val (sure, rest) = (pullsRanked.take(4) + checksRanked + pullsRanked.drop(4))
            .partition { it.route.key in input.confirmed }
        val checksShown = checksRanked.take(MAX_LOOPS - minOf(pulls.size, 4)).toSet()
        return (sure + rest.filter { it.route.kind == Kind.PULL || it in checksShown }).take(MAX_LOOPS)
    }

    private fun loop(found: Found, nightEffects: List<NightEffect>): InsightDraft {
        val (kind, entry, app) = found.route
        val episodes = found.episodes
        val weeks = recentDays.size / 7.0
        val perWeek = episodes.size / weeks
        val stay = episodes.map { it.secondsIn(app).toDouble() }.median()
        val daysSeen = episodes.distinctBy { it.dayKey }.size
        val middle = episodes.mapNotNull { e ->
            e.visits.drop(1).takeWhile { it.appPkg != app }.map { it.appPkg }.distinct()
                .takeIf { kind == Kind.PULL && entry != null && entry != app }
        }.flatten().filter { it != entry }.groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.takeIf { it.value >= episodes.size * 0.4 }?.key
        val exits = episodes.groupingBy { it.last }.eachCount()
        val returns = episodes.mapNotNull { gapAfter[it.startTs] }.map { it / 1000.0 }
        val again = if (kind == Kind.PULL) null else {
            episodes.map { (it.startTs - before.getValue(it.startTs).endTs) / 1000.0 }.median()
        }
        val hours = List(24) { h -> episodes.count { it.hour == h } }
        val peak = (0..23).maxBy { h -> (0..2).sumOf { hours[(h + it) % 24] } }
        val peakShare = (0..2).sumOf { hours[(peak + it) % 24] }.toDouble() / episodes.size
        val night = nightEffects.firstOrNull { kind == Kind.PULL && it.app == app }
        val sure = when {
            daysSeen >= 20 && (found.excess == null || found.excess.z >= 5) -> "very"
            daysSeen >= 12 -> "fairly"
            else -> "early"
        }
        val name = label(app)
        val often = times(perWeek)
        val included = partsNamed(app, episodes)
        val (headline, detail) = when {
            kind == Kind.CHECK -> "You keep going back to $name" to
                "$often you reopen it within 10 minutes of putting it down, for ${short(stay)}."
            entry == null -> "$name holds you, whatever you opened first" to
                "$often you end up there for ${InsightFormat.duration(stay)}$included."
            entry == app -> "You go straight to $name and stay" to
                "$often you open it first and stay for ${InsightFormat.duration(stay)}$included."
            else -> "${label(entry)} leads you to $name" to
                "$often you open ${label(entry)} first and end up ${Sites.inside(app, name)} for ${InsightFormat.duration(stay)}$included."
        }
        val payload = mapOf(
            "kind" to kind.name.lowercase(),
            "entry" to entry,
            "middle" to middle,
            "app" to app,
            "staySeconds" to stay,
            "perWeek" to perWeek,
            "weekSeconds" to episodes.sumOf { it.secondsIn(app) } / weeks,
            "appWeekSeconds" to recent.map { it.secondsIn(app) }.filter { it >= longS }.sum() / weeks,
            "hours" to hours,
            "peakHour" to peak.takeIf { peakShare >= 0.35 },
            "peakShare" to peakShare,
            "exitHere" to (exits[app] ?: 0).toDouble() / episodes.size,
            "exitApp" to exits.filterKeys { it != app }.maxByOrNull { it.value }?.key,
            "returnSeconds" to returns.takeIf { it.isNotEmpty() }?.median(),
            "againSeconds" to again,
            "nightLater" to night?.later,
            "nightRestLess" to night?.restLess,
            "daysSeen" to daysSeen,
            "daysTotal" to recentDays.size,
            "longSeconds" to longS,
            "lift" to found.excess?.lift,
            "sure" to sure,
            "trend" to trend(found.route),
            "trigger" to input.trigger(episodes),
            "examples" to episodes.takeLast(3).reversed().map { e ->
                mapOf("start" to e.startTs, "visits" to e.visits.map { listOf(it.appPkg, it.seconds) })
            },
        )
        val rank = if (found.route.key in input.confirmed) 0.5 else 0.0
        return InsightDraft(
            type = InsightTypes.LOOP,
            dedupeKey = found.route.key,
            confidence = (0.5 * (1 - 1 / (1 + found.weight / weeks / 3600)) + rank).coerceIn(0.0, 1.0),
            windowStart = recent.first().startTs,
            windowEnd = input.now,
            statPayload = toJson(payload),
            text = "$headline\n$detail",
        )
    }

    /** Names the players and viewers that a good part of the time in [app] was spent in. */
    private fun partsNamed(app: String, episodes: List<Episode>): String {
        val parts = handovers.parts(app)
        if (parts.isEmpty()) return ""
        val from = episodes.first().startTs
        val times = episodes.map { it.startTs to it.endTs }
        val seconds = HashMap<String, Long>()
        var i = 0
        for (s in separate.dropWhile { it.endTs < from }) {
            while (i < times.size && times[i].second <= s.startTs) i++
            if (i == times.size) break
            if (s.startTs >= times[i].first && (s.appPkg == app || s.appPkg in parts)) seconds.merge(s.appPkg, s.endTs - s.startTs, Long::plus)
        }
        val total = seconds.values.sum()
        val named = parts.filter { (seconds[it] ?: 0) * 5 >= total && total > 0 }.sortedByDescending { seconds[it] }.take(2)
        return if (named.isEmpty()) "" else ", ${named.joinToString(" and ") { label(it) }} included"
    }

    private fun dailyCounts(route: Route): List<Double> {
        val counts = all.filter { matches(route, it) }.groupingBy { it.dayKey }.eachCount()
        return days.map { (counts[it] ?: 0).toDouble() }
    }

    private fun trend(route: Route): String {
        val counts = dailyCounts(route)
        val before = counts.dropLast(TREND_DAYS)
        val lately = counts.takeLast(TREND_DAYS)
        if (before.size < TREND_DAYS || abs(Stats.mannWhitneyZ(lately, before)) < 3) return "steady"
        val ratio = lately.average() / before.average().coerceAtLeast(1e-6)
        return when {
            ratio >= 5 -> "new"
            ratio >= 1.4 -> "growing"
            ratio <= 0.7 -> "fading"
            else -> "steady"
        }
    }

    /** Loops from the months before that have all but stopped. */
    private fun goneLoops(current: List<Found>): List<InsightDraft> {
        val earlier = all.filter { it.dayKey < recentDays.first() }
        if (days.size - recentDays.size < TREND_DAYS) return emptyList()
        return strongest(detect(earlier)).filter { f -> current.none { it.route == f.route } }.mapNotNull { found ->
            val (kind, entry, app) = found.route
            // Long stays in an app have faded only if they have however they began.
            val counts = dailyCounts(if (entry == app && kind == Kind.PULL) Route(kind, null, app) else found.route)
            val then = counts.dropLast(recentDays.size).average() * 7
            val now = counts.takeLast(TREND_DAYS).average() * 7
            if (then < 3 || now > then / 4) return@mapNotNull null
            if (Stats.mannWhitneyZ(counts.takeLast(TREND_DAYS), counts.dropLast(recentDays.size)) > -4) return@mapNotNull null
            val name = when {
                kind == Kind.CHECK -> "rechecking ${label(app)}"
                entry == null || entry == app -> "long stays ${Sites.inside(app, label(app))}"
                else -> "${label(entry)} to ${label(app)}"
            }
            draft(
                InsightTypes.LOOP_GONE, found.route.key, 0.6,
                "A loop that faded: $name",
                "It used to happen ${times(then).lowercase()}. In the last four weeks: " +
                    (if (now < 0.75) "hardly ever" else times(now).lowercase()) + ".",
            )
        }.take(2)
    }

    // --- Ways in, chains, ways out, returns ----------------------------------

    /** Apps that get opened for a moment, after which the time goes elsewhere. */
    private fun doors(): List<InsightDraft> {
        fun strays(e: Episode) = e.seconds >= longS &&
            e.secondsIn(e.first) + handovers.nextSteps(e.first).sumOf { e.secondsIn(it) } < e.seconds / 2
        return recent.groupBy { it.first }.mapNotNull { (app, cases) ->
            if (cases.count(::strays) < MIN_LOOP_COUNT) return@mapNotNull null
            val others = recent.filter { it.first != app }
            val excess = Stats.excess(cases, others, { it.moment }, ::strays)
            if (excess.z < MIN_Z || excess.lift < 1.5) return@mapNotNull null
            val rate = cases.count(::strays).toDouble() / cases.size
            excess.z to draft(
                InsightTypes.DOOR, app, 0.8,
                "Opening ${label(app)} first often turns into something longer",
                "${percent(rate)} of the times you start there, you're still on the phone after ${longS / 60} minutes, " +
                    "mostly in other apps. Starting elsewhere at the same hours: ${percent(rate / excess.lift)}.",
                Chart(listOf("Other apps first", "${label(app)} first"), listOf(rate / excess.lift * 100, rate * 100), setOf(1), "percent"),
            )
        }.sortedByDescending { it.first }.take(1).map { it.second }
    }

    private class Step(val from: String, val to: String, val moment: Int, val dayKey: String)

    private fun chains(loops: List<Found>): List<InsightDraft> {
        val shown = loops.map { it.route.entry to it.route.app }.toSet()
        val steps = recent.flatMap { e -> e.visits.zipWithNext { a, b -> Step(a.appPkg, b.appPkg, e.moment, e.dayKey) } }
        val byFrom = steps.groupBy { it.from }
        return steps.groupBy { it.from to it.to }.mapNotNull { (pair, hits) ->
            val (from, to) = pair
            if (pair in shown || hits.size < MIN_CHAIN_COUNT || hits.distinctBy { it.dayKey }.size < MIN_LOOP_DAYS) return@mapNotNull null
            val cases = byFrom.getValue(from)
            // The same choice from elsewhere: `to`, or anything that is neither `from` nor `to`. Counting
            // steps back to `from` would make a favourite app seem to lead everywhere.
            val others = steps.filter { it.from != from && it.from != to && it.to != from }
            val excess = Stats.excess(cases, others, { it.moment }) { it.to == to }
            if (excess.z < MIN_Z || excess.lift < 1.5) return@mapNotNull null
            excess.z to draft(
                InsightTypes.CHAIN, "$from>$to", 0.7,
                "After ${label(from)}, you tend to open ${label(to)}",
                "When you move on from ${label(from)}, ${percent(hits.size.toDouble() / cases.size)} of the time it's to ${label(to)}. " +
                    "That's ${factor(excess.lift)} as often as from other apps at the same hours.",
            )
        }.sortedByDescending { it.first }.take(2).map { it.second }
    }

    private fun wayOut(): InsightDraft? {
        val long = recent.filter { it.seconds >= longS }
        if (long.size < MIN_LOOP_COUNT) return null
        fun holder(e: Episode) = e.visits.groupBy { it.appPkg }.maxBy { (_, v) -> v.sumOf { it.seconds } }.key
        val inside = long.count { it.last == holder(it) }.toDouble() / long.size
        val exit = long.filter { it.last != holder(it) }.groupingBy { it.last }.eachCount().maxByOrNull { it.value }
        val quick = recent.count { it.seconds < 60 }.toDouble() / recent.size
        return draft(
            InsightTypes.WAY_OUT, "", 0.5,
            if (inside >= 0.5) "Long sessions mostly end inside the app that held you" else "You usually leave a long session through another app",
            "After ${longS / 60} minutes or more, you lock the phone straight from that app ${percent(inside)} of the time." +
                (exit?.takeIf { it.value >= long.size * 0.1 }?.let { " Otherwise the last stop is most often ${label(it.key)}." } ?: "") +
                " ${percent(quick)} of all sessions are over within a minute.",
        )
    }

    private fun comingBack(): InsightDraft? {
        val gaps = recent.mapNotNull { gapAfter[it.startTs] }.filter { it < 3 * 60 * 60 * 1000L }.map { it / 60_000.0 }
        if (gaps.size < 100) return null
        val buckets = listOf(0.0, 2.0, 5.0, 10.0, 30.0, 60.0, 180.0)
        val counts = buckets.zipWithNext { lo, hi -> gaps.count { it >= lo && it < hi } * 100.0 / gaps.size }
        val typical = gaps.median()
        val soon = recent.filter { (gapAfter[it.startTs] ?: Long.MAX_VALUE) <= SOON_MS }.map { it.startTs }.toSet()
        val to = all.zipWithNext().filter { it.first.startTs in soon }.groupingBy { it.second.first }.eachCount()
            .maxByOrNull { it.value }
        return draft(
            InsightTypes.COMING_BACK, "", 0.55,
            "You're usually back on the phone within ${InsightFormat.duration(typical * 60)}",
            "${percent(counts.take(3).sum() / 100)} of the time you return within 10 minutes" +
                (to?.let { ", most often to ${label(it.key)}" } ?: "") + ".",
            Chart(
                listOf("<2m", "2–5m", "5–10m", "10–30m", "30–60m", "1–3h"), counts,
                setOf(counts.indices.maxBy { counts[it] }), "percent",
            ),
        )
    }

    // --- When and what kind --------------------------------------------------

    private fun weakHours(): InsightDraft? {
        val total = IntArray(24)
        val long = IntArray(24)
        recent.forEach { total[it.hour]++; if (it.seconds >= longS) long[it.hour]++ }
        val overall = long.sum().toDouble() / total.sum()
        class Window(val start: Int, val rate: Double, val z: Double)
        val best = (0..23).mapNotNull { h ->
            val hours = (0..2).map { (h + it) % 24 }
            val n = hours.sumOf { total[it] }
            if (n < 40) return@mapNotNull null
            val rate = hours.sumOf { long[it] }.toDouble() / n
            Window(h, rate, (rate - overall) / kotlin.math.sqrt(overall * (1 - overall) / n + 1e-12))
        }.maxByOrNull { it.z }?.takeIf { it.z >= 4 && it.rate >= overall * 1.4 } ?: return null
        return draft(
            InsightTypes.WEAK_HOURS, "", 0.75,
            "You're most easily pulled in between ${hour(best.start)} and ${hour(best.start + 3)}",
            "${percent(best.rate)} of the times you pick up the phone then, you stay ${longS / 60} minutes or more. " +
                "Over the whole day it's ${percent(overall)}.",
            Chart(
                List(24) { if (it % 6 == 0) hour(it) else "" },
                List(24) { if (total[it] < 10) 0.0 else long[it] * 100.0 / total[it] },
                (0..2).map { (best.start + it) % 24 }.toSet(), "percent",
            ),
        )
    }

    private fun sessionTypes(): InsightDraft? {
        val nightStarts = recent.filter { (gapAfter[it.startTs] ?: 0) >= 3 * 60 * 60 * 1000L && (it.hour >= 19 || it.hour < 4) }
            .map { it.endTs }
        fun beforeSleep(e: Episode) = nightStarts.binarySearch(e.endTs).let { at ->
            val next = nightStarts.getOrNull(if (at >= 0) at else -at - 1)
            next != null && next - e.endTs <= 60 * 60 * 1000L
        }
        fun share(e: Episode, test: (String) -> Boolean) =
            e.visits.sumOf { if (test(it.appPkg)) it.seconds else 0 }.toDouble() / e.seconds.coerceAtLeast(1)
        val types = recent.groupBy { e ->
            when {
                e.seconds < 60 -> "Quick check"
                beforeSleep(e) -> "Wind down"
                e.seconds >= longS -> "Long pull"
                share(e, AppPackages::isMessaging) > 0.5 -> "Reply"
                share(e, AppPackages::isLookup) > 0.5 -> "Search"
                else -> "Short visit"
            }
        }
        val rows = types.map { (name, e) ->
            Triple(name, e.size.toDouble() / recentDays.size, e.sumOf { it.seconds }.toDouble() / recentDays.size)
        }.sortedByDescending { it.third }
        val total = rows.sumOf { it.third }
        val top = rows.first()
        return draft(
            InsightTypes.SESSION_TYPES, "", 0.8,
            "${plural(top.first)} take ${percent(top.third / total)} of your phone time",
            "They are ${percent(top.second / rows.sumOf { it.second })} of the times you pick it up.",
            extra = mapOf("types" to rows.map { listOf(it.first, it.second, it.third) }, "longMinutes" to longS / 60),
        )
    }

    // --- Effects -------------------------------------------------------------

    /**
     * Evenings with an app against evenings without it. Use is measured in the
     * two hours before the owner's early bedtimes, so staying up late cannot by
     * itself create the use it is compared with.
     */
    private fun nightEffects(): List<NightEffect> {
        val from = LocalDate.parse(days.first())
        val candidates = input.nights.filter { it.morning > from }
        if (candidates.size < 30) return emptyList()
        val until = candidates.map { it.downMinute }.sorted()[candidates.size / 5]
        val nights = candidates.filter { it.downMinute >= until }
        val windows = nights.map { night ->
            val midday = night.morning.minusDays(1).atTime(12, 0).atZone(input.zone).toInstant().toEpochMilli()
            val end = midday + (until * 60_000).toLong()
            end - 2 * 60 * 60 * 1000L to end
        }
        val sorted = input.sessions.sortedBy { it.startTs }
        val use = windows.map { (start, end) ->
            var i = sorted.binarySearchBy(start - 6 * 60 * 60 * 1000L) { it.startTs }.let { if (it < 0) -it - 1 else it }
            val seconds = HashMap<String, Long>()
            while (i < sorted.size && sorted[i].startTs < end) {
                val s = sorted[i++]
                val overlap = minOf(s.endTs, end) - maxOf(s.startTs, start)
                if (overlap > 0) seconds.merge(s.appPkg, overlap / 1000, Long::plus)
            }
            seconds
        }
        // Weekend nights run later anyway; compare each night with its own kind.
        fun adjusted(value: (Night) -> Double): List<Double> {
            val usual = nights.groupBy { isWeekendNight(it) }.mapValues { (_, n) -> n.map(value).median() }
            return nights.map { value(it) - usual.getValue(isWeekendNight(it)) }
        }
        val down = adjusted { it.downMinute }
        val rest = adjusted { it.restMinutes }

        return use.flatMap { it.keys }.distinct().mapNotNull { app ->
            val (with, without) = nights.indices.partition { (use[it][app] ?: 0) >= 15 * 60 }
            if (with.size < 10 || without.size < 10) return@mapNotNull null
            fun z(v: List<Double>) = Stats.mannWhitneyZ(with.map { v[it] }, without.map { v[it] })
            fun difference(v: List<Double>) = with.map { v[it] }.median() - without.map { v[it] }.median()
            val later = difference(down)
            if (abs(z(down)) < 3.5 || abs(later) < 15) return@mapNotNull null
            val restLess = -difference(rest)
            val restCounts = abs(z(rest)) >= 2.5 && abs(restLess) >= 15 && restLess > 0 == later > 0
            val minutes = InsightFormat.duration(abs(later) * 60)
            val window = "${InsightFormat.clock(until + 12 * 60 - 120)} and ${InsightFormat.clock(until + 12 * 60)}"
            NightEffect(
                app, later, if (restCounts) restLess else 0.0,
                draft(
                    InsightTypes.NIGHT_EFFECT, app, 0.85,
                    "Evenings with ${label(app)} end $minutes ${if (later > 0) "later" else "earlier"}",
                    "Compared with evenings when you spend less than 15 minutes in it between $window. " +
                        (if (restCounts) "The phone then also rests ${InsightFormat.duration(abs(restLess) * 60)} ${if (restLess > 0) "less" else "more"}. " else "") +
                        "They go together; that doesn't prove one causes the other.",
                    extra = mapOf("app" to app, "later" to later, "from" to (until - 120 + 12 * 60).roundToInt(), "with" to with.size, "without" to without.size),
                ),
            ) to abs(z(down))
        }.sortedByDescending { it.second }.take(2).map { it.first }
    }

    private fun isWeekendNight(night: Night) = night.morning.dayOfWeek in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    /** The longest stretch without the phone in each day, between the first use and 22:00. */
    private fun focus(): InsightDraft? {
        class Stretch(val dayKey: String, val seconds: Double, val startHour: Int, val breaker: String)
        val longest = recent.groupBy { it.dayKey }.mapNotNull { (day, episodes) ->
            episodes.zipWithNext().filter { (_, b) -> b.hour in 6..21 }
                .maxByOrNull { (a, b) -> b.startTs - a.endTs }
                ?.let { (a, b) ->
                    Stretch(day, (b.startTs - a.endTs) / 1000.0, Instant.ofEpochMilli(a.endTs).atZone(input.zone).hour, b.first)
                }
        }
        if (longest.size < MIN_DAYS) return null
        val typical = longest.map { it.seconds }.median()
        val breaker = longest.groupingBy { it.breaker }.eachCount().maxBy { it.value }
        val byWeekday = DayOfWeek.entries.map { dow ->
            longest.filter { LocalDate.parse(it.dayKey).dayOfWeek == dow }.map { it.seconds }.takeIf { it.isNotEmpty() }?.median() ?: 0.0
        }
        val startHour = longest.map { it.startHour.toDouble() }.median().roundToInt()
        return draft(
            InsightTypes.FOCUS, "", 0.65,
            "Your longest stretch without the phone is about ${InsightFormat.duration(typical)}",
            "On a typical day it starts around ${hour(startHour)}. " +
                "${label(breaker.key)} ends it most often (${percent(breaker.value.toDouble() / longest.size)} of days).",
            Chart(
                DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }, byWeekday,
                setOf(byWeekday.indices.maxBy { byWeekday[it] }),
            ),
        )
    }

    // --- Words ---------------------------------------------------------------

    private fun times(perWeek: Double): String = when {
        perWeek >= 10.5 -> "About ${(perWeek / 7).roundToInt().coerceAtLeast(2)} times a day"
        perWeek >= 5.5 -> "About once a day"
        perWeek >= 1.5 -> "About ${perWeek.roundToInt()} times a week"
        else -> "About once a week"
    }

    private fun short(seconds: Double) = if (seconds < 90) "${seconds.roundToInt()} seconds" else InsightFormat.duration(seconds)
    private fun percent(share: Double) = "${(share * 100).roundToInt()}%"
    private fun factor(lift: Double) = if (lift < 1.9) "%.1f times".format(Locale.US, lift) else if (lift < 2.5) "twice" else "${lift.roundToInt()} times"
    private fun hour(h: Int) = "%02d:00".format(Locale.US, Math.floorMod(h, 24))
    private fun plural(type: String) = when (type) {
        "Quick check" -> "Quick checks"
        "Reply" -> "Replies"
        "Search" -> "Searches"
        "Wind down" -> "The last sessions before sleep"
        else -> "${type}s"
    }

    private fun draft(
        type: String,
        key: String,
        confidence: Double,
        headline: String,
        detail: String,
        chart: Chart? = null,
        extra: Map<String, Any?> = emptyMap(),
    ) = InsightDraft(
        type = type,
        dedupeKey = "$type:$key",
        confidence = confidence,
        windowStart = recent.first().startTs,
        windowEnd = input.now,
        statPayload = toJson(extra + listOfNotNull(chart?.let { "chart" to it })),
        text = "$headline\n$detail",
    )

    companion object {
        const val MIN_DAYS = 14
        const val RECENT_DAYS = 56

        /** What counts as long for this person: the top fifth of their episodes, within 10 to 20 minutes. */
        fun longThreshold(episodes: List<Episode>): Int {
            val lengths = episodes.map { it.seconds }.sorted()
            if (lengths.isEmpty()) return 600
            return lengths[(lengths.size * 0.8).toInt().coerceAtMost(lengths.lastIndex)].coerceIn(600, 1200) / 60 * 60
        }
        private const val TREND_DAYS = 28
        private const val MAX_LOOPS = 5
        private const val MIN_LOOP_COUNT = 12
        private const val MIN_CHECK_COUNT = 30
        private const val MIN_CHAIN_COUNT = 20
        private const val MIN_LOOP_DAYS = 8
        private const val MIN_Z = 4.0
        private const val CHECK_S = 120
        private const val SOON_MS = 10 * 60 * 1000L
    }
}
