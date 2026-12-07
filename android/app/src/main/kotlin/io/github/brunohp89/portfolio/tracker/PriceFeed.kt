package io.github.brunohp89.portfolio.tracker

import io.github.brunohp89.portfolio.core.Buckets
import io.github.brunohp89.portfolio.core.Nyse
import io.github.brunohp89.portfolio.core.Position
import io.github.brunohp89.portfolio.data.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

data class LivePrice(val price: Double, val t: Long, val src: String)

/** Status of a price source, for the pills. */
enum class FeedStatus { OFF, CONNECTING, OK, ERROR }

/**
 * Live prices, as in tracker.js: Coinbase WebSocket (crypto), Finnhub WebSocket (stocks, optional),
 * Yahoo spark polling through the proxy (stocks, ETFs, fund NAVs and the benchmark), every 30 s with
 * the US market window open, every 10 minutes otherwise. Also keeps the day's reference prices
 * (price at local midnight) for the day change.
 */
class PriceFeed(private val scope: CoroutineScope, private val market: MarketData, private val pollSec: Int = 30) {
    private val json = Json { ignoreUnknownKeys = true }
    private val live = ConcurrentHashMap<String, LivePrice>()
    private val barLast = ConcurrentHashMap<String, Pair<Long, Double>>()
    private val dayRef = ConcurrentHashMap<String, Double>()
    private val dayRefFromBars = ConcurrentHashMap.newKeySet<String>()
    private var refDay = 0L
    val benchLive = ConcurrentHashMap<String, Double>()

    /** Bumped (at most a few times a second) when any price changes: the UI recomputes on it. */
    private val _tick = MutableStateFlow(0L)
    val tick: StateFlow<Long> = _tick.asStateFlow()
    val cryptoStatus = MutableStateFlow(FeedStatus.OFF)
    val stocksStatus = MutableStateFlow(FeedStatus.OFF)

    private var positions: List<Position> = emptyList()
    private var benchmark: List<String> = emptyList()
    private var finnhubKey: String? = null
    private var cbSocket: WebSocket? = null
    private var fhSocket: WebSocket? = null
    private val jobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    private var dirty = false

    /** Where the price of [p] comes from now (tracker.js row "Fonte"): live, Yahoo, snapshot or fisso. */
    fun sourceOf(p: Position): String = if (!p.isMarket) "fisso" else when (live[p.symbol]?.src) {
        null -> "snapshot"
        "poll" -> "Yahoo"
        "saved" -> "ultimo noto"
        else -> "live"
    }

    fun priceOf(p: Position): Double {
        val lv = live[p.symbol]; val bl = barLast[p.symbol]
        if (lv != null && (bl == null || lv.t >= bl.first)) return lv.price
        if (bl != null) return bl.second
        return p.price
    }

    fun dayRefOf(p: Position): Double? {
        ensureDay()
        return dayRef[p.symbol]
    }

    fun noteBars(symbol: String, lastT: Long, lastClose: Double) {
        val t = minOf(lastT, Instant.now().epochSecond)
        val cur = barLast[symbol]
        if (cur == null || t >= cur.first) barLast[symbol] = t to lastClose
        dirty = true
    }

    /** References from bars covering midnight: the last close before it (crypto and hourly series). */
    fun refsFromBars(symbol: String, bars: List<io.github.brunohp89.portfolio.core.Bar>) {
        val m = ensureDay()
        var ref: Double? = null
        for (b in bars) { if (b.t < m) ref = b.c else break }
        if (ref != null) { dayRef[symbol] = ref; dayRefFromBars += symbol; dirty = true }
    }

    private fun setRef(symbol: String, price: Double?, fromBars: Boolean) {
        if (price == null || !price.isFinite() || price <= 0) return
        if (!fromBars && symbol in dayRefFromBars) return
        dayRef[symbol] = price
        if (fromBars) dayRefFromBars += symbol
    }

