package com.revela.app

import com.revela.analysis.CheckInAnswer
import com.revela.analysis.InsightTypes
import com.revela.core.db.InsightEntity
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
) {
    /** Shares, out of 100, of who starts phone use. */
    data class Lead(val finding: InsightEntity, val you: Int, val phone: Int)

    fun loop(id: Long): Loop? =
        loops.firstOrNull { it.id == id } ?: wrong.firstOrNull { it.id == id }?.let(Loop::parse)

    fun name(pkg: String): String = names[pkg] ?: pkg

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

        fun build(feed: List<InsightEntity>, wrong: List<InsightEntity>, label: (String) -> String): MapState {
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
            )
        }

        private fun parseLead(finding: InsightEntity): Lead? = runCatching {
            val phone = JSONObject(finding.statPayload).getJSONObject("chart").getJSONArray("values").getDouble(1).roundToInt()
            Lead(finding, 100 - phone, phone)
        }.getOrNull()
    }
}
