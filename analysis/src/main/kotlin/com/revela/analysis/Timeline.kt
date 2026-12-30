package com.revela.analysis

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** Answers "what was the phone doing at this moment?" over a sorted list of episodes. */
class Timeline(val episodes: List<Episode>, private val zone: ZoneId) {

    private val starts = LongArray(episodes.size) { episodes[it].startTs }

    private fun indexAt(ts: Long): Int = starts.binarySearch(ts).let { if (it >= 0) it else -it - 2 }

    /** The episode [ts] falls into, if the phone was in use. */
    fun at(ts: Long): Episode? = episodes.getOrNull(indexAt(ts))?.takeIf { ts <= it.endTs }

    /** Milliseconds since the phone was put down; null while it is in use. */
    fun idleFor(ts: Long): Long? {
        val last = episodes.getOrNull(indexAt(ts)) ?: return null
        return (ts - last.endTs).takeIf { it > 0 }
    }

    /** The next episode, if it starts within [ms] after [ts]. */
    fun nextWithin(ts: Long, ms: Long): Episode? =
        episodes.getOrNull(indexAt(ts) + 1)?.takeIf { it.startTs - ts <= ms }

    /** Seconds spent in each app between [from] and [to]. */
    fun use(from: Long, to: Long): Map<String, Int> {
        val out = HashMap<String, Int>()
        var i = indexAt(from).coerceAtLeast(0)
        while (i < episodes.size && episodes[i].startTs < to) {
            for (v in episodes[i++].visits) {
                val overlap = minOf(v.startTs + v.seconds * 1000L, to) - maxOf(v.startTs, from)
                if (overlap > 0) out.merge(v.appPkg, (overlap / 1000).toInt(), Int::plus)
            }
        }
        return out
    }

    /** Same three hours of the same kind of day, like [Episode.moment]. */
    fun moment(ts: Long): Int {
        val at = Instant.ofEpochMilli(ts).atZone(zone)
        val day = at.minusHours(4).dayOfWeek
        return at.hour / 3 + if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) 8 else 0
    }

    /**
     * [moment], and how recently the phone was put down. Messages arrive in
     * conversations, when it was in hand a minute ago and would be picked up
     * again anyway.
     */
    fun idleMoment(ts: Long): Int = moment(ts) + 16 * when (idleFor(ts) ?: 0) {
        in 0..5 * MINUTE -> 0
        in 0..20 * MINUTE -> 1
        in 0..60 * MINUTE -> 2
        else -> 3
    }

    companion object {
        const val MINUTE = 60_000L
    }
}
