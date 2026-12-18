package io.github.brunohp89.portfolio.ui.tracker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.core.Buckets
import io.github.brunohp89.portfolio.ui.ChangePill
import io.github.brunohp89.portfolio.ui.ChipRow
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.SurfaceCard
import io.github.brunohp89.portfolio.ui.signColor
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

private val TRADE_LABEL = mapOf("buy" to "Acquisto", "sell" to "Vendita", "reinvest" to "Reinvestimento", "out" to "Uscita", "sent" to "Invio")

/**
 * One position: its price chart (interval, period, candles or line, the shared indicators, the
 * trades and the average cost) and the position's figures: value, cost, open and closed P&L,
 * income, weight, 52-week range, trades.
 */
@Composable
fun SymbolDetail(model: TrackerModel, symbol: String, finnhubKey: String?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    LaunchedEffect(symbol) { model.openDetail(symbol) }
    val d by model.detail.collectAsState()
    val st by model.state.collectAsState()
    val live by model.live.collectAsState()
    val snap = st.snapshot
    val row = live.rows.firstOrNull { it.p.symbol == symbol }
    val p = row?.p ?: snap?.positions?.firstOrNull { it.symbol == symbol }
    if (snap == null || p == null) { LaunchedEffect(Unit) { onBack() }; return }
    val price = row?.price ?: p.price
    val value = p.qty * price
    val lastBar = remember(price, d.interval) {
        val t = Buckets.chartTime(Buckets.start(Instant.now().epochSecond, d.interval.sec))
        Bar(t, price, price, price, price)
    }
    val closedPnl = snap.closed.orEmpty().filter { it.symbol == symbol }.sumOf { it.pnl }
    val (div, int) = snap.incomeBySymbol[symbol] ?: (0.0 to 0.0)
    val openPnl = value - p.cost
    val totalPnl = openPnl + closedPnl + div + int
    val trades = snap.movesOf(symbol)
    val uri = LocalUriHandler.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) { Text("← Tracker") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SymbolIcon(p, finnhubKey, 44.dp)
                Column(Modifier.weight(1f)) {
                    Text(p.symbol, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold))
                    Muted(p.name, maxLines = 2)
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("$" + Fmt.price(price), style = MaterialTheme.typography.displayMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val ref = row?.dayPct
                    ChangePill(Fmt.signedMoney(row?.dayUsd?.let { if (p.qty != 0.0) it / p.qty else null }, "USD", 2) + " · " + Fmt.pct(ref), ref)
                    Muted("oggi · " + (row?.source ?: "snapshot"))
                }
                d.periodOpen?.takeIf { it != 0.0 }?.let { o ->
                    val ch = price / o - 1
                    Text("Nel periodo (" + (RANGE_LABEL[d.range] ?: d.range) + "): " + Fmt.signedMoney(price - o, "USD", 2) + " · " + Fmt.pct(ch), style = MaterialTheme.typography.bodyMedium, color = signColor(ch))
                }
            }
        }
        item {
            SurfaceCard(Modifier.fillMaxWidth(), padding = PaddingValues(10.dp), clipContent = false) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChipRow(Interval.entries.map { it.key to it.label }, d.interval.key, { key -> model.setDetailInterval(Interval.entries.first { it.key == key }) })
                    ChipRow(d.interval.ranges.map { it to RANGE_LABEL.getValue(it) }, d.range, model::setDetailRange)
                }
                val panes = st.indicators.count { (it["type"] as? JsonPrimitive)?.content in setOf("rsi", "macd") }.coerceAtMost(2)
                Box(Modifier.fillMaxWidth().height((300 + panes * 90).dp)) {
                    NativeChart(d.payload, d.version, lastBar, null, onTap = {}, modifier = Modifier.fillMaxSize())
                    if (d.loading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipRow(listOf("candle" to "Candele", "line" to "Linea"), if (d.candles) "candle" else "line", { model.setDetailCandles(it == "candle") })
                    if (p.qty > 0 && p.cost > 0) Muted("linea tratteggiata: prezzo medio", Modifier.weight(1f))
                }
                d.note?.let { Muted(it) }
            }
        }
        item {
            Eyebrow("La tua posizione")
            SurfaceCard(Modifier.fillMaxWidth()) {
                Line("Quantità", Fmt.qty(p.qty))
                Line("Valore", Fmt.money(value, "USD", 2))
                if (p.qty > 0 && p.cost > 0) Line("Prezzo medio di carico", "$" + Fmt.price(p.cost / p.qty))
                Line("Costo", Fmt.money(p.cost, "USD", 2))
                Line("P&L aperto", Fmt.signedMoney(openPnl, "USD", 2) + (if (p.cost != 0.0) " (" + Fmt.pct(openPnl / p.cost, 1) + ")" else ""), signColor(openPnl))
                row?.dayUsd?.let { Line("P&L di oggi", Fmt.signedMoney(it, "USD", 2), signColor(it)) }
                if (closedPnl != 0.0) Line("P&L chiuso (vendite)", Fmt.signedMoney(closedPnl, "USD", 2), signColor(closedPnl))
                if (div != 0.0) Line("Dividendi", Fmt.signedMoney(div, "USD", 2), signColor(div))
                if (int != 0.0) Line("Interessi", Fmt.signedMoney(int, "USD", 2), signColor(int))
                if (closedPnl != 0.0 || div != 0.0 || int != 0.0) {
                    Line("P&L totale", Fmt.signedMoney(totalPnl, "USD", 2) + (if (p.cost != 0.0) " (" + Fmt.pct(totalPnl / p.cost, 1) + " sul costo)" else ""), signColor(totalPnl), bold = true)
                }
                row?.let { Line("Peso nella vista", Fmt.pct(it.weight, 1, signed = false)) }
                Line("Conto", p.account.ifBlank { "—" })
                if (p.cls.isNotBlank()) Line("Classe", p.cls)
            }
        }
        item {
            Eyebrow("Prezzo")
            SurfaceCard(Modifier.fillMaxWidth()) {
                if (d.high52 != null && d.low52 != null) {
                    Line("Massimo 52 settimane", "$" + Fmt.price(d.high52), null)
                    Line("Minimo 52 settimane", "$" + Fmt.price(d.low52), null)
                    Line("Dal massimo", Fmt.pct(price / d.high52!! - 1, 1), signColor(price / d.high52!! - 1))
                }
                d.ath?.let { ath ->
                    val top = maxOf(ath, price) // a new high today counts as the high
                    val months = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")
                    val whenText = if (price >= ath) "oggi" else d.athDate?.let { s ->
                        runCatching { months[s.substring(5, 7).toInt() - 1] + " " + s.take(4) + (if (s.length >= 10) " (" + s.substring(8, 10).trimStart('0') + ")" else "") }.getOrDefault(s)
                    }
                    Line("Massimo storico" + (d.athSince?.let { " dal $it" } ?: ""), "$" + Fmt.price(top) + (whenText?.let { " · $it" } ?: ""), null)
                    Line("Dal massimo storico", Fmt.pct(price / top - 1, 1), signColor(price / top - 1))
                }
                if (d.high52 == null && d.ath == null) Muted(if (d.loading) "Carico lo storico…" else "Storico non disponibile")
            }
        }
        d.info?.profile?.let { pr ->
            item {
                Eyebrow("Società")
                SurfaceCard(Modifier.fillMaxWidth()) {
                    Line("Nome", pr.name)
                    pr.industry?.let { Line("Settore", it) }
                    listOfNotNull(pr.country, pr.exchange).takeIf { it.isNotEmpty() }?.let { Line("Paese · borsa", it.joinToString(" · ")) }
                    pr.marketCapM?.let { Line("Capitalizzazione", capText(it)) }
                    pr.ipo?.let { Line("Quotata dal", it) }
                    pr.web?.let { url -> Line("Sito", url.removePrefix("https://").removePrefix("http://").trimEnd('/'), MaterialTheme.colorScheme.primary, onClick = { uri.openUri(url) }) }
                }
            }
        }
        d.info?.takeIf { it.profile != null }?.let { info ->
            val m = info.metrics
            item {
                Eyebrow("Dati chiave")
                SurfaceCard(Modifier.fillMaxWidth()) {
                    m["peTTM"]?.let { Line("P/E (12 mesi)", Fmt.number(it, 1)) }
                    m["epsTTM"]?.let { Line("EPS (12 mesi)", "$" + Fmt.number(it, 2)) }
                    m["beta"]?.let { Line("Beta", Fmt.number(it, 2)) }
                    m["dividendYieldIndicatedAnnual"]?.takeIf { it > 0 }?.let { Line("Rendimento da dividendo", Fmt.pct(it / 100, 2, signed = false)) }
                    listOf("13WeekPriceReturnDaily" to "Rendimento 3 mesi", "26WeekPriceReturnDaily" to "Rendimento 6 mesi", "yearToDatePriceReturnDaily" to "Rendimento da inizio anno", "52WeekPriceReturnDaily" to "Rendimento 1 anno")
                        .forEach { (k, label) -> m[k]?.let { Line(label, Fmt.pct(it / 100, 1), signColor(it)) } }
                    info.earnings?.let { e ->
                        val hour = when (e.hour) { "bmo" -> " (prima dell'apertura)"; "amc" -> " (dopo la chiusura)"; else -> "" }
                        Line("Prossima trimestrale", e.date + hour)
                        e.epsEstimate?.let { Line("EPS atteso", "$" + Fmt.number(it, 2)) }
                        e.revenueEstimate?.let { Line("Ricavi attesi", capText(it / 1e6)) }
                    }
                    info.recommendation?.takeIf { it.total > 0 }?.let { r -> Analysts(r) }
                    if (m.isEmpty() && info.earnings == null && info.recommendation == null) Muted("Nessun dato disponibile")
                }
            }
        }
        d.info?.news?.takeIf { it.isNotEmpty() }?.let { news ->
            item {
                Eyebrow(if (d.info?.generalNews == true) "Notizie crypto" else "Notizie")
                SurfaceCard(Modifier.fillMaxWidth()) {
                    news.forEachIndexed { i, n ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().clickable { uri.openUri(n.url) }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(n.headline, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Muted(listOfNotNull(n.source, ago(n.time)).joinToString(" · "))
                        }
                    }
                    Muted("Fonte: Finnhub. Tocca una notizia per aprirla.")
                }
            }
        }
        if (d.infoLoading) item { Muted("Carico società e notizie…") }
        else if (p.kind == "crypto" || p.kind == "equity") {
            val info = d.info
            val err = info?.error
            val emptyCrypto = p.kind == "crypto" && info != null && err == null && info.news.isEmpty()
            if (err != null || emptyCrypto) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted(if (err != null) "Notizie non disponibili: $err" else "Nessuna notizia crypto al momento", Modifier.weight(1f))
                    TextButton(onClick = model::retryInfo) { Text("Riprova") }
                }
            }
        }
        if (trades.isNotEmpty()) item {
            Eyebrow("Operazioni (" + trades.size + ")")
            SurfaceCard(Modifier.fillMaxWidth()) {
                trades.firstOrNull { it.kind == "buy" }?.let { Line("Primo acquisto", it.date.take(10)) }
                for ((i, t) in trades.asReversed().take(8).withIndex()) {
                    if (i > 0 || trades.any { it.kind == "buy" }) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Line(t.date.take(10) + " · " + (TRADE_LABEL[t.kind] ?: t.kind), listOfNotNull(t.qty.takeIf { it != 0.0 }?.let { Fmt.qty(it) }, t.amount?.let { Fmt.money(kotlin.math.abs(it), "USD", 2) }).joinToString(" · "))
                }
                if (trades.size > 8) Muted("Le " + (trades.size - 8) + " più vecchie sul grafico (periodo Max)")
            }
        }
    }
}

