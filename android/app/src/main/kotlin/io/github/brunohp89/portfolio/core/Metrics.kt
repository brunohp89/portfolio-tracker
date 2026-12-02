package io.github.brunohp89.portfolio.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Views of the tracker. The broker view filters by the broker's display name (private label). */
enum class Scope(val label: String) { ALL("Tutto"), BROKER("Broker"), CRYPTO("Crypto"), CUSTOM("Simboli") }

/** Prices the calculations read: live price, and the day's reference price (null = snapshot's previous close). */
fun interface PriceSource {
    fun price(p: Position): Double
    fun dayRef(p: Position): Double? = null
}

private const val DAY_MS = 86_400_000.0
private const val YEAR_DAYS = 365.25 // same year length as the brief's xirr()

private fun isoDayMs(iso: String): Long = LocalDate.parse(iso.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/**
 * Port of tracker.js's KPI functions (updateKpis, pnlParts, xirr, scopeFlows, irrStats, buildTwrBase,
 * twrStats, benchStats). Same inputs, same formulas: checked against tracker.js by the golden test.
 */
class Metrics(
    val snap: Snapshot,
    val scope: Scope,
    /** Display name of the broker account (positions' "account"). */
    val brokerName: String,
    /** Snapshot key of the broker's series and flows. */
    val brokerKey: String,
    val prices: PriceSource,
    val includeStatic: Boolean = true,
    /** Symbols of the "Simboli" view. */
    val custom: Set<String> = emptySet(),
) {
    val positions: List<Position> = when (scope) {
        Scope.ALL -> snap.positions
        Scope.BROKER -> snap.positions.filter { it.account == brokerName }
        Scope.CRYPTO -> snap.positions.filter { it.kind == "crypto" }
        Scope.CUSTOM -> snap.positions.filter { it.symbol in custom }
    }

    private val staticIncluded get() = includeStatic && scope != Scope.CRYPTO

    private fun prevOf(p: Position): Double? = prices.dayRef(p) ?: p.prev

    data class Kpis(val value: Double, val day: Double, val dayPct: Double, val pnl: Double, val pnlPct: Double, val total: Double)

    fun kpis(): Kpis {
        var value = 0.0; var day = 0.0; var pnl = 0.0; var prevVal = 0.0
        for (p in positions) {
            if (!p.isMarket) {
                if (!staticIncluded) continue
                value += p.value; pnl += p.value - p.cost; prevVal += p.value; continue
            }
            val px = prices.price(p); val pv = prevOf(p)
            value += p.qty * px; pnl += p.qty * px - p.cost
            if (pv != null && pv != 0.0) { day += p.qty * (px - pv); prevVal += p.qty * pv } else prevVal += p.qty * px
        }
        var total = 0.0
        for (p in snap.positions) total += if (p.isMarket) p.qty * prices.price(p) else p.value
        return Kpis(value, day, if (prevVal != 0.0) day / prevVal else 0.0, pnl, if (value - pnl != 0.0) pnl / (value - pnl) else 0.0, total)
    }

    /** Value of the view today at live prices, cash and CDs always included (as irrStats and twrStats do). */
    fun valueWithStatic(): Double = positions.sumOf { if (it.isMarket) it.qty * prices.price(it) else it.value }

    private fun scopeClosed(): List<ClosedLine> {
        val closed = snap.closed.orEmpty()
        return when (scope) {
            Scope.CRYPTO -> closed.filter { c -> snap.positions.firstOrNull { it.symbol == c.symbol }?.kind == "crypto" }
            Scope.CUSTOM -> closed.filter { it.symbol in custom }
            else -> closed
        }
    }

    fun closedLines(): List<ClosedLine> = scopeClosed()

    fun realized(): Double? {
        if (snap.closed == null && snap.realized == null) return null
        if ((scope == Scope.ALL || scope == Scope.BROKER) && snap.realized != null && snap.realized.isFinite()) return snap.realized
        return scopeClosed().sumOf { it.pnl }
    }

    data class PnlPart(val key: String, val label: String, val value: Double?)
    data class PnlParts(val parts: List<PnlPart>, val total: Double, val complete: Boolean, val invested: Double, val base: Double?)

    fun pnlParts(): PnlParts {
        var open = 0.0; var openCost = 0.0
        for (p in positions) {
            if (!p.isMarket) { if (staticIncluded) { open += p.value - p.cost; openCost += p.cost }; continue }
            open += p.qty * prices.price(p) - p.cost; openCost += p.cost
        }
        val inc = snap.income
        var div: Double? = 0.0; var int: Double? = 0.0; var fees: Double? = 0.0
        if (scope == Scope.ALL || scope == Scope.BROKER) {
            div = inc?.dividends ?: Double.NaN; int = inc?.interest ?: Double.NaN; fees = inc?.fees ?: Double.NaN
        } else if (scope == Scope.CUSTOM) {
            // Fees are per account, not per symbol: left out of a selection (as tracker.js does).
            div = custom.sumOf { snap.incomeBySymbol[it]?.first ?: 0.0 }; int = custom.sumOf { snap.incomeBySymbol[it]?.second ?: 0.0 }; fees = null
        }
        val closed = realized() ?: Double.NaN
        val parts = listOf(
            PnlPart("open", "P&L aperto", open),
            PnlPart("closed", "P&L chiuso", closed),
            PnlPart("div", "Dividendi e distribuzioni", div),
            PnlPart("int", "Interessi", int),
            PnlPart("fees", "Commissioni", fees?.let { -it }),
        )
        val known = parts.filter { it.value != null && it.value.isFinite() }
        val total = known.sumOf { it.value!! }
        val closedCost = scopeClosed().sumOf { if (it.cost.isFinite()) it.cost else 0.0 }
        val invested = openCost + closedCost
        val contrib = if (scope == Scope.ALL) snap.contribNet ?: snap.history?.get("contrib")?.lastOrNull() else null
        val base = contrib?.takeIf { it != 0.0 } ?: invested.takeIf { it != 0.0 }
        return PnlParts(parts, total, known.size == parts.size, invested, base)
    }

    // ---------- money-weighted return ----------

    data class Flow(val date: String, val amount: Double)

    /** Trades of the view (tracker.js tradeEvents): crypto is what left the wallet, broker the rest. */
    fun scopeTrades(): List<Trade> = snap.trades.orEmpty().filter {
        when (scope) {
            Scope.CUSTOM -> it.symbol in custom
            Scope.CRYPTO -> it.kind == "sent"
            Scope.BROKER -> it.kind != "sent"
            Scope.ALL -> true
        }
    }

    /** External flows of the view, money in > 0 (tracker.js scopeFlows). */
    fun scopeFlows(): List<Flow>? {
        if (scope == Scope.CUSTOM) return null // flows are per account, not per symbol
        val f = snap.flows
        if (f != null) {
            val am = f[brokerKey].orEmpty().map { Flow(it.first, it.second) }
            val cr = f["crypto"].orEmpty().map { Flow(it.first, it.second) }
            return when (scope) { Scope.BROKER -> am; Scope.CRYPTO -> cr; Scope.ALL -> am + cr }
        }
        val h = snap.history
        val contrib = h?.get("contrib")
        if (scope == Scope.ALL && h != null && contrib != null && contrib.isNotEmpty()) {
            val list = mutableListOf<Flow>()
            var prev = 0.0
            h.dates.forEachIndexed { i, d ->
                val c = contrib.getOrNull(i) ?: return@forEachIndexed
                if (!c.isFinite()) return@forEachIndexed
                if (abs(c - prev) >= 0.005) list += Flow(d, c - prev)
                prev = c
            }
            val tail = snap.contribNet
            if (tail != null && tail.isFinite() && abs(tail - prev) >= 0.005) list += Flow(snap.asof, tail - prev)
            return list
        }
        return null
    }

    data class Irr(val rate: Double?, val first: String, val years: Double, val net: Double, val count: Int, val value: Double)

    fun irr(nowMs: Long = System.currentTimeMillis()): Irr? {
        val flows = scopeFlows()?.takeIf { it.isNotEmpty() } ?: return null
        val value = valueWithStatic()
        val cfs = flows.map { (isoDayMs(it.date).toDouble()) to -it.amount }.toMutableList()
        cfs += nowMs.toDouble() to value
        val first = flows.minOf { it.date }.take(10)
        return Irr(xirr(cfs), first, (nowMs - isoDayMs(first)) / DAY_MS / YEAR_DAYS, flows.sumOf { it.amount }, flows.size, value)
    }

    /** MWR of the view computed by the brief (snapshot.mwr), for comparison. */
    fun briefMwr(): Double? = when (scope) {
        Scope.ALL -> snap.mwr["total"]
        Scope.BROKER -> snap.mwr[brokerKey]
        Scope.CRYPTO -> snap.mwr["crypto"]
        Scope.CUSTOM -> null
    }

    // ---------- time-weighted return ----------

    class TwrBase(val dates: List<String>, val idx: List<Double?>, val start: Int, val last: Int, val lastValue: Double, val level: Double, val pending: Double)

    private fun scopeHistoryValues(h: History): List<Double?>? {
        if (scope == Scope.CUSTOM) return null
        val value = h["value"] ?: return null
        if (scope == Scope.ALL) return value
        val bk = h[brokerKey] ?: return null
        return if (scope == Scope.BROKER) bk else value.mapIndexed { i, v -> if (v == null || bk.getOrNull(i) == null) null else v - bk[i]!! }
    }

    private fun firstOnOrAfter(dates: List<String>, d: String): Int {
        var lo = 0; var hi = dates.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (dates[mid] < d) lo = mid + 1 else hi = mid }
        return lo
    }

    val twrBase: TwrBase? by lazy { buildTwrBase() }

    private fun buildTwrBase(): TwrBase? {
        if (scope == Scope.CUSTOM) return null
        val h = snap.history ?: return null
        if (h.dates.isEmpty()) return null
        val vals = scopeHistoryValues(h) ?: return null
        val f = snap.flows ?: return null
        val bkFlow = h["flow_$brokerKey"] ?: return null
        if (bkFlow.size != h.dates.size) return null
        val dates = h.dates.map { it.take(10) }
        val n = dates.size
        val flow = DoubleArray(n)
        val lastDay = dates[n - 1]
        var pending = 0.0
        if (scope != Scope.CRYPTO) {
            bkFlow.forEachIndexed { i, a -> flow[i] += a ?: 0.0 }
            for ((d, a) in f[brokerKey].orEmpty()) if (d.take(10) > lastDay) pending += a
        }
        if (scope != Scope.BROKER) {
            for ((d, a) in f["crypto"].orEmpty()) {
                val i = firstOnOrAfter(dates, d.take(10))
                if (i < n) flow[i] += a else pending += a
            }
        }
        val idx = MutableList<Double?>(n) { null }
        var level = 1.0; var prev: Double? = null; var start = -1; var last = -1; var carry = 0.0
        for (i in 0 until n) {
            val v = vals.getOrNull(i)
            if (v == null || !v.isFinite()) { carry += flow[i]; continue }
            val fl = flow[i] + carry
            carry = 0.0
            if (prev != null && prev + fl / 2 > 1) level *= 1 + (v - prev - fl) / (prev + fl / 2)
            if (start < 0 && (v > 1 || fl > 0)) start = i
            if (start >= 0) idx[i] = level
            prev = v; last = i
        }
        pending += carry
        if (start < 0) return null
        return TwrBase(dates, idx, start, last, vals[last]!!, level, pending)
    }

    data class Twr(val total: Double, val annual: Double?, val years: Double, val first: String, val ytd: Double?, val y1: Double?, val step: Double, val lastDate: String, val index: Double)

    fun twr(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = io.github.brunohp89.portfolio.core.AppZone.zone): Twr? {
        val b = twrBase ?: return null
        val value = valueWithStatic()
        val den = b.lastValue + b.pending / 2
        val step = if (den > 1) (value - b.lastValue - b.pending) / den else 0.0
        val index = b.level * (1 + step)
        val year = Instant.ofEpochMilli(nowMs).atZone(zone).year
        val years = (nowMs - isoDayMs(b.dates[b.start])) / DAY_MS / YEAR_DAYS
        val yearAgo = Instant.ofEpochMilli(nowMs - 365L * 86_400_000L).atZone(ZoneOffset.UTC).toLocalDate().toString()
        return Twr(
            total = index - 1,
            annual = if (years > 0.5) index.pow(1 / years) - 1 else null,
            years = years,
            first = b.dates[b.start],
            ytd = since(b, index, "$year-01-01"),
            y1 = since(b, index, yearAgo),
            step = step,
            lastDate = b.dates[b.last],
            index = index,
        )
    }

    private fun since(b: TwrBase, index: Double, iso: String): Double? {
        var i = firstOnOrAfter(b.dates, iso) - 1
        while (i >= 0 && b.idx[i] == null) i--
        return if (i >= b.start) index / b.idx[i]!! - 1 else null
    }

    data class Bench(val total: Double, val annual: Double?, val ytd: Double?, val y1: Double?, val step: Double, val live: Boolean, val name: String, val diff: Double)

    /** Benchmark TWR over the same days; [live] gives the benchmark tickers' live prices. */
    fun bench(t: Twr, live: Map<String, Double>, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = io.github.brunohp89.portfolio.core.AppZone.zone): Bench? {
        val bm = snap.benchmark ?: return null
        val h = snap.history ?: return null
        val series = h["bench"] ?: return null
        if (series.size != h.dates.size) return null
        if (scope == Scope.CRYPTO || scope == Scope.CUSTOM) return null
        val b = twrBase ?: return null
        var factor = 0.0; var isLive = true
        for ((sym, w) in bm.weights) {
            val p0 = bm.lastPx[sym] ?: return null
            val q = live[sym]
            if (q == null) isLive = false
            factor += w * (if (q != null) q / p0 else 1.0)
        }
        val lastB = series.last() ?: return null
        val index = lastB * factor
        fun sinceB(iso: String): Double? {
            var i = firstOnOrAfter(b.dates, iso) - 1
            while (i >= 0 && b.idx[i] == null) i--
            val bi = series.getOrNull(i)
            return if (i >= b.start && bi != null && bi != 0.0) index / bi - 1 else null
        }
        val startB = series[b.start] ?: return null
        val total = index / startB - 1
        val annual = if (t.years > 0.5) (1 + total).pow(1 / t.years) - 1 else null
        val year = Instant.ofEpochMilli(nowMs).atZone(zone).year
        val yearAgo = Instant.ofEpochMilli(nowMs - 365L * 86_400_000L).atZone(ZoneOffset.UTC).toLocalDate().toString()
        val diff = if (t.annual != null && annual != null) t.annual - annual else t.total - total
        return Bench(total, annual, sinceB("$year-01-01"), sinceB(yearAgo), factor - 1, isLive, bm.name, diff)
    }

    /** Daily real values of the view from the brief's history (Storico reale). */
    fun realHistory(): List<Pair<String, Double>>? {
        val h = snap.history ?: return null
        val vals = scopeHistoryValues(h) ?: return null
        return h.dates.indices.mapNotNull { i -> vals.getOrNull(i)?.takeIf { it.isFinite() }?.let { h.dates[i] to it } }.takeIf { it.isNotEmpty() }
    }

    companion object {
        /**
         * Annual rate r that makes the present value of the flows zero (tracker.js xirr):
         * bisection on [-99%, +500%]; null when the NPV does not change sign there.
         * cfs: (epoch ms, amount) from the investor's side (money in < 0, value today > 0).
         */
        fun xirr(cfs: List<Pair<Double, Double>>): Double? {
            if (cfs.size < 2) return null
            val t0 = cfs.minOf { it.first }
            fun npv(r: Double) = cfs.sumOf { (t, a) -> a / (1 + r).pow((t - t0) / DAY_MS / YEAR_DAYS) }
            var lo = -0.99; var hi = 5.0; var fLo = npv(lo)
            if (!fLo.isFinite() || fLo * npv(hi) > 0) return null
            var i = 0
            while (i < 100 && hi - lo > 1e-9) {
                val mid = (lo + hi) / 2; val fMid = npv(mid)
                if (fLo * fMid <= 0) hi = mid else { lo = mid; fLo = fMid }
                i++
            }
            return (lo + hi) / 2
        }
    }
}

