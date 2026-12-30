package com.revela.analysis

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class SessionRow(val appPkg: String, val startTs: Long, val endTs: Long)

/** The long phone-free stretch of one night, with the apps on either side of it. */
data class Night(
    /** Date of the morning it ends. */
    val morning: LocalDate,
    /** Minutes after the previous midday, so 23:50 and 00:10 sort correctly. */
    val downMinute: Double,
    /** Minutes after midnight. */
    val upMinute: Double,
    val lastApp: String,
    val firstApp: String,
) {
    val restMinutes: Double get() = upMinute + 12 * 60 - downMinute
}

object Nights {

    private const val MIN_GAP_MS = 3 * 60 * 60 * 1000L
    private const val MAX_GAP_MS = 14 * 60 * 60 * 1000L

    /**
     * One night per morning: the longest gap in app use that starts between
     * 19:00 and 09:00 and ends between 03:00 and 15:00. Glances at the lock
     * screen do not count as use; gaps over 14 h are more likely a phone that
     * was off, so they are skipped rather than read as sleep.
     */
    fun find(sessions: List<SessionRow>, zone: ZoneId): List<Night> {
        val sorted = sessions.sortedBy { it.startTs }
        val best = HashMap<LocalDate, Pair<Long, Night>>()
        for (i in 1 until sorted.size) {
            val last = sorted[i - 1]
            val first = sorted[i]
            val gap = first.startTs - last.endTs
            if (gap !in MIN_GAP_MS..MAX_GAP_MS) continue
            val down = Instant.ofEpochMilli(last.endTs).atZone(zone)
            val up = Instant.ofEpochMilli(first.startTs).atZone(zone)
            if (up.hour !in 3..14 || down.hour in 9..18) continue
            val morning = up.toLocalDate()
            if ((best[morning]?.first ?: 0) >= gap) continue
            val midday = morning.minusDays(1).atTime(12, 0).atZone(zone)
            best[morning] = gap to Night(
                morning = morning,
                downMinute = ChronoUnit.MINUTES.between(midday, down).toDouble(),
                upMinute = (up.hour * 60 + up.minute).toDouble(),
                lastApp = last.appPkg,
                firstApp = first.appPkg,
            )
        }
        return best.values.map { it.second }.sortedBy { it.morning }
    }
}
