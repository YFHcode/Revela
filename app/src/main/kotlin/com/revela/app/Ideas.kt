package com.revela.app

import com.revela.analysis.InsightTypes
import com.revela.analysis.TestAction
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.core.model.AppPackages
import com.revela.core.model.Sites
import com.revela.insights.Experiment
import org.json.JSONObject

/** Something on the owner's map that an experiment can settle. */
data class Idea(val design: TestDesign, /** What the map shows so far. */ val because: String)

/** Turns the links of the map into experiments the phone can check. */
object Ideas {

    private const val MAX = 4

    fun from(map: MapState, experiments: List<Experiment>, /** Long enough to say what a usual day on a site is. */ sitesKnown: Boolean = true): List<Idea> {
        val findings = map.groups.flatMap { it.second }
        val pulls = map.loops.filter { !it.isCheck }

        val mute = findings.filter { it.type == InsightTypes.MESSAGE_TRIGGER }
            .map { Idea(TestDesign(TestAction.MUTE, it.dedupeKey.substringAfter(':'), TestOutcome.PICKUPS), it.text.substringBefore('\n')) } +
            map.loops.mapNotNull { loop ->
                (loop.trigger as? Loop.Trigger.Message)?.let {
                    Idea(TestDesign(TestAction.MUTE, it.app, TestOutcome.PICKUPS), "${map.name(it.app)} often sets this off: ${loop.finding.text.substringBefore('\n')}")
                }
            }
        val evening = findings.filter { it.type == InsightTypes.NIGHT_EFFECT }.mapNotNull { finding ->
            val facts = runCatching { JSONObject(finding.statPayload) }.getOrNull() ?: return@mapNotNull null
            if (facts.optDouble("later", 0.0) <= 0 || !facts.has("from")) return@mapNotNull null
            // On the half hour, and never so early that it takes the whole evening.
            val from = ((facts.getInt("from") + 15) / 30 * 30).coerceIn(18 * 60, 23 * 60 + 30)
            Idea(TestDesign(TestAction.EVENING, facts.getString("app"), TestOutcome.PHONE_DOWN, fromMinute = from), finding.text.substringBefore('\n'))
        }
        val doors = pulls.filter { (sitesKnown || !Sites.isSite(it.app)) && it.entry != null && it.entry != it.app && !AppPackages.isEssential(it.entry) }
            .map { Idea(TestDesign(TestAction.CLOSED, it.entry!!, TestOutcome.APP_TIME, target = it.app), it.finding.text.substringBefore('\n')) }
        val holds = map.loops.mapNotNull {
            val design = when {
                !AppPackages.isEssential(it.app) -> TestDesign(TestAction.CLOSED, it.app, if (it.isCheck) TestOutcome.PICKUPS else TestOutcome.PHONE_TIME)
                // Nobody should be out of reach for a day, but a stay can be cut short.
                !it.isCheck && (AppPackages.isMessaging(it.app) || it.app in AppPackages.READABLE_BROWSERS) ->
                    TestDesign(TestAction.SHORT, it.app, TestOutcome.PHONE_TIME)
                else -> return@mapNotNull null
            }
            Idea(design, it.finding.text.substringBefore('\n'))
        }

        // The best of each kind first, so that the choice is a real one.
        val kinds = listOf(mute, evening, holds, doors)
        val ranked = (0 until (kinds.maxOf { it.size })).flatMap { i -> kinds.mapNotNull { it.getOrNull(i) } }
        val settled = experiments.filter { it.running || it.state == com.revela.core.db.ExperimentState.DONE }.map { key(it.design) }.toSet()
        return ranked.filter { key(it.design) !in settled }.distinctBy { it.design.action to it.design.app }.take(MAX)
    }

    /** The same question, even if the evening now starts half an hour later. */
    private fun key(d: TestDesign) = d.copy(fromMinute = null)
}

/** How well a link of the map is known. */
enum class Proof { SEEN, CAUSE, NOT_CAUSE }
