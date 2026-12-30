package com.revela.capture

import com.revela.core.db.SiteDao
import com.revela.core.db.SiteVisitEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the browser shows. An empty [host] means no site: a new tab, a search being typed. */
data class SiteReading(val browser: String, val host: String, val isPrivate: Boolean)

/** Turns a stream of readings into one row per stretch on a site. */
class SiteTracker(private val dao: () -> SiteDao, val isEnabled: () -> Boolean) {

    private class Open(val id: Long, val reading: SiteReading, var savedTs: Long)

    private val mutex = Mutex()
    private var open: Open? = null
    private var candidate: Pair<SiteReading, Long>? = null

    /**
     * @param reading null when the address bar is out of sight, which changes nothing.
     * @return true if another look is needed soon: a site is only recorded once it stays. That skips
     * redirects, and private tabs that do not look private yet while they open.
     */
    suspend fun onReading(reading: SiteReading?, now: Long): Boolean = mutex.withLock {
        if (!isEnabled()) {
            open = null
            candidate = null
            return false
        }
        val current = open?.takeIf { now - it.savedTs < FORGET_MS }
        if (reading == null || reading == current?.reading) {
            if (reading != null) candidate = null
            if (current != null && now - current.savedTs >= SAVE_EVERY_MS) {
                dao().extend(current.id, now)
                current.savedTs = now
            }
            return candidate != null
        }
        val since = candidate?.takeIf { it.first == reading }?.second
        if (since == null) {
            candidate = reading to now
            return true
        }
        if (now - since < SETTLE_MS) return true
        candidate = null
        current?.let { dao().extend(it.id, since) }
        val stored = if (reading.host.isEmpty() || dao().isIgnored(reading.host)) reading.copy(host = "", isPrivate = false) else reading
        val id = dao().insert(SiteVisitEntity(host = stored.host, isPrivate = stored.isPrivate, browser = stored.browser, startTs = since, endTs = now))
        open = Open(id, reading, now)
        false
    }

    /** After stored visits were deleted or changed: what is on screen now starts anew. */
    suspend fun reset() = mutex.withLock {
        open = null
        candidate = null
    }

    companion object {
        const val SETTLE_MS = 1_000L
        private const val SAVE_EVERY_MS = 20_000L

        /** After this long without a sign, what is on screen counts as a new visit. */
        private const val FORGET_MS = 60 * 60 * 1000L
    }
}
