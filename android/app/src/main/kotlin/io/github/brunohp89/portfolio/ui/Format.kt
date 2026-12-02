package io.github.brunohp89.portfolio.ui

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Italian number formatting, as in the approved design: "$318.420", "−$84,12", "+0,41%". */
object Fmt {
    private val it = Locale.ITALY
    private val symbols = DecimalFormatSymbols(it)
    private fun pattern(decimals: Int) = DecimalFormat(if (decimals == 0) "#,##0" else "#,##0." + "0".repeat(decimals), symbols)

    const val MINUS = "−"

    fun currencySymbol(currency: String?) = when (currency) {
        "USD", null -> "$"
        "EUR" -> "€"
        else -> "$currency "
    }

    fun money(v: Double?, currency: String? = "USD", decimals: Int = 0): String {
        if (v == null || !v.isFinite()) return "—"
        val s = pattern(decimals).format(abs(v))
        return (if (v < 0) MINUS else "") + currencySymbol(currency) + s
    }

    fun signedMoney(v: Double?, currency: String? = "USD", decimals: Int = 0): String {
        if (v == null || !v.isFinite()) return "—"
        return (if (v >= 0) "+" else "") + money(v, currency, decimals)
    }

    /** [v] as a fraction: 0.0041 -> "+0,41%". */
    fun pct(v: Double?, decimals: Int = 2, signed: Boolean = true): String {
        if (v == null || !v.isFinite()) return "—"
        val s = pattern(decimals).format(abs(v * 100))
        val sign = if (!signed) (if (v < 0) MINUS else "") else if (v >= 0) "+" else MINUS
        return "$sign$s%"
    }

    fun number(v: Double?, decimals: Int = 2): String = if (v == null || !v.isFinite()) "—" else (if (v < 0) MINUS else "") + pattern(decimals).format(abs(v))

    fun qty(v: Double?): String {
        if (v == null || !v.isFinite()) return "—"
        val f = DecimalFormat("#,##0.########", symbols)
        return f.format(v)
    }

    fun price(v: Double?): String = number(v, if (v != null && abs(v) < 1) 4 else 2)

    private val dayFmt = DateTimeFormatter.ofPattern("d MMM", it)
    private val dayYearFmt = DateTimeFormatter.ofPattern("d MMM yyyy", it)
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", it)
    private val weekdayFmt = DateTimeFormatter.ofPattern("EEEE d MMM", it)

    /** "oggi 14:05", "ieri", "3 dic" for an ISO instant or date. */
    fun whenShort(iso: String?, zone: ZoneId = io.github.brunohp89.portfolio.core.AppZone.zone): String {
        if (iso.isNullOrBlank()) return "—"
        val today = LocalDate.now(zone)
        val instant = parseInstant(iso)
        if (instant != null) {
            val t = instant.atZone(zone)
            return when (t.toLocalDate()) {
                today -> "oggi " + timeFmt.format(t)
                today.minusDays(1) -> "ieri " + timeFmt.format(t)
                else -> if (t.year == today.year) dayFmt.format(t) else dayYearFmt.format(t)
            }
        }
        val d = runCatching { LocalDate.parse(iso.take(10)) }.getOrNull() ?: return iso
        return when (d) {
            today -> "oggi"
            today.minusDays(1) -> "ieri"
            else -> if (d.year == today.year) dayFmt.format(d) else dayYearFmt.format(d)
        }
    }

    fun time(instant: Instant, zone: ZoneId = io.github.brunohp89.portfolio.core.AppZone.zone): String = timeFmt.format(instant.atZone(zone))

    fun weekday(date: LocalDate): String = weekdayFmt.format(date)

    fun day(date: LocalDate): String = if (date.year == LocalDate.now().year) dayFmt.format(date) else dayYearFmt.format(date)

    fun parseInstant(iso: String): Instant? =
        if (iso.length <= 10) null else runCatching { Instant.parse(iso) }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }.getOrNull()
}
