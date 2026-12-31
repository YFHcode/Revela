package com.revela.analysis

import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.random.Random

/** What the owner does differently on test days. Names are stored; do not rename. */
enum class TestAction {
    /** Turn an app's notifications off. */
    MUTE,

    /** Leave an app closed from a given time until the night. */
    EVENING,

    /** Leave an app closed all day. */
    CLOSED,

    /** Keep every stay in an app short: for apps the owner can't do without for a day. */
    SHORT,
}

/** What is measured. Every hypothesis is that the test days bring it down. Names are stored; do not rename. */
enum class TestOutcome { PICKUPS, PHONE_TIME, APP_TIME, PHONE_DOWN }

enum class TestVerdict { CAUSE, NO_EFFECT, UNSURE }

data class TestDesign(
    val action: TestAction,
    val app: String,
    val outcome: TestOutcome,
    /** The app whose time is measured, for [TestOutcome.APP_TIME]. */
    val target: String? = null,
    /** Minutes after midnight, for [TestAction.EVENING]. */
    val fromMinute: Int? = null,
)

/**
 * Two weeks in which every weekday is once a test day and once a usual day, in
 * random order. So neither weekends nor the owner's mood decide which is which.
 */
data class TestRound(val start: LocalDate, val plan: List<Boolean>) {

    val end: LocalDate get() = start.plusDays(DAYS - 1L)

    /** Null outside the round. */
    fun isTestDay(day: LocalDate): Boolean? = plan.getOrNull(ChronoUnit.DAYS.between(start, day).toInt())

    override fun toString() = "$start:" + plan.joinToString("") { if (it) "1" else "0" }

    companion object {
        const val DAYS = 14

        fun random(start: LocalDate, random: Random) = TestRound(start, arrangement(random))

        fun parse(text: String): TestRound {
            val (start, plan) = text.split(':')
            return TestRound(LocalDate.parse(start), plan.map { it == '1' })
        }

        /** Three or four test days in the first week, the others in the second. */
        internal fun arrangement(random: Random): List<Boolean> {
            val count = if (random.nextBoolean()) 3 else 4
            val first = (0 until DAYS / 2).shuffled(random).take(count).toSet()
            return List(DAYS) { if (it < DAYS / 2) it in first else it - DAYS / 2 !in first }
        }
    }
}

/** One day of an experiment. [value] and [followed] are null when the phone was not observed. */
data class TestDay(val date: LocalDate, val isTest: Boolean, val value: Double?, val followed: Boolean?)

data class TestResult(
    val verdict: TestVerdict,
    /** Average on test days minus average on usual days. */
    val effect: Double,
    /** The effect is probably between these two. */
    val low: Double,
    val high: Double,
    val testAverage: Double,
    val usualAverage: Double,
    /** Share of pretend experiments on earlier days that showed a difference at least this large. */
    val chance: Double,
    val days: List<TestDay>,
    /** Seconds a day in the app itself on usual days; what leaving it closed frees at most. */
    val appSeconds: Double,
    /** The other measures, on test days and on usual days; described, not judged. */
    val others: Map<TestOutcome, Pair<Double, Double>>,
) {
    val testDays: Int get() = days.count { it.isTest && it.followed != null }
    val followedDays: Int get() = days.count { it.isTest && it.followed == true }

    fun toJson(): String = toJson(
        mapOf(
            "verdict" to verdict.name,
            "effect" to effect,
            "low" to low,
            "high" to high,
            "testAverage" to testAverage,
            "usualAverage" to usualAverage,
            "chance" to "%.4f".format(java.util.Locale.US, chance),
            "appSeconds" to appSeconds,
            "days" to days.map { listOf(it.date.toString(), it.isTest, it.value, it.followed) },
            "others" to others.map { (outcome, v) -> listOf(outcome.name, v.first, v.second) },
        ),
    )
}

