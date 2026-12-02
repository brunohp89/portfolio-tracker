package io.github.brunohp89.portfolio.ui.tracker

import io.github.brunohp89.portfolio.PortfolioApplication
import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.core.Buckets
import io.github.brunohp89.portfolio.core.Metrics
import io.github.brunohp89.portfolio.core.Position
import io.github.brunohp89.portfolio.core.PriceSource
import io.github.brunohp89.portfolio.core.Scope
import io.github.brunohp89.portfolio.core.Snapshot
import io.github.brunohp89.portfolio.core.SnapshotParser
import io.github.brunohp89.portfolio.core.SymbolSeries
import io.github.brunohp89.portfolio.core.aggregate
import io.github.brunohp89.portfolio.core.resample
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.Labels
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.data.userMessage
import io.github.brunohp89.portfolio.tracker.MarketData
import io.github.brunohp89.portfolio.tracker.PriceFeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Candle interval of the chart and the periods it offers (tracker.js INTERVALS). */
enum class Interval(val key: String, val label: String, val sec: Long, val intraday: Boolean, val ranges: List<String>, val defaultRange: String) {
    H1("1h", "1h", 3_600, true, listOf("1M", "3M", "6M", "1Y"), "3M"),
    H4("4h", "4h", 14_400, true, listOf("3M", "6M", "1Y"), "6M"),
    D1("1D", "1G", 86_400, false, listOf("3M", "6M", "1Y", "2Y", "5Y", "MAX"), "3M"),
    W1("1W", "1S", 604_800, false, listOf("1Y", "2Y", "5Y", "MAX"), "5Y");

    val allRanges: List<String> get() = ranges + "LASTC"
}

val RANGE_LABEL = mapOf("1M" to "1M", "3M" to "3M", "6M" to "6M", "1Y" to "1A", "2Y" to "2A", "5Y" to "5A", "MAX" to "Max", "LASTC" to "Ultimo versamento")
private val RANGE_DAYS = mapOf("1M" to 30L, "3M" to 92L, "6M" to 183L, "1Y" to 366L, "2Y" to 731L, "5Y" to 1827L)
private const val MAX_START = 1_420_070_400L // 2015-01-01 UTC
private const val INTRADAY_DAYS = 366L
private const val INTRADAY_MAX_DAYS = 729L

data class PositionRow(val p: Position, val price: Double, val value: Double, val dayPct: Double?, val pnl: Double, val weight: Double)

data class TrackerState(
    val snapshot: Snapshot? = null,
    val labels: Labels = Labels(),
    val loading: Boolean = false,
    val error: String? = null,
    val scope: Scope = Scope.ALL,
    val interval: Interval = Interval.D1,
    val range: String = "3M",
    val candles: Boolean = true,
    val realValue: Boolean = false,
    val chartLoading: Boolean = false,
    val chartNote: String? = null,
    /** JSON for the chart page: bars, view, indicators, drawings. Replaced on every rebuild. */
    val chartPayload: String? = null,
    val chartVersion: Int = 0,
    val brokerName: String = "Broker",
)

/** KPIs and rows recomputed at every price tick. */
data class LiveView(
    val kpis: Metrics.Kpis? = null,
    val pnl: Metrics.PnlParts? = null,
    val irr: Metrics.Irr? = null,
    val briefMwr: Double? = null,
    val twr: Metrics.Twr? = null,
    val bench: Metrics.Bench? = null,
    val rows: List<PositionRow> = emptyList(),
    /** Last chart bar at live prices, chart time. */
    val lastBar: Bar? = null,
)

class TrackerModel(private val scope: CoroutineScope, private val api: WorkerApi, private val app: PortfolioApplication) {
    private val store = app.store
    private val _state = MutableStateFlow(TrackerState())
    val state: StateFlow<TrackerState> = _state.asStateFlow()
    private val _live = MutableStateFlow(LiveView())
    val live: StateFlow<LiveView> = _live.asStateFlow()

