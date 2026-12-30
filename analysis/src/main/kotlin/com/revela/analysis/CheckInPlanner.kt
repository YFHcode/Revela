package com.revela.analysis

import java.time.Instant
import java.time.ZoneId

/** The three questions Revela asks. Names are stored in the log; do not rename. */
enum class CheckInKind(val answers: List<CheckInAnswer>) {
    WHY(listOf(CheckInAnswer.REPLY, CheckInAnswer.NEED, CheckInAnswer.BORED, CheckInAnswer.UNSURE)),
    MOOD(listOf(CheckInAnswer.BETTER, CheckInAnswer.SAME, CheckInAnswer.WORSE)),
    ENERGY(listOf(CheckInAnswer.LOW, CheckInAnswer.OKAY, CheckInAnswer.HIGH)),
}

enum class CheckInAnswer { REPLY, NEED, BORED, UNSURE, BETTER, SAME, WORSE, LOW, OKAY, HIGH }

/** A question about the episode that started at [aboutTs]. */
data class CheckInQuestion(val kind: CheckInKind, val aboutTs: Long, val app: String, val seconds: Int, val askedTs: Long)

/** An answered question. [aboutTs] is the start of the episode it is about. */
data class CheckIn(val kind: CheckInKind, val aboutTs: Long, val app: String, val answer: CheckInAnswer)

/** Decides whether now is a moment to ask, so that questions stay few and spread over the day. */
object CheckInPlanner {

    const val MAX_WHY = 3
    private const val LONG_S = 15 * 60
    private const val MINUTE = 60_000L

    /**
     * @param episodes today's episodes so far, oldest first.
     * @param asked questions already asked today, answered or not.
     * @param chance 0..1, drawn fresh each time; keeps the questions from always hitting the same hours.
     */
    fun next(now: Long, zone: ZoneId, episodes: List<Episode>, asked: List<CheckInQuestion>, chance: Double): CheckInQuestion? {
        val last = episodes.lastOrNull() ?: return null
        val hour = Instant.ofEpochMilli(now).atZone(zone).hour
        val sinceAsked = now - (asked.maxOfOrNull { it.askedTs } ?: 0)
        val sinceUse = now - last.endTs
        if (sinceUse > 20 * MINUTE || sinceUse < 0) return null // too long ago to remember
        fun count(kind: CheckInKind) = asked.count { it.kind == kind }
        fun ask(kind: CheckInKind) = CheckInQuestion(kind, last.startTs, last.first, last.seconds, now)

        return when {
            hour in 5..11 && count(CheckInKind.ENERGY) == 0 -> ask(CheckInKind.ENERGY)
            hour !in 8..21 || sinceAsked < 90 * MINUTE -> null
            last.seconds >= LONG_S && count(CheckInKind.MOOD) == 0 -> {
                val app = last.visits.groupBy { it.appPkg }.maxBy { (_, v) -> v.sumOf { it.seconds } }.key
                CheckInQuestion(CheckInKind.MOOD, last.startTs, app, last.secondsIn(app), now)
            }
            count(CheckInKind.WHY) < MAX_WHY && sinceAsked >= 3 * 60 * MINUTE && chance < 0.35 &&
                now - last.startTs <= 30 * MINUTE -> ask(CheckInKind.WHY)
            else -> null
        }
    }
}
