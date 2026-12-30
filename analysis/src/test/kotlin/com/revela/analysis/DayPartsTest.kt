package com.revela.analysis

import com.revela.core.model.DayType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DayPartsTest {

    // Mon 2026-12-07 .. Fri 2026-12-18: ten weekdays.
    private val weekdays = (0..11L).map { LocalDate.parse("2026-12-07").plusDays(it) }.filter { it.dayOfWeek.value <= 5 }
    private val hours = weekdays.flatMap { d ->
        listOf(
            HourRow(d.toString(), 8, "lessons", 600),
            HourRow(d.toString(), 8, "chat", 300),
            HourRow(d.toString(), 21, "chat", 3000),
            HourRow(d.plusDays(1).toString(), 1, "video", 900),
        )
    }

    @Test
    fun `each part lists its apps and the one that belongs there`() {
        val parts = DayParts.summarize(hours, DayType.WEEKDAY, "2026-12-19").associateBy { it.part }
        val morning = parts.getValue(DayParts.Part.MORNING)
        assertEquals(900.0, morning.secondsPerDay, 0.0)
        assertEquals(listOf("lessons", "chat"), morning.apps.map { it.appPkg })
        assertEquals("lessons", morning.signature)
        // 01:00 on Saturday still belongs to Friday.
        assertEquals(900.0, parts.getValue(DayParts.Part.NIGHT).secondsPerDay, 0.0)
    }

    @Test
    fun `usual by now counts whole past hours and part of the current one`() {
        assertEquals(900.0, DayParts.usualByNow(hours, "2026-12-21", 12, 0)!!, 0.0)
        assertEquals(900.0 + 1500.0, DayParts.usualByNow(hours, "2026-12-21", 21, 30)!!, 0.0)
        assertNull("no comparable weekend days", DayParts.usualByNow(hours, "2026-12-20", 12, 0))
    }
}