    private var market = MarketData(null)
    private var feed = PriceFeed(scope, market)
    private var etag: String? = store.getString("tracker.etag")
    private var aggConstant = 0.0
    private var aggSeries: List<Pair<Position, SymbolSeries>> = emptyList()
    private var buildJob: Job? = null
    private var tickJob: Job? = null
    private var statusJob: Job? = null
    private var indicators: JsonElement = JsonArray(emptyList())
    private var drawings: JsonElement? = null
    private var running = false

    init {
        _state.update {
            it.copy(
                scope = runCatching { Scope.valueOf(store.getString("tracker.scope") ?: "ALL") }.getOrDefault(Scope.ALL),
                interval = Interval.entries.firstOrNull { i -> i.key == store.getString("tracker.interval") } ?: Interval.D1,
                candles = store.getString("tracker.candles") != "false",
                realValue = store.getString("tracker.real") == "true",
            )
        }
        val iv = _state.value.interval
        val savedRange = store.getString("tracker.range")
        _state.update { it.copy(range = if (savedRange != null && savedRange in iv.allRanges) savedRange else iv.defaultRange) }
        app.cache.get("labels")?.let { t -> runCatching { AppJson.decodeFromString<Labels>(t) }.getOrNull()?.let { l -> _state.update { it.copy(labels = l) } } }
        app.cache.get("snapshot")?.let { t -> runCatching { SnapshotParser.parse(t) }.getOrNull()?.let { applySnapshot(it, fromCache = true) } }
        app.cache.get("indicators")?.let { t -> runCatching { AppJson.parseToJsonElement(t).jsonObject["indicators"] }.getOrNull()?.let { indicators = it } }
        app.cache.get("drawings")?.let { t -> runCatching { AppJson.parseToJsonElement(t).jsonObject["drawings"] }.getOrNull()?.let { drawings = it } }
        refresh()
    }

    private val brokerName get() = _state.value.labels.broker ?: "Broker"
    private val brokerKey get() = _state.value.labels.brokerKey ?: "broker"

