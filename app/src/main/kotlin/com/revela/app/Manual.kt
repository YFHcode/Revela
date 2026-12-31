package com.revela.app

import com.revela.analysis.InsightTypes
import com.revela.analysis.TestVerdict
import com.revela.app.ui.formatDuration
import com.revela.core.db.InsightEntity

/** One page on how the owner works with the phone, put together from the map and the experiments. */
data class Manual(val summary: String, val sections: List<Section>) {

    data class Section(val title: String, val lines: List<Line>, /** Said when there are no lines. */ val empty: String? = null)

    data class Line(val text: String, val proof: Proof)

    companion object {
        fun build(map: MapState, text: ExperimentText): Manual {
            val findings = map.groups.flatMap { it.second }
            fun InsightEntity.headline() = this.text.substringBefore('\n')
            fun lines(vararg types: String, max: Int = 4) = findings.filter { it.type in types }
                .sortedBy { types.indexOf(it.type) }.take(max)
                // What was tested is said once, in the words of the result.
                .filter { map.testOf(it) == null }.map { Line(it.headline(), Proof.SEEN) }
            val settled = map.tests.filter { it.result != null && it.result!!.verdict != TestVerdict.UNSURE }
            fun results(vararg outcomes: com.revela.analysis.TestAction) = settled.filter { it.design.action in outcomes && it.result!!.verdict == TestVerdict.CAUSE }
                .map { Line(text.headline(it.design, it.result), Proof.CAUSE) }

            val top = map.loops.filter { !it.isCheck }.groupBy { it.app }.mapValues { (_, l) -> l.maxOf { it.appWeekSeconds } }.maxByOrNull { it.value }
            val summary = listOfNotNull(
                map.lead?.let { "You start ${it.you}% of your sessions; your phone starts ${it.phone}%." },
                top?.let { "${map.name(it.key)} holds you longest: ${formatDuration(it.value)} a week in long stays." },
                findings.firstOrNull { it.type == InsightTypes.WEAK_HOURS }?.let { "${it.headline()}." },
            ).joinToString(" ")

            return Manual(
                summary,
                listOf(
                    Section(
                        "Your triggers",
                        results(com.revela.analysis.TestAction.MUTE) +
                            lines(InsightTypes.MESSAGE_TRIGGER, InsightTypes.REASONS, InsightTypes.PERSON_TRIGGER, InsightTypes.ARRIVAL),
                        "Nothing stands out yet. Notifications and quick questions, under Settings → Choose signals, show what sets you off.",
                    ),
                    Section(
                        "Your traps",
                        map.loops.take(3).map { Line(it.finding.headline(), Proof.SEEN) } + lines(InsightTypes.DOOR, max = 1) +
                            findings.filter { it.type == InsightTypes.PLACE_EFFECT && "more easily" in it.text }.map { Line(it.headline(), Proof.SEEN) },
                    ),
                    Section(
                        "What the phone steers",
                        results(com.revela.analysis.TestAction.EVENING, com.revela.analysis.TestAction.CLOSED, com.revela.analysis.TestAction.SHORT) +
                            lines(InsightTypes.NIGHT_EFFECT, InsightTypes.MOOD, InsightTypes.DECISION, InsightTypes.ENERGY, InsightTypes.DAY_LOAD, InsightTypes.MOVEMENT, max = 5),
                        "Nothing clear yet.",
                    ),
                    Section(
                        "What helps",
                        settled.mapNotNull { text.help(it.design, it.result!!) }.map { Line(it, Proof.CAUSE) } +
                            findings.filter { it.type == InsightTypes.PLACE_EFFECT && "less easily" in it.text }.map { Line(it.headline(), Proof.SEEN) },
                        "Nothing proven yet. Each experiment that finds a cause adds a line here.",
                    ),
                    Section(
                        "What makes no difference",
                        settled.filter { it.result!!.verdict == TestVerdict.NO_EFFECT }.map { Line(text.headline(it.design, it.result), Proof.NOT_CAUSE) },
                    ),
                ).filter { it.lines.isNotEmpty() || it.empty != null },
            )
        }
    }
}
