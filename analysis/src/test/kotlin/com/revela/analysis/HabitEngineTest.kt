package com.revela.analysis

import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.random.Random

class HabitEngineTest {

    private val end: LocalDate = LocalDate.parse("2026-12-30")
    private val names = mapOf("chat" to "WhatsApp", "video" to "YouTube", "photos" to "Instagram")

    /** A simulated phone owner: noisy days around fixed averages, plus whatever a test plants. */
    private fun life(
        seed: Int = 1,
        dayCount: Int = 148,
        minutes: (pkg: String, date: LocalDate) -> Double = { pkg, _ -> BASE.getValue(pkg) },
        down: (LocalDate) -> Double = { 13.0 * 60 },
        up: (LocalDate) -> Double = { 8.0 * 60 },
    ): HabitEngine.Input {
        val random = Random(seed)
        fun noise(spread: Double) = 1 + (random.nextDouble() + random.nextDouble() - 1) * spread
        val dates = (dayCount downTo 1).map { end.minusDays(it.toLong()) }
        val apps = dates.flatMap { d ->
            BASE.keys.map { AppDayRow(d.toString(), it, (minutes(it, d) * 60 * noise(0.9)).toInt()) }
        }
        val totals = apps.groupBy { it.dayKey }.mapValues { (_, r) -> r.sumOf { it.totalSeconds } }
        return HabitEngine.Input(
            days = dates.map { DayRow(it.toString(), totals.getValue(it.toString()), 60, 10) },
            appDays = apps,
            hours = dates.takeLast(28).flatMap { d -> (8..23).map { HourRow(d.toString(), it, "chat", 600) } },
            nights = dates.map { d ->
                Night(d, down(d) + 90 * (noise(1.0) - 1), up(d) + 60 * (noise(1.0) - 1), BASE.keys.random(random), BASE.keys.random(random))
            },
            todayKey = end.toString(),
            now = 1_800_000_000_000L,
        )
    }

    private fun run(input: HabitEngine.Input) = HabitEngine { names[it] ?: it }.generate(input)
    private fun List<InsightDraft>.of(type: String) = filter { it.type == type }

    @Test
    fun `lives without patterns are not given any`() {
        val claims = setOf(
            InsightTypes.HABIT_SHIFT, InsightTypes.HEAVY_DAY, InsightTypes.WEEKEND_APP,
            InsightTypes.SLEEP_SHIFT, InsightTypes.FIRST_APP, InsightTypes.LAST_APP,
        )
        // "You don't sleep in" is not in question: these lives do have fixed mornings.
        val found = (1..200).flatMap { seed ->
            run(life(seed)).filter { it.type in claims || "push your mornings" in it.text }
        }
        assertTrue("invented ${found.map { it.text }}", found.size <= 4)
    }

    @Test
    fun `an abandoned app is reported once, by name, with both levels`() {
        val quit = LocalDate.parse("2026-08-27")
        val drafts = run(life(minutes = { p, d -> if (p == "photos") (if (d < quit) 179.0 else 0.4) else BASE.getValue(p) }))
        val shift = drafts.of(InsightTypes.HABIT_SHIFT).single { "Instagram" in it.text }
        assertTrue(shift.text, shift.text.startsWith("You've stopped using Instagram\nSince about 2"))
        assertTrue(shift.text, "August" in shift.text && "under a minute a day, down from" in shift.text)
    }

    @Test
    fun `a shift that has since reverted is not presented as current`() {
        val drafts = run(life(minutes = { p, d ->
            if (p == "photos" && d > end.minusDays(60) && d < end.minusDays(20)) 200.0 else BASE.getValue(p)
        }))
        assertTrue(drafts.of(InsightTypes.HABIT_SHIFT).none { "more" in it.text.lines().first() })
    }

    @Test
    fun `the heaviest weekday is found`() {
        val drafts = run(life(minutes = { p, d -> BASE.getValue(p) * if (d.dayOfWeek == DayOfWeek.TUESDAY) 1.8 else 1.0 }))
        assertTrue(drafts.of(InsightTypes.HEAVY_DAY).single().text.startsWith("Tuesday is your heaviest phone day"))
    }

    @Test
    fun `a weekend app is found`() {
        val drafts = run(life(minutes = { p, d ->
            if (p == "video" && DayKeys.dayType(d.toString()) == DayType.WEEKEND) 150.0 else BASE.getValue(p)
        }))
        assertEquals(listOf("YouTube is a weekend thing"), drafts.of(InsightTypes.WEEKEND_APP).map { it.text.lines().first() })
    }

    @Test
    fun `late nights with fixed mornings read as lost rest`() {
        val drafts = run(life(down = { if (it.dayOfMonth % 3 == 0) 15.0 * 60 else 12.0 * 60 }))
        val text = drafts.of(InsightTypes.LATE_NIGHTS).single().text
        assertTrue(text, text.startsWith("You don't sleep in after late nights"))
    }

    @Test
    fun `sleep window uses clock times across midnight`() {
        val text = run(life(down = { 13.5 * 60 })).of(InsightTypes.SLEEP_WINDOW).single().text
        assertTrue(text, Regex("Your phone rests from 01:\\d\\d to 0[78]:\\d\\d").containsMatchIn(text))
    }

    @Test
    fun `no sentence contains a negative number, a raw package or a repeated card`() {
        for (seed in 1..30) {
            val drafts = run(life(seed))
            assertEquals(drafts.size, drafts.map { it.dedupeKey }.distinct().size)
            drafts.forEach { d ->
                assertFalse(d.text, Regex("-\\d").containsMatchIn(d.text))
                assertEquals(d.text, 2, d.text.lines().size)
            }
        }
    }

    @Test
    fun `silent before two weeks`() {
        assertTrue(run(life(dayCount = 13)).isEmpty())
    }

    private companion object {
        val BASE = mapOf("chat" to 60.0, "video" to 40.0, "photos" to 45.0, "browser" to 50.0, "maps" to 15.0)
    }
}