    fun refresh() {
        scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val labels = runCatching { api.labels() }.getOrNull()
                if (labels != null && labels != _state.value.labels) {
                    app.cache.put("labels", AppJson.encodeToString(labels))
                    _state.update { it.copy(labels = labels, brokerName = labels.broker ?: "Broker") }
                }
                runCatching { api.indicators() }.getOrNull()?.let { t ->
                    app.cache.put("indicators", t); indicators = AppJson.parseToJsonElement(t).jsonObject["indicators"] ?: indicators
                }
                runCatching { api.drawings() }.getOrNull()?.let { t ->
                    app.cache.put("drawings", t); drawings = AppJson.parseToJsonElement(t).jsonObject["drawings"]
                }
                val res = api.snapshot(if (_state.value.snapshot != null) etag else null)
                if (res != null) {
                    val (text, tag) = res
                    val snap = SnapshotParser.parse(text)
                    app.cache.put("snapshot", text)
                    etag = tag; store.putString("tracker.etag", tag)
                    applySnapshot(snap, fromCache = false)
                } else if (labels != null) {
                    _state.value.snapshot?.let { applySnapshot(it, fromCache = false) }
                }
                _state.update { it.copy(loading = false) }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    private fun applySnapshot(snap: Snapshot, fromCache: Boolean) {
        val same = _state.value.snapshot?.let { it.asof == snap.asof && it.positions == snap.positions } == true
        _state.update { it.copy(snapshot = snap, brokerName = it.labels.broker ?: "Broker") }
        if (same && !fromCache && running) { rebuild(); return }
        market = MarketData(snap.proxy)
        feed.stop()
        feed = PriceFeed(scope, market)
        if (running || !fromCache) startFeed()
        rebuild()
    }

    private fun startFeed() {
        val snap = _state.value.snapshot ?: return
        running = true
        val finnhub = if (store.settings.value.finnhubEnabled) snap.finnhub else null
        feed.start(snap.positions, snap.benchmark?.weights?.keys?.toList().orEmpty(), finnhub)
        tickJob?.cancel()
        tickJob = scope.launch { feed.tick.collect { recompute() } }
        // The screen observes the model's status flows, which follow whichever feed is current.
        statusJob?.cancel()
        statusJob = scope.launch {
            launch { feed.cryptoStatus.collect { cryptoStatus.value = it } }
            launch { feed.stocksStatus.collect { stocksStatus.value = it } }
        }
    }

    fun resume() {
        if (!running) startFeed()
        refresh()
    }

    fun pause() {
        running = false
        tickJob?.cancel()
        statusJob?.cancel()
        feed.stop()
        cryptoStatus.value = io.github.brunohp89.portfolio.tracker.FeedStatus.OFF
        stocksStatus.value = io.github.brunohp89.portfolio.tracker.FeedStatus.OFF
    }

    fun stop() = pause()

    val cryptoStatus = MutableStateFlow(io.github.brunohp89.portfolio.tracker.FeedStatus.OFF)
    val stocksStatus = MutableStateFlow(io.github.brunohp89.portfolio.tracker.FeedStatus.OFF)

    // ---------- view controls ----------

    fun setScope(s: Scope) { store.putString("tracker.scope", s.name); _state.update { it.copy(scope = s) }; rebuild() }

    fun setInterval(iv: Interval) {
        store.putString("tracker.interval", iv.key)
        val range = if (_state.value.range in iv.allRanges) _state.value.range else iv.defaultRange
        store.putString("tracker.range", range)
        _state.update { it.copy(interval = iv, range = range) }
        rebuild()
    }

    fun setRange(r: String) { store.putString("tracker.range", r); _state.update { it.copy(range = r, chartVersion = it.chartVersion + 1) }; rebuildPayloadOnly() }

    fun setCandles(on: Boolean) { store.putString("tracker.candles", on.toString()); _state.update { it.copy(candles = on) }; rebuildPayloadOnly() }

    fun setReal(on: Boolean) { store.putString("tracker.real", on.toString()); _state.update { it.copy(realValue = on) }; rebuild() }

    // ---------- live KPIs ----------

    private fun metrics(s: TrackerState = _state.value): Metrics? {
        val snap = s.snapshot ?: return null
        return Metrics(snap, s.scope, brokerName, brokerKey, object : PriceSource {
            override fun price(p: Position) = feed.priceOf(p)
            override fun dayRef(p: Position) = feed.dayRefOf(p)
        })
    }

    private fun recompute() {
        val m = metrics() ?: return
        val k = m.kpis()
        val twr = m.twr()
        val rows = m.positions.map { p ->
            val px = if (p.isMarket) feed.priceOf(p) else 0.0
            val value = if (p.isMarket) p.qty * px else p.value
            val ref = if (p.isMarket) feed.dayRefOf(p) ?: p.prev else null
            PositionRow(p, px, value, if (ref != null && ref != 0.0) px / ref - 1 else null, value - p.cost, if (k.total != 0.0) value / k.total else 0.0)
        }.sortedWith(compareByDescending<PositionRow> { it.p.isMarket }.thenByDescending { it.value })
        _live.value = LiveView(
            kpis = k,
            pnl = m.pnlParts(),
            irr = m.irr(),
            briefMwr = m.briefMwr(),
            twr = twr,
            bench = twr?.let { m.bench(it, feed.benchLive) },
            rows = rows,
            lastBar = liveLastBar(m),
        )
    }

    /** Current value of the view as the chart's last bar (tracker.js applyLiveToChart). */
    private fun liveLastBar(m: Metrics): Bar? {
        val s = _state.value
        if (aggSeries.isEmpty() && aggConstant == 0.0) return null
        val value = aggConstant + aggSeries.sumOf { (p, ser) -> ser.qty * feed.priceOf(p) }
        val now = Instant.now().epochSecond
        val k = Buckets.start(now, s.interval.sec)
        return Bar(Buckets.chartTime(k), value, value, value, value)
    }

    // ---------- chart ----------

    private fun lastContribStart(snap: Snapshot): Long {
        val h = snap.history ?: return MAX_START
        val c = h["contrib"] ?: return MAX_START
        for (i in c.size - 1 downTo 1) {
            val a = c[i]; val b = c[i - 1]
            if (a != null && b != null && kotlin.math.abs(a - b) >= 1) return Buckets.localDay(h.dates[i]) + 86_400
        }
        return MAX_START
    }

    private var lastBars: List<Bar> = emptyList()
    private var lastBarsMeta: Pair<Long, Long> = 0L to 0L // (start of data, first time all symbols have data)

    fun rebuild() {
        val snapshot = _state.value.snapshot ?: return
        buildJob?.cancel()
        buildJob = scope.launch {
            val s = _state.value
            val m = metrics(s) ?: return@launch
            _state.update { it.copy(chartLoading = true, chartNote = null) }
            val iv = s.interval
            val now = Instant.now().epochSecond
            val bucket: (Long) -> Long = { t -> Buckets.start(t, iv.sec) }
            val market = m.positions.filter { it.isMarket }
            val staticValue = m.positions.filter { !it.isMarket && s.scope != Scope.CRYPTO }.sumOf { it.value }
            var start = if (iv.intraday) maxOf(now - INTRADAY_MAX_DAYS * 86_400, minOf(now - INTRADAY_DAYS * 86_400, lastContribStart(snapshot) - 86_400)) else MAX_START
            val real = if (s.realValue && !iv.intraday) m.realHistory() else null
            if (real != null) {
                // Storico reale: daily closes from the brief, then the holdings at live prices after the last day.
                val lastT = Buckets.localDay(real.last().first)
                val results = market.map { p -> async { p to runCatching { this@TrackerModel.market.bars(p, "1h", lastT - 7 * 86_400, now) }.getOrNull() } }.awaitAll()
                val series = results.filter { !it.second.isNullOrEmpty() }.map { (p, bars) -> p to SymbolSeries(p.qty, bars!!) }
                val missing = results.filter { it.second.isNullOrEmpty() }.map { it.first }
                results.forEach { (p, bars) -> bars?.lastOrNull()?.let { feed.noteBars(p.symbol, it.t, it.c) } }
                val constant = staticValue + missing.sumOf { it.qty * feed.priceOf(it) }
                aggSeries = series; aggConstant = constant
                val days = ArrayList<Bar>()
                var prev: Double? = null
                for ((d, v) in real) {
                    val t = Buckets.localDay(d)
                    if (prev != null) days += Bar(t, prev, maxOf(prev, v), minOf(prev, v), v)
                    prev = v
                }
                val tail = aggregate(series.map { it.second }, constant, lastT + 86_400) { t -> Buckets.start(t, 86_400) }.filter { it.t > lastT }.toMutableList()
                if (tail.isNotEmpty() && prev != null) tail[0] = tail[0].copy(o = prev, h = maxOf(tail[0].h, prev), l = minOf(tail[0].l, prev))
                lastBars = resample(days + tail, bucket)
                lastBarsMeta = Buckets.localDay(real.first().first) to Buckets.localDay(real.first().first)
                _state.update { it.copy(chartNote = if (missing.isNotEmpty()) "Senza prezzi recenti: " + missing.joinToString { p -> p.symbol } else null) }
            } else {
                val results = market.map { p ->
                    async { p to runCatching { this@TrackerModel.market.bars(p, if (iv.intraday) "1h" else "1d", start, now) } }
                }.awaitAll()
                val ok = results.filter { it.second.getOrNull()?.isNotEmpty() == true }.map { (p, r) -> p to SymbolSeries(p.qty, r.getOrThrow()) }
                val missing = results.filter { it.second.getOrNull().isNullOrEmpty() }.map { it.first }
                ok.forEach { (p, ser) -> ser.bars.lastOrNull()?.let { feed.noteBars(p.symbol, it.t, it.c) } }
                if (iv.intraday) ok.forEach { (p, ser) -> feed.refsFromBars(p.symbol, ser.bars) }
                val constant = staticValue + missing.sumOf { it.qty * feed.priceOf(it) }
                val allFrom = ok.maxOfOrNull { it.second.bars.first().t } ?: start
                if (!iv.intraday) start = maxOf(start, minOf(allFrom, now - RANGE_DAYS.getValue("5Y") * 86_400))
                aggSeries = ok; aggConstant = constant
                var bars = aggregate(ok.map { it.second }, constant, start, bucket)
                if (bars.isEmpty()) {
                    val v = constant + ok.sumOf { (p, ser) -> ser.qty * feed.priceOf(p) }
                    bars = listOf(Bar(bucket(now), v, v, v, v))
                }
                lastBars = bars
                lastBarsMeta = start to (if (iv.intraday) start else allFrom)
                val note = when {
                    !this@TrackerModel.market.hasProxy && market.any { it.kind != "crypto" } -> "Proxy Yahoo non configurato nello snapshot: storico azioni non disponibile"
                    missing.isNotEmpty() -> "Senza storico (valore costante): " + missing.joinToString { it.symbol }
                    else -> null
                }
                _state.update { it.copy(chartNote = note) }
            }
            rebuildPayloadOnly()
            _state.update { it.copy(chartLoading = false) }
            recompute()
        }
    }

    /** Range start of the zoom (UTC seconds) for the current interval and period. */
    private fun rangeFrom(s: TrackerState, snap: Snapshot): Long? {
        val now = Instant.now().epochSecond
        return when (s.range) {
            "LASTC" -> lastContribStart(snap)
            "MAX" -> lastBarsMeta.second
            else -> RANGE_DAYS[s.range]?.let { now - it * 86_400 }
        }
    }

    private fun rebuildPayloadOnly() {
        val s = _state.value
        val snap = s.snapshot ?: return
        val viewKey = when (s.scope) { Scope.ALL -> "all"; Scope.BROKER -> "broker"; Scope.CRYPTO -> "crypto" }
        val from = rangeFrom(s, snap)?.let { Buckets.chartTime(Buckets.start(it, s.interval.sec)) }
        val payload = buildJsonObject {
            put("type", if (s.candles) "candle" else "line")
            put("interval", s.interval.key)
            put("view", viewKey)
            if (from != null) put("from", from)
            put("bars", buildJsonArray {
                for (b in lastBars) add(buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(Buckets.chartTime(b.t))); add(kotlinx.serialization.json.JsonPrimitive(b.o)); add(kotlinx.serialization.json.JsonPrimitive(b.h)); add(kotlinx.serialization.json.JsonPrimitive(b.l)); add(kotlinx.serialization.json.JsonPrimitive(b.c)) })
            })
            put("indicators", indicators)
            // Markers keep their real time: place each on the bar holding it in this interval.
            val d = (drawings as? JsonObject)?.get(viewKey) as? JsonObject
            if (d != null) {
                put("markers", buildJsonArray {
                    for (m in (d["markers"] as? JsonArray).orEmpty()) {
                        val o = m as? JsonObject ?: continue
                        val t = (o["t"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: continue
                        add(buildJsonObject {
                            put("time", Buckets.chartTime(Buckets.start(t, s.interval.sec)))
                            put("text", (o["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "")
                        })
                    }
                })
                put("levels", d["levels"] ?: JsonArray(emptyList()))
            }
            put("contribDay", lastContribStart(snap).let { Buckets.chartTime(it) })
        }
        _state.update { it.copy(chartPayload = AppJson.encodeToString(payload), chartVersion = it.chartVersion + 1) }
    }

    /** Patrimonio (portfolio at live prices + accounts), or null without account data. */
    fun netWorth(liquidityUsd: Double?): Double? = liquidityUsd?.let { l -> _live.value.kpis?.total?.plus(l) }

    @Suppress("unused")
    private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()
}
