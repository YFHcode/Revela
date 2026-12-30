package com.revela.capture

import com.revela.core.model.CollectorSource
import com.revela.core.model.EventLog
import com.revela.core.model.RawEvent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cursor-based incremental collector over the system usage-event buffer.
 *
 * Each run reads events in `(cursor, now - SAFETY_LAG]`, appends them to the
 * raw log, and advances the cursor — all in one transaction (via [EventLog]),
 * so restarts can never produce gaps or duplicates. A busy phone can hand out
 * events minutes after they happened, so each run also looks again at the time
 * just before the cursor and adds what was not there yet.
 *
 * Runs are serialized: the periodic worker and an app-open refresh can overlap,
 * and two runs reading the same cursor would both append the same events.
 */
class UsageStatsCollector(
    private val source: UsageEventSource,
    private val eventLog: EventLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val mutex = Mutex()

    suspend fun collectOnce() = mutex.withLock {
        val now = clock()
        val endTs = now - SAFETY_LAG_MS
        val cursor = eventLog.cursor(CURSOR_KEY)
        if (cursor != null && endTs <= cursor) return@withLock

        val from = if (cursor == null) endTs - INITIAL_LOOKBACK_MS + 1 else cursor + 1 - LATE_MS
        val logged = if (cursor == null) emptySet() else eventLog.logged(CollectorSource.USAGE_STATS, from, cursor).mapTo(HashSet()) { it.key() }
        val events = source.eventsBetween(from, endTs).filter { it.key() !in logged }
        eventLog.appendAndAdvance(events, CURSOR_KEY, endTs)
    }

    private fun RawEvent.key() = Triple(ts, type, appPkg)

    companion object {
        const val CURSOR_KEY = "usage_stats.cursor"

        /** Margin for events not yet flushed into the queryable buffer. */
        const val SAFETY_LAG_MS = 10_000L

        /** How late an event may turn up and still be recorded. */
        const val LATE_MS = 60 * 60 * 1000L

        /** On first run, backfill whatever the OS still has (usually a week or so). */
        const val INITIAL_LOOKBACK_MS = 14 * 24 * 60 * 60 * 1000L
    }
}
