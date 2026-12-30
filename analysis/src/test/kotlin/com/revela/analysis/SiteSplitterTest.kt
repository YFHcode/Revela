package com.revela.analysis

import com.revela.core.model.Sites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class SiteSplitterTest {

    private val chrome = "com.android.chrome"
    private val reddit = Sites.key("reddit.com")
    private val day = LocalDate.parse("2026-11-02")

    /** Seconds after 10:00 on [day]. */
    private fun at(seconds: Int, date: LocalDate = day) = date.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli() + seconds * 1000L
    private fun visit(host: String, from: Int, to: Int, private: Boolean = false, date: LocalDate = day) = SiteVisit(host, private, chrome, at(from, date), at(to, date))
    private fun used(from: Int, to: Int, app: String = chrome, date: LocalDate = day) = SessionRow(app, at(from, date), at(to, date))
    private fun split(sessions: List<SessionRow>, vararg visits: SiteVisit) =
        SiteSplitter(visits.toList()).split(sessions).map { Triple(it.appPkg, ((it.startTs - at(0)) / 1000).toInt(), ((it.endTs - at(0)) / 1000).toInt()) }

    @Test
    fun `sites take the browser's place and other apps are left alone`() {
        assertEquals(
            listOf(Triple("com.whatsapp", 0, 20), Triple(reddit, 20, 200), Triple(Sites.key("bbc.com"), 200, 300)),
            split(listOf(used(0, 20, "com.whatsapp"), used(20, 300)), visit("reddit.com", 21, 200), visit("bbc.com", 200, 290)),
        )
    }

    @Test
    fun `time never exceeds the browser's and is never lost`() {
        val sessions = listOf(used(0, 100), used(500, 900), used(2000, 2100))
        val rows = SiteSplitter(listOf(visit("reddit.com", 50, 700), visit("", 700, 710), visit("bbc.com", 800, 850))).split(sessions)
        assertEquals(sessions.sumOf { it.endTs - it.startTs }, rows.sumOf { it.endTs - it.startTs })
        assertTrue(rows.zipWithNext().all { (a, b) -> a.endTs <= b.startTs })
        assertEquals("nothing is known that late", chrome, rows.last().appPkg)
    }

    @Test
    fun `a page read without touching the phone stays on for ten minutes`() {
        assertEquals(
            listOf(Triple(reddit, 0, 630), Triple(chrome, 630, 2000)),
            split(listOf(used(0, 2000)), visit("reddit.com", 0, 30)),
        )
    }

    @Test
    fun `new tabs, typing and redirects belong to where they lead`() {
        assertEquals(
            listOf(Triple(reddit, 0, 300)),
            split(listOf(used(0, 300)), visit("", 1, 40), visit("t.co", 40, 42), visit("reddit.com", 42, 299)),
        )
        assertEquals("staying on a new tab is the browser", listOf(Triple(chrome, 0, 120)), split(listOf(used(0, 120)), visit("", 0, 110)))
    }

    @Test
    fun `private sites are counted together without names`() {
        assertEquals(
            listOf(Triple(Sites.PRIVATE_BROWSING, 0, 400)),
            split(listOf(used(0, 400)), visit("secret.com", 0, 200, private = true), visit("other.com", 200, 390, private = true)),
        )
    }

    @Test
    fun `days without recording are not days without a site`() {
        val dates = (0L..29L).map { day.plusDays(it) }
        val sessions = dates.map { used(0, 600, date = it) }
        fun history(recorded: (Int) -> Boolean) =
            SiteHistory(dates.filterIndexed { i, _ -> recorded(i) }.map { visit("reddit.com", 0, 590, date = it) }, sessions, ZoneOffset.UTC)

        val late = history { it >= 10 && it != 15 }
        assertEquals(dates[10].toString(), late.firstDay)
        assertFalse(late.covers(dates[9].toString()))
        assertFalse("off for a day", late.covers(dates[15].toString()))
        assertTrue(late.covers(dates[16].toString()))
        assertEquals("a long break starts anew", dates[20].toString(), history { it < 10 || it >= 20 }.firstDay)
        assertNull(history { false }.firstDay)
    }

    @Test
    fun `the report says when, and what comes before and after`() {
        val rows = SiteSplitter(listOf(visit("reddit.com", 30, 300), visit("reddit.com", 3570, 3700))).split(
            listOf(used(0, 30, "com.whatsapp"), used(30, 300), used(300, 320, "com.google.android.youtube"), used(3570, 3700)),
        )
        val stat = SiteReport.build(rows, ZoneOffset.UTC).single()
        assertEquals(400, stat.seconds)
        assertEquals(2, stat.visits)
        assertEquals(300, stat.hours[10])
        assertEquals("crosses the hour", 100, stat.hours[11])
        assertEquals(setOf("com.whatsapp" to 1, null to 1), stat.before.toSet())
        assertEquals(setOf("com.google.android.youtube" to 1, null to 1), stat.after.toSet())
    }

    @Test
    fun `an experiment on a site ignores days on which sites were not recorded`() {
        val seen = day.plusDays(1)
        val book = DayBook(listOf(used(0, 600), SessionRow(reddit, at(0, seen), at(600, seen))), emptyList(), emptyList(), ZoneOffset.UTC, sitesSeen = { it == seen.toString() })
        val design = TestDesign(TestAction.CLOSED, reddit, TestOutcome.PHONE_TIME)
        assertNull(book.value(TestOutcome.APP_TIME, reddit, day))
        assertEquals(600.0, book.value(TestOutcome.APP_TIME, reddit, seen)!!, 0.0)
        assertNull("not a kept day", book.followed(design, day, isTest = true, usualNotices = 0.0))
        assertEquals(false, book.followed(design, seen, isTest = true, usualNotices = 0.0))
        assertEquals(0.0, book.value(TestOutcome.APP_TIME, "com.whatsapp", day)!!, 0.0)
    }
}