/** What the phone's log says about single days, in the terms of an experiment. */
class DayBook(
    sessions: List<SessionRow>,
    nights: List<Night>,
    notices: List<Notice>,
    private val zone: ZoneId,
    /** Whether websites were recorded on a day; if not, their absence means nothing. */
    private val sitesSeen: (String) -> Boolean = { true },
) {

    private val episodes = Episodes.build(sessions, zone).groupBy { it.dayKey }
    private val nightAfter = nights.associateBy { it.morning.minusDays(1) }
    private val noticeCounts = notices.groupBy { it.appPkg }
        .mapValues { (_, all) -> all.groupingBy { DayKeys.dayKey(it.ts, zone) }.eachCount() }

    /** Null when the phone was not observed that day. */
    fun value(outcome: TestOutcome, target: String?, day: LocalDate): Double? {
        val today = episodes[day.toString()] ?: return null
        return when (outcome) {
            TestOutcome.PICKUPS -> today.size.toDouble()
            TestOutcome.PHONE_TIME -> today.sumOf { it.seconds }.toDouble()
            TestOutcome.APP_TIME -> today.sumOf { it.secondsIn(target!!) }.toDouble().takeIf { isKnown(target!!, day) }
            TestOutcome.PHONE_DOWN -> nightAfter[day]?.downMinute
        }
    }

    private fun isKnown(app: String, day: LocalDate) = !Sites.isSite(app) || sitesSeen(day.toString())

    fun notices(app: String, day: LocalDate): Int = noticeCounts[app]?.get(day.toString()) ?: 0

    /** Seconds in [app] on [day], from [fromMinute] on if given. */
    fun seconds(app: String, day: LocalDate, fromMinute: Int?): Int {
        val from = fromMinute?.let { day.atStartOfDay(zone).plusMinutes(it.toLong()).toInstant().toEpochMilli() } ?: 0
        return episodes[day.toString()].orEmpty().sumOf { e ->
            e.visits.sumOf { v ->
                val end = v.startTs + v.seconds * 1000L
                if (v.appPkg != app || end <= from) 0 else ((end - maxOf(v.startTs, from)) / 1000).toInt()
            }
        }
    }

    /** The most seconds spent in [app] within one time on the phone. */
    fun longestStay(app: String, day: LocalDate): Int = episodes[day.toString()].orEmpty().maxOfOrNull { it.secondsIn(app) } ?: 0

    /** Whether the plan was kept: null when unobserved. A few seconds by accident don't count. */
    fun followed(design: TestDesign, day: LocalDate, isTest: Boolean, usualNotices: Double): Boolean? {
        if (episodes[day.toString()] == null) return null
        return when (design.action) {
            TestAction.MUTE -> notices(design.app, day).let { if (isTest) it <= maxOf(1.0, usualNotices * 0.25) else it > 0 || usualNotices < 3 }
            TestAction.EVENING, TestAction.CLOSED ->
                if (!isKnown(design.app, day)) null else !isTest || seconds(design.app, day, design.fromMinute) < SLIP_S
            TestAction.SHORT -> if (!isKnown(design.app, day)) null else !isTest || longestStay(design.app, day) < SHORT_S + SLIP_S
        }
    }

    companion object {
        /** The longest stay [TestAction.SHORT] allows; the map calls nothing shorter a long stay. */
        const val SHORT_S = 600
        const val SLIP_S = 180
    }
}

/**
 * Judges an experiment. The days were assigned at random, so a difference between
 * test days and usual days is caused by the plan or by chance; how much chance can
 * do is measured on the owner's own earlier days, by running thousands of pretend
 * experiments on them in which nothing was changed.
 */
