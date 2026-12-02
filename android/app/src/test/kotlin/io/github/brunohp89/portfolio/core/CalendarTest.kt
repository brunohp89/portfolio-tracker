package io.github.brunohp89.portfolio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class CalendarTest {
    @Test
    fun nyseHolidays2026() {
        val (hol, early) = Nyse.calendar(2026)
        // Published NYSE calendar for 2026.
        listOf("2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25", "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25")
            .forEach { assertTrue(it, hol.containsKey(LocalDate.parse(it))) }
        assertEquals(10, hol.size)
        assertTrue(early.containsKey(LocalDate.parse("2026-11-27")))
        assertTrue(early.containsKey(LocalDate.parse("2026-12-24")))
    }

    @Test
    fun openAndClosed() {
        val ny = ZoneId.of("America/New_York")
        assertTrue(Nyse.isOpen(ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ny).toInstant()))
        assertFalse(Nyse.isOpen(ZonedDateTime.of(2026, 12, 1, 16, 0, 0, 0, ny).toInstant()))
        assertFalse(Nyse.isOpen(ZonedDateTime.of(2026, 11, 26, 11, 0, 0, 0, ny).toInstant())) // Thanksgiving
        assertFalse(Nyse.isOpen(ZonedDateTime.of(2026, 11, 27, 13, 30, 0, 0, ny).toInstant())) // early close
    }

    @Test
    fun localBuckets() {
        val rome = ZoneId.of("Europe/Rome")
        val t = ZonedDateTime.of(2026, 12, 2, 15, 45, 0, 0, rome).toEpochSecond()
        assertEquals(ZonedDateTime.of(2026, 12, 2, 0, 0, 0, 0, rome).toEpochSecond(), Buckets.start(t, 86_400, rome))
        assertEquals(ZonedDateTime.of(2026, 11, 30, 0, 0, 0, 0, rome).toEpochSecond(), Buckets.start(t, 604_800, rome)) // Monday
        assertEquals(ZonedDateTime.of(2026, 12, 2, 12, 0, 0, 0, rome).toEpochSecond(), Buckets.start(t, 14_400, rome))
        assertEquals(t - t % 3600, Buckets.start(t, 3_600, rome))
    }
}
