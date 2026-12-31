package com.revela.app

import com.revela.analysis.CheckInAnswer
import com.revela.analysis.InsightTypes
import com.revela.analysis.TestAction
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestVerdict
import com.revela.core.db.ExperimentState
import com.revela.core.db.InsightEntity
import com.revela.insights.Experiment
import org.json.JSONObject
import kotlin.math.roundToInt

/** One loop of the map, read back from its stored finding. */
data class Loop(
    val finding: InsightEntity,
    /** Rechecking an app, rather than being held by one. */
    val isCheck: Boolean,
    /** First app opened; null when it varies. */
    val entry: String?,
    val middle: String?,
    val app: String,
    val staySeconds: Double,
    val perWeek: Double,
    val weekSeconds: Double,
    /** All long stays in [app], however they began. */
    val appWeekSeconds: Double,
    val hours: List<Double>,
    val peakHour: Int?,
    val peakShare: Double,
    /** Share of times the phone is locked straight from [app]. */
    val exitHere: Double,
    val exitApp: String?,
    val returnSeconds: Double?,
    val againSeconds: Double?,
    /** Minutes later the phone goes down on evenings with [app]; negative means earlier. */
    val nightLater: Double?,
    val nightRestLess: Double?,
    val daysSeen: Int,
    val daysTotal: Int,
    /** From how many seconds on a stay counts as long. */
    val longSeconds: Int,
    /** How many times more often than chance, where that applies. */
    val lift: Double?,
    val sure: String,
    val trend: String,
    val examples: List<Example>,
    /** What usually sets it off; null while unknown. */
    val trigger: Trigger?,
) {
    /** A message, a reason the owner gave, or neither. */
    sealed interface Trigger {
        data class Message(val app: String, val share: Double) : Trigger
        data class Reason(val answer: CheckInAnswer, val count: Int, val asked: Int) : Trigger
        data object Self : Trigger
    }

    val id get() = finding.id

    data class Example(val startTs: Long, val visits: List<Pair<String, Int>>)

    companion object {
        fun parse(finding: InsightEntity): Loop? = runCatching {
            val j = JSONObject(finding.statPayload)
            fun text(key: String) = if (j.isNull(key)) null else j.getString(key)
            fun number(key: String) = if (j.isNull(key)) null else j.getDouble(key)
            val hours = j.getJSONArray("hours")
            val examples = j.getJSONArray("examples")
            Loop(
                finding = finding,
                isCheck = j.getString("kind") == "check",
                entry = text("entry"),
                middle = text("middle"),
                app = j.getString("app"),
                staySeconds = j.getDouble("staySeconds"),
                perWeek = j.getDouble("perWeek"),
                weekSeconds = j.getDouble("weekSeconds"),
                appWeekSeconds = j.optDouble("appWeekSeconds", j.getDouble("weekSeconds")),
                hours = List(hours.length()) { hours.getDouble(it) },
                peakHour = number("peakHour")?.toInt(),
                peakShare = j.getDouble("peakShare"),
                exitHere = j.getDouble("exitHere"),
                exitApp = text("exitApp"),
                returnSeconds = number("returnSeconds"),
                againSeconds = number("againSeconds"),
                nightLater = number("nightLater"),
                nightRestLess = number("nightRestLess"),
                daysSeen = j.getInt("daysSeen"),
                daysTotal = j.getInt("daysTotal"),
                longSeconds = j.optInt("longSeconds", 600),
                lift = number("lift"),
                sure = j.getString("sure"),
                trend = j.getString("trend"),
                examples = List(examples.length()) { i ->
                    val e = examples.getJSONObject(i)
                    val visits = e.getJSONArray("visits")
                    Example(e.getLong("start"), List(visits.length()) { v -> visits.getJSONArray(v).let { it.getString(0) to it.getInt(1) } })
                },
                trigger = j.optJSONObject("trigger")?.let(::parseTrigger),
            )
        }.getOrNull()

        private fun parseTrigger(j: JSONObject): Trigger? = when (j.getString("kind")) {
            "message" -> Trigger.Message(j.getString("app"), j.getDouble("share"))
            "reason" -> Trigger.Reason(CheckInAnswer.valueOf(j.getString("answer")), j.getInt("count"), j.getInt("asked"))
            "self" -> Trigger.Self
            else -> null
        }
    }
}

