package com.revela.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.exp
import kotlin.random.Random

class ExperimentEngineTest {

    private val zone: ZoneId = ZoneId.of("Europe/Paris")
    private val start: LocalDate = LocalDate.parse("2026-10-20") // the clock changes inside the first round

    /** What test days change in a simulated life. */
    private class Change(
        /** Share of the ordinary pickups that disappears. */
        val pickups: Double = 0.0,
        val videoStops: Boolean = false,
        /** Share of the video time that goes to another app instead. */
        val replaced: Double = 0.0,
        val bedEarlier: Long = 0,
        val muted: Boolean = false,
    )

    private fun gauss(r: Random) = List(12) { r.nextDouble() }.sum() - 6

    /** Busy weekends, moods that last for days, and now and then a wild day. */
    private fun life(seed: Int, rounds: List<TestRound>, change: Change = Change(), history: Int = 112): DayBook {
        val r = Random(seed)
        val sessions = mutableListOf<SessionRow>()
        val notices = mutableListOf<Notice>()
        var mood = 0.0
        for (d in -history until rounds.last().end.toEpochDay().toInt() - start.toEpochDay().toInt() + 2) {
            val date = start.plusDays(d.toLong())
            mood = 0.5 * mood + 0.15 * gauss(r)
            val busy = exp(mood + 0.12 * gauss(r) + if (date.dayOfWeek.value >= 6) 0.2 else 0.0) * if (r.nextInt(40) == 0) 2.5 else 1.0
            val test = rounds.firstNotNullOfOrNull { it.isTestDay(date) } == true
            val pickups = (40 * busy * if (test) 1 - change.pickups else 1.0).toInt().coerceAtLeast(3)
            val bed = date.atTime(23, 15).atZone(zone).plusMinutes((45 * gauss(r)).toLong().coerceIn(-150, 150) - if (test) change.bedEarlier else 0)
            val morning = date.atTime(7, 30).atZone(zone)
            val step = java.time.Duration.between(morning, bed).seconds / pickups
            repeat(pickups) { i ->
                val at = if (i == pickups - 1) bed.minusSeconds(200) else morning.plusSeconds(step * i + r.nextLong(step / 2))
                val long = i % 5 == 0
                val video = (400 + 300 * r.nextDouble()).toLong().coerceAtMost(step / 3)
                fun use(app: String, from: Long, seconds: Long) {
                    if (seconds > 0) sessions += SessionRow(app, at.plusSeconds(from).toInstant().toEpochMilli(), at.plusSeconds(from + seconds).toInstant().toEpochMilli())
                }
                use("chat", 0, 40)
                if (long && i < pickups - 1) {
                    if (test && change.videoStops) use("photos", 41, (video * change.replaced).toLong()) else use("video", 41, video)
                }
            }
            if (!(test && change.muted)) repeat(20) { notices += Notice(morning.plusMinutes(it * 40L).toInstant().toEpochMilli(), "chat", null, null) }
        }
        return DayBook(sessions, Nights.find(sessions, zone), notices, zone)
    }

    private val mute = TestDesign(TestAction.MUTE, "chat", TestOutcome.PICKUPS)
    private val closed = TestDesign(TestAction.CLOSED, "video", TestOutcome.PHONE_TIME)
    private val evening = TestDesign(TestAction.EVENING, "video", TestOutcome.PHONE_DOWN, fromMinute = 21 * 60)

    private fun rounds(seed: Int, count: Int): List<TestRound> = Random(seed * 31 + 7).let { r ->
        List(count) { TestRound.random(start.plusDays(it * 15L), r) }
    }

    /** Goes on for up to six weeks, like the app offers, and stops at the first clear answer. */
    private fun run(seed: Int, design: TestDesign, change: Change): TestResult {
        val all = rounds(seed, 3)
        val book = life(seed, all, change)
        return (1..3).map { ExperimentEngine(book, design, all.take(it)).evaluate()!! }.let { looks -> looks.firstOrNull { it.verdict != TestVerdict.UNSURE } ?: looks.last() }
    }

    @Test
    fun `every weekday is once a test day and once a usual day`() {
        repeat(200) { seed ->
            val round = TestRound.random(start, Random(seed))
            assertTrue((0..6).all { round.plan[it] != round.plan[it + 7] })
            assertEquals(round, TestRound.parse(round.toString()))
        }
        assertNull(TestRound.random(start, Random(1)).isTestDay(start.minusDays(1)))
        assertNull(TestRound.random(start, Random(1)).isTestDay(start.plusDays(14)))
    }

