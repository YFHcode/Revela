package com.revela.insights

import com.revela.analysis.DayBook
import com.revela.analysis.ExperimentEngine
import com.revela.analysis.Nights
import com.revela.analysis.SessionRow
import com.revela.analysis.SiteHistory
import com.revela.analysis.TestAction
import com.revela.analysis.TestDay
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestResult
import com.revela.analysis.TestRound
import com.revela.analysis.TestVerdict
import com.revela.core.db.ExperimentEntity
import com.revela.core.db.ExperimentState
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/** An experiment as the rest of the app sees it. */
data class Experiment(
    val id: Long,
    val design: TestDesign,
    val rounds: List<TestRound>,
    val state: ExperimentState,
    val result: TestResult?,
) {
    val running get() = state == ExperimentState.RUNNING

    /** Days on which something was done differently, or was meant to be. */
    val testDays: List<LocalDate>
        get() = rounds.flatMap { r -> r.plan.indices.filter { r.plan[it] }.map { r.start.plusDays(it.toLong()) } }

    /** The last round's answer is still open and another round may settle it. */
    val canGoOn get() = state == ExperimentState.DONE && result?.verdict != TestVerdict.CAUSE &&
        result?.verdict != TestVerdict.NO_EFFECT && rounds.size < ExperimentEngine.MAX_ROUNDS

    companion object {
        fun of(row: ExperimentEntity) = Experiment(
            id = row.id,
            design = TestDesign(TestAction.valueOf(row.action), row.appPkg, TestOutcome.valueOf(row.outcome), row.targetPkg, row.fromMinute),
            rounds = row.rounds.lines().map(TestRound::parse),
            state = row.state,
            result = row.result?.let { runCatching { parse(JSONObject(it)) }.getOrNull() },
        )

        private fun parse(j: JSONObject): TestResult {
            val days = j.getJSONArray("days")
            val others = j.getJSONArray("others")
            return TestResult(
                verdict = TestVerdict.valueOf(j.getString("verdict")),
                effect = j.getDouble("effect"),
                low = j.getDouble("low"),
                high = j.getDouble("high"),
                testAverage = j.getDouble("testAverage"),
                usualAverage = j.getDouble("usualAverage"),
                chance = j.getString("chance").toDouble(),
                days = List(days.length()) { i ->
                    days.getJSONArray(i).let { d ->
                        TestDay(
                            LocalDate.parse(d.getString(0)), d.getBoolean(1),
                            if (d.isNull(2)) null else d.getDouble(2), if (d.isNull(3)) null else d.getBoolean(3),
                        )
                    }
                },
                appSeconds = j.getDouble("appSeconds"),
                others = (0 until others.length()).associate { i ->
                    others.getJSONArray(i).let { TestOutcome.valueOf(it.getString(0)) to (it.getDouble(1) to it.getDouble(2)) }
                },
            )
        }
    }
}

/** Where a running experiment stands. */
data class ExperimentProgress(
    val experiment: Experiment,
    val today: LocalDate,
    /** Null before the first day and once the round is over. */
    val isTestDay: Boolean?,
    /** This round's days so far, today included. */
    val days: List<TestDay>,
    /** Today so far: seconds in the app during the hours that count, its longest stay, or notifications from it. */
    val soFar: Int,
) {
    val round: TestRound get() = experiment.rounds.last()
}

/**
 * Starts, follows and judges experiments, one at a time. The plan is drawn when a
 * round starts and only today's part is ever shown, so that no day is chosen, or
 * prepared for, by the owner.
 */
