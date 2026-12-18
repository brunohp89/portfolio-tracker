package io.github.brunohp89.portfolio.ui.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.core.Nyse
import io.github.brunohp89.portfolio.core.Scope
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.tracker.FeedStatus
import io.github.brunohp89.portfolio.ui.AppSwitch
import io.github.brunohp89.portfolio.ui.ChangePill
import io.github.brunohp89.portfolio.ui.ChipRow
import io.github.brunohp89.portfolio.ui.ErrorLine
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.ScreenHeader
import io.github.brunohp89.portfolio.ui.Segmented
import io.github.brunohp89.portfolio.ui.SettingsButton
import io.github.brunohp89.portfolio.ui.StatTile
import io.github.brunohp89.portfolio.ui.StatusDot
import io.github.brunohp89.portfolio.ui.SurfaceCard
import io.github.brunohp89.portfolio.ui.UpdateModel
import io.github.brunohp89.portfolio.ui.accounts.AccountsModel
import io.github.brunohp89.portfolio.ui.accounts.liquidityUsd
import io.github.brunohp89.portfolio.ui.signColor
import androidx.compose.ui.graphics.Color
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs

/** Indicator types and their parameters (same ranges as tracker.js and the Worker). */
private data class Param(val key: String, val label: String, val def: Double, val min: Double, val max: Double)
private val IND_TYPES = linkedMapOf(
    "sma" to ("Media mobile semplice (SMA)" to listOf(Param("n", "Periodi", 20.0, 2.0, 400.0))),
    "ema" to ("Media mobile esponenziale (EMA)" to listOf(Param("n", "Periodi", 50.0, 2.0, 400.0))),
    "bb" to ("Bande di Bollinger" to listOf(Param("n", "Periodi", 20.0, 2.0, 400.0), Param("k", "Dev. std", 2.0, 0.5, 5.0))),
    "rsi" to ("RSI" to listOf(Param("n", "Periodi", 14.0, 2.0, 100.0))),
    "macd" to ("MACD" to listOf(Param("f", "Veloce", 12.0, 2.0, 100.0), Param("s", "Lenta", 26.0, 3.0, 200.0), Param("g", "Segnale", 9.0, 2.0, 100.0))),
)

private fun indName(o: JsonObject): String {
    val type = (o["type"] as? JsonPrimitive)?.contentOrNull ?: "?"
    val params = IND_TYPES[type]?.second.orEmpty().joinToString(", ") { p -> (o[p.key] as? JsonPrimitive)?.doubleOrNull?.let { v -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString() } ?: "" }
    return type.uppercase() + " " + params
}

/** A tap of a drawing tool sent by the chart page. */
private data class ChartTap(val tool: String, val time: Long?, val price: Double?, val hitKind: String?, val hitId: Long?, val hitText: String?)

private fun parseTap(json: String): ChartTap? = runCatching {
    val o = AppJson.parseToJsonElement(json).jsonObject
    val hit = o["hit"] as? JsonObject
    ChartTap(
        (o["tool"] as JsonPrimitive).content,
        (o["time"] as? JsonPrimitive)?.longOrNull,
        (o["price"] as? JsonPrimitive)?.doubleOrNull,
        (hit?.get("kind") as? JsonPrimitive)?.contentOrNull,
        (hit?.get("id") as? JsonPrimitive)?.longOrNull,
        (hit?.get("text") as? JsonPrimitive)?.contentOrNull,
    )
}.getOrNull()