/** Everything the Map screen and its loop pages show. */
data class MapState(
    val loops: List<Loop>,
    /** The rest of the map: titled groups in reading order. */
    val groups: List<Pair<String, List<InsightEntity>>>,
    val lead: Lead?,
    /** How long stays in an app leave the owner: true for better, false for worse. */
    val feelings: Map<String, Boolean>,
    /** Marked wrong by the owner; kept so that can be undone. */
    val wrong: List<InsightEntity>,
    val names: Map<String, String>,
    /** Finished experiments, oldest first. */
    val tests: List<Experiment> = emptyList(),
) {
    /** Shares, out of 100, of who starts phone use. */
    data class Lead(val finding: InsightEntity, val you: Int, val phone: Int)

    fun loop(id: Long): Loop? =
        loops.firstOrNull { it.id == id } ?: wrong.firstOrNull { it.id == id }?.let(Loop::parse)

    fun name(pkg: String): String = names[pkg] ?: pkg

    /** The latest answer to "does this app do that?", if it was clear. */
    private fun answer(action: TestAction, app: String, outcome: TestOutcome, target: String? = null): Experiment? = tests.lastOrNull {
        it.design.run { this.action == action && this.app == app && this.outcome == outcome && this.target == target } &&
            it.result != null && it.result!!.verdict != TestVerdict.UNSURE
    }

    private fun proof(test: Experiment?): Proof = when {
        test == null -> Proof.SEEN
        // A cause in the other direction is not the one the map draws.
        test.result!!.verdict == TestVerdict.CAUSE && test.result!!.effect < 0 -> Proof.CAUSE
        else -> Proof.NOT_CAUSE
    }

    /** From what sets [loop] off to the app opened first. */
    fun triggerProof(loop: Loop): Proof = proof((loop.trigger as? Loop.Trigger.Message)?.let { answer(TestAction.MUTE, it.app, TestOutcome.PICKUPS) })

    /** From the app opened first to the one that holds. */
    fun entryProof(loop: Loop): Proof =
        proof(loop.entry?.takeIf { it != loop.app }?.let { answer(TestAction.CLOSED, it, TestOutcome.APP_TIME, loop.app) })

    /** From the app that holds to what it adds up to. */
    fun effectProof(app: String, isCheck: Boolean): Proof = (
        if (isCheck) listOf(answer(TestAction.CLOSED, app, TestOutcome.PICKUPS))
        else listOf(answer(TestAction.EVENING, app, TestOutcome.PHONE_DOWN), answer(TestAction.CLOSED, app, TestOutcome.PHONE_TIME), answer(TestAction.SHORT, app, TestOutcome.PHONE_TIME))
        ).map(::proof).let { p -> p.firstOrNull { it == Proof.CAUSE } ?: p.firstOrNull { it == Proof.NOT_CAUSE } ?: Proof.SEEN }

    /** Minutes later the phone goes down on evenings with [app]: as measured by an experiment, else as seen. */
    fun nightLater(app: String, seen: Double?): Double? =
        answer(TestAction.EVENING, app, TestOutcome.PHONE_DOWN)?.takeIf { proof(it) == Proof.CAUSE }?.let { -it.result!!.effect } ?: seen

    /** The experiment that settled [finding], if any. */
    fun testOf(finding: InsightEntity): Experiment? {
        val app = finding.dedupeKey.substringAfter(':')
        return when (finding.type) {
            InsightTypes.MESSAGE_TRIGGER -> answer(TestAction.MUTE, app, TestOutcome.PICKUPS)
            InsightTypes.NIGHT_EFFECT -> answer(TestAction.EVENING, app, TestOutcome.PHONE_DOWN)
            else -> null
        }
    }

    /** Experiments about any part of [loop]. */
    fun testsOf(loop: Loop): List<Experiment> {
        val apps = setOfNotNull((loop.trigger as? Loop.Trigger.Message)?.app.takeIf { triggerProof(loop) != Proof.SEEN })
        return tests.filter { t ->
            t.result != null && when (t.design.action) {
                TestAction.MUTE -> t.design.app in apps
                TestAction.EVENING, TestAction.SHORT -> !loop.isCheck && t.design.app == loop.app
                TestAction.CLOSED -> if (t.design.target != null) t.design.app == loop.entry && t.design.target == loop.app else t.design.app == loop.app
            }
        }
    }

    companion object {
        private val GROUPS = listOf(
            "What sets it off" to listOf(
                InsightTypes.MESSAGE_TRIGGER, InsightTypes.PERSON_TRIGGER, InsightTypes.REASONS, InsightTypes.ARRIVAL,
                InsightTypes.PLACE_EFFECT, InsightTypes.DOOR, InsightTypes.IGNORED,
            ),
            "How it works" to listOf(
                InsightTypes.LOOP_GONE, InsightTypes.WEAK_HOURS, InsightTypes.SESSION_TYPES, InsightTypes.CHAIN,
                InsightTypes.WAY_OUT, InsightTypes.COMING_BACK, InsightTypes.FOCUS,
            ),
            "What it does to your days" to listOf(
                InsightTypes.NIGHT_EFFECT, InsightTypes.MOOD, InsightTypes.ENERGY, InsightTypes.DECISION,
                InsightTypes.DAY_LOAD, InsightTypes.MOVEMENT,
            ),
            "People and places" to listOf(
                InsightTypes.PERSON_OPENED, InsightTypes.RELATIONSHIP_DRIFT, InsightTypes.COMMS_TIMING, InsightTypes.PLACE_RHYTHM,
            ),
        )

        fun build(
            feed: List<InsightEntity>,
            wrong: List<InsightEntity>,
            label: (String) -> String,
            experiments: List<Experiment> = emptyList(),
        ): MapState {
            val loops = feed.filter { it.type == InsightTypes.LOOP }.sortedByDescending { it.confidence }.mapNotNull(Loop::parse)
            val wrongHere = wrong.filter { it.type in InsightTypes.MAP }
            val packages = (loops + wrongHere.mapNotNull(Loop::parse)).flatMap { l ->
                listOfNotNull(l.entry, l.middle, l.app, l.exitApp, (l.trigger as? Loop.Trigger.Message)?.app) + l.examples.flatMap { e -> e.visits.map { it.first } }
            }
            return MapState(
                loops = loops,
                groups = GROUPS.map { (title, types) ->
                    title to feed.filter { it.type in types }.sortedWith(compareBy({ types.indexOf(it.type) }, { -it.confidence }))
                }.filter { it.second.isNotEmpty() },
                lead = feed.firstOrNull { it.type == InsightTypes.LEADING }?.let(::parseLead),
                feelings = feed.filter { it.type == InsightTypes.MOOD }.mapNotNull { mood ->
                    runCatching { JSONObject(mood.statPayload).let { it.getString("app") to (it.getString("feeling") == "better") } }.getOrNull()
                }.toMap(),
                wrong = wrongHere,
                names = packages.distinct().associateWith(label),
                tests = experiments.filter { it.state == ExperimentState.DONE },
            )
        }

        private fun parseLead(finding: InsightEntity): Lead? = runCatching {
            val phone = JSONObject(finding.statPayload).getJSONObject("chart").getJSONArray("values").getDouble(1).roundToInt()
            Lead(finding, 100 - phone, phone)
        }.getOrNull()
    }
}
