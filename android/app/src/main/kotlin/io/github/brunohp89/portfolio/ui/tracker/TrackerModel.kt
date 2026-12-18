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
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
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

data class PositionRow(val p: Position, val price: Double, val value: Double, val dayPct: Double?, val pnl: Double, val weight: Double, val dayUsd: Double? = null, val source: String = "")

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
    /** Symbols of the "Simboli" view. */
    val custom: Set<String> = emptySet(),
    /** Price scale: 0 normal, 1 logarithmic, 2 percentage. */
    val scaleMode: Int = 0,
    val showFlows: Boolean = true,
    val showTrades: Boolean = true,
    /** CDs and cash in the view's value (tracker.js includeStatic; crypto has none). */
    val includeStatic: Boolean = true,
    /** "Valore reale" line over today's positions (positions mode). */
    val showReal: Boolean = true,
    /** "Versamenti" line of the net contributions (Storico reale, Tutto). */
    val showContrib: Boolean = true,
    /** Drawing tool in use: null, "ruler", "marker", "level", "erase". */
    val tool: String? = null,
    val indicators: List<JsonObject> = emptyList(),
    val editNote: String? = null,
)

/** Detail page of one symbol: its own price chart (interval, period, candles or line). */
data class DetailState(
    val symbol: String? = null,
    val interval: Interval = Interval.D1,
    val range: String = "3M",
    val candles: Boolean = true,
    val loading: Boolean = false,
    val note: String? = null,
    val payload: String? = null,
    val version: Int = 0,
    /** Open of the first bar of the period shown, for the period's change. */
    val periodOpen: Double? = null,
    val high52: Double? = null,
    val low52: Double? = null,
    /** All-time high and the day (ISO) or month of it; [athSince] set when it only covers the phone's history (from 2015). */
    val ath: Double? = null,
    val athDate: String? = null,
    val athSince: String? = null,
    /** Company, key metrics, analysts, earnings and news from Finnhub; null until loaded or when off. */
    val info: io.github.brunohp89.portfolio.tracker.SymbolInfo? = null,
    val infoLoading: Boolean = false,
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
    val es: io.github.brunohp89.portfolio.core.Risk.Es? = null,
    val esLoading: Boolean = false,
    val closed: List<io.github.brunohp89.portfolio.core.ClosedLine> = emptyList(),
    /** Realized P&L of the view (tracker.js scopeRealized), null when the snapshot has none. */
    val realized: Double? = null,
    /** Change over the chart's period: (amount, share, label). */
    val period: Triple<Double, Double, String>? = null,
)

class TrackerModel(private val scope: CoroutineScope, private val api: WorkerApi, private val app: PortfolioApplication) {
    private val store = app.store
    private val _state = MutableStateFlow(TrackerState())
    val state: StateFlow<TrackerState> = _state.asStateFlow()
    private val _live = MutableStateFlow(LiveView())
    val live: StateFlow<LiveView> = _live.asStateFlow()

    private val dailyStore = io.github.brunohp89.portfolio.tracker.DailyStore(app.cache)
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


    private val brokerName get() = _state.value.labels.broker ?: "Broker"
    private val brokerKey get() = _state.value.labels.brokerKey ?: "broker"

    private var refreshJob: Job? = null

    /** Labels, indicators, drawings and the snapshot from the Worker, in parallel; one run at a time. */
    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val hasSnap = _state.value.snapshot != null
                val labelsCall = async { runCatching { api.labels() }.getOrNull() }
                val indicatorsCall = async { runCatching { api.indicators() }.getOrNull() }
                val drawingsCall = async { runCatching { api.drawings() }.getOrNull() }
                val snapCall = async { api.snapshot(if (hasSnap) etag else null) }
                val labels = labelsCall.await()
                var labelsChanged = false
                if (labels != null && labels != _state.value.labels) {
                    labelsChanged = true
                    app.cache.put("labels", AppJson.encodeToString(labels))
                    _state.update { it.copy(labels = labels, brokerName = labels.broker ?: "Broker") }
                }
                val indicatorsText = indicatorsCall.await()
                val indicatorsChanged = indicatorsText != null && indicatorsText != app.cache.get("indicators")
                indicatorsText?.let { t ->
                    app.cache.put("indicators", t); AppJson.parseToJsonElement(t).jsonObject["indicators"]?.let { setIndicatorsLocal(it) }
                }
                val drawingsText = drawingsCall.await()
                val drawingsChanged = drawingsText != null && drawingsText != app.cache.get("drawings")
                drawingsText?.let { t -> app.cache.put("drawings", t); drawings = AppJson.parseToJsonElement(t).jsonObject["drawings"] }
                val res = snapCall.await()
                val snap = res?.let { (text, tag) ->
                    SnapshotParser.parse(text).also {
                        app.cache.put("snapshot", text)
                        etag = tag; store.putString("tracker.etag", tag)
                    }
                }
                when {
                    snap != null -> applySnapshot(snap)
                    // Same snapshot (304): the prices and the chart already running stay as they are.
                    labelsChanged -> { recompute(); rebuild() }
                    (drawingsChanged || indicatorsChanged) && lastBars.isNotEmpty() -> rebuildPayloadOnly(keepZoom = true)
                }
                _state.update { it.copy(loading = false) }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    private var marketProxy: String? = null
    private var feedKey: List<Any?>? = null