class ExperimentRunner(
    private val db: RevelaDatabase,
    private val random: Random = Random.Default,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {

    private val mutex = Mutex()

    private suspend fun rows() = db.experimentDao().all().first()

    suspend fun running(): Experiment? = rows().firstOrNull { it.state == ExperimentState.RUNNING }?.let(Experiment::of)

    /** Begins tomorrow, so that the first day is a whole one. Does nothing while another experiment runs. */
    suspend fun start(design: TestDesign, now: Long) = mutex.withLock {
        if (running() != null) return@withLock
        db.experimentDao().insert(
            ExperimentEntity(
                createdTs = now,
                action = design.action.name,
                appPkg = design.app,
                outcome = design.outcome.name,
                targetPkg = design.target,
                fromMinute = design.fromMinute,
                rounds = TestRound.random(today(now).plusDays(1), random).toString(),
            ),
        )
    }

    /** Two more weeks for an open answer. */
    suspend fun goOn(id: Long, now: Long) = mutex.withLock {
        val row = rows().firstOrNull { it.id == id } ?: return@withLock
        if (running() != null || !Experiment.of(row).canGoOn) return@withLock
        val round = TestRound.random(today(now).plusDays(1), random)
        db.experimentDao().update(row.copy(rounds = "${row.rounds}\n$round", state = ExperimentState.RUNNING))
    }

    /** A round that never began leaves no trace; later ones are remembered, because their days were not ordinary. */
    suspend fun stop(id: Long, now: Long) = mutex.withLock {
        val row = rows().firstOrNull { it.id == id && it.state == ExperimentState.RUNNING } ?: return@withLock
        val rounds = row.rounds.lines()
        val begun = rounds.filter { TestRound.parse(it).start <= today(now) }
        when {
            begun.isEmpty() -> db.experimentDao().delete(id)
            begun.size < rounds.size -> db.experimentDao().update(row.copy(rounds = begun.joinToString("\n"), state = ExperimentState.DONE))
            else -> db.experimentDao().update(row.copy(state = ExperimentState.STOPPED))
        }
    }

    suspend fun progress(now: Long): ExperimentProgress? {
        val experiment = running() ?: return null
        val today = today(now)
        val round = experiment.rounds.last()
        val engine = engine(experiment)
        val book = engine.first
        return ExperimentProgress(
            experiment, today, round.isTestDay(today),
            days = engine.second.days(today).filter { it.date >= round.start },
            soFar = with(experiment.design) {
                when (action) {
                    TestAction.MUTE -> book.notices(app, today)
                    TestAction.SHORT -> book.longestStay(app, today)
                    TestAction.EVENING, TestAction.CLOSED -> book.seconds(app, today, fromMinute)
                }
            },
        )
    }

    /** Judges the running experiment once its round is over; returns it then, else null. Sessions must be up to date. */
    suspend fun finishIfDue(now: Long): Experiment? = mutex.withLock {
        val row = rows().firstOrNull { it.state == ExperimentState.RUNNING } ?: return@withLock null
        val experiment = Experiment.of(row)
        // The last night only ends the next day.
        val wait = if (experiment.design.outcome == TestOutcome.PHONE_DOWN) 1L else 0L
        if (today(now) <= experiment.rounds.last().end.plusDays(wait)) return@withLock null
        val done = row.copy(state = ExperimentState.DONE, result = engine(experiment).second.evaluate()?.toJson())
        db.experimentDao().update(done)
        Experiment.of(done)
    }

    private suspend fun engine(experiment: Experiment): Pair<DayBook, ExperimentEngine> {
        val zoneId = zone()
        val from = experiment.rounds.first().start.minusDays(113)
        val used = db.sessionDao().since(from.toString()).filterNot { AppPackages.isAlarmClock(it.appPkg) }
            .map { SessionRow(it.appPkg, it.startTs, it.endTs) }
        // An experiment on the browser itself needs it in one piece.
        val sites = if (listOfNotNull(experiment.design.app, experiment.design.target).none(Sites::isSite)) null else {
            SiteHistory(db.siteDao().since(from.atStartOfDay(zoneId).toInstant().toEpochMilli()).map { it.toVisit() }, used, zoneId)
        }
        val sessions = sites?.split(used) ?: used
        val notices = SignalReader(db).notices(from.atStartOfDay(zoneId).toInstant().toEpochMilli())
        val book = DayBook(sessions, Nights.find(sessions, zoneId), notices, zoneId, sitesSeen = { sites == null || sites.covers(it) })
        val others = rows().filter { it.id != experiment.id }.flatMap { Experiment.of(it).testDays }.toSet()
        return book to ExperimentEngine(book, experiment.design, experiment.rounds, others)
    }

    private fun today(now: Long): LocalDate = LocalDate.parse(DayKeys.dayKey(now, zone()))
}