@Composable
fun TrackerScreen(model: TrackerModel, update: UpdateModel, accounts: AccountsModel, onSettings: () -> Unit) {
    val st by model.state.collectAsState()
    val live by model.live.collectAsState()
    val acc by accounts.state.collectAsState()
    val up by update.state.collectAsState()
    val crypto by model.cryptoStatus.collectAsState()
    val stocks by model.stocksStatus.collectAsState()
    var clock by remember { mutableStateOf(Nyse.countdown()) }
    var pickSymbols by remember { mutableStateOf(false) }
    var editIndicators by remember { mutableStateOf(false) }
    var pendingTap by remember { mutableStateOf<ChartTap?>(null) }
    var sort by rememberSaveable { mutableStateOf("day") }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var nyseOpen by remember { mutableStateOf(Nyse.isOpen()) }
    var nowText by remember { mutableStateOf("") }
    val finnhubOn = androidx.compose.ui.platform.LocalContext.current.let { (it.applicationContext as io.github.brunohp89.portfolio.PortfolioApplication).store.settings.value.finnhubEnabled }
    LaunchedEffect(Unit) {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
        while (true) {
            clock = Nyse.countdown(); nyseOpen = Nyse.isOpen()
            val z = io.github.brunohp89.portfolio.core.AppZone.zone
            val now = java.time.ZonedDateTime.now(z)
            nowText = fmt.format(now) + " " + now.zone.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ITALY)
            delay(1_000)
        }
    }
    // The list's scroll position, kept while a position's page is open: back returns to the same place.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // A position's own page, opened by tapping its row.
    detail?.let { sym ->
        SymbolDetail(model, sym, model.finnhubKey(), onBack = { model.closeDetail(); detail = null })
        return
    }
    val snap = st.snapshot
    val k = live.kpis
    val fhKey = remember(snap) { model.finnhubKey() }

    if (pickSymbols && snap != null) {
        SymbolPicker(snap.positions, st.custom, fhKey, onDone = { set -> pickSymbols = false; if (set.isNotEmpty()) model.setCustom(set) }, onDismiss = { pickSymbols = false })
    }
    if (editIndicators) IndicatorsDialog(st.indicators, onAdd = model::addIndicator, onRemove = model::removeIndicator, onDismiss = { editIndicators = false })
    pendingTap?.let { tap ->
        when (tap.tool) {
            "marker", "level" -> NoteDialog(
                title = if (tap.tool == "marker") "Nuovo marker" else "Livello a " + Fmt.money(tap.price, "USD", 2),
                maxLen = if (tap.tool == "marker") 40 else 30,
                onSave = { text -> if (tap.tool == "marker") tap.time?.let { model.addMarker(it, text) } else tap.price?.let { model.addLevel(it, text) }; pendingTap = null },
                onDismiss = { pendingTap = null },
            )
            "erase" -> AlertDialog(
                onDismissRequest = { pendingTap = null },
                title = { Text(if (tap.hitKind == "marker") "Eliminare il marker?" else "Eliminare il livello?") },
                text = { Text(tap.hitText?.takeIf { it.isNotBlank() } ?: "Senza nota") },
                confirmButton = { TextButton(onClick = { tap.hitKind?.let { kind -> tap.hitId?.let { model.removeDrawing(kind, it) } }; pendingTap = null }) { Text("Elimina") } },
                dismissButton = { TextButton(onClick = { pendingTap = null }) { Text("Annulla") } },
            )
            else -> pendingTap = null
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenHeader("Tracker") { SettingsButton(onSettings) }
            // The PWA's status pills: crypto feed, stock and fund feed, NYSE, clock with its time zone
            val m = PortfolioThemeExtras.market
            fun feedColor(f: FeedStatus) = when (f) { FeedStatus.OK -> m.up; FeedStatus.CONNECTING -> m.warn; FeedStatus.ERROR -> m.down; FeedStatus.OFF -> null }
            fun feedText(f: FeedStatus, live: String) = when (f) { FeedStatus.OK -> live; FeedStatus.CONNECTING -> "connessione…"; FeedStatus.ERROR -> "errore"; FeedStatus.OFF -> "prezzi dello snapshot" }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(feedColor(crypto), "Crypto: " + feedText(crypto, "live"))
                Pill(feedColor(stocks), "Azioni/fondi: " + feedText(stocks, if (finnhubOn) "Finnhub live + Yahoo" else "Yahoo"))
                Pill(if (nyseOpen) m.up else MaterialTheme.colorScheme.outlineVariant, clock)
                Pill(null, nowText)
            }
        }
        up.release?.let { r ->
            item {
                SurfaceCard(Modifier.fillMaxWidth(), onClick = update::install) {
                    Text("Aggiornamento disponibile: ${r.name}", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                    Muted(if (up.progress != null) "Download ${(up.progress!! * 100).toInt()}%…" else "Tocca per scaricarlo e installarlo")
                    up.error?.let { ErrorLine(it) }
                }
            }
        }
        if (snap == null) {
            item {
                if (st.error != null) ErrorLine(st.error!!) { model.refresh() }
                else Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            return@LazyColumn
        }
        item {
            Segmented(
                listOf(Scope.ALL to "Tutto", Scope.BROKER to st.brokerName, Scope.CRYPTO to "Crypto", Scope.CUSTOM to "Simboli"),
                st.scope,
                { s -> if (s == Scope.CUSTOM && (st.custom.isEmpty() || st.scope == Scope.CUSTOM)) pickSymbols = true else model.setScope(s) },
                Modifier.fillMaxWidth(),
            )
            if (st.scope == Scope.CUSTOM) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted("Simboli: " + st.custom.sorted().joinToString(", "), Modifier.weight(1f), maxLines = 2)
                    TextButton(onClick = { pickSymbols = true }) { Text("Cambia") }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val eurRate = acc.wallet?.fx?.rate
                Muted(when (st.scope) { Scope.ALL -> "Portafoglio"; Scope.BROKER -> st.brokerName; Scope.CRYPTO -> "Crypto"; Scope.CUSTOM -> "Simboli scelti" } +
                    (if (st.includeStatic && st.scope != Scope.CRYPTO) "" else ", senza CD e liquidità"))
                Text(Fmt.money(k?.value, "USD"), style = MaterialTheme.typography.displayMedium)
                if (eurRate != null && k != null) Text("≈ " + Fmt.money(k.value / eurRate, "EUR"), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Broker view: the CDs' accrued interest inside the value, and the total the broker's app shows (CDs at face).
                val accrued = if (st.scope == Scope.BROKER) model.cdAccrued(st) else null
                if (accrued != null && k != null) {
                    Text(
                        "Di cui interessi maturati sui CD: ${Fmt.money(accrued, "USD", 2)} (al ${snap.asof})\nNell'app ${st.brokerName}: ≈ ${Fmt.money(k.value - accrued, "USD", 2)}",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChangePill(Fmt.signedMoney(k?.day) + " · " + Fmt.pct(k?.dayPct), k?.day)
                    EsText(k?.day, live)
                }
                val liq = acc.wallet?.let { liquidityUsd(it) }
                if (liq != null && k != null) {
                    // A transfer to the broker the bank has not taken yet is in both: count it once
                    val dismissed by accounts.dismissedTransit.collectAsState()
                    val transit = remember(snap, acc.recent, acc.wallet, dismissed) {
                        io.github.brunohp89.portfolio.data.InTransit.find(snap.flows, acc.recent, java.time.LocalDate.now(), acc.wallet?.accounts, dismissed)
                    }
                    val adj = io.github.brunohp89.portfolio.data.InTransit.adjustment(transit)
                    val nw = k.total + liq - adj
                    // Net worth stands out: accent color, larger type; its parts follow on the next line.
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Patrimonio", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(Fmt.money(nw), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.primary)
                    }
                    val eur = acc.wallet?.fx?.rate
                    Text(
                        listOfNotNull(eur?.let { "≈ " + Fmt.money(nw / it, "EUR") }, Fmt.pct(if (nw > 0) k.total / nw else null, 1, signed = false) + " investito").joinToString(" · "),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Liquidity = net worth minus the whole portfolio: bank and manual accounts, cards netted.
                    val cash = liq - adj
                    Text(
                        "Liquidità ${Fmt.money(cash)}" + (eur?.let { " (≈ " + Fmt.money(cash / it, "EUR") + ")" } ?: "") + " · " + Fmt.pct(if (nw > 0) cash / nw else null, 1, signed = false) + " del patrimonio",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (transit.isNotEmpty()) Text(
                        transit.joinToString(" · ") { t -> (if (t.amount > 0) "Versamento in transito " else "Prelievo in transito ") + Fmt.money(kotlin.math.abs(t.amount)) + " del " + t.date.substring(8, 10) + "/" + t.date.substring(5, 7) } +
                            (if (adj > 0) ": già nel conto Ameriprise, la banca non l'ha ancora addebitato, contato una volta" else ": uscito da Ameriprise, la banca non l'ha ancora accreditato"),
                        style = MaterialTheme.typography.bodyMedium, color = io.github.brunohp89.portfolio.ui.accounts.pendingColor(),
                    )
                }
            }
        }
        item {
            SurfaceCard(Modifier.fillMaxWidth(), padding = PaddingValues(10.dp), clipContent = false) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChipRow(Interval.entries.map { it.key to it.label }, st.interval.key, { key -> Interval.entries.first { it.key == key }.let(model::setInterval) })
                    ChipRow(st.interval.allRanges.map { it to RANGE_LABEL.getValue(it) }, st.range, model::setRange)
                }
                val panes = st.indicators.count { (it["type"] as? JsonPrimitive)?.content in setOf("rsi", "macd") }.coerceAtMost(2)
                Box(Modifier.fillMaxWidth().height((300 + panes * 90).dp)) {
                    NativeChart(
                        st.chartPayload, st.chartVersion, live.lastBar, st.tool,
                        onTap = { json -> parseTap(json)?.let { t -> if (t.tool != "erase" || t.hitKind != null) pendingTap = t } },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (st.chartLoading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp)
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipRow(listOf("candle" to "Candele", "line" to "Linea"), if (st.candles) "candle" else "line", { model.setCandles(it == "candle") })
                    ChipRow(listOf("0" to "$", "2" to "%", "1" to "Log"), st.scaleMode.toString(), { model.setScale(it.toInt()) })
                    ChipRow(listOf("f" to "Versamenti"), if (st.showFlows) "f" else "", { model.setShowFlows(!st.showFlows) })
                    ChipRow(listOf("t" to "Operazioni"), if (st.showTrades) "t" else "", { model.setShowTrades(!st.showTrades) })
                }
                // Drawing tools: shared with the PWA through the Worker.
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipRow(listOf("ruler" to "Righello", "marker" to "Marker", "level" to "Livello", "erase" to "Cancella"), st.tool ?: "", { model.setTool(it) })
                    ChipRow(listOf("ind" to "ƒx Indicatori (${st.indicators.size})"), "", { editIndicators = true })
                }
                st.tool?.let { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Muted(
                            when (t) {
                                "ruler" -> "Tocca l'inizio e poi la fine sul grafico."
                                "marker" -> "Tocca una candela per metterci un marker con nota."
                                "level" -> "Tocca il prezzo dove tracciare un livello orizzontale."
                                else -> "Tocca un marker o un livello per eliminarlo."
                            },
                            Modifier.weight(1f),
                        )
                        if (t == "erase") TextButton(onClick = { model.clearDrawings(); model.setTool(null) }) { Text("Svuota vista") }
                        TextButton(onClick = { model.setTool(null) }) { Text("Fine") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted("Storico reale (valore effettivo del conto dal brief, candele 1G e 1S)", Modifier.weight(1f))
                    AppSwitch(checked = st.realValue, onCheckedChange = model::setReal, enabled = !st.interval.intraday && st.scope != Scope.CUSTOM)
                }
                if (!st.realValue) Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted("Valore reale: linea del valore effettivo sopra le posizioni di oggi", Modifier.weight(1f))
                    AppSwitch(checked = st.showReal, onCheckedChange = model::setShowReal, enabled = !st.interval.intraday && st.scope != Scope.CUSTOM)
                }
                if (st.realValue) Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted("Versamenti: linea dei versamenti netti cumulati (solo Tutto)", Modifier.weight(1f))
                    AppSwitch(checked = st.showContrib, onCheckedChange = model::setShowContrib, enabled = st.scope == Scope.ALL)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted("CD e liquidità nel totale (valore fisso)", Modifier.weight(1f))
                    AppSwitch(checked = st.includeStatic, onCheckedChange = model::setIncludeStatic, enabled = st.scope != Scope.CRYPTO && !st.realValue)
                }
                st.chartNote?.let { Muted(it) }
                st.editNote?.let { n -> Row(verticalAlignment = Alignment.CenterVertically) { Muted(n, Modifier.weight(1f)); TextButton(onClick = model::clearEditNote) { Text("OK") } } }
            }
        }
        item { Kpis(live, st.scope, k, snap.benchmark?.weights?.keys?.joinToString("+")) }
        live.pnl?.let { p -> item { PnlBreakdown(p) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Eyebrow("Posizioni", Modifier.weight(1f).padding(top = 4.dp))
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ChipRow(listOf("value" to "Valore", "day" to "Giorno %", "dayUsd" to "Giorno $", "pnl" to "P&L", "pnlPct" to "P&L %", "weight" to "Peso", "symbol" to "Simbolo", "name" to "Nome", "src" to "Fonte"), sort, { sort = it })
            }
        }
        val rows = when (sort) {
            "day" -> live.rows.sortedByDescending { it.dayPct ?: Double.NEGATIVE_INFINITY }
            "dayUsd" -> live.rows.sortedByDescending { it.dayUsd ?: Double.NEGATIVE_INFINITY }
            "pnl" -> live.rows.sortedByDescending { it.pnl }
            "pnlPct" -> live.rows.sortedByDescending { if (it.p.cost != 0.0) it.value / it.p.cost - 1 else Double.NEGATIVE_INFINITY }
            "weight" -> live.rows.sortedByDescending { it.weight }
            "symbol" -> live.rows.sortedBy { it.p.symbol }
            "name" -> live.rows.sortedBy { it.p.name.lowercase() }
            "src" -> live.rows.sortedBy { it.source }
            else -> live.rows
        }
        items(rows) { r ->
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().clickable(enabled = r.p.isMarket) { detail = r.p.symbol }.heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SymbolIcon(r.p, fhKey)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val mk = Nyse.marketOf(r.p.kind)
                            StatusDot(when (mk) { true -> PortfolioThemeExtras.market.up; false -> MaterialTheme.colorScheme.outlineVariant; null -> Color.Transparent })
                            Text(r.p.symbol, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(r.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Muted(
                            if (r.p.isMarket) "${Fmt.qty(r.p.qty)} × ${Fmt.price(r.price)} · ${r.p.name}" else r.p.name,
                            maxLines = 1,
                        )
                        if (r.p.cost != 0.0) Text("P&L " + Fmt.signedMoney(r.pnl) + " (" + Fmt.pct(r.pnl / r.p.cost, 1) + ")", style = MaterialTheme.typography.bodySmall, color = signColor(r.pnl))
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(Fmt.money(r.value, "USD"), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        if (r.p.isMarket) Text(Fmt.signedMoney(r.dayUsd) + " · " + Fmt.pct(r.dayPct), style = MaterialTheme.typography.bodySmall, color = signColor(r.dayPct))
                        Muted("peso " + Fmt.pct(r.weight, 1, signed = false))
                    }
                }
            }
        }
        if (live.rows.isNotEmpty()) item {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text("Totale", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.money(live.rows.sumOf { it.value }), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                    val dayTot = live.rows.sumOf { it.dayUsd ?: 0.0 }; val pnlTot = live.rows.sumOf { it.pnl }
                    Text("giorno " + Fmt.signedMoney(dayTot), style = MaterialTheme.typography.bodySmall, color = signColor(dayTot))
                    Text("P&L " + Fmt.signedMoney(pnlTot), style = MaterialTheme.typography.bodySmall, color = signColor(pnlTot))
                }
            }
        }
        if (live.closed.isNotEmpty()) item { ClosedPositions(live) }
        item {
            Muted("Snapshot del ${snap.asof} · prezzi: crypto ${status(crypto)}, azioni ${status(stocks)}", Modifier.padding(top = 8.dp))
            st.error?.let { ErrorLine(it) { model.refresh() } }
        }
    }
}