    /**
     * Shows [snap]. The price feed (and the market data cache) is replaced only when what it follows
     * changed (positions, benchmark, proxy, Finnhub, polling), carrying over the prices it has; the
     * chart and the risk figures are rebuilt only once the screen runs.
     */
    private fun applySnapshot(snap: Snapshot, force: Boolean = false) {
        val prev = _state.value.snapshot
        _state.update { it.copy(snapshot = snap, brokerName = it.labels.broker ?: "Broker") }
        val cfg = store.settings.value
        val proxy = cfg.proxyOverride.ifBlank { null } ?: snap.proxy
        val finnhub = if (cfg.finnhubEnabled) cfg.finnhubKeyOverride.ifBlank { null } ?: snap.finnhub else null
        val key = listOf(snap.positions, snap.benchmark?.weights?.keys?.toList(), proxy, finnhub, cfg.pollSec, cfg.timeZone)
        if (force || key != feedKey) {
            val saved = if (feedKey == null) app.cache.get("tracker.prices") else feed.exportPrices()
            feedKey = key
            if (force || proxy != marketProxy || prev == null) { market = MarketData(proxy, dailyStore); marketProxy = proxy }
            feed.stop()
            feed = PriceFeed(scope, market, cfg.pollSec)
            saved?.let { feed.importPrices(it) }
            if (running) startFeed()
            riskCloses = emptyMap(); riskLoaded = false
            val held = snap.positions.filter { it.isMarket }.map { io.github.brunohp89.portfolio.tracker.MarketData.storeKey(it) }
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { dailyStore.retain(held) }
        }
        recompute()
        if (running) rebuild() else chartStale = true
    }

    /** The chart (and the risk figures after it) wait for the screen: set when they must be built. */
    private var chartStale = false

    // ---------- expected shortfall (daily closes over 420 days) ----------

    private var riskCloses: Map<String, Map<String, Double>> = emptyMap()
    private var riskJob: Job? = null
    private var riskLoaded = false

    private fun loadRisk() {
        val snap = _state.value.snapshot ?: return
        riskLoaded = true
        riskJob?.cancel()
        riskJob = scope.launch {
            _live.update { it.copy(esLoading = true) }
            val now = Instant.now().epochSecond
            val got = snap.positions.filter { it.isMarket }.map { p ->
                async { p.symbol to runCatching { market.bars(p, "1d", now - io.github.brunohp89.portfolio.core.Risk.FETCH_DAYS * 86_400, now) }.getOrNull() }
            }.awaitAll()
            riskCloses = got.mapNotNull { (sym, bars) ->
                bars?.takeIf { it.isNotEmpty() }?.let { b -> sym to b.filter { it.c > 0 && it.c.isFinite() }.associate { io.github.brunohp89.portfolio.core.Risk.utcDate(it.t) to it.c } }
            }.toMap()
            _live.update { it.copy(esLoading = false) }
            recompute()
        }
    }

