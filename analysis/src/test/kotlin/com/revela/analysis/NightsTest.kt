package com.revela.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class NightsTest {

    private val zone = ZoneId.of("Africa/Casablanca")

    private fun session(app: String, start: String, minutes: Long): SessionRow {
        val ts = LocalDateTime.parse(start).atZone(zone).toInstant().toEpochMilli()
        return SessionRow(app, ts, ts + minutes * 60_000)
    }

    @Test
    fun `a night after midnight belongs to the morning it ends`() {
        val night = Nights.find(
            listOf(
                session("mail", "2026-12-01T21:00", 10),
                session("video", "2026-12-02T01:00", 30),
                session("chat", "2026-12-02T08:15", 5),
            ),
            zone,
        ).single()
        assertEquals(LocalDate.parse("2026-12-02"), night.morning)
        assertEquals(13.5 * 60, night.downMinute, 0.0)
        assertEquals(8.25 * 60, night.upMinute, 0.0)
        assertEquals(6.75 * 60, night.restMinutes, 0.0)
        assertEquals("video" to "chat", night.lastApp to night.firstApp)
    }

    @Test
    fun `quiet afternoons and switched-off phones are not nights`() {
        assertTrue(
            Nights.find(
                listOf(
                    session("a", "2026-12-01T10:00", 5),
                    session("a", "2026-12-01T14:30", 5),
                    session("a", "2026-12-03T09:00", 5),
                ),
                zone,
            ).isEmpty(),
        )
    }
}
