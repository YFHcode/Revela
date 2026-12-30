package com.revela.analysis

import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import java.time.Instant
import java.time.ZoneId

/** Time in one app before moving to another. */
data class Visit(val appPkg: String, val startTs: Long, val seconds: Int)

/** One time on the phone, from the first app opened to the last one left. */
data class Episode(
    val dayKey: String,
    val hour: Int,
    val startTs: Long,
    val endTs: Long,
    val visits: List<Visit>,
) {
    val first: String get() = visits.first().appPkg
    val last: String get() = visits.last().appPkg
    val seconds: Int = visits.sumOf { it.seconds }

    /** Comparable moments: the same three hours of the day, on the same kind of day. */
    val moment: Int = hour / 3 + if (DayKeys.dayType(dayKey) == DayType.WEEKEND) 8 else 0

    fun secondsIn(app: String): Int = visits.sumOf { if (it.appPkg == app) it.seconds else 0 }
}

object Episodes {

    /** Coming back this soon continues the same episode. */
    const val JOIN_MS = 30_000L

    fun build(sessions: List<SessionRow>, zone: ZoneId): List<Episode> {
        val out = mutableListOf<Episode>()
        var visits = mutableListOf<Visit>()
        var end = 0L
        fun close() {
            val start = visits.firstOrNull()?.startTs ?: return
            out += Episode(DayKeys.dayKey(start, zone), Instant.ofEpochMilli(start).atZone(zone).hour, start, end, visits)
            visits = mutableListOf()
        }
        for (s in sessions.sortedBy { it.startTs }) {
            if (s.startTs - end > JOIN_MS) close()
            val seconds = ((s.endTs - s.startTs) / 1000).toInt()
            val previous = visits.lastOrNull()
            if (previous?.appPkg == s.appPkg) {
                visits[visits.lastIndex] = previous.copy(seconds = previous.seconds + seconds)
            } else {
                visits += Visit(s.appPkg, s.startTs, seconds)
            }
            end = maxOf(end, s.endTs)
        }
        close()
        return out
    }
}
