package io.github.brunohp89.portfolio.tracker

import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.core.Buckets
import io.github.brunohp89.portfolio.core.Nyse
import io.github.brunohp89.portfolio.core.Position
import io.github.brunohp89.portfolio.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Price data of one symbol: last price, previous close and time, from a quote. */
data class Quote(val price: Double, val prev: Double?, val t: Long?)

/**
 * Yahoo Finance (through the yahoo-proxy Worker, the snapshot's config.proxy) and Coinbase Exchange,
 * as in tracker.js: Yahoo chart and spark endpoints, Coinbase candles for crypto, a short cache.
 */
class MarketData(private val proxyBase: String?, private val disk: DailyStore? = null) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val yahooLimit = Semaphore(4)
    private val coinbaseLimit = Semaphore(1)
    private val cache = ConcurrentHashMap<String, Pair<Long, List<Bar>>>()

    val hasProxy: Boolean get() = !proxyBase.isNullOrBlank()

    private fun proxyUrl(path: String): String? {
        var base = proxyBase?.trim()?.trimEnd('/') ?: return null
        if (base.isEmpty()) return null
        if (!base.startsWith("http")) base = "https://$base"
        return base + path
    }

    private suspend fun getJson(url: String): kotlinx.serialization.json.JsonElement = withContext(Dispatchers.IO) {
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            json.parseToJsonElement(res.body.string())
        }
    }

    fun yahooSymbol(p: Position): String = if (p.kind == "crypto") "${p.symbol}-USD" else p.symbol.replace('.', '-')

    /** Yahoo chart bars: interval "60m" or "1d" between [start] and [end] (UTC seconds), or a [range]. */
    suspend fun yahooChart(ysym: String, interval: String, start: Long, end: Long, range: String? = null): Pair<List<Bar>, Quote?> {
        val span = if (range != null) "range=$range" else "period1=$start&period2=$end"
        val url = proxyUrl("/v8/finance/chart/${URLEncoder.encode(ysym, "UTF-8")}?interval=$interval&$span&includePrePost=false") ?: throw IOException("Proxy Yahoo non configurato")
        val j = yahooLimit.withPermit { getJson(url) }.jsonObject
        val res = (j["chart"] as? JsonObject)?.get("result")?.let { (it as? JsonArray)?.firstOrNull() as? JsonObject } ?: throw IOException("risposta Yahoo vuota")
        val ts = (res["timestamp"] as? JsonArray)?.map { (it as? JsonPrimitive)?.longOrNull } ?: emptyList()
        val q = ((res["indicators"] as? JsonObject)?.get("quote") as? JsonArray)?.firstOrNull() as? JsonObject
        fun col(k: String) = (q?.get(k) as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
        val o = col("open"); val h = col("high"); val l = col("low"); val c = col("close")
        val bars = ArrayList<Bar>(ts.size)
        for (i in ts.indices) {
            val t = ts[i] ?: continue
            val close = c?.getOrNull(i) ?: continue
            if (!close.isFinite()) continue
            val open = o?.getOrNull(i) ?: close
            bars += Bar(t, open, h?.getOrNull(i) ?: maxOf(open, close), l?.getOrNull(i) ?: minOf(open, close), close)
        }
        val m = res["meta"] as? JsonObject
        val price = (m?.get("regularMarketPrice") as? JsonPrimitive)?.doubleOrNull
        val prev = ((m?.get("chartPreviousClose") ?: m?.get("previousClose")) as? JsonPrimitive)?.doubleOrNull
        val t = (m?.get("regularMarketTime") as? JsonPrimitive)?.longOrNull
        return bars to price?.let { Quote(it, prev, t) }
    }

    private val athCache = ConcurrentHashMap<String, Pair<Long, Pair<Double, Long>?>>()

    /**
     * All-time high of [p] (price, time of its month) from Yahoo's monthly bars over the whole
     * history (split-adjusted highs, as the prices shown), or null without the proxy or an answer.
     * Kept for 6 hours.
     */
    suspend fun allTimeHigh(p: Position): Pair<Double, Long>? {
        val now = System.currentTimeMillis()
        athCache[p.symbol]?.let { (at, v) -> if (now - at < 6 * 3_600_000L) return v }
        if (!hasProxy) return null
        val bars = runCatching { yahooChart(yahooSymbol(p), "1mo", 0, 0, range = "max").first }.getOrNull() ?: return null
        val top = bars.filter { it.h.isFinite() && it.h > 0 }.maxByOrNull { it.h }
        val v = top?.let { it.h to it.t }
        athCache[p.symbol] = now to v
        return v
    }

    /** Coinbase Exchange candles (300 per request), oldest first. */
    suspend fun coinbaseCandles(product: String, gran: Long, start: Long, end: Long): List<Bar> {
        val out = ArrayList<Bar>()
        var e = end
        while (e > start) {
            val s = maxOf(start, e - gran * 300)
            val url = "https://api.exchange.coinbase.com/products/$product/candles?granularity=$gran" +
                "&start=${Instant.ofEpochSecond(s)}&end=${Instant.ofEpochSecond(e)}"
            val rows = coinbaseLimit.withPermit {
                val r = getJson(url)
                delay(340) // public API: about 3 requests a second
                r
            } as? JsonArray ?: throw IOException("risposta Coinbase non valida")
            for (k in rows) {
                val a = k.jsonArray
                fun n(i: Int) = (a[i] as JsonPrimitive).doubleOrNull ?: 0.0
                out += Bar((a[0] as JsonPrimitive).longOrNull ?: continue, n(3), n(2), n(1), n(4))
            }
            if (rows.isEmpty() && out.isNotEmpty()) break
            e = s
        }
        return out.sortedBy { it.t }.distinctBy { it.t }
    }

    /**
     * Bars of one position: hourly ("1h") or daily ("1d"). Crypto from Coinbase (Yahoo for long daily
     * windows), the rest from Yahoo; fund NAVs placed at 16:00 New York time. Cached 5 minutes.
     */
    suspend fun bars(p: Position, base: String, start: Long, end: Long): List<Bar> {
        val daily = base == "1d" || p.kind == "fund"
        val fetchStart = if (p.kind == "fund") start - 10 * 86_400 else start
        if (daily && disk != null) return dailyHistory(p, end).filter { it.t >= fetchStart }
        val key = "${p.symbol}|$daily|${fetchStart / 600}"
        cache[key]?.let { (at, bars) -> if (System.currentTimeMillis() - at < 5 * 60_000) return bars }
        val bars = fetch(p, daily, fetchStart, end)
        cache[key] = System.currentTimeMillis() to bars
        return bars
    }

    private val history = ConcurrentHashMap<String, Pair<Long, List<Bar>>>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Daily history kept on the phone, or null when there is none (no network). */
    suspend fun storedDaily(p: Position): List<Bar>? =
        history[p.symbol]?.second ?: disk?.let { d -> withContext(Dispatchers.IO) { d.load(storeKey(p)) } }?.takeIf { it.isNotEmpty() }

    /**
     * The whole daily history of [p] since 2015 (the chart's indicators need all of it): the days kept
     * on the phone plus the last week downloaded again. When the overlap disagrees (a split, a fix of
     * the data) the whole history is downloaded again. Only days older than 2 days are kept, so a day
     * still moving is never stored. Without network the kept days are returned as they are.
     */
    private suspend fun dailyHistory(p: Position, end: Long): List<Bar> = locks.getOrPut(p.symbol) { Mutex() }.withLock {
        val nowMs = System.currentTimeMillis()
        history[p.symbol]?.let { (at, bars) -> if (nowMs - at < 5 * 60_000) return@withLock bars }
        val d = disk!!
        val stored = history[p.symbol]?.second ?: withContext(Dispatchers.IO) { d.load(storeKey(p)) }.orEmpty()
        var rewrite = false
        val bars: List<Bar> = if (stored.isEmpty()) {
            fetch(p, true, HISTORY_START, end)
        } else {
            val last = stored.last().t
            val fresh = try {
                fetch(p, true, last - 7 * 86_400, end)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return@withLock stored
            }
            val byT = HashMap<Long, Bar>(stored.size * 2).apply { for (b in stored) put(b.t, b) }
            val consistent = fresh.filter { it.t <= last }.all { f -> byT[f.t]?.let { kotlin.math.abs(it.c / f.c - 1) < 0.05 } ?: true }
            when {
                !consistent -> { rewrite = true; fetch(p, true, HISTORY_START, end) }
                fresh.isEmpty() -> stored
                else -> stored.filter { it.t < fresh.first().t } + fresh
            }
        }
        val cut = nowMs / 1000 - 2 * 86_400
        val complete = bars.filter { it.t < cut }
        if (rewrite || complete.size != stored.size || complete.lastOrNull()?.t != stored.lastOrNull()?.t) {
            withContext(Dispatchers.IO) { d.save(storeKey(p), complete) }
        }
        history[p.symbol] = nowMs to bars
        bars
    }

    private suspend fun fetch(p: Position, daily: Boolean, fetchStart: Long, end: Long): List<Bar> {
        val gran = if (daily) 86_400L else 3_600L
        var bars: List<Bar> = if (p.kind == "crypto") {
            val requests = (end - fetchStart) / (gran * 300) + 1
            val viaCb: suspend () -> List<Bar> = { coinbaseCandles("${p.symbol}-USD", gran, fetchStart, end) }
            val viaYahoo: suspend () -> List<Bar> = { yahooChart(yahooSymbol(p), if (daily) "1d" else "60m", fetchStart, end).first }
            if (hasProxy && requests > 6) runCatching { viaYahoo() }.getOrElse { viaCb() }
            else runCatching { viaCb() }.getOrElse { if (hasProxy) viaYahoo() else throw it }
        } else {
            yahooChart(yahooSymbol(p), if (daily) "1d" else "60m", fetchStart, end).first
        }
        if (p.kind == "fund") bars = bars.map { it.copy(t = Nyse.closeOf(Math.floorDiv(it.t, 86_400L) * 86_400L)) }
        if (p.kind == "crypto" && daily) {
            bars = bars.map { it.copy(t = it.t + 12 * 3600) }
            // Daily crypto bars start at midnight UTC; the chart's days start at local midnight, as the
            // day's change does. Rebuild the days from hourly bars where there are hourly bars (Yahoo
            // keeps 2 years; Coinbase is asked for 60 days only, 5 requests); older days stay as they are.
            val local = runCatching { localDays(p, fetchStart, end) }.getOrDefault(emptyList())
            if (local.isNotEmpty()) {
                val first = local.first().t
                bars = bars.filter { Buckets.start(it.t, 86_400) < Buckets.start(first, 86_400) } + local
            }
        }
        return bars
    }

    /** Daily bars of a crypto from its hourly bars, one per local day (whole days only, today included), at local noon. */
    private suspend fun localDays(p: Position, fetchStart: Long, end: Long): List<Bar> {
        val maxDays = if (hasProxy) 729L else 60L
        val from = Buckets.localMidnight(maxOf(fetchStart, end - maxDays * 86_400)) + 86_400 // first whole local day
        if (from >= end) return emptyList()
        val hourly = if (hasProxy) runCatching { yahooChart(yahooSymbol(p), "60m", from, end).first }.getOrNull()?.takeIf { it.isNotEmpty() }
        else null
        val bars = hourly ?: coinbaseCandles("${p.symbol}-USD", 3_600L, maxOf(from, end - 60 * 86_400), end)
        val out = ArrayList<Bar>()
        for (b in bars.sortedBy { it.t }) {
            if (b.t < from || !b.c.isFinite() || b.c <= 0) continue
            val day = Buckets.start(b.t, 86_400)
            val t = day + 12 * 3600
            val last = out.lastOrNull()
            if (last != null && last.t == t) out[out.size - 1] = Bar(t, last.o, maxOf(last.h, b.h), minOf(last.l, b.l), b.c)
            else out += Bar(t, b.o, b.h, b.l, b.c)
        }
        return out
    }

    companion object {
        private const val HISTORY_START = 1_420_070_400L // 2015-01-01 UTC, as the chart's MAX_START

        /** Key of a symbol's kept daily history: crypto days on local midnight since this version. */
        fun storeKey(p: Position): String = if (p.kind == "crypto") p.symbol + "@local-days-1" else p.symbol
    }

    /** Spark quotes for up to 20 Yahoo symbols per call. */
    suspend fun spark(ysyms: List<String>): Map<String, Quote> {
        val url = proxyUrl("/v8/finance/spark?symbols=" + ysyms.joinToString(",") { URLEncoder.encode(it, "UTF-8") } + "&range=1d&interval=5m") ?: return emptyMap()
        val j = yahooLimit.withPermit { getJson(url) }
        val out = HashMap<String, Quote>()
        val results = ((j as? JsonObject)?.get("spark") as? JsonObject)?.get("result") as? JsonArray
        if (results != null) {
            for (r in results) {
                val o = r as? JsonObject ?: continue
                val sym = (o["symbol"] as? JsonPrimitive)?.content ?: continue
                val m = ((o["response"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("meta") as? JsonObject ?: continue
                val price = (m["regularMarketPrice"] as? JsonPrimitive)?.doubleOrNull ?: continue
                val prev = ((m["chartPreviousClose"] ?: m["previousClose"]) as? JsonPrimitive)?.doubleOrNull
                out[sym] = Quote(price, prev, (m["regularMarketTime"] as? JsonPrimitive)?.longOrNull)
            }
        } else if (j is JsonObject) {
            // Newer spark format: { SYM: { close: [...], timestamp: [...], chartPreviousClose } }
            for ((sym, v) in j) {
                val o = v as? JsonObject ?: continue
                val closes = (o["close"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: continue
                val last = closes.lastOrNull() ?: continue
                val prev = ((o["chartPreviousClose"] ?: o["previousClose"]) as? JsonPrimitive)?.doubleOrNull
                val t = (o["timestamp"] as? JsonArray)?.lastOrNull()?.let { (it as? JsonPrimitive)?.longOrNull }
                out[sym] = Quote(last, prev, t)
            }
        }
        return out
    }
}
