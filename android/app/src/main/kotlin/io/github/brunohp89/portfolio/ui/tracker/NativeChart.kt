package io.github.brunohp89.portfolio.ui.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.charts.niceTicks
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The Tracker's chart, drawn natively (it was a WebView with Lightweight Charts, which some phones
 * composed without its canvases). It takes the same payload the model builds: bars in chart time
 * (wall clock shifted to UTC), the view's indicators, markers, levels, deposits, trades and extra
 * lines. Drag sideways to pan, pinch to zoom, tap to read a bar; vertical drags scroll the screen.
 * With a drawing tool on, taps go to the app as the chart page's messages did.
 */

private class Cb(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double)
private class Mk(val id: JsonElement?, val t: Long, val text: String)
private class Lv(val id: JsonElement?, val price: Double, val text: String)
private class Fl(val t: Long, val amount: Double)
private class Tr(val t: Long, val kind: String, val sym: String, val qty: Double, val amount: Double?)
private class Ln(val name: String, val color: Color, val dashed: Boolean, val pts: List<Pair<Long, Double>>)
private class Ind(val type: String, val color: Color?, val n: Int, val k: Double, val f: Int, val s: Int, val g: Int)

private class Payload(
    val candle: Boolean, val scale: Int, val intraday: Boolean, val from: Long?, val keepZoom: Boolean,
    val bars: List<Cb>, val inds: List<Ind>, val markers: List<Mk>, val levels: List<Lv>,
    val flows: List<Fl>, val trades: List<Tr>, val lines: List<Ln>,
)

private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun hex(s: String?): Color? = s?.takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) }?.let { Color(android.graphics.Color.parseColor(it)) }