    private fun ensureDay(): Long {
        val m = Buckets.localMidnight(Instant.now().epochSecond)
        if (m != refDay) {
            val rolled = refDay != 0L
            refDay = m
            dayRef.clear(); dayRefFromBars.clear()
            if (rolled && Instant.now().epochSecond - m < 120) {
                for (p in positions) if (p.isMarket) setRef(p.symbol, priceOf(p), true)
            } else if (rolled) {
                scope.launch { loadDayRefs() }
            }
        }
        return m
    }

    private fun tickNow(symbol: String, price: Double, t: Long, src: String) {
        if (!price.isFinite() || price <= 0) return
        live[symbol] = LivePrice(price, t, src)
        dirty = true
    }

    fun start(positions: List<Position>, benchmark: List<String>, finnhubKey: String?) {
        stop()
        this.positions = positions
        this.benchmark = benchmark
        this.finnhubKey = finnhubKey?.takeIf { it.isNotBlank() && !it.equals("off", true) }
        ensureDay()
        // Quotes first: one spark call per 20 symbols gives every stock's price, so it goes ahead of
        // the per-symbol day references in the proxy's queue.
        jobs += scope.launch { pollLoop() }
        jobs += scope.launch { loadDayRefs() }
        jobs += scope.launch {
            // Coalesce ticks: at most 4 UI updates a second.
            while (isActive) {
                delay(250)
                if (dirty) { dirty = false; _tick.value = _tick.value + 1 }
            }
        }
        connectCoinbase(0)
        connectFinnhub(0)
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        cbSocket?.cancel(); cbSocket = null
        fhSocket?.cancel(); fhSocket = null
        cryptoStatus.value = FeedStatus.OFF
        stocksStatus.value = FeedStatus.OFF
    }

    private suspend fun loadDayRefs() {
        val m = ensureDay()
        val now = Instant.now().epochSecond
        coroutineScope {
            for (p in positions.filter { it.isMarket }) launch {
                runCatching {
                    val bars = market.bars(p, "1h", m - 5 * 86_400, now)
                    if (bars.isNotEmpty()) { refsFromBars(p.symbol, bars); noteBars(p.symbol, bars.last().t, bars.last().c) }
                }
            }
        }
    }

    /**
     * Last known prices and today's references, to open the next session with them (shown as
     * "ultimo noto" until a live price arrives) instead of the snapshot's prices.
     */
    fun exportPrices(): String = buildJsonObject {
        put("day", refDay)
        put("live", buildJsonObject { for ((s, v) in live) put(s, buildJsonArray { add(v.price); add(v.t) }) })
        put("bars", buildJsonObject { for ((s, v) in barLast) put(s, buildJsonArray { add(v.first); add(v.second) }) })
        put("refs", buildJsonObject { for ((s, v) in dayRef) put(s, v) })
    }.toString()