/** One OHLC bar, time in UTC seconds. */
data class Bar(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double)

/** Per-symbol bars and the quantity held. */
class SymbolSeries(val qty: Double, val bars: List<Bar>)

/**
 * tracker.js aggregate(): sums every symbol's bars (current quantities) on the union of their
 * timestamps, forward-filling each between its own bars, and resamples to the view interval with
 * [bucket]. A portfolio has no gaps: each bar opens where the previous one closed.
 */
fun aggregate(series: List<SymbolSeries>, constant: Double, start: Long, bucket: (Long) -> Long): List<Bar> {
    val ts = series.flatMap { s -> s.bars.filter { it.t >= start }.map { it.t } }.toSortedSet().toList()
    if (ts.isEmpty()) return emptyList()
    val ptr = IntArray(series.size)
    val lastClose = DoubleArray(series.size) { i ->
        val s = series[i]
        var seed: Double? = null
        for (b in s.bars) { if (b.t < start) seed = b.c else break }
        seed ?: s.bars.firstOrNull()?.o ?: 0.0
    }
    series.forEachIndexed { i, s -> while (ptr[i] < s.bars.size && s.bars[ptr[i]].t < start) ptr[i]++ }
    val out = mutableListOf<Bar>()
    var cur: Bar? = null
    for (t in ts) {
        var o = constant; var h = constant; var l = constant; var c = constant
        for (i in series.indices) {
            val s = series[i]; val q = s.qty
            val b = if (ptr[i] < s.bars.size && s.bars[ptr[i]].t == t) s.bars[ptr[i]++] else null
            if (b != null) { o += q * b.o; h += q * b.h; l += q * b.l; c += q * b.c; lastClose[i] = b.c }
            else { val v = q * lastClose[i]; o += v; h += v; l += v; c += v }
        }
        val k = bucket(t)
        if (cur == null || cur.t != k) {
            val open = cur?.c ?: o
            cur = Bar(k, open, max(open, h), min(open, l), c)
            out += cur
        } else {
            cur = Bar(cur.t, cur.o, max(cur.h, h), min(cur.l, l), c)
            out[out.size - 1] = cur
        }
    }
    return out
}

/** tracker.js resample(): merges consecutive bars into [bucket]s. */
fun resample(bars: List<Bar>, bucket: (Long) -> Long): List<Bar> {
    val out = mutableListOf<Bar>()
    for (b in bars) {
        val k = bucket(b.t)
        val cur = out.lastOrNull()
        if (cur == null || cur.t != k) out += Bar(k, b.o, b.h, b.l, b.c)
        else out[out.size - 1] = Bar(cur.t, cur.o, max(cur.h, b.h), min(cur.l, b.l), b.c)
    }
    return out
}