private fun parse(json: String): Payload? = runCatching {
    val p = kotlinx.serialization.json.Json.parseToJsonElement(json) as JsonObject
    // Strictly increasing times with finite prices; bars sharing a time (clocks going back) merged.
    val raw = (p["bars"] as? JsonArray).orEmpty().mapNotNull { b ->
        val a = b as? JsonArray ?: return@mapNotNull null
        val v = (0..4).map { a.getOrNull(it).num() ?: return@mapNotNull null }
        if (v.any { !it.isFinite() }) null else Cb(v[0].toLong(), v[1], v[2], v[3], v[4])
    }.sortedBy { it.t }
    val bars = ArrayList<Cb>()
    for (b in raw) {
        val last = bars.lastOrNull()
        if (last != null && last.t == b.t) bars[bars.size - 1] = Cb(last.t, last.o, max(last.h, b.h), min(last.l, b.l), b.c) else bars += b
    }
    Payload(
        candle = p["type"].str() != "line",
        scale = p["scale"].num()?.toInt() ?: 0,
        intraday = p["interval"].str().let { it == "1h" || it == "4h" },
        from = p["from"].num()?.toLong(),
        keepZoom = (p["keepZoom"] as? JsonPrimitive)?.booleanOrNull == true,
        bars = bars,
        inds = (p["indicators"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Ind(o["type"].str() ?: return@mapNotNull null, hex(o["color"].str()), o["n"].num()?.toInt() ?: 20, o["k"].num() ?: 2.0,
                o["f"].num()?.toInt() ?: 12, o["s"].num()?.toInt() ?: 26, o["g"].num()?.toInt() ?: 9)
        },
        markers = (p["markers"] as? JsonArray).orEmpty().mapNotNull { e -> val o = e as? JsonObject ?: return@mapNotNull null; Mk(o["id"], o["time"].num()?.toLong() ?: return@mapNotNull null, o["text"].str() ?: "") },
        levels = (p["levels"] as? JsonArray).orEmpty().mapNotNull { e -> val o = e as? JsonObject ?: return@mapNotNull null; Lv(o["id"], o["price"].num() ?: return@mapNotNull null, o["text"].str() ?: "") },
        flows = (p["flows"] as? JsonArray).orEmpty().mapNotNull { e -> val o = e as? JsonObject ?: return@mapNotNull null; Fl(o["time"].num()?.toLong() ?: return@mapNotNull null, o["amount"].num() ?: 0.0) },
        trades = (p["trades"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Tr(o["time"].num()?.toLong() ?: return@mapNotNull null, o["kind"].str() ?: "", o["sym"].str() ?: "", o["qty"].num() ?: 0.0, o["amount"].num())
        },
        lines = (p["lines"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val pts = (o["points"] as? JsonArray).orEmpty().mapNotNull { x -> val a = x as? JsonArray ?: return@mapNotNull null; (a.getOrNull(0).num()?.toLong() ?: return@mapNotNull null) to (a.getOrNull(1).num() ?: return@mapNotNull null) }.sortedBy { it.first }
            Ln(o["name"].str() ?: "", hex(o["color"].str()) ?: Color.Gray, (o["dashed"] as? JsonPrimitive)?.booleanOrNull == true, pts)
        },
    )
}.getOrNull()

// ---------- indicator math (tracker.js: SMA, EMA seeded with SMA, Bollinger with population SD, Wilder's RSI, MACD) ----------

private fun smaOf(v: List<Double?>, n: Int): List<Double?> {
    val out = MutableList<Double?>(v.size) { null }
    var sum = 0.0; var cnt = 0
    for (i in v.indices) {
        val x = v[i]
        if (x == null) { sum = 0.0; cnt = 0; continue }
        sum += x; cnt++
        if (cnt > n) sum -= v[i - n] ?: 0.0
        if (cnt >= n) out[i] = sum / n
    }
    return out
}

private fun emaOf(v: List<Double?>, n: Int): List<Double?> {
    val out = MutableList<Double?>(v.size) { null }
    val a = 2.0 / (n + 1)
    var prev: Double? = null; var seed = 0.0; var cnt = 0
    for (i in v.indices) {
        val x = v[i] ?: continue
        if (prev == null) { seed += x; cnt++; if (cnt == n) { prev = seed / n; out[i] = prev } }
        else { prev = a * x + (1 - a) * prev; out[i] = prev }
    }
    return out
}

private fun bollingerOf(v: List<Double?>, n: Int, k: Double): Triple<List<Double?>, List<Double?>, List<Double?>> {
    val mid = smaOf(v, n)
    val up = MutableList<Double?>(v.size) { null }; val lo = MutableList<Double?>(v.size) { null }
    for (i in (n - 1) until v.size) {
        val m = mid[i] ?: continue
        var s = 0.0
        for (j in i - n + 1..i) { val d = (v[j] ?: m) - m; s += d * d }
        val sd = kotlin.math.sqrt(s / n)
        up[i] = m + k * sd; lo[i] = m - k * sd
    }
    return Triple(up, mid, lo)
}

private fun rsiOf(v: List<Double?>, n: Int): List<Double?> {
    val out = MutableList<Double?>(v.size) { null }
    var gain = 0.0; var loss = 0.0
    for (i in 1 until v.size) {
        val d = (v[i] ?: continue) - (v[i - 1] ?: continue)
        val g = max(d, 0.0); val l = max(-d, 0.0)
        if (i <= n) { gain += g; loss += l; if (i < n) continue; gain /= n; loss /= n }
        else { gain = (gain * (n - 1) + g) / n; loss = (loss * (n - 1) + l) / n }
        out[i] = if (loss == 0.0) (if (gain == 0.0) 50.0 else 100.0) else 100 - 100 / (1 + gain / loss)
    }
    return out
}

private fun macdOf(v: List<Double?>, f: Int, s: Int, g: Int): Triple<List<Double?>, List<Double?>, List<Double?>> {
    val ef = emaOf(v, f); val es = emaOf(v, s)
    val macd = v.indices.map { i -> val a = ef[i]; val b = es[i]; if (a != null && b != null) a - b else null }
    val signal = emaOf(macd, g)
    val hist = v.indices.map { i -> val a = macd[i]; val b = signal[i]; if (a != null && b != null) a - b else null }
    return Triple(macd, signal, hist)
}

// ---------- formatting ----------

private val MONTHS = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")
private fun utc(t: Long) = Instant.ofEpochSecond(t).atZone(ZoneOffset.UTC)
private fun fmtTime(t: Long, intraday: Boolean): String {
    val d = utc(t)
    val day = "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} ${d.year % 100}"
    return if (intraday) "$day %02d:%02d".format(d.hour, d.minute) else day
}
private fun usd(v: Double): String = Fmt.money(v, "USD", if (abs(v) < 100) 2 else 0)
private fun kfmt(v: Double): String = (if (v >= 0) "+" else Fmt.MINUS) + if (abs(v) >= 1000) Fmt.number(abs(v) / 1000, 1) + "k" else Fmt.number(abs(v), 0)
private val TRADE_LABEL = mapOf("buy" to "acquisto", "sell" to "vendita", "reinvest" to "reinvestimento", "out" to "trasferimento in uscita", "sent" to "inviate dal wallet")
private val TRADE_COLOR = Color(0xFFF0B429)
private val MARKER_COLOR = Color(0xFFE3B65E)
private val LEVEL_COLOR = Color(0xFFB39DDB)

/**
 * The chart. [payload] is the model's JSON (new [version] = new data); [lastBar] the live value
 * (chart time); [tool] the drawing tool in use; [onTap] receives the same JSON messages the chart
 * page used to send ({"type":"tap","tool","time","price","hit"}).
 */
@Composable
fun NativeChart(payload: String?, version: Int, lastBar: Bar?, tool: String?, onTap: (String) -> Unit, modifier: Modifier = Modifier) {
    val p = remember(version, payload) { payload?.let(::parse) }
    val scheme = MaterialTheme.colorScheme
    val market = PortfolioThemeExtras.market
    val tm = rememberTextMeasurer()
    val axisStyle = TextStyle(fontSize = 10.sp, color = scheme.onSurfaceVariant)

    // Bars with the live value applied to the last one (or a new bar when a new period started).
    val bars: List<Cb> = remember(p, lastBar) {
        val b = p?.bars ?: emptyList()
        val lb = lastBar
        if (b.isEmpty() || lb == null || !lb.c.isFinite()) b
        else {
            val last = b.last()
            when {
                lb.t < last.t -> b
                // A live bar with its own open (today's daily candle: the value at local midnight) keeps it
                lb.t == last.t -> { val o = if (lb.o != lb.c) lb.o else last.o; b.dropLast(1) + Cb(last.t, o, maxOf(last.h, lb.c, o), minOf(last.l, lb.c, o), lb.c) }
                else -> { val o = if (lb.o != lb.c) lb.o else last.c; b + Cb(lb.t, o, max(o, lb.c), min(o, lb.c), lb.c) }
            }
        }
    }
    val n = bars.size

    // Visible window in bar indices (fractional), kept across live updates, reset on new data unless keepZoom.
    // Saveable, so the zoom survives the chart scrolling out of the list and back. NaN = never set:
    // the first data set then always opens on its period, even when it asks to keep the zoom.
    var viewStart by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var viewEnd by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var startClose by rememberSaveable { mutableStateOf<Double?>(null) }
    /** The period's window: from the range start to the last bar, with a little room on the right. */
    fun resetView() {
        if (p == null || p.bars.isEmpty()) return
        val nb = p.bars.size
        var i = 0
        if (p.from != null) while (i < nb - 1 && p.bars[i].t < p.from) i++
        viewStart = i - 0.5f
        viewEnd = nb - 1 + 3f
        startClose = p.bars[max(0, i - 1)].c
    }
    remember(version) {
        if (p != null && p.bars.isNotEmpty() && !(p.keepZoom && !viewStart.isNaN() && viewEnd > viewStart && viewStart < p.bars.size)) resetView()
        0
    }
    var cross by remember(version) { mutableStateOf<Int?>(null) }
    var crossY by remember(version) { mutableStateOf<Float?>(null) }
    var rulerA by remember(version, tool) { mutableStateOf<Pair<Int, Double>?>(null) }
    var ruler by remember(version, tool) { mutableStateOf<Pair<Pair<Int, Double>, Pair<Int, Double>>?>(null) }

    if (p == null || n == 0) {
        Box(modifier) {
            Canvas(Modifier.matchParentSize()) {
                val lay = tm.measure(AnnotatedString(if (payload == null) "" else "Nessun dato"), TextStyle(fontSize = 13.sp, color = scheme.onSurfaceVariant))
                drawText(lay, topLeft = Offset((size.width - lay.size.width) / 2, (size.height - lay.size.height) / 2))
            }
        }
        return
    }

    // Indicators, computed once per data set
    val closes = remember(bars) { bars.map<Cb, Double?> { it.c } }
    val overlays = remember(p, closes) {
        if (p.scale == 2) emptyList() else p.inds.flatMap { ind ->
            val col = ind.color ?: scheme.primary
            when (ind.type) {
                "sma" -> listOf(Triple(smaOf(closes, ind.n), col, false))
                "ema" -> listOf(Triple(emaOf(closes, ind.n), col, false))
                "bb" -> bollingerOf(closes, ind.n, ind.k).let { (u, m, l) -> listOf(Triple(u, col, false), Triple(m, col, true), Triple(l, col, false)) }
                else -> emptyList()
            }
        }
    }
    val panes = remember(p, closes) {
        p.inds.filter { it.type == "rsi" || it.type == "macd" }.take(2).map { ind ->
            val col = ind.color ?: scheme.primary
            if (ind.type == "rsi") Pane(true, listOf(rsiOf(closes, ind.n) to col), emptyList())
            else macdOf(closes, ind.f, ind.s, ind.g).let { (m, s, h) -> Pane(false, listOf(m to col, s to scheme.onSurfaceVariant), h) }
        }
    }
    val tradesBy = remember(p) { p.trades.groupBy { it.t } }
    val idxOf = remember(bars) { bars.withIndex().associate { it.value.t to it.index } }

    // Layout (px), shared by drawing and touch
    val density = androidx.compose.ui.platform.LocalDensity.current
    var axisW = with(density) { 56.dp.toPx() } // set from the widest label below
    val timeH = with(density) { 20.dp.toPx() }
    val paneH = with(density) { 90.dp.toPx() }
    val legendH = with(density) { 34.dp.toPx() }
    val slop = with(density) { 8.dp.toPx() }

    fun plotW(w: Float) = w - axisW
    fun mainH(h: Float) = h - timeH - panes.size * paneH
    fun barW(w: Float) = plotW(w) / max(1e-3f, viewEnd - viewStart)
    fun xOf(i: Float, w: Float) = (i - viewStart + 0f) * barW(w)
    fun idxAt(x: Float, w: Float) = (viewStart + x / barW(w)).roundToInt().coerceIn(0, n - 1)

    // Price scale of the main pane (values of the visible bars, the non-dashed lines; indicators excluded, as before)
    fun tr(v: Double, base: Double): Double? = when (p.scale) {
        1 -> if (v > 0) ln(v) else null
        2 -> if (base != 0.0) (v / base - 1) * 100 else null
        else -> v
    }
    fun inv(y: Double, base: Double): Double = when (p.scale) { 1 -> exp(y); 2 -> base * (1 + y / 100); else -> y }
    val i0 = max(0, ceil(viewStart).toInt()); val i1 = min(n - 1, floor(viewEnd).toInt())
    val base = bars[i0.coerceAtMost(n - 1)].c
    var lo = Double.POSITIVE_INFINITY; var hi = Double.NEGATIVE_INFINITY
    for (i in i0..max(i0, i1)) {
        val b = bars.getOrNull(i) ?: continue
        val a = tr(if (p.candle) b.l else b.c, base); val z = tr(if (p.candle) b.h else b.c, base)
        if (a != null) lo = min(lo, a); if (z != null) hi = max(hi, z)
    }
    for (l in p.lines) if (!l.dashed) for ((t, v) in l.pts) { val i = idxOf[t] ?: continue; if (i in i0..i1) tr(v, base)?.let { lo = min(lo, it); hi = max(hi, it) } }
    if (!lo.isFinite() || !hi.isFinite()) { lo = 0.0; hi = 1.0 }
    if (hi - lo < 1e-9) { lo -= 1; hi += 1 }
    val span = hi - lo
    val yLo = lo - span * 0.08 / 0.78; val yHi = hi + span * 0.14 / 0.78
    fun yOf(v: Double, h: Float): Float? = tr(v, base)?.let { ((1 - (it - yLo) / (yHi - yLo)) * mainH(h)).toFloat() }
    fun priceAt(y: Float, h: Float): Double = inv(yHi - (y / mainH(h)) * (yHi - yLo), base)

    // Price axis labels, and the axis as wide as the widest of them (as TradingView sizes it)
    val ticks = if (p.scale == 1) niceTicks(exp(yLo), exp(yHi), 5).filter { it > 0 } else niceTicks(yLo, yHi, 5)
    fun tickLabel(t: Double) = if (p.scale == 2) Fmt.number(t, 1) + "%" else usd(t)
    val lastLabel = if (p.scale == 2) Fmt.number(tr(bars.last().c, base) ?: 0.0, 2) + "%" else usd(bars.last().c)
    val labelStyleBold = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    axisW = (ticks.map { tm.measure(AnnotatedString(tickLabel(it)), axisStyle).size.width.toFloat() } +
        tm.measure(AnnotatedString(lastLabel), labelStyleBold).size.width.toFloat() + with(density) { 4.dp.toPx() })
        .max() + with(density) { 8.dp.toPx() }

    fun tapAt(o: Offset, w: Float, h: Float) {
        if (o.x > plotW(w)) return
        val i = idxAt(o.x, w)
        if (tool == null) { cross = if (cross == i) null else i; crossY = o.y; return }
        val price = priceAt(o.y.coerceIn(0f, mainH(h)), h)
        if (tool == "ruler") {
            val a = rulerA
            if (a == null || ruler != null) { ruler = null; rulerA = i to price } else { ruler = a to (i to price); rulerA = null }
            return
        }
        var hit: JsonObject? = null
        if (tool == "erase") {
            p.markers.firstOrNull { m -> val j = idxOf[m.t]; m.id != null && j != null && abs(j - i) <= 1 }?.let { m ->
                hit = buildJsonObject { put("kind", "marker"); put("id", m.id!!); put("text", m.text) }
            } ?: p.levels.firstOrNull { l -> yOf(l.price, h)?.let { abs(it - o.y) <= with(density) { 14.dp.toPx() } } == true }?.let { l ->
                hit = buildJsonObject { put("kind", "level"); put("id", l.id ?: JsonNull); put("text", l.text) }
            }
        }
        onTap(buildJsonObject {
            put("type", "tap"); put("tool", tool); put("time", bars[i].t); put("price", price)
            put("hit", hit ?: JsonNull)
        }.toString())
    }

    val tapLatest = androidx.compose.runtime.rememberUpdatedState<(Offset, Float, Float) -> Unit> { o, w, h -> tapAt(o, w, h) }
    val axisLatest = androidx.compose.runtime.rememberUpdatedState(axisW)
    var lastAxisTap by remember { mutableStateOf(0L) }
    fun onAxes(o: Offset, w: Float, h: Float) = o.x > w - axisLatest.value || o.y > h - timeH
    fun setCross(o: Offset, w: Float, h: Float) {
        cross = ((viewStart + o.x.coerceIn(0f, w - axisLatest.value) / ((w - axisLatest.value) / max(1e-3f, viewEnd - viewStart))).roundToInt()).coerceIn(0, n - 1)
        crossY = o.y.coerceIn(0f, h - timeH)
    }
    Canvas(
        modifier.pointerInput(n, tool, version) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = down.position
                var last = start
                var mode = 0 // 0 undecided, 1 pan, 2 pinch, 3 let the screen scroll, 4 move the crosshair
                val w0 = size.width.toFloat(); val h0 = size.height.toFloat()
                do {
                    // A finger held still for a moment starts the crosshair (as a long press does in TradingView).
                    val ev = (if (mode == 0 && !onAxes(start, w0, h0)) withTimeoutOrNull(350L) { awaitPointerEvent() } else awaitPointerEvent())
                    if (ev == null) { mode = 4; setCross(start, w0, h0); continue }
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.size >= 2) {
                        mode = 2
                        val zoom = ev.calculateZoom(); val pan = ev.calculatePan(); val c = ev.calculateCentroid()
                        val w = size.width.toFloat(); val width = viewEnd - viewStart
                        val anchor = viewStart + (c.x / plotW(w)) * width
                        val nw = (width / zoom).coerceIn(8f, n + 40f)
                        var ns = anchor - (c.x / plotW(w)) * nw - pan.x / (plotW(w) / nw)
                        ns = ns.coerceIn(-nw + 5f, n - 5f)
                        viewStart = ns; viewEnd = ns + nw
                        ev.changes.forEach { it.consume() }
                    } else if (pressed.size == 1 && mode != 2) {
                        val ch = pressed[0]
                        val d = ch.position - start
                        // Sideways: moves the crosshair when it is on, else pans. Up and down: scrolls the screen.
                        if (mode == 0 && (abs(d.x) > slop || abs(d.y) > slop)) mode = if (abs(d.x) > abs(d.y)) (if (cross != null) 4 else 1) else 3
                        if (mode == 4) { setCross(ch.position, w0, h0); ch.consume() }
                        if (mode == 1) {
                            val w = size.width.toFloat()
                            val shift = -(ch.position.x - last.x) / barW(w)
                            val width = viewEnd - viewStart
                            val ns = (viewStart + shift).coerceIn(-width + 5f, n - 5f)
                            viewStart = ns; viewEnd = ns + width
                            ch.consume()
                        }
                        last = ch.position
                    }
                } while (ev == null || ev.changes.any { it.pressed })
                if (mode == 0) {
                    if (onAxes(start, w0, h0)) {
                        // Double tap on an axis: back to the period's window, scale fitted (TradingView's reset)
                        val now = System.currentTimeMillis()
                        if (now - lastAxisTap < 350) { resetView(); cross = null; lastAxisTap = 0L } else lastAxisTap = now
                    } else tapLatest.value(start, w0, h0)
                }
            }
        },
    ) {
        val w = size.width; val h = size.height
        val pw = plotW(w); val mh = mainH(h)
        val grid = scheme.outlineVariant.copy(alpha = 0.5f)
        val bw = barW(w)

        // Grid and price axis
        for (t in ticks) {
            val y = if (p.scale == 1) ((1 - (ln(t) - yLo) / (yHi - yLo)) * mh).toFloat() else ((1 - (t - yLo) / (yHi - yLo)) * mh).toFloat()
            if (y < 0 || y > mh) continue
            drawLine(grid, Offset(0f, y), Offset(pw, y), 1f)
            text(tm, tickLabel(t), Offset(pw + 4.dp.toPx(), y - 7.dp.toPx()), axisStyle)
        }
        drawLine(scheme.outlineVariant, Offset(pw, 0f), Offset(pw, h - timeH), 1f)

        clipRect(0f, 0f, pw, h) {
            // Time axis labels (about 5)
            val step = max(1, ((viewEnd - viewStart) / 5).roundToInt())
            var i = max(0, ceil(viewStart).toInt())
            while (i <= min(n - 1, floor(viewEnd).toInt())) {
                val x = xOf(i.toFloat(), w)
                drawLine(grid, Offset(x, 0f), Offset(x, h - timeH), 1f)
                val d = utc(bars[i].t)
                val lab = if (p.intraday) "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} %02d:%02d".format(d.hour, d.minute) else "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} ${d.year % 100}"
                text(tm, lab, Offset(x - 22.dp.toPx(), h - timeH + 3.dp.toPx()), axisStyle)
                i += step
            }

            // Main series
            clipRect(0f, 0f, pw, mh) {
                val from = max(0, floor(viewStart).toInt() - 1); val to = min(n - 1, ceil(viewEnd).toInt() + 1)
                if (p.candle) {
                    val body = max(1f, bw * 0.7f)
                    for (k in from..to) {
                        val b = bars[k]
                        val col = if (b.c >= b.o) market.up else market.down
                        val x = xOf(k.toFloat(), w)
                        val yh = yOf(b.h, h) ?: continue; val yl = yOf(b.l, h) ?: continue
                        val yo = yOf(b.o, h) ?: continue; val yc = yOf(b.c, h) ?: continue
                        drawLine(col, Offset(x, yh), Offset(x, yl), max(1f, bw * 0.12f))
                        drawRect(col, Offset(x - body / 2, min(yo, yc)), Size(body, max(1f, abs(yc - yo))))
                    }
                } else {
                    val path = Path(); var started = false
                    for (k in from..to) {
                        val y = yOf(bars[k].c, h) ?: continue; val x = xOf(k.toFloat(), w)
                        if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
                    }
                    val area = Path().apply { addPath(path); lineTo(xOf(to.toFloat(), w), mh); lineTo(xOf(from.toFloat(), w), mh); close() }
                    drawPath(area, scheme.primary.copy(alpha = 0.15f))
                    drawPath(path, scheme.primary, style = Stroke(2.dp.toPx()))
                }
                // Overlays: indicators and extra lines
                for ((vals, col, dashed) in overlays) series(vals, from, to, w, h, ::xOf, ::yOf, col, if (dashed) 1.dp.toPx() else 1.6.dp.toPx(), dashed)
                for (l in p.lines) {
                    val path = Path(); var started = false
                    for ((t, v) in l.pts) {
                        val k = idxOf[t] ?: continue
                        val y = yOf(v, h) ?: continue; val x = xOf(k.toFloat(), w)
                        if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
                    }
                    drawPath(path, l.color, style = Stroke(if (l.dashed) 1.dp.toPx() else 2.dp.toPx(), pathEffect = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null))
                }
                // Levels
                for (l in p.levels) {
                    val y = yOf(l.price, h) ?: continue
                    drawLine(LEVEL_COLOR, Offset(0f, y), Offset(pw, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
                    if (l.text.isNotBlank()) text(tm, l.text, Offset(6f, y - 15.dp.toPx()), TextStyle(fontSize = 10.sp, color = LEVEL_COLOR))
                }
                // Markers above, deposits and trades below
                for (m in p.markers) {
                    val k = idxOf[m.t] ?: continue; if (k < from || k > to) continue
                    val x = xOf(k.toFloat(), w); val y = (yOf(bars[k].h, h) ?: continue) - 6.dp.toPx()
                    arrow(x, y, down = true, MARKER_COLOR)
                    if (m.text.isNotBlank()) text(tm, m.text, Offset(x - 20.dp.toPx(), y - 22.dp.toPx()), TextStyle(fontSize = 10.sp, color = MARKER_COLOR))
                }
                val below = HashMap<Int, Float>()
                for (f in p.flows) {
                    val k = idxOf[f.t] ?: continue; if (k < from || k > to) continue
                    val x = xOf(k.toFloat(), w); val y = (yOf(bars[k].l, h) ?: continue) + 6.dp.toPx() + (below[k] ?: 0f)
                    val col = if (f.amount >= 0) market.up else market.down
                    arrow(x, y, down = false, col)
                    text(tm, kfmt(f.amount), Offset(x - 14.dp.toPx(), y + 9.dp.toPx()), TextStyle(fontSize = 10.sp, color = col))
                    below[k] = (below[k] ?: 0f) + 24.dp.toPx()
                }
                for (t in tradesBy.keys) {
                    val k = idxOf[t] ?: continue; if (k < from || k > to) continue
                    val x = xOf(k.toFloat(), w); val y = (yOf(bars[k].l, h) ?: continue) + 10.dp.toPx() + (below[k] ?: 0f)
                    drawCircle(TRADE_COLOR, 3.5.dp.toPx(), Offset(x, y))
                }
                // Ruler
                (ruler ?: rulerA?.let { it to it })?.let { (a, b) ->
                    val xa = xOf(a.first.toFloat(), w); val xb = xOf(b.first.toFloat(), w)
                    val ya = yOf(a.second, h) ?: return@let; val yb = yOf(b.second, h) ?: return@let
                    val col = if (b.second >= a.second) market.up else market.down
                    drawRect(col.copy(alpha = 0.13f), Offset(min(xa, xb), min(ya, yb)), Size(abs(xb - xa).coerceAtLeast(2f), abs(yb - ya).coerceAtLeast(2f)))
                    drawRect(col, Offset(min(xa, xb), min(ya, yb)), Size(abs(xb - xa).coerceAtLeast(2f), abs(yb - ya).coerceAtLeast(2f)), style = Stroke(1.dp.toPx()))
                    if (ruler != null) {
                        val d = b.second - a.second
                        val lab = (if (d >= 0) "+" else Fmt.MINUS) + usd(abs(d)) + " (" + Fmt.pct(if (a.second != 0.0) d / a.second else 0.0, 2) + ") · " + abs(b.first - a.first) + " barre"
                        text(tm, lab, Offset(min(xa, xb), (min(ya, yb) - 16.dp.toPx()).coerceAtLeast(legendH)), TextStyle(fontSize = 11.sp, color = scheme.onSurface, background = scheme.surfaceContainer))
                    }
                }
                // Last value line and label
                val lastC = bars.last().c
                yOf(lastC, h)?.let { y ->
                    val col = if (bars.last().c >= bars.last().o) market.up else market.down
                    drawLine(col.copy(alpha = 0.6f), Offset(0f, y), Offset(pw, y), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
                }
                // Crosshair
                cross?.let { k ->
                    val x = xOf(k.toFloat(), w)
                    drawLine(scheme.onSurfaceVariant, Offset(x, 0f), Offset(x, h - timeH), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                    crossY?.takeIf { it < mh }?.let { cy -> drawLine(scheme.onSurfaceVariant, Offset(0f, cy), Offset(pw, cy), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))) }
                }
            }

            // Indicator panes
            panes.forEachIndexed { pi, pane ->
                val top = mh + pi * paneH
                drawLine(scheme.outlineVariant, Offset(0f, top), Offset(w, top), 1f)
                val from = max(0, floor(viewStart).toInt()); val to = min(n - 1, ceil(viewEnd).toInt())
                val vis = (pane.lines.flatMap { (v, _) -> (from..to).mapNotNull { v.getOrNull(it) } } + (from..to).mapNotNull { pane.hist.getOrNull(it) })
                val pLo = if (pane.rsi) 0.0 else (vis.minOrNull() ?: -1.0).coerceAtMost(0.0)
                val pHi = if (pane.rsi) 100.0 else (vis.maxOrNull() ?: 1.0).coerceAtLeast(0.0)
                val r = (pHi - pLo).takeIf { it > 0 } ?: 1.0
                fun py(v: Double) = (top + 6f + (1 - (v - pLo) / r) * (paneH - 12f)).toFloat()
                clipRect(0f, top, pw, top + paneH) {
                    if (pane.rsi) for (lvl in listOf(70.0, 30.0)) drawLine(grid, Offset(0f, py(lvl)), Offset(pw, py(lvl)), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                    for (k in from..to) {
                        val v = pane.hist.getOrNull(k) ?: continue
                        val x = xOf(k.toFloat(), w); val y0 = py(0.0); val y1 = py(v)
                        drawRect((if (v >= 0) market.up else market.down).copy(alpha = 0.6f), Offset(x - max(1f, bw * 0.35f), min(y0, y1)), Size(max(1f, bw * 0.7f), abs(y1 - y0)))
                    }
                    for ((vals, col) in pane.lines) series(vals, from, to, w, h, ::xOf, { v, _ -> py(v) }, col, 1.6.dp.toPx(), false)
                }
                val lastV = pane.lines.firstOrNull()?.first?.lastOrNull { it != null }
                if (lastV != null) text(tm, if (abs(lastV) >= 100) Fmt.number(lastV, 0) else Fmt.number(lastV, 2), Offset(pw + 6f, py(lastV) - 7.dp.toPx()), axisStyle)
            }
        }
        // Last value label on the price axis
        yOf(bars.last().c, h)?.takeIf { it in 0f..mh }?.let { y ->
            val col = if (bars.last().c >= bars.last().o) market.up else market.down
            val lay = tm.measure(AnnotatedString(lastLabel), labelStyleBold.copy(color = Color.White))
            drawRect(col, Offset(pw + 2f, y - lay.size.height / 2f - 2f), Size(lay.size.width + 4.dp.toPx(), lay.size.height + 4f))
            drawText(lay, topLeft = Offset(pw + 2.dp.toPx(), y - lay.size.height / 2f))
        }

        // Legend: the bar under the crosshair, or the last one
        val k = cross ?: (n - 1)
        val b = bars[k]
        val chg = startClose?.let { if (it != 0.0) bars.last().c / it - 1 else null }
        val legend = buildAnnotatedString {
            withStyle(SpanStyle(color = scheme.onSurface)) {
                append(fmtTime(b.t, p.intraday) + "  ")
                if (p.candle) append("A ${usd(b.o)} M ${usd(b.h)} m ${usd(b.l)} C ")
            }
            withStyle(SpanStyle(color = scheme.onSurface, fontWeight = FontWeight.SemiBold)) { append(usd(b.c)) }
            if (chg != null && cross == null) withStyle(SpanStyle(color = if (chg >= 0) market.up else market.down)) { append("  " + Fmt.pct(chg, 2) + " nel periodo") }
            tradesBy[b.t]?.takeIf { cross != null }?.let { list ->
                withStyle(SpanStyle(color = scheme.onSurfaceVariant)) { append("\nOperazioni: ") }
                list.take(4).forEachIndexed { j, t ->
                    if (j > 0) append(" · ")
                    withStyle(SpanStyle(color = TRADE_COLOR)) { append(TRADE_LABEL[t.kind] ?: t.kind) }
                    append(" ${t.sym}" + (if (t.qty != 0.0) " ${Fmt.qty(t.qty)}" else "") + (t.amount?.let { " (${usd(it)})" } ?: ""))
                }
                if (list.size > 4) append(" e altre ${list.size - 4}")
            }
        }
        val lay = tm.measure(legend, TextStyle(fontSize = 11.sp), constraints = androidx.compose.ui.unit.Constraints(maxWidth = (pw - 12f).toInt().coerceAtLeast(10)))
        drawRect(scheme.surfaceContainer.copy(alpha = 0.85f), Offset(4f, 4f), Size(lay.size.width + 8f, lay.size.height + 4f))
        drawText(lay, topLeft = Offset(8f, 6f))
    }
}

private class Pane(val rsi: Boolean, val lines: List<Pair<List<Double?>, Color>>, val hist: List<Double?>)

private fun DrawScope.text(tm: TextMeasurer, s: String, at: Offset, style: TextStyle) {
    val lay = tm.measure(AnnotatedString(s), style)
    drawText(lay, topLeft = at)
}

private fun DrawScope.arrow(x: Float, y: Float, down: Boolean, color: Color) {
    val s = 5.dp.toPx()
    val path = Path().apply {
        if (down) { moveTo(x - s, y - s); lineTo(x + s, y - s); lineTo(x, y + s * 0.4f) }
        else { moveTo(x - s, y + s); lineTo(x + s, y + s); lineTo(x, y - s * 0.4f) }
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.series(
    vals: List<Double?>, from: Int, to: Int, w: Float, h: Float,
    xOf: (Float, Float) -> Float, yOf: (Double, Float) -> Float?, color: Color, width: Float, dashed: Boolean,
) {
    val path = Path(); var started = false
    for (k in from..to) {
        val v = vals.getOrNull(k)
        if (v == null) { started = false; continue }
        val y = yOf(v, h) ?: continue; val x = xOf(k.toFloat(), w)
        if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null))
}