    /** Seeds prices saved by [exportPrices]; newer data already here wins. References only from today. */
    fun importPrices(text: String) {
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val today = ensureDay()
        (o["live"] as? JsonObject)?.forEach { (s, v) ->
            val a = v as? JsonArray ?: return@forEach
            val price = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@forEach
            val t = (a.getOrNull(1) as? JsonPrimitive)?.longOrNull ?: return@forEach
            if (price.isFinite() && price > 0 && (live[s]?.t ?: Long.MIN_VALUE) < t) live[s] = LivePrice(price, t, "saved")
        }
        (o["bars"] as? JsonObject)?.forEach { (s, v) ->
            val a = v as? JsonArray ?: return@forEach
            val t = (a.getOrNull(0) as? JsonPrimitive)?.longOrNull ?: return@forEach
            val c = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@forEach
            if ((barLast[s]?.first ?: Long.MIN_VALUE) < t) barLast[s] = t to c
        }
        if ((o["day"] as? JsonPrimitive)?.longOrNull == today) {
            (o["refs"] as? JsonObject)?.forEach { (s, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { dayRef.putIfAbsent(s, it) } }
        }
        dirty = true
    }

    private suspend fun pollLoop() {
        while (scope.isActive) {
            pollOnce()
            delay(if (Nyse.isUsWindow()) pollSec.coerceAtLeast(10) * 1000L else 600_000L)
        }
    }

    private suspend fun pollOnce() {
        val stocks = positions.filter { it.kind == "equity" || it.kind == "fund" }
        if (!market.hasProxy) { if (finnhubKey == null) stocksStatus.value = FeedStatus.OFF; return }
        var ok = 0; var fail = 0
        val syms = stocks.map { market.yahooSymbol(it) } + benchmark
        for (batch in syms.distinct().chunked(20)) {
            val got = runCatching { market.spark(batch) }.getOrDefault(emptyMap())
            for (ysym in batch) {
                var q = got[ysym]
                if (q == null) q = runCatching { market.yahooChart(ysym, "5m", 0, 0, range = "1d").second }.getOrNull()
                if (q == null) { fail++; continue }
                ok++
                if (ysym in benchmark) benchLive[ysym] = q.price
                val p = stocks.firstOrNull { market.yahooSymbol(it) == ysym } ?: continue
                val m = ensureDay()
                setRef(p.symbol, if (q.t != null && q.t < m) q.price else q.prev, false)
                val cur = live[p.symbol]
                tickNow(p.symbol, q.price, q.t ?: Instant.now().epochSecond, if (cur?.src == "live") "live" else "poll")
            }
        }
        if (fhSocket == null || stocksStatus.value != FeedStatus.OK) {
            stocksStatus.value = if (ok > 0) FeedStatus.OK else if (fail > 0) FeedStatus.ERROR else stocksStatus.value
        }
        dirty = true
    }

    private fun connectCoinbase(retry: Int) {
        val products = positions.filter { it.kind == "crypto" }.map { "${it.symbol}-USD" }
        if (products.isEmpty()) return
        cryptoStatus.value = FeedStatus.CONNECTING
        val req = Request.Builder().url("wss://ws-feed.exchange.coinbase.com").build()
        cbSocket = Http.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ids = products.joinToString(",") { "\"$it\"" }
                webSocket.send("""{"type":"subscribe","product_ids":[$ids],"channels":["ticker"]}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                when ((m["type"] as? JsonPrimitive)?.content) {
                    "subscriptions" -> cryptoStatus.value = FeedStatus.OK
                    "ticker" -> {
                        val sym = (m["product_id"] as? JsonPrimitive)?.content?.substringBefore('-') ?: return
                        val price = (m["price"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return
                        val t = (m["time"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() } ?: Instant.now().epochSecond
                        tickNow(sym, price, t, "live")
                    }
                    "error" -> cryptoStatus.value = FeedStatus.ERROR
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reconnect()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = reconnect()

            private fun reconnect() {
                if (cbSocket == null) return // stopped on purpose
                cryptoStatus.value = FeedStatus.ERROR
                jobs += scope.launch {
                    delay(minOf(30_000L, 1000L shl minOf(retry, 5)))
                    if (cbSocket != null) connectCoinbase(retry + 1)
                }
            }
        })
    }

    private fun connectFinnhub(retry: Int) {
        val key = finnhubKey ?: return
        val syms = positions.filter { it.kind == "equity" }.map { it.symbol }
        if (syms.isEmpty()) return
        val req = Request.Builder().url("wss://ws.finnhub.io?token=$key").build()
        fhSocket = Http.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                stocksStatus.value = FeedStatus.OK
                for (s in syms) webSocket.send("""{"type":"subscribe","symbol":"$s"}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                if ((m["type"] as? JsonPrimitive)?.content != "trade") return
                val last = HashMap<String, Pair<Double, Long>>()
                for (tr in (m["data"] as? JsonArray).orEmpty()) {
                    val o = tr as? JsonObject ?: continue
                    val s = (o["s"] as? JsonPrimitive)?.content ?: continue
                    val p = (o["p"] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val t = (o["t"] as? JsonPrimitive)?.longOrNull ?: continue
                    last[s] = p to t / 1000
                }
                for ((s, v) in last) tickNow(s, v.first, v.second, "live")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reconnect()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = reconnect()

            private fun reconnect() {
                if (fhSocket == null) return
                jobs += scope.launch {
                    delay(minOf(60_000L, 2000L shl minOf(retry, 5)))
                    if (fhSocket != null) connectFinnhub(retry + 1)
                }
            }
        })
    }
}