private fun status(s: FeedStatus) = when (s) {
    FeedStatus.OK -> "live"
    FeedStatus.CONNECTING -> "connessione…"
    FeedStatus.ERROR -> "errore"
    FeedStatus.OFF -> "dallo snapshot"
}

/** Today's loss as a share of the one-day 95% expected shortfall (as the PWA's "Perdita / ES 95%"). */
@Composable
private fun EsText(day: Double?, live: LiveView) {
    val es = live.es
    val m = PortfolioThemeExtras.market
    when {
        es == null || es.es <= 0 -> Text(if (live.esLoading) "ES in calcolo…" else "oggi", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        day != null && day < 0 -> {
            val loss = -day
            val ratio = loss / es.es
            val color = if (ratio >= 1) m.down else if (loss >= es.var95) m.warn else MaterialTheme.colorScheme.onSurfaceVariant
            Text("${(ratio * 100).toInt()}% dell'ES ${Fmt.money(-es.es)}", style = MaterialTheme.typography.bodyLarge, color = color)
        }
        else -> Text("ES 95% " + Fmt.money(-es.es), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Kpis(live: LiveView, scope: Scope, k: io.github.brunohp89.portfolio.core.Metrics.Kpis?, benchName: String?) {
    val pnl = live.pnl
    val irr = live.irr
    val twr = live.twr
    val bench = live.bench
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The PWA's cards: open and closed P&L, period, weight of the view, benchmark
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("P&L aperto", Fmt.signedMoney(k?.pnl), Modifier.weight(1f), sub = k?.let { Fmt.pct(it.pnlPct, 1) }, valueColor = signColor(k?.pnl))
            StatTile("P&L chiuso", live.realized?.let { Fmt.signedMoney(it) } ?: "—", Modifier.weight(1f), sub = "realizzato", valueColor = signColor(live.realized))
            StatTile("Periodo", live.period?.let { Fmt.signedMoney(it.first) } ?: "—", Modifier.weight(1f), sub = live.period?.let { Fmt.pct(it.second, 1) + " · " + it.third }, valueColor = signColor(live.period?.first))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Peso", k?.let { if (it.total != 0.0) Fmt.pct(it.value / it.total, 1, signed = false) else "—" } ?: "—", Modifier.weight(1f),
                sub = if (scope == Scope.ALL) "del portafoglio" else k?.let { "di " + Fmt.money(it.total) })
            StatTile("Benchmark ${benchName ?: ""} (TWR)", bench?.annual?.let { Fmt.pct(it, 1) } ?: bench?.total?.let { Fmt.pct(it, 1) } ?: "—", Modifier.weight(1f),
                sub = bench?.let { "vista " + Fmt.pct(twr?.annual ?: twr?.total, 1) + " · scarto " + (if (it.diff >= 0) "+" else Fmt.MINUS) + Fmt.number(abs(it.diff * 100), 1) + " pt" })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("P&L totale", Fmt.signedMoney(pnl?.total), Modifier.weight(1f), sub = pnl?.base?.let { Fmt.pct(pnl.total / it, 1) }, valueColor = signColor(pnl?.total))
            StatTile(
                "XIRR annuo",
                irr?.rate?.let { Fmt.pct(it, 1) } ?: live.briefMwr?.let { Fmt.pct(it, 1) } ?: "—",
                Modifier.weight(1f),
                sub = if (scope == Scope.CUSTOM) "non calcolabile per simboli" else live.briefMwr?.let { "brief " + Fmt.pct(it, 1) },
            )
            StatTile(
                "TWR vs bench.",
                bench?.let { (if (it.diff >= 0) "+" else Fmt.MINUS) + Fmt.number(abs(it.diff * 100), 1) + " pt" } ?: twr?.let { Fmt.pct(it.annual ?: it.total, 1) } ?: "—",
                Modifier.weight(1f),
                sub = twr?.let { "TWR " + Fmt.pct(it.annual ?: it.total, 1) + (bench?.annual?.let { b -> " · " + Fmt.pct(b, 1) } ?: "") },
                valueColor = signColor(bench?.diff),
            )
        }
        live.es?.let { es ->
            Muted("ES 95% a 1 giorno ${Fmt.money(-es.es)} · VaR ${Fmt.money(-es.var95)} su ${es.n} ${if (es.cryptoOnly) "giorni" else "giorni di borsa"}" +
                if (es.missing.isNotEmpty()) " · senza storico: " + es.missing.joinToString(", ") else "")
        }
    }
}

/** Where the P&L comes from: open, closed, dividends, interest, fees (tracker.js pnlParts). */
@Composable
private fun PnlBreakdown(p: io.github.brunohp89.portfolio.core.Metrics.PnlParts) {
    val m = PortfolioThemeExtras.market
    val colors = listOf(MaterialTheme.colorScheme.primary, m.up, MaterialTheme.colorScheme.onSurfaceVariant, m.warn, m.down)
    val known = p.parts.filter { it.value != null && it.value.isFinite() }
    val gross = known.sumOf { abs(it.value!!) }.takeIf { it > 0 } ?: 1.0
    SurfaceCard(Modifier.fillMaxWidth()) {
        Eyebrow("Da dove viene il P&L")
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            p.parts.forEachIndexed { i, part ->
                val v = part.value
                if (v != null && v.isFinite() && v != 0.0) Box(Modifier.weight((abs(v) / gross).toFloat().coerceAtLeast(0.005f)).height(10.dp).background(colors[i].copy(alpha = if (v < 0) 0.55f else 1f)))
            }
        }
        p.parts.forEachIndexed { i, part ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(colors[i]))
                Text(part.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                val ok = part.value != null && part.value.isFinite()
                Text(if (ok) Fmt.signedMoney(part.value) else if (part.key == "fees") "non attribuibili" else "—", style = MaterialTheme.typography.bodySmall, color = if (ok) signColor(part.value) else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Muted("Totale " + Fmt.signedMoney(p.total) + (p.base?.let { " (" + Fmt.pct(p.total / it, 1) + ")" } ?: "") + if (p.complete) "" else " · senza commissioni")
    }
}

@Composable
private fun ClosedPositions(live: LiveView) {
    var open by rememberSaveable { mutableStateOf(false) }
    val total = live.pnl?.parts?.firstOrNull { it.key == "closed" }?.value
    SurfaceCard(Modifier.fillMaxWidth(), onClick = { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Posizioni chiuse · ${live.closed.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(Fmt.signedMoney(total), style = MaterialTheme.typography.bodyMedium, color = signColor(total))
        }
        if (open) {
            for (c in live.closed) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(c.symbol, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                    Muted(Fmt.money(c.proceeds) + " / " + Fmt.money(c.cost))
                    Text("  " + Fmt.signedMoney(c.pnl), style = MaterialTheme.typography.bodySmall, color = signColor(c.pnl))
                }
            }
            Muted("Incassato / costo · P&L realizzato." + if (live.closed.any { it.held }) " Alcuni titoli sono ancora in portafoglio: i loro proventi sono nelle posizioni." else "")
        }
    }
}

@Composable
private fun SymbolPicker(positions: List<io.github.brunohp89.portfolio.core.Position>, selected: Set<String>, finnhubKey: String?, onDone: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var sel by remember { mutableStateOf(selected) }
    val symbols = positions.map { it.symbol }.distinct()
    // Quick selections of the PWA's picker
    val groups = listOf(
        "Tutti" to symbols.toSet(), "Nessuno" to emptySet(),
        "Azioni ed ETF" to positions.filter { it.kind == "equity" }.map { it.symbol }.toSet(),
        "Fondi comuni" to positions.filter { it.kind == "fund" }.map { it.symbol }.toSet(),
        "Crypto" to positions.filter { it.kind == "crypto" }.map { it.symbol }.toSet(),
        "CD e liquidità" to positions.filter { !it.isMarket }.map { it.symbol }.toSet(),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Simboli della vista") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, set) in groups) androidx.compose.material3.AssistChip(onClick = { sel = set }, label = { Text(label) })
                }
                for (s in symbols.sorted()) {
                    Row(Modifier.fillMaxWidth().clickable { sel = if (s in sel) sel - s else sel + s }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = s in sel, onCheckedChange = { sel = if (it) sel + s else sel - s })
                        positions.firstOrNull { it.symbol == s }?.let { SymbolIcon(it, finnhubKey, 24.dp) }
                        Text("  $s")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(sel) }, enabled = sel.isNotEmpty()) { Text("Mostra") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

@Composable
private fun NoteDialog(title: String, maxLen: Int, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it.take(maxLen) }, label = { Text("Nota (facoltativa)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }) { Text("Salva") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/** Indicators of the chart, shared with the PWA: list, remove, add with parameters. */
@Composable
private fun IndicatorsDialog(list: List<JsonObject>, onAdd: (String, Map<String, Double>) -> Unit, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    var type by remember { mutableStateOf("sma") }
    val params = IND_TYPES.getValue(type).second
    var values by remember(type) { mutableStateOf(params.associate { it.key to Fmt.number(it.def, if (it.def % 1.0 == 0.0) 0 else 1) }) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Indicatori") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (list.isEmpty()) Muted("Nessun indicatore.")
                for (o in list) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(indName(o), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { (o["id"] as? JsonPrimitive)?.content?.let(onRemove) }) { Text("Togli") }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Aggiungi", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    ChipRow(IND_TYPES.keys.map { it to it.uppercase() }, type, { type = it; error = null })
                }
                Muted(IND_TYPES.getValue(type).first)
                for (p in params) {
                    OutlinedTextField(values[p.key] ?: "", { v -> values = values + (p.key to v) }, label = { Text("${p.label} (${Fmt.number(p.min, if (p.min % 1.0 == 0.0) 0 else 1)}–${Fmt.number(p.max, 0)})") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                }
                error?.let { ErrorLine(it) }
                OutlinedButton(onClick = {
                    val parsed = params.associate { p -> p.key to values[p.key]?.replace(',', '.')?.toDoubleOrNull() }
                    val bad = params.firstOrNull { p -> parsed[p.key]?.let { it < p.min || it > p.max } ?: true }
                    if (bad != null) { error = "${bad.label}: tra ${Fmt.number(bad.min, 1)} e ${Fmt.number(bad.max, 0)}"; return@OutlinedButton }
                    onAdd(type, parsed.mapValues { it.value!! })
                }, enabled = list.size < 8) { Text("Aggiungi ${type.uppercase()}") }
                Muted("Al massimo 8 indicatori e 2 pannelli (RSI, MACD). Valgono per ogni vista e per la PWA.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fine") } },
    )
}

/** A status pill as in the PWA's header: a dot (none when the source is off) and a short text. */
@Composable
private fun Pill(dot: Color?, text: String) {
    Row(
        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (dot != null) StatusDot(dot)
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}
