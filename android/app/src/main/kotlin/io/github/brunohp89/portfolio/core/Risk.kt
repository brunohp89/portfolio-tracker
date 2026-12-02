package io.github.brunohp89.portfolio.core

import java.time.Instant
import java.time.ZoneOffset

/**
 * One-day 95% expected shortfall of the market positions of a view, by historical simulation, as in
 * tracker.js (esReturns, esStats) and the brief's hist_es95_1d: daily closes of every held symbol, the
 * last [LOOKBACK] days on which every symbol has a return, applied to the values at the start of the
 * day; ES = mean P&L at or below the 5% quantile (numpy's linear quantile). The grid is New York
 * trading days (or calendar days when the view is crypto only); days not closed yet are left out.
 */
object Risk {
    const val LOOKBACK = 250
    const val ALPHA = 0.05
    const val MIN_DAYS = 60
    const val FETCH_DAYS = 420L

    data class Es(val es: Double, val var95: Double, val n: Int, val from: String, val to: String, val base: Double, val cryptoOnly: Boolean, val missing: List<String>)

    fun utcDate(tSec: Long): String = Instant.ofEpochSecond(tSec).atZone(ZoneOffset.UTC).toLocalDate().toString()
    fun nyDate(tSec: Long): String = Instant.ofEpochSecond(tSec).atZone(Nyse.NY).toLocalDate().toString()

    fun quantileSorted(a: List<Double>, q: Double): Double {
        val pos = q * (a.size - 1)
        val lo = kotlin.math.floor(pos).toInt()
        val hi = minOf(lo + 1, a.size - 1)
        return a[lo] + (a[hi] - a[lo]) * (pos - lo)
    }

    /**
     * [held]: the market positions with history, each with its closes by UTC date; [startValue]: qty x
     * the price at the start of the day; [nowSec] decides which days are closed.
     */
    fun es(held: List<Pair<Position, Map<String, Double>>>, startValue: (Position) -> Double, missing: List<String>, nowSec: Long): Es? {
        if (held.isEmpty()) return null
        val cryptoOnly = held.all { it.first.kind == "crypto" }
        val cut = if (cryptoOnly) utcDate(nowSec) else nyDate(nowSec)
        val grid = sortedSetOf<String>()
        for ((p, closes) in held) {
            if (!cryptoOnly && p.kind == "crypto") continue
            for (d in closes.keys) if (d < cut) grid += d
        }
        val dates = grid.toList()
        val filled = held.map { (_, m) ->
            val own = m.keys.sorted()
            var j = -1
            dates.map { d ->
                while (j + 1 < own.size && own[j + 1] <= d) j++
                if (j >= 0) m[own[j]] else null
            }
        }
        val pnl = ArrayList<Double>()
        val days = ArrayList<String>()
        val v = held.map { startValue(it.first) }
        for (i in 1 until dates.size) {
            var total = 0.0
            var ok = true
            for (k in held.indices) {
                val a = filled[k][i - 1]; val b = filled[k][i]
                if (a == null || b == null) { ok = false; break }
                total += v[k] * (b / a - 1)
            }
            if (ok) { pnl += total; days += dates[i] }
        }
        val n = minOf(pnl.size, LOOKBACK)
        if (n < MIN_DAYS) return null
        val tail = pnl.takeLast(n)
        val sorted = tail.sorted()
        val q = quantileSorted(sorted, ALPHA)
        val worst = sorted.filter { it <= q }
        return Es(-worst.sum() / worst.size, -q, n, days[days.size - n], days.last(), v.sum(), cryptoOnly, missing)
    }
}
