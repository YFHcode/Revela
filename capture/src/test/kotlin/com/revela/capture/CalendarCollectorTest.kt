package com.revela.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarCollectorTest {

    private fun minutes(vararg spans: IntRange) =
        CalendarCollector.busyMinutes(spans.map { it.first * 60_000L..it.last * 60_000L }, 100 * 60_000L, 1000 * 60_000L)

    @Test
    fun `overlapping events count once and only within the day`() {
        assertEquals(0.0, minutes(), 0.0)
        assertEquals(60.0, minutes(200..260), 0.0)
        assertEquals(90.0, minutes(230..290, 200..260, 210..220), 0.0)
        assertEquals(50.0 + 100.0, minutes(0..150, 900..5000), 0.0)
        assertEquals(0.0, minutes(0..100, 1000..1100), 0.0)
    }
}