    private fun startFeed() {
        val snap = _state.value.snapshot ?: return
        val cfg = store.settings.value
        val finnhub = if (cfg.finnhubEnabled) cfg.finnhubKeyOverride.ifBlank { null } ?: snap.finnhub else null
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

    /**
     * The screen shows: live prices first (quotes, WebSockets, day references), then the chart's
     * history, then the Worker. They share the proxy's few connections, so the order is what decides
     * how soon the values are current.
     */
    fun resume() {
        if (!running) {
            running = true
            startFeed()
            if (chartStale || lastBars.isEmpty()) { chartStale = false; rebuild() }
        }
        refresh()
    }

    fun pause() {
        if (running) app.cache.put("tracker.prices", feed.exportPrices())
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

    fun setScope(s: Scope) { store.putString("tracker.scope", s.name); _state.update { it.copy(scope = s, tool = null) }; rebuild() }

    fun setCustom(symbols: Set<String>) {
        store.putString("tracker.custom", symbols.sorted().joinToString(","))
        _state.update { it.copy(custom = symbols, scope = Scope.CUSTOM, tool = null) }
        store.putString("tracker.scope", Scope.CUSTOM.name)
        rebuild()
    }

    fun setScale(mode: Int) { store.putString("tracker.scale", mode.toString()); _state.update { it.copy(scaleMode = mode) }; rebuildPayloadOnly(keepZoom = true) }

    fun setIncludeStatic(on: Boolean) { store.putString("tracker.static", on.toString()); _state.update { it.copy(includeStatic = on) }; recompute(); rebuild() }
    fun setShowReal(on: Boolean) { store.putString("tracker.realLine", on.toString()); _state.update { it.copy(showReal = on) }; rebuildPayloadOnly(keepZoom = true) }
    fun setShowContrib(on: Boolean) { store.putString("tracker.contribLine", on.toString()); _state.update { it.copy(showContrib = on) }; rebuildPayloadOnly(keepZoom = true) }

    fun setShowTrades(on: Boolean) { store.putString("tracker.trades", on.toString()); _state.update { it.copy(showTrades = on) }; rebuildPayloadOnly(keepZoom = true) }
    fun setShowFlows(on: Boolean) { store.putString("tracker.flows", on.toString()); _state.update { it.copy(showFlows = on) }; rebuildPayloadOnly(keepZoom = true) }

    fun setTool(tool: String?) { _state.update { it.copy(tool = if (it.tool == tool) null else tool) } }

    fun clearEditNote() { _state.update { it.copy(editNote = null) } }

    // ---------- indicators (shared with the PWA) ----------

    private fun setIndicatorsLocal(e: JsonElement) {
        indicators = e
        _state.update { it.copy(indicators = (e as? JsonArray)?.mapNotNull { x -> x as? JsonObject }.orEmpty()) }
    }

    private fun saveIndicators(list: List<JsonObject>) {
        val before = indicators
        setIndicatorsLocal(JsonArray(list))
        rebuildPayloadOnly(keepZoom = true)
        scope.launch {
            try {
                val t = api.saveIndicators(JsonArray(list))
                app.cache.put("indicators", t)
                AppJson.parseToJsonElement(t).jsonObject["indicators"]?.let { setIndicatorsLocal(it) }
            } catch (e: Exception) {
                setIndicatorsLocal(before)
                rebuildPayloadOnly(keepZoom = true)
                _state.update { it.copy(editNote = "Indicatori non salvati: " + e.userMessage()) }
            }
        }
    }

    /** Adds an indicator: type sma|ema|bb|rsi|macd with its parameters (the Worker checks the ranges). */
    fun addIndicator(type: String, params: Map<String, Double>) {
        val colors = listOf("#f0b429", "#e040fb", "#00bcd4", "#ff7043", "#8bc34a", "#90a4ae", "#ffd54f", "#4dd0e1")
        val list = _state.value.indicators
        if (list.size >= 8) { _state.update { it.copy(editNote = "Al massimo 8 indicatori") }; return }
        val used = list.mapNotNull { (it["color"] as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
        val item = buildJsonObject {
            put("id", System.currentTimeMillis())
            put("type", type)
            put("color", colors.firstOrNull { it !in used } ?: colors[list.size % colors.size])
            for ((k, v) in params) put(k, v)
        }
        saveIndicators(list + item)
    }

    fun removeIndicator(id: String) = saveIndicators(_state.value.indicators.filter { (it["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content != id })

    // ---------- drawings (shared with the PWA) ----------

    private fun viewKey(s: TrackerState = _state.value): String = when (s.scope) {
        Scope.ALL -> "all"; Scope.BROKER -> "broker"; Scope.CRYPTO -> "crypto"; Scope.CUSTOM -> "custom:" + s.custom.sorted().joinToString(",")
    }

    private fun drawingOp(op: JsonObject) {
        scope.launch {
            try {
                val t = api.drawingOp(op)
                app.cache.put("drawings", t)
                drawings = AppJson.parseToJsonElement(t).jsonObject["drawings"]
                rebuildPayloadOnly(keepZoom = true)
            } catch (e: Exception) {
                _state.update { it.copy(editNote = "Disegno non salvato: " + e.userMessage()) }
            }
        }
    }

    /** Real (UTC) start time of the bar drawn at chart time [chartTime], or null. */
    private fun barTimeAt(chartTime: Long): Long? = lastBars.firstOrNull { Buckets.chartTime(it.t) == chartTime }?.t

    fun addMarker(chartTime: Long, text: String) {
        val t = barTimeAt(chartTime) ?: return
        drawingOp(buildJsonObject {
            put("op", "add"); put("view", viewKey()); put("kind", "marker")
            put("item", buildJsonObject { put("id", System.currentTimeMillis()); put("t", t); put("day", !_state.value.interval.intraday); put("text", text.take(40)) })
        })
    }

    fun addLevel(price: Double, text: String) = drawingOp(buildJsonObject {
        put("op", "add"); put("view", viewKey()); put("kind", "level")
        put("item", buildJsonObject { put("id", System.currentTimeMillis()); put("price", Math.round(price * 100) / 100.0); put("text", text.take(30)) })
    })

    fun removeDrawing(kind: String, id: Long) = drawingOp(buildJsonObject { put("op", "remove"); put("view", viewKey()); put("kind", kind); put("id", id) })

    fun clearDrawings() = drawingOp(buildJsonObject { put("op", "clear"); put("view", viewKey()) })

    fun setInterval(iv: Interval) {
        val range = if (_state.value.range in iv.allRanges) _state.value.range else iv.defaultRange
        _state.update { it.copy(interval = iv, range = range) }
        rebuild()
    }

    fun setRange(r: String) { _state.update { it.copy(range = r, chartVersion = it.chartVersion + 1) }; rebuildPayloadOnly() }

    fun setCandles(on: Boolean) { _state.update { it.copy(candles = on) }; rebuildPayloadOnly() }

    private var pricesConfig: List<Any> = store.settings.value.let { listOf(it.timeZone, it.proxyOverride, it.finnhubKeyOverride, it.pollSec, it.finnhubEnabled) }

    /** Settings that change prices or times (zone, proxy, Finnhub, polling): restarts the feed and redraws. */
    fun pricesSettingsChanged() {
        val cfg = store.settings.value
        val now = listOf(cfg.timeZone, cfg.proxyOverride, cfg.finnhubKeyOverride, cfg.pollSec, cfg.finnhubEnabled)
        if (now == pricesConfig) return
        pricesConfig = now
        _state.value.snapshot?.let { applySnapshot(it, force = true) }
    }

    /** Finnhub key for company logos: the one in Settings, else the snapshot's. */
    fun finnhubKey(): String? = store.settings.value.finnhubKeyOverride.ifBlank { null } ?: _state.value.snapshot?.finnhub

    /** The snapshot as JSON (the PWA's "Esporta snapshot JSON"), or null when none is loaded. */
    fun snapshotJson(): String? = app.cache.get("snapshot")

    fun setReal(on: Boolean) { store.putString("tracker.real", on.toString()); _state.update { it.copy(realValue = on) }; rebuild() }

    // ---------- live KPIs ----------

    private fun metrics(s: TrackerState = _state.value): Metrics? {
        val snap = s.snapshot ?: return null
        return Metrics(snap, s.scope, brokerName, brokerKey, object : PriceSource {
            override fun price(p: Position) = feed.priceOf(p)
            override fun dayRef(p: Position) = feed.dayRefOf(p)
        }, includeStatic = s.includeStatic, custom = s.custom)
    }

    private fun recompute() {
        val m = metrics() ?: return
        val k = m.kpis()
        val twr = m.twr()
        val s = _state.value
        val staticIn = s.includeStatic && s.scope != Scope.CRYPTO
        // Rows of the view (CDs and cash only when they count), weights on the view's value (tracker.js renderTable).
        val rows = m.positions.filter { it.isMarket || staticIn }.map { p ->
            val px = if (p.isMarket) feed.priceOf(p) else 0.0
            val value = if (p.isMarket) p.qty * px else p.value
            val ref = if (p.isMarket) feed.dayRefOf(p) ?: p.prev else null
            PositionRow(p, px, value, if (ref != null && ref != 0.0) px / ref - 1 else null, value - p.cost, if (k.value != 0.0) value / k.value else 0.0,
                if (ref != null && ref != 0.0) p.qty * (px - ref) else null, feed.sourceOf(p))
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
            es = esOf(m),
            esLoading = _live.value.esLoading,
            closed = m.closedLines().sortedByDescending { kotlin.math.abs(it.pnl) },
            realized = m.realized(),
            period = periodChange(),
        )
    }

    /** Change over the period shown (tracker.js updatePeriodKpi): first bar's open to the live value. */
    private fun periodChange(): Triple<Double, Double, String>? {
        val s = _state.value
        val snap = s.snapshot ?: return null
        if (lastBars.isEmpty()) return null
        val from = rangeFrom(s, snap)?.let { Buckets.start(it, s.interval.sec) }
        val i = from?.let { barIndexAtOrAfter(it).takeIf { j -> j >= 0 } } ?: 0
        val a = lastBars[i].o
        val z = _live.value.lastBar?.c ?: lastBars.last().c
        // (4 days of slack: the first bar can come after a weekend or a holiday)
        val cut = if (from != null && lastBars[0].t - from > 4 * 86_400) " (dati dal " + java.time.Instant.ofEpochSecond(lastBars[0].t).atZone(io.github.brunohp89.portfolio.core.AppZone.zone).toLocalDate().let { "${it.dayOfMonth}/${it.monthValue}/${it.year}" } + ")" else ""
        return Triple(z - a, if (a != 0.0) z / a - 1 else 0.0, (RANGE_LABEL[s.range] ?: s.range) + cut)
    }

    private fun esOf(m: Metrics): io.github.brunohp89.portfolio.core.Risk.Es? {
        if (riskCloses.isEmpty()) return null
        val all = m.positions.filter { it.isMarket }
        val held = all.filter { riskCloses.containsKey(it.symbol) && it.qty != 0.0 }
        return io.github.brunohp89.portfolio.core.Risk.es(
            held.map { it to riskCloses.getValue(it.symbol) },
            { p -> p.qty * ((feed.dayRefOf(p) ?: p.prev)?.takeIf { it != 0.0 } ?: feed.priceOf(p)) },
            all.filter { !riskCloses.containsKey(it.symbol) }.map { it.symbol },
            Instant.now().epochSecond,
        )
    }

    /** Current value of the view as the chart's last bar (tracker.js applyLiveToChart). */
    private fun liveLastBar(m: Metrics): Bar? {
        val s = _state.value
        if (aggSeries.isEmpty() && aggConstant == 0.0) return null
        val value = aggConstant + aggSeries.sumOf { (p, ser) -> ser.qty * feed.priceOf(p) }
        val now = Instant.now().epochSecond
        val k = Buckets.start(now, s.interval.sec)
        // Today's daily candle opens at the value of local midnight, the same reference as the day's
        // change: crypto daily bars start at midnight UTC (19:00 or 20:00 in New York the evening
        // before), so the candle and the day's change could disagree in sign.
        val open = if (s.interval.sec == 86_400L) value - m.kpis().day else value
        return Bar(Buckets.chartTime(k), open, max(open, value), min(open, value), value)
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
            val staticValue = m.positions.filter { !it.isMarket && s.scope != Scope.CRYPTO && s.includeStatic }.sumOf { it.value }
            val start = if (iv.intraday) maxOf(now - INTRADAY_MAX_DAYS * 86_400, minOf(now - INTRADAY_DAYS * 86_400, lastContribStart(snapshot) - 86_400)) else MAX_START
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
                val from = start
                // Daily and weekly candles: draw at once from the history kept on the phone, then again
                // once the last days are downloaded (the live price makes today's candle meanwhile).
                var drewCached = false
                if (!iv.intraday) {
                    val cached = market.map { p -> p to this@TrackerModel.market.storedDaily(p) }
                    if (market.isNotEmpty() && cached.all { !it.second.isNullOrEmpty() }) {
                        drawSeries(cached.map { (p, b) -> p to SymbolSeries(p.qty, b!!.filter { it.t >= from }) }.filter { it.second.bars.isNotEmpty() }, emptyList(), from, now, iv, staticValue, bucket, market)
                        rebuildPayloadOnly()
                        _state.update { it.copy(chartLoading = false) }
                        recompute()
                        drewCached = true
                    }
                }
                val results = market.map { p ->
                    async { p to runCatching { this@TrackerModel.market.bars(p, if (iv.intraday) "1h" else "1d", from, now) } }
                }.awaitAll()
                val ok = results.filter { it.second.getOrNull()?.isNotEmpty() == true }.map { (p, r) -> p to SymbolSeries(p.qty, r.getOrThrow()) }
                val missing = results.filter { it.second.getOrNull().isNullOrEmpty() }.map { it.first }
                drawSeries(ok, missing, from, now, iv, staticValue, bucket, market)
                rebuildPayloadOnly(keepZoom = drewCached)
                _state.update { it.copy(chartLoading = false) }
                recompute()
                if (!riskLoaded) loadRisk()
                return@launch
            }
            rebuildPayloadOnly()
            _state.update { it.copy(chartLoading = false) }
            recompute()
            // Expected shortfall needs another year of daily closes per symbol: after the chart, not before it.
            if (!riskLoaded) loadRisk()
        }
    }

    /** Chart bars of the view from the series of its symbols (constant value for those without one). */
    private fun drawSeries(
        ok: List<Pair<Position, SymbolSeries>>, missing: List<Position>, from: Long, now: Long, iv: Interval,
        staticValue: Double, bucket: (Long) -> Long, market: List<Position>,
    ) {
        var start = from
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
            !this.market.hasProxy && market.any { it.kind != "crypto" } -> "Proxy Yahoo non configurato nello snapshot: storico azioni non disponibile"
            missing.isNotEmpty() -> "Senza storico (valore costante): " + missing.joinToString { it.symbol }
            else -> null
        }
        _state.update { it.copy(chartNote = note) }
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

    /** Index of the first bar at or after [t] (UTC s), or -1. */
    private fun barIndexAtOrAfter(t: Long): Int {
        var lo = 0; var hi = lastBars.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (lastBars[mid].t < t) lo = mid + 1 else hi = mid }
        return if (lo < lastBars.size) lo else -1
    }

    private fun lineJson(name: String, color: String, dashed: Boolean, pts: Map<Long, Double>) = buildJsonObject {
        put("name", name); put("color", color); put("dashed", dashed)
        put("points", buildJsonArray { for ((t, v) in pts) add(buildJsonArray { add(t); add(v) }) })
    }

    /** Bar holding an event of the day [iso], or -1 when it falls before the history or after now (tracker.js computeFlowBars). */
    private fun barOfDay(iso: String, sec: Long): Int {
        val ts = runCatching { Buckets.localDay(iso) }.getOrNull() ?: return -1
        val key = Buckets.start(ts, sec)
        if (lastBars.isEmpty() || key < lastBars[0].t || ts > System.currentTimeMillis() / 1000) return -1
        return barIndexAtOrAfter(key)
    }

    private fun rebuildPayloadOnly(keepZoom: Boolean = false) {
        val s = _state.value
        val snap = s.snapshot ?: return
        val viewKey = viewKey(s)
        val from = rangeFrom(s, snap)?.let { Buckets.chartTime(Buckets.start(it, s.interval.sec)) }
        val payload = buildJsonObject {
            put("type", if (s.candles) "candle" else "line")
            put("scale", s.scaleMode)
            put("keepZoom", keepZoom)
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
                        // A marker made on a daily or weekly bar goes on the first bar of that day here.
                        val i = barIndexAtOrAfter(Buckets.start(t, s.interval.sec)).takeIf { it >= 0 } ?: continue
                        add(buildJsonObject {
                            put("id", o["id"] ?: kotlinx.serialization.json.JsonNull)
                            put("time", Buckets.chartTime(lastBars[i].t))
                            put("text", (o["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "")
                        })
                    }
                })
                put("levels", d["levels"] ?: JsonArray(emptyList()))
            }
            put("contribDay", lastContribStart(snap).let { Buckets.chartTime(it) })
            // Deposits and withdrawals of the view, on the bar of their day.
            if (s.showFlows) {
                val flows = metrics(s)?.scopeFlows().orEmpty()
                put("flows", buildJsonArray {
                    for (f in flows) {
                        val i = barOfDay(f.date, s.interval.sec).takeIf { it >= 0 } ?: continue
                        add(buildJsonObject { put("time", Buckets.chartTime(lastBars[i].t)); put("amount", f.amount) })
                    }
                })
            }
            // Lines over the chart: the real value of the view over today's positions, or the net
            // contributions over the real history (tracker.js renderRealLine and renderRealOverlay).
            val m = metrics(s)
            put("lines", buildJsonArray {
                val daily = !s.interval.intraday
                if (s.showReal && !s.realValue && daily && s.scope != Scope.CUSTOM) m?.realHistory()?.let { real ->
                    val pts = sortedMapOf<Long, Double>()
                    for ((d, v) in real) {
                        val key = Buckets.start(runCatching { Buckets.localDay(d) }.getOrNull() ?: continue, s.interval.sec)
                        val j = barIndexAtOrAfter(key)
                        if (j >= 0 && lastBars[j].t == key) pts[Buckets.chartTime(lastBars[j].t)] = v // weekly bars: the last day wins
                    }
                    pts[Buckets.chartTime(lastBars.last().t)] = lastBars.last().c // today the positions are the real portfolio
                    add(lineJson("Valore reale", "#d1d4dc", false, pts))
                }
                if (s.showContrib && s.realValue && daily && s.scope == Scope.ALL) snap.history?.let { h ->
                    val contrib = h["contrib"] ?: return@let
                    val pts = sortedMapOf<Long, Double>()
                    val first = lastBars.firstOrNull()?.t ?: return@let
                    for (i in h.dates.indices) {
                        val v = contrib.getOrNull(i)?.takeIf { it.isFinite() } ?: continue
                        val t = runCatching { Buckets.localDay(h.dates[i]) }.getOrNull() ?: continue
                        val key = Buckets.start(t, s.interval.sec)
                        if (key < first) continue
                        pts[Buckets.chartTime(key)] = v
                    }
                    if (pts.isNotEmpty()) pts[Buckets.chartTime(lastBars.last().t)] = pts.getValue(pts.lastKey())
                    add(lineJson("versamenti", "#8a93a6", true, pts))
                }
            })
            // Trades of the view, on the bar of their day; the chart lists them in the legend.
            if (s.showTrades) {
                put("trades", buildJsonArray {
                    for (t in metrics(s)?.scopeTrades().orEmpty()) {
                        val i = barOfDay(t.date, s.interval.sec).takeIf { it >= 0 } ?: continue
                        add(buildJsonObject {
                            put("time", Buckets.chartTime(lastBars[i].t))
                            put("kind", t.kind); put("sym", t.symbol); put("qty", t.qty)
                            t.amount?.let { put("amount", it) }
                        })
                    }
                })
            }
        }
        _state.update { it.copy(chartPayload = AppJson.encodeToString(payload), chartVersion = it.chartVersion + 1) }
    }

    /**
     * Interest accrued on the view's CDs and not yet paid, as the brief counts it: a CD is quoted at
     * par (price 100, quantity = face amount), so its value over the face is the accrued interest.
     * The broker's own app shows the CDs at face, so its total is the view's value minus this.
     * As of the snapshot's date; null when the view holds no CD with accrued interest.
     */
    fun cdAccrued(s: TrackerState = _state.value): Double? {
        if (!s.includeStatic || s.scope == Scope.CRYPTO) return null
        val sum = metrics(s)?.positions.orEmpty()
            .filter { !it.isMarket && kotlin.math.abs(it.price - 100.0) < 1e-9 && it.qty > 0 && it.value > it.qty }
            .sumOf { it.value - it.qty }
        return sum.takeIf { it >= 0.005 }
    }

    // ---------- one symbol: price chart of the detail page ----------

    private val _detail = MutableStateFlow(DetailState())
    val detail: StateFlow<DetailState> = _detail.asStateFlow()
    private var detailBars: List<Bar> = emptyList()
    private var detailJob: Job? = null

    private fun detailPosition(symbol: String?): Position? = _state.value.snapshot?.positions?.firstOrNull { it.symbol == symbol && it.isMarket }

    fun openDetail(symbol: String) {
        if (_detail.value.symbol == symbol) return
        detailBars = emptyList()
        _detail.value = DetailState(symbol = symbol)
        loadDetail()
        loadInfo()
    }

    private var finnhubClient: io.github.brunohp89.portfolio.tracker.Finnhub? = null
    private var infoJob: Job? = null

    /** Finnhub's page data for stocks (ETFs and funds get none) and crypto news; nothing with Finnhub off. */
    private fun loadInfo() {
        val p = detailPosition(_detail.value.symbol) ?: return
        if (p.kind != "equity" && p.kind != "crypto") return
        val key = finnhubKey()?.takeIf { store.settings.value.finnhubEnabled && it.isNotBlank() && !it.equals("off", true) }
        if (key == null) {
            _detail.update { it.copy(info = io.github.brunohp89.portfolio.tracker.SymbolInfo(error = "Finnhub è disattivato nelle Impostazioni o manca la chiave")) }
            return
        }
        val client = finnhubClient?.takeIf { finnhubClientKey == key } ?: io.github.brunohp89.portfolio.tracker.Finnhub(key).also { finnhubClient = it; finnhubClientKey = key }
        infoJob?.cancel()
        infoJob = scope.launch {
            _detail.update { it.copy(infoLoading = true) }
            val info = try {
                client.info(p.symbol, p.kind == "crypto")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                io.github.brunohp89.portfolio.tracker.SymbolInfo(error = e.userMessage())
            }
            _detail.update { if (it.symbol == p.symbol) it.copy(info = info, infoLoading = false) else it }
        }
    }
    private var finnhubClientKey: String? = null

    /** Asks Finnhub again for the page's company data and news. */
    fun retryInfo() = loadInfo()

    fun closeDetail() { detailJob?.cancel(); infoJob?.cancel(); detailBars = emptyList(); _detail.value = DetailState() }

    fun setDetailInterval(iv: Interval) {
        _detail.update { it.copy(interval = iv, range = if (it.range in iv.ranges) it.range else iv.defaultRange) }
        loadDetail()
    }

    fun setDetailRange(r: String) { _detail.update { it.copy(range = r) }; detailPayload() }

    fun setDetailCandles(on: Boolean) { _detail.update { it.copy(candles = on) }; detailPayload() }

    private fun loadDetail() {
        val p = detailPosition(_detail.value.symbol) ?: return
        detailJob?.cancel()
        detailJob = scope.launch {
            _detail.update { it.copy(loading = true, note = null) }
            val iv = _detail.value.interval
            val now = Instant.now().epochSecond
            try {
                // Daily history comes from the phone's copy (see MarketData.dailyHistory); hourly from Yahoo.
                val raw = if (iv.intraday) market.bars(p, "1h", now - INTRADAY_DAYS * 86_400, now) else market.bars(p, "1d", MAX_START, now)
                detailBars = resample(raw, { t -> Buckets.start(t, iv.sec) })
                raw.lastOrNull()?.let { feed.noteBars(p.symbol, it.t, it.c) }
                val year = detailBars.filter { it.t >= now - 365 * 86_400 }
                _detail.update {
                    it.copy(
                        high52 = year.maxOfOrNull { b -> b.h }, low52 = year.minOfOrNull { b -> b.l },
                        note = if (raw.isEmpty()) "Storico non disponibile" else null,
                    )
                }
                detailPayload()
                // All-time high: Yahoo's monthly bars over the whole history; without them, the daily
                // history on the phone (from 2015), said so. Never below the highs already seen.
                val fromYahoo = market.allTimeHigh(p)
                val daily = if (iv.intraday) null else raw.maxByOrNull { it.h }?.let { it.h to it.t }
                val best = listOfNotNull(fromYahoo, daily).maxByOrNull { it.first }
                if (best != null) {
                    val day = java.time.Instant.ofEpochSecond(best.second).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val monthly = fromYahoo != null && best === fromYahoo
                    _detail.update {
                        it.copy(
                            ath = best.first,
                            athDate = if (monthly) day.toString().take(7) else day.toString(),
                            athSince = if (fromYahoo == null) raw.firstOrNull()?.let { b -> java.time.Instant.ofEpochSecond(b.t).atZone(java.time.ZoneOffset.UTC).year.toString() } else null,
                        )
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _detail.update { it.copy(note = "Storico non disponibile: " + e.userMessage()) }
            } finally {
                _detail.update { it.copy(loading = false) }
            }
        }
    }

    private fun detailPayload() {
        val d = _detail.value
        val p = detailPosition(d.symbol) ?: return
        val bars = detailBars
        if (bars.isEmpty()) { _detail.update { it.copy(payload = null, version = it.version + 1, periodOpen = null) }; return }
        val sec = d.interval.sec
        val now = Instant.now().epochSecond
        val fromT = RANGE_DAYS[d.range]?.let { Buckets.start(now - it * 86_400, sec) }
        fun indexAtOrAfter(t: Long): Int { val i = bars.indexOfFirst { it.t >= t }; return i }
        val first = fromT?.let { indexAtOrAfter(it).takeIf { i -> i >= 0 } } ?: 0
        val payload = buildJsonObject {
            put("type", if (d.candles) "candle" else "line")
            put("scale", 0)
            put("keepZoom", false)
            put("interval", d.interval.key)
            put("view", "sym:" + p.symbol)
            if (fromT != null) put("from", Buckets.chartTime(fromT))
            put("bars", buildJsonArray {
                for (b in bars) add(buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(Buckets.chartTime(b.t))); add(kotlinx.serialization.json.JsonPrimitive(b.o)); add(kotlinx.serialization.json.JsonPrimitive(b.h)); add(kotlinx.serialization.json.JsonPrimitive(b.l)); add(kotlinx.serialization.json.JsonPrimitive(b.c)) })
            })
            put("indicators", indicators)
            // The symbol's trades, on the bar of their day.
            put("trades", buildJsonArray {
                for (t in _state.value.snapshot?.movesOf(p.symbol).orEmpty()) {
                    val day = runCatching { Buckets.localDay(t.date) }.getOrNull() ?: continue
                    val i = indexAtOrAfter(Buckets.start(day, sec)).takeIf { it >= 0 } ?: continue
                    add(buildJsonObject {
                        put("time", Buckets.chartTime(bars[i].t))
                        put("kind", t.kind); put("sym", t.symbol); put("qty", t.qty)
                        t.amount?.let { put("amount", it) }
                    })
                }
            })
            // Average cost of the position: above it the position is in profit.
            if (p.qty > 0 && p.cost > 0) {
                put("lines", buildJsonArray {
                    add(lineJson("prezzo medio", "#f0b429", true, sortedMapOf(Buckets.chartTime(bars.first().t) to p.cost / p.qty, Buckets.chartTime(bars.last().t) to p.cost / p.qty)))
                })
            }
        }
        _detail.update { it.copy(payload = AppJson.encodeToString(payload), version = it.version + 1, periodOpen = bars[first].o) }
    }

    /** Patrimonio (portfolio at live prices + accounts), or null without account data. */
    fun netWorth(liquidityUsd: Double?): Double? = liquidityUsd?.let { l -> _live.value.kpis?.total?.plus(l) }

    @Suppress("unused")
    private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()

    // Last in the class on purpose: Kotlin runs property initializers and init blocks in text order,
    // and this one already reads state declared above (risk closes, bars, feed key).
    init {
        _state.update {
            it.copy(
                scope = runCatching { Scope.valueOf(store.getString("tracker.scope") ?: "ALL") }.getOrDefault(Scope.ALL),
                // The chart always opens on daily candles over the last 3 months; other choices last for the session.
                interval = Interval.D1,
                range = Interval.D1.defaultRange,
                candles = true,
                realValue = store.getString("tracker.real") == "true",
                custom = store.getString("tracker.custom")?.split(',')?.filter { s -> s.isNotBlank() }?.toSet().orEmpty(),
                scaleMode = store.getString("tracker.scale")?.toIntOrNull() ?: 0,
                showFlows = store.getString("tracker.flows") != "false",
                showTrades = store.getString("tracker.trades") != "false",
                includeStatic = store.getString("tracker.static") != "false",
                showReal = store.getString("tracker.realLine") != "false",
                showContrib = store.getString("tracker.contribLine") != "false",
            )
        }
        app.cache.get("labels")?.let { t -> runCatching { AppJson.decodeFromString<Labels>(t) }.getOrNull()?.let { l -> _state.update { it.copy(labels = l) } } }
        app.cache.get("indicators")?.let { t -> runCatching { AppJson.parseToJsonElement(t).jsonObject["indicators"] }.getOrNull()?.let { setIndicatorsLocal(it) } }
        app.cache.get("drawings")?.let { t -> runCatching { AppJson.parseToJsonElement(t).jsonObject["drawings"] }.getOrNull()?.let { drawings = it } }
        // The cached snapshot and the last prices seen give the KPIs at once; nothing is fetched here:
        // resume() (always called when the screen shows) starts the prices, then the chart, then the Worker.
        app.cache.get("snapshot")?.let { t -> runCatching { SnapshotParser.parse(t) }.getOrNull()?.let { applySnapshot(it) } }
    }
}
