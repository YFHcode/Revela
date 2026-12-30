package com.revela.capture

import com.revela.core.db.IgnoredSiteEntity
import com.revela.core.db.SiteDao
import com.revela.core.db.SiteVisitEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteTrackerTest {

    private class Rows : SiteDao {
        val visits = mutableListOf<SiteVisitEntity>()
        val ignored = mutableSetOf<String>()
        override suspend fun insert(visit: SiteVisitEntity): Long { visits += visit.copy(id = visits.size + 1L); return visits.size.toLong() }
        override suspend fun extend(id: Long, endTs: Long) { visits.replaceAll { if (it.id == id) it.copy(endTs = endTs) else it } }
        override suspend fun isIgnored(host: String) = host in ignored
        override suspend fun since(from: Long) = visits
        override fun changes(): Flow<Double> = flowOf(0.0)
        override fun firstTs(): Flow<Long?> = flowOf(null)
        override suspend fun deleteAll() = visits.clear()
        override suspend fun forget(host: String) = Unit
        override suspend fun ignore(site: IgnoredSiteEntity) { ignored += site.host }
        override suspend fun stopIgnoring(host: String) { ignored -= host }
        override fun ignored(): Flow<List<String>> = flowOf(emptyList())
    }

    private val rows = Rows()
    private var enabled = true
    private val tracker = SiteTracker({ rows }) { enabled }
    private fun page(host: String, private: Boolean = false) = SiteReading("com.android.chrome", host, private)
    private fun seen() = rows.visits.map { listOf(it.host, it.isPrivate, it.startTs, it.endTs) }

    @Test
    fun `one row per stay, from first to last sight`() = runTest {
        assertTrue("look again", tracker.onReading(page("reddit.com"), 0))
        assertFalse(tracker.onReading(page("reddit.com"), 1_200))
        for (t in 5_000L..60_000L step 5_000) tracker.onReading(page("reddit.com"), t)
        tracker.onReading(page("bbc.com"), 70_000)
        tracker.onReading(page("bbc.com"), 71_500)
        assertEquals(listOf(listOf("reddit.com", false, 0L, 70_000L), listOf("bbc.com", false, 70_000L, 71_500L)), seen())
    }

    @Test
    fun `a private tab is never stored as an open one while it opens`() = runTest {
        tracker.onReading(page("secret.com"), 0) // the badge is not there yet
        tracker.onReading(page("secret.com", private = true), 400)
        tracker.onReading(page("secret.com", private = true), 1_600)
        assertEquals(listOf(listOf("secret.com", true, 400L, 1_600L)), seen())
    }

    @Test
    fun `redirects leave no trace, hidden address bars change nothing`() = runTest {
        tracker.onReading(page("t.co"), 0)
        tracker.onReading(page("reddit.com"), 500)
        tracker.onReading(page("reddit.com"), 1_700)
        tracker.onReading(null, 40_000)
        assertEquals(listOf(listOf("reddit.com", false, 500L, 40_000L)), seen())
    }

    @Test
    fun `ignored sites leave only time in the browser`() = runTest {
        rows.ignored += "bank.com"
        for (t in listOf(0L, 1_200L, 30_000L)) tracker.onReading(page("bank.com", private = true), t)
        assertEquals(listOf(listOf("", false, 0L, 30_000L)), seen())
    }

    @Test
    fun `nothing is stored while it is off`() = runTest {
        enabled = false
        for (t in listOf(0L, 1_200L, 30_000L)) assertFalse(tracker.onReading(page("reddit.com"), t))
        assertEquals(emptyList<Any>(), seen())
    }

    @Test
    fun `after deleting everything the open page starts a new row`() = runTest {
        for (t in listOf(0L, 1_200L)) tracker.onReading(page("reddit.com"), t)
        rows.deleteAll()
        tracker.reset()
        for (t in listOf(50_000L, 51_200L)) tracker.onReading(page("reddit.com"), t)
        assertEquals(listOf(listOf("reddit.com", false, 50_000L, 51_200L)), seen())
    }
}