    @Test
    fun `nothing changed is hardly ever called a cause`() {
        val designs = listOf(mute, closed, evening)
        // The plan is followed to the letter; it just makes no difference.
        val idle = Change(muted = true, videoStops = true, replaced = 1.0)
        val results = (1..450).map { seed -> run(seed, designs[seed % 3], idle) }
        val counts = results.groupingBy { it.verdict }.eachCount()
        println("nothing changed: $counts, by design ${designs.indices.map { d -> results.filterIndexed { i, r -> (i + 1) % 3 == d && r.verdict == TestVerdict.CAUSE }.size }}")
        assertTrue("$counts", (counts[TestVerdict.CAUSE] ?: 0) <= 22) // 5%, over up to three looks each
    }

    @Test
    fun `real effects are found and measured`() {
        fun found(design: TestDesign, change: Change, looks: String): List<TestResult> {
            val results = (1..60).map { run(it, design, change) }
            println("$looks: ${results.groupingBy { it.verdict }.eachCount()}, after two weeks: ${results.count { it.verdict == TestVerdict.CAUSE && it.days.size == 14 }}")
            assertTrue("no real effect may be reversed", results.none { it.verdict == TestVerdict.CAUSE && it.effect > 0 })
            return results.filter { it.verdict == TestVerdict.CAUSE }
        }
        val fewer = found(mute, Change(muted = true, pickups = 0.4), "40% fewer pickups")
        assertTrue("${fewer.size}", fewer.size >= 50)
        assertTrue(fewer.map { it.effect }.average() in -22.0..-13.0)
        val earlier = found(evening, Change(videoStops = true, replaced = 1.0, bedEarlier = 60), "an hour earlier")
        assertTrue("${earlier.size}", earlier.size >= 40)
        assertTrue(earlier.map { it.effect }.average() in -85.0..-50.0)
        assertTrue(found(closed, Change(videoStops = true), "video closed").size >= 50)
    }

    @Test
    fun `time that only moves to another app is not called saved`() {
        val results = (1..60).map { run(it, closed, Change(videoStops = true, replaced = 1.0)) }
        println("replaced: ${results.groupingBy { it.verdict }.eachCount()}")
        assertTrue(results.count { it.verdict == TestVerdict.CAUSE } <= 5)
    }

    @Test
    fun `the plan is checked day by day`() {
        val all = rounds(3, 1)
        val kept = ExperimentEngine(life(3, all, Change(muted = true, pickups = 0.4)), mute, all).evaluate()!!
        assertEquals(kept.testDays, kept.followedDays)
        assertTrue(kept.days.filter { !it.isTest }.all { it.followed == true })
        val ignored = ExperimentEngine(life(3, all), mute, all).evaluate()!!
        assertEquals(0, ignored.followedDays)
        assertEquals("nothing was tried, so nothing was shown", TestVerdict.UNSURE, ignored.verdict)
        val opened = ExperimentEngine(life(3, all), closed, all).evaluate()!!
        assertEquals(0, opened.followedDays)
    }

    @Test
    fun `a stay is short or long however it was put together`() {
        val day = LocalDate.parse("2026-12-01")
        fun at(minute: Int) = day.atTime(12, 0).atZone(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
        fun book(vararg stays: Triple<String, Int, Int>) = DayBook(stays.map { SessionRow(it.first, at(it.second), at(it.third)) }, emptyList(), emptyList(), zone)
        val short = TestDesign(TestAction.SHORT, "chat", TestOutcome.PHONE_TIME)
        fun kept(book: DayBook) = book.followed(short, day, isTest = true, usualNotices = 0.0)
        assertEquals("often is fine", true, kept(book(Triple("chat", 0, 9), Triple("chat", 20, 29), Triple("chat", 40, 49))))
        assertEquals("not in between other apps", false, kept(book(Triple("chat", 0, 8), Triple("mail", 8, 9), Triple("chat", 9, 17))))
        assertEquals(true, book(Triple("chat", 0, 40)).followed(short, day, isTest = false, usualNotices = 0.0))
        assertNull("phone not seen", kept(DayBook(emptyList(), emptyList(), emptyList(), zone)))
    }

    @Test
    fun `without enough history or days there is no answer`() {
        val all = rounds(1, 1)
        assertNull(ExperimentEngine(life(1, all, history = 10), mute, all).evaluate())
        assertNull(ExperimentEngine(DayBook(emptyList(), emptyList(), emptyList(), zone), mute, all).evaluate())
    }
}
