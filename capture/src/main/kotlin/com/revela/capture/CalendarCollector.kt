package com.revela.capture

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import com.revela.core.db.DaySignal
import com.revela.core.db.DaySignalDao
import com.revela.core.db.DaySignalEntity
import com.revela.core.model.DayKeys
import java.time.LocalDate
import java.time.ZoneId

/**
 * How full each day was, in minutes. Titles, people and places of events are
 * never read. The calendar keeps its own past, so earlier weeks fill in at once.
 */
class CalendarCollector(
    private val context: Context,
    private val signals: () -> DaySignalDao,
    private val hasPermission: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun collectOnce() {
        if (!hasPermission()) return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.parse(DayKeys.dayKey(clock(), zone))
        val from = today.minusDays(LOOKBACK_DAYS)
        fun ts(day: LocalDate) = day.atTime(DayKeys.DAY_BOUNDARY_HOUR.toInt(), 0).atZone(zone).toInstant().toEpochMilli()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, ts(from)); ContentUris.appendId(it, ts(today)) }
            .build()
        val spans = mutableListOf<LongRange>()
        context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END),
            // All-day entries (birthdays, holidays) say nothing about how full a day is.
            "${CalendarContract.Instances.ALL_DAY} = 0 AND ${CalendarContract.Instances.VISIBLE} = 1 AND " +
                "COALESCE(${CalendarContract.Instances.SELF_ATTENDEE_STATUS}, 0) != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}",
            null,
            null,
        )?.use { cursor -> while (cursor.moveToNext()) spans += cursor.getLong(0)..cursor.getLong(1) } ?: return
        if (spans.isEmpty()) return // an unused calendar is not a quiet life

        val firstUsed = spans.minOf { it.first }
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { it < today }.filter { ts(it.plusDays(1)) > firstUsed }
        signals().upsert(
            days.map { DaySignalEntity(it.toString(), DaySignal.BUSY_MINUTES, busyMinutes(spans, ts(it), ts(it.plusDays(1)))) }.toList(),
        )
    }

    companion object {
        const val LOOKBACK_DAYS = 120L

        /** Minutes between [start] and [end] covered by at least one of [spans]. */
        fun busyMinutes(spans: List<LongRange>, start: Long, end: Long): Double {
            var covered = 0L
            var until = start
            for (span in spans.sortedBy { it.first }) {
                val a = maxOf(span.first, until)
                val b = minOf(span.last, end)
                if (b > a) {
                    covered += b - a
                    until = b
                }
            }
            return covered / 60_000.0
        }
    }
}
