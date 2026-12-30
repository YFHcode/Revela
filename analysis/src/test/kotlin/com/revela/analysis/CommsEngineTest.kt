package com.revela.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

class CommsEngineTest {

    private val engine = CommsEngine()
    private val start: LocalDate = LocalDate.parse("2026-04-01")
    private val now = 1_760_000_000_000L
    private val alice = ContactRef(1L, "Alice")
    private val contacts = mapOf(1L to alice)

    private fun hourHist(hour: Int, count: Int) = IntArray(24).also { it[hour] = count }

    @Test
    fun `evening chat pattern surfaces a timing insight`() {
        // 20 active days, ~5 messages each between 21:00-22:00.
        val days = (0 until 20).map { i ->
            ContactDay(start.plusDays(i.toLong()).toString(), 1L, 5, hourHist(21, 5))
        }
        val drafts = engine.generate(days, contacts, todayKey = "2026-06-01", now = now)
        val timing = drafts.filter { it.type == InsightTypes.COMMS_TIMING }
        assertEquals(1, timing.size)
        assertTrue(timing.single().text.contains("Alice"))
        assertTrue(timing.single().text.contains("21:00"))
    }

    @Test
    fun `too few messages stays quiet`() {
        val days = (0 until 5).map { i ->
            ContactDay(start.plusDays(i.toLong()).toString(), 1L, 1, hourHist(21, 1))
        }
        val drafts = engine.generate(days, contacts, "2026-06-01", now)
        assertTrue(drafts.none { it.type == InsightTypes.COMMS_TIMING })
    }

    @Test
    fun `messages spread evenly across the day give no timing insight`() {
        val flat = IntArray(24) { 1 }
        val days = (0 until 20).map { i ->
            ContactDay(start.plusDays(i.toLong()).toString(), 1L, 24, flat)
        }
        val drafts = engine.generate(days, contacts, "2026-06-01", now)
        assertTrue(drafts.none { it.type == InsightTypes.COMMS_TIMING })
    }

    /** Daily counts for [size] days, written in bursts of days as people do. */
    private fun bursts(seed: Int, size: Int, perWeek: (Int) -> Double): List<Int> {
        val random = Random(seed)
        var talking = false
        return List(size) { day ->
            talking = if (talking) random.nextDouble() < 0.6 else random.nextDouble() < 0.3
            if (!talking) 0 else (0 until 40).count { random.nextDouble() < perWeek(day) / 3 / 40 }
        }
    }

    private fun drift(vararg people: List<Int>): List<InsightDraft> {
        val days = people.flatMapIndexed { id, counts ->
            counts.mapIndexedNotNull { d, n -> if (n == 0) null else ContactDay(start.plusDays(d.toLong()).toString(), id + 1L, n, hourHist(21, n)) }
        }
        val names = people.indices.associate { it + 1L to ContactRef(it + 1L, listOf("Alice", "Bob")[it]) }
        return engine.generate(days, names, "2026-12-30", now).filter { it.type == InsightTypes.RELATIONSHIP_DRIFT }
    }

    @Test
    fun `drifting apart, going silent and getting closer are found`() {
        fun found(headline: String, perWeek: (Int) -> Double) = (1..100).count { seed ->
            val steady = bursts(seed, 140) { 12.0 }
            val lines = drift(steady, bursts(1000 + seed, 140, perWeek)).filter { it.entityIds == ",2," }.map { it.text.lines().first() }
            assertTrue("$lines", lines.all { it == headline })
            lines.isNotEmpty()
        }
        val rates = listOf(
            found("You hear less from Bob lately") { if (it < 112) 20.0 else 1.0 },
            found("You hear less from Bob lately") { if (it < 112) 20.0 else 0.0 },
            found("You hear more from Bob lately") { if (it < 112) 2.0 else 25.0 },
        )
        println("real drift found, of 100: $rates")
        assertTrue("$rates", rates.all { it >= 70 })
    }

    @Test
    fun `days on which an experiment muted messages are not silence`() {
        val plans = (0..1).map { TestRound.random(start.plusDays(112L + 14 * it), Random(it)) }
        val muted = (112 until 140).map { start.plusDays(it.toLong()) }.filter { d -> plans.any { it.isTestDay(d) == true } }.map { it.toString() }.toSet()
        assertEquals(14, muted.size)
        fun claims(known: Set<String>) = (1..200).count { seed ->
            // On the usual days in between, people write exactly as before.
            val days = bursts(seed, 140) { 30.0 }.mapIndexedNotNull { d, n ->
                val day = start.plusDays(d.toLong()).toString()
                if (n == 0 || day in muted) null else ContactDay(day, 1L, n, hourHist(21, n))
            }
            engine.generate(days, contacts, "2026-12-30", now, known).any { it.type == InsightTypes.RELATIONSHIP_DRIFT }
        }
        println("drift claimed because of muting, of 200: ${claims(emptySet())} unaware, ${claims(muted)} aware")
        assertTrue(claims(muted) <= 4)
    }

    @Test
    fun `an unchanged friendship is not called drifting`() {
        val claims = (1..600).sumOf { seed -> drift(bursts(seed, 140) { listOf(4.0, 10.0, 30.0)[seed % 3] }).size }
        println("false drift claims: $claims of 600")
        assertTrue("$claims of 600", claims <= 6)
    }

    @Test
    fun `steady weekly frequency is not drift`() {
        val days = (0 until 84).map { i ->
            ContactDay(start.plusDays(i.toLong()).toString(), 1L, 2, hourHist(21, 2))
        }
        val drafts = engine.generate(days, contacts, "2026-09-01", now)
        assertTrue(drafts.none { it.type == InsightTypes.RELATIONSHIP_DRIFT })
    }

    @Test
    fun `unknown contact is skipped`() {
        val days = (0 until 20).map { i ->
            ContactDay(start.plusDays(i.toLong()).toString(), 99L, 5, hourHist(21, 5))
        }
        assertTrue(engine.generate(days, contacts, "2026-06-01", now).isEmpty())
    }
}