class ExperimentEngine(
    private val book: DayBook,
    private val design: TestDesign,
    private val rounds: List<TestRound>,
    /** Days of other experiments, which are not ordinary days. */
    private val excluded: Set<LocalDate> = emptySet(),
) {

    private val start = rounds.first().start
    private val history = (1..HISTORY_DAYS).map { start.minusDays(it.toLong()) }.reversed().filter { it !in excluded }
    val usualNotices: Double = history.filter { book.notices(design.app, it) > 0 }.takeLast(28)
        .map { book.notices(design.app, it).toDouble() }.let { if (it.isEmpty()) 0.0 else it.median() }

    fun days(until: LocalDate): List<TestDay> = rounds.flatMap { round ->
        round.plan.mapIndexed { i, test ->
            val day = round.start.plusDays(i.toLong())
            TestDay(day, test, book.value(design.outcome, design.target, day), book.followed(design, day, test, usualNotices))
        }
    }.filter { it.date <= until }

    /** Null while there is too little to compare. */
    fun evaluate(): TestResult? {
        val main = Measure(design.outcome, design.target)
        val pairs = main.pairs()
        val pretend = main.pretend()
        val days = days(rounds.last().end)
        if (pairs.size < 5 || pretend.isEmpty()) return null

        val effect = pairs.map { it.first - it.second }.average()
        val usual = pairs.map { it.second }.average()
        val chance = (1.0 + pretend.count { abs(it) >= abs(effect) }) / (pretend.size + 1)
        val spread = pretend.map { abs(it) }.sorted()[(pretend.size * 0.9).toInt()]
        val margin = when (design.outcome) {
            TestOutcome.PHONE_DOWN -> 30.0
            TestOutcome.APP_TIME -> usual * 0.3
            else -> usual * 0.2
        }
        val tested = days.filter { it.isTest && it.followed != null }
        val kept = tested.count { it.followed == true }.toDouble() / tested.size.coerceAtLeast(1)
        val verdict = when {
            chance <= MAX_CHANCE && abs(effect) >= margin / 3 && kept >= 0.5 && main.shuffled(effect) <= 0.1 -> TestVerdict.CAUSE
            effect - spread > -margin && effect + spread < margin && kept >= 0.7 -> TestVerdict.NO_EFFECT
            else -> TestVerdict.UNSURE
        }
        val others = listOf(TestOutcome.PICKUPS, TestOutcome.PHONE_TIME, TestOutcome.PHONE_DOWN).filter { it != design.outcome }
            .mapNotNull { outcome ->
                Measure(outcome, null).pairs().takeIf { it.size >= 5 }?.let { p -> outcome to (p.map { it.first }.average() to p.map { it.second }.average()) }
            }.toMap()
        return TestResult(
            verdict, effect, effect - spread, effect + spread, usual + effect, usual, chance, days,
            appSeconds = days.filter { !it.isTest && it.value != null }.map { book.seconds(design.app, it.date, design.fromMinute).toDouble() }
                .let { if (it.isEmpty()) 0.0 else it.average() },
            others = others,
        )
    }

    private inner class Measure(outcome: TestOutcome, target: String?) {

        private val raw: (LocalDate) -> Double? = { book.value(outcome, target, it) }
        private val past = history.associateWith(raw).filterValues { it != null }.mapValues { it.value!! }

        /** One wild day must not decide a two-week comparison, so days far outside the usual range are pulled to its edge. */
        private val range: ClosedFloatingPointRange<Double> = past.values.sorted().let { v ->
            if (v.size < 8) return@let Double.NEGATIVE_INFINITY..Double.POSITIVE_INFINITY
            val low = v[v.size / 4]
            val high = v[v.size * 3 / 4]
            val reach = 1.5 * maxOf(high - low, v[v.size / 2] * 0.25, 1.0)
            low - reach..high + reach
        }

        private fun value(day: LocalDate): Double? = raw(day)?.coerceIn(range)

        private fun pair(a: LocalDate, aIsTest: Boolean, value: (LocalDate) -> Double?): Pair<Double, Double>? {
            val first = value(a) ?: return null
            val second = value(a.plusDays(7)) ?: return null
            return if (aIsTest) first to second else second to first
        }

        /** The same weekday in both weeks: test day, usual day. */
        private val byRound: List<List<Pair<Double, Double>?>> = rounds.map { r ->
            List(7) { pair(r.start.plusDays(it.toLong()), r.plan[it], ::value) }
        }

        fun pairs(): List<Pair<Double, Double>> = byRound.flatten().filterNotNull()

        /** Differences that experiments of this shape show on earlier days, when nothing was changed. */
        fun pretend(): List<Double> {
            val clipped = past.mapValues { it.value.coerceIn(range) }
            val starts = history.filter { s -> (0 until 7).count { clipped[s.plusDays(it.toLong())] != null && clipped[s.plusDays(it + 7L)] != null } >= 5 }
            if (starts.size < MIN_WINDOWS) return emptyList()
            val random = Random(start.toEpochDay())
            return List(PRETEND) {
                byRound.flatMap { real ->
                    val from = starts[random.nextInt(starts.size)]
                    val plan = TestRound.arrangement(random)
                    real.mapIndexedNotNull { i, observed -> observed?.let { pair(from.plusDays(i.toLong()), plan[i], clipped::get) } }
                }.map { it.first - it.second }.let { if (it.isEmpty()) 0.0 else it.average() }
            }
        }

        /** The other safeguard: how often another draw of test days would have split these same days as far apart. */
        fun shuffled(effect: Double): Double {
            val random = Random(start.toEpochDay() + 1)
            val hits = (1..PRETEND).count {
                val differences = byRound.flatMapIndexed { r, pairs ->
                    val plan = TestRound.arrangement(random)
                    pairs.mapIndexedNotNull { i, p -> p?.let { (it.first - it.second) * if (plan[i] == rounds[r].plan[i]) 1 else -1 } }
                }
                abs(differences.average()) >= abs(effect) - 1e-9
            }
            return hits.toDouble() / PRETEND
        }
    }

    companion object {
        /** Finished days needed before a first experiment. */
        const val MIN_HISTORY_DAYS = 28
        const val MAX_ROUNDS = 3
        private const val HISTORY_DAYS = 112
        private const val MIN_WINDOWS = 8
        private const val PRETEND = 2000

        /** Strict, because an open answer is looked at again after four and six weeks. */
        private const val MAX_CHANCE = 0.01
    }
}