/** Analysts' ratings of the last month as a stacked bar, strong buy to strong sell. */
@Composable
private fun Analysts(r: io.github.brunohp89.portfolio.tracker.Recommendation) {
    val mk = io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras.market
    val parts = listOf(r.strongBuy to mk.up, r.buy to mk.up.copy(alpha = 0.6f), r.hold to MaterialTheme.colorScheme.outline, r.sell to mk.down.copy(alpha = 0.6f), r.strongSell to mk.down)
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Analisti (" + r.period.take(7) + ", " + r.total + ")", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))) {
            parts.filter { it.first > 0 }.forEach { (n, c) -> Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(c)) }
        }
        Muted("Strong buy ${r.strongBuy} · Buy ${r.buy} · Hold ${r.hold} · Sell ${r.sell} · Strong sell ${r.strongSell}")
    }
}

/** Millions of USD as billions ("mld") or millions ("mln"). */
private fun capText(millions: Double): String = if (millions >= 1000) "$" + Fmt.number(millions / 1000, 1) + " mld" else "$" + Fmt.number(millions, 0) + " mln"

private fun ago(t: Long): String? {
    if (t <= 0) return null
    val s = Instant.now().epochSecond - t
    return when {
        s < 3600 -> "${maxOf(1, s / 60)} min fa"
        s < 86_400 -> "${s / 3600} h fa"
        else -> "${s / 86_400} g fa"
    }
}

@Composable
private fun Line(label: String, value: String, color: Color? = null, bold: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, fontFeatureSettings = "tnum"), color = color ?: MaterialTheme.colorScheme.onSurface)
    }
}
