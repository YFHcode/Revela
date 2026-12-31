package com.revela.analysis

import com.revela.core.model.AppPackages
import com.revela.core.model.Sites

/**
 * Some apps do their work in another one: a video app that plays in a separate
 * player, a chat that shows photos in a viewer. That is one thing the owner
 * does, not one app leading to another.
 */
class Handovers private constructor(
    /** Apps used almost only as a part of another one, with that one. */
    val partOf: Map<String, String>,
    /** Where an app's own next step usually is, even if that app is also used by itself. */
    private val nextStep: Map<String, Set<String>>,
) {

    fun nextSteps(app: String): Set<String> = nextStep[app].orEmpty()

    /** Everything counted as [app]. */
    fun parts(app: String): Set<String> = partOf.filterValues { it == app }.keys

    fun join(sessions: List<SessionRow>): List<SessionRow> =
        if (partOf.isEmpty()) sessions else sessions.map { s -> partOf[s.appPkg]?.let { s.copy(appPkg = it) } ?: s }

    private class Step(val from: String, val to: String, val gapMs: Long, val dayKey: String)

    companion object {
        private const val MIN_COUNT = 10
        private const val MIN_DAYS = 4
        /** High, because a habit such as sliding from a chat into videos must stay visible. */
        private const val PART_SHARE = 0.75
        private const val NEXT_SHARE = 0.5

        /** An app opens another in a moment; going there by way of the home screen takes longer. */
        private const val DIRECT_MS = 4_000.0

        fun find(sessions: List<SessionRow>, dayKey: (Long) -> String): Handovers {
            val steps = mutableListOf<Step>()
            val arrivals = HashMap<String, Int>()
            var last: SessionRow? = null
            for (s in sessions.sortedBy { it.startTs }) {
                val before = last
                last = s
                if (before?.appPkg == s.appPkg) continue // unlocking the phone in the player again is no new decision to open it
                arrivals.merge(s.appPkg, 1, Int::plus)
                if (before == null) continue
                val gap = s.startTs - before.endTs
                if (gap <= Episodes.JOIN_MS) steps += Step(before.appPkg, s.appPkg, gap, dayKey(s.startTs))
            }
            val leaving = steps.groupingBy { it.from }.eachCount()
            val direct = steps.groupBy { it.from to it.to }.filter { (_, hits) ->
                hits.size >= MIN_COUNT && hits.distinctBy { it.dayKey }.size >= MIN_DAYS && hits.map { it.gapMs.toDouble() }.median() <= DIRECT_MS
            }
            val next = direct.filter { (pair, hits) -> hits.size >= leaving.getValue(pair.first) * NEXT_SHARE }.keys
                .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

            val owner = HashMap<String, String>()
            for ((pair, hits) in direct.entries.sortedByDescending { it.value.size }) {
                val (from, to) = pair
                // People, sites and errands are goals of their own, wherever they were reached from.
                if (AppPackages.isMessaging(to) || AppPackages.isLookup(to) || to in AppPackages.READABLE_BROWSERS ||
                    AppPackages.decision(to) != null || Sites.isSite(to) || Sites.isSite(from)
                ) continue
                if (hits.size < arrivals.getValue(to) * PART_SHARE || to in owner) continue
                if (generateSequence(from) { owner[it] }.any { it == to }) continue // two apps cannot be parts of each other
                owner[to] = from
            }
            val top = owner.keys.associateWith { app -> generateSequence(app) { owner[it] }.last() }
            return Handovers(top, next)
        }
    }
}
