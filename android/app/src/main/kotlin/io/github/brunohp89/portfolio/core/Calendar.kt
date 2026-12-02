package io.github.brunohp89.portfolio.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Bars of 4 hours or more follow local wall-clock time (daily from midnight, weekly from Monday), as in tracker.js. */
object Buckets {
    fun start(t: Long, sec: Long, zone: ZoneId = AppZone.zone): Long {
        if (sec < 14_400) return Math.floorDiv(t, sec) * sec
        val z = Instant.ofEpochSecond(t).atZone(zone)
        val s: ZonedDateTime = when (sec) {
            604_800L -> z.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(zone)
            86_400L -> z.toLocalDate().atStartOfDay(zone)
            else -> z.truncatedTo(ChronoUnit.DAYS).plusHours((z.hour / (sec / 3600)) * (sec / 3600))
        }
        return s.toEpochSecond()
    }

    /** Lightweight Charts draws times as UTC: shift to the wall clock so axes show local hours and dates. */
    fun chartTime(t: Long, zone: ZoneId = AppZone.zone): Long = t + zone.rules.getOffset(Instant.ofEpochSecond(t)).totalSeconds

    fun localMidnight(nowSec: Long, zone: ZoneId = AppZone.zone): Long =
        Instant.ofEpochSecond(nowSec).atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()

    fun localDay(iso: String, zone: ZoneId = AppZone.zone): Long = LocalDate.parse(iso.take(10)).atStartOfDay(zone).toEpochSecond()
}

/** NYSE regular session with holidays and 13:00 early closes, derived from the exchange's rules (tracker.js nyseCalendar). */
/** Time zone of the app's charts and dates: the phone's, or the one chosen in Settings. */
object AppZone {
    @Volatile var zone: ZoneId = ZoneId.systemDefault()
        private set

    fun set(id: String?) {
        zone = id?.takeIf { it.isNotBlank() }?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
    }
}

object Nyse {
    val NY: ZoneId = ZoneId.of("America/New_York")
    private val cache = HashMap<Int, Pair<Map<LocalDate, String>, Map<LocalDate, String>>>()

    @Synchronized
    fun calendar(y: Int): Pair<Map<LocalDate, String>, Map<LocalDate, String>> = cache.getOrPut(y) {
        fun date(m: Int, d: Int) = LocalDate.of(y, m, d)
        fun nth(m: Int, dow: DayOfWeek, n: Int) = date(m, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, dow))
        fun last(m: Int, dow: DayOfWeek) = date(m, 1).with(TemporalAdjusters.lastInMonth(dow))
        fun observed(d: LocalDate) = when (d.dayOfWeek) { DayOfWeek.SATURDAY -> d.minusDays(1); DayOfWeek.SUNDAY -> d.plusDays(1); else -> d }
        // Easter Sunday (anonymous Gregorian algorithm); Good Friday two days earlier.
        val a = y % 19; val b = y / 100; val c = y % 100; val d = b / 4; val e = b % 4; val f = (b + 8) / 25
        val g = (b - f + 1) / 3; val h = (19 * a + b - d - g + 15) % 30; val i = c / 4; val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7; val mm = (a + 11 * h + 22 * l) / 451
        val em = (h + l - 7 * mm + 114) / 31; val ed = ((h + l - 7 * mm + 114) % 31) + 1
        val hol = linkedMapOf<LocalDate, String>()
        if (date(1, 1).dayOfWeek != DayOfWeek.SATURDAY) hol[observed(date(1, 1))] = "Capodanno"
        hol[nth(1, DayOfWeek.MONDAY, 3)] = "Martin Luther King Jr. Day"
        hol[nth(2, DayOfWeek.MONDAY, 3)] = "Presidents' Day"
        hol[LocalDate.of(y, em, ed).minusDays(2)] = "Venerdì Santo"
        hol[last(5, DayOfWeek.MONDAY)] = "Memorial Day"
        hol[observed(date(6, 19))] = "Juneteenth"
        hol[observed(date(7, 4))] = "Independence Day"
        hol[nth(9, DayOfWeek.MONDAY, 1)] = "Labor Day"
        val tg = nth(11, DayOfWeek.THURSDAY, 4)
        hol[tg] = "Thanksgiving"
        hol[observed(date(12, 25))] = "Natale"
        val early = linkedMapOf<LocalDate, String>()
        early[tg.plusDays(1)] = "giorno dopo Thanksgiving"
        fun trading(x: LocalDate) = x.dayOfWeek != DayOfWeek.SATURDAY && x.dayOfWeek != DayOfWeek.SUNDAY && !hol.containsKey(x)
        if (trading(date(12, 24))) early[date(12, 24)] = "vigilia di Natale"
        val j3 = date(7, 3)
        if (j3.dayOfWeek.value in 1..4 && trading(j3)) early[j3] = "vigilia di Independence Day"
        hol to early
    }

    private fun isTradingDay(d: LocalDate): Boolean = d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY && !calendar(d.year).first.containsKey(d)

    private fun closeTime(d: LocalDate): LocalTime = if (calendar(d.year).second.containsKey(d)) LocalTime.of(13, 0) else LocalTime.of(16, 0)

    fun isOpen(now: Instant = Instant.now()): Boolean {
        val z = now.atZone(NY)
        val d = z.toLocalDate()
        if (!isTradingDay(d)) return false
        val t = z.toLocalTime()
        return !t.isBefore(LocalTime.of(9, 30)) && t.isBefore(closeTime(d))
    }

    /** Pre-market to after-hours on a weekday: when polling Yahoo often is worth it. */
    fun isUsWindow(now: Instant = Instant.now()): Boolean {
        val z = now.atZone(NY)
        if (z.dayOfWeek == DayOfWeek.SATURDAY || z.dayOfWeek == DayOfWeek.SUNDAY) return false
        val m = z.hour * 60 + z.minute
        return m in (4 * 60)..(20 * 60)
    }

    /** "NYSE chiude tra 1h 05m" / "NYSE apre tra 2g 16h". */
    /** Market of a position kind (tracker.js marketStatus): crypto always open, CDs and cash none, else the NYSE. */
    fun marketOf(kind: String?, now: Instant = Instant.now()): Boolean? = when (kind) {
        "crypto" -> true
        "static" -> null
        else -> isOpen(now)
    }

    fun countdown(now: Instant = Instant.now()): String {
        val z = now.atZone(NY)
        if (isOpen(now)) {
            val close = z.toLocalDate().atTime(closeTime(z.toLocalDate())).atZone(NY).toInstant()
            return "NYSE chiude tra " + fmt(close.epochSecond - now.epochSecond)
        }
        var d = z.toLocalDate()
        repeat(14) {
            if (isTradingDay(d)) {
                val open = d.atTime(9, 30).atZone(NY).toInstant()
                if (open.isAfter(now)) return "NYSE apre tra " + fmt(open.epochSecond - now.epochSecond)
            }
            d = d.plusDays(1)
        }
        return "NYSE chiusa"
    }

    private fun fmt(sec: Long): String {
        val m = maxOf(1L, (sec + 59) / 60)
        if (m < 60) return "${m}m"
        val h = m / 60
        if (h < 24) return "${h}h ${(m % 60).toString().padStart(2, '0')}m"
        return "${h / 24}g ${h % 24}h"
    }

    /** A fund's NAV is known after the close: place it at 16:00 New York time of its date. */
    fun closeOf(dayStartUtc: Long): Long =
        Instant.ofEpochSecond(dayStartUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate().atTime(16, 0).atZone(NY).toEpochSecond()
}
