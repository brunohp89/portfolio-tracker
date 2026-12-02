package io.github.brunohp89.portfolio.ui.tracker

import androidx.compose.foundation.border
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import io.github.brunohp89.portfolio.ui.AppSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.core.Nyse
import io.github.brunohp89.portfolio.core.Scope
import io.github.brunohp89.portfolio.tracker.FeedStatus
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
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.coroutines.delay

@Composable
fun TrackerScreen(model: TrackerModel, update: UpdateModel, accounts: AccountsModel, onSettings: () -> Unit) {
    val st by model.state.collectAsState()
    val live by model.live.collectAsState()
    val acc by accounts.state.collectAsState()
    val up by update.state.collectAsState()
    val crypto by model.cryptoStatus.collectAsState()
    val stocks by model.stocksStatus.collectAsState()
    var clock by remember { mutableStateOf(Nyse.countdown()) }
    var chartError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { while (true) { clock = Nyse.countdown(); delay(30_000) } }
    val snap = st.snapshot
    val k = live.kpis

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenHeader("Tracker") {
                val ok = crypto == FeedStatus.OK || stocks == FeedStatus.OK
                Row(
                    Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(if (ok) PortfolioThemeExtras.market.up else MaterialTheme.colorScheme.outlineVariant)
                    Text(clock, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SettingsButton(onSettings)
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
                listOf(Scope.ALL to "Tutto", Scope.BROKER to st.brokerName, Scope.CRYPTO to "Crypto"),
                st.scope,
                model::setScope,
                Modifier.fillMaxWidth(),
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(Fmt.money(k?.value, "USD"), style = MaterialTheme.typography.displayMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChangePill(Fmt.signedMoney(k?.day) + " · " + Fmt.pct(k?.dayPct), k?.day)
                    Muted("oggi")
                }
                val liq = acc.wallet?.let { liquidityUsd(it) }
                if (liq != null && k != null) {
                    val nw = k.total + liq
                    Muted("Patrimonio ${Fmt.money(nw)} · liquidità ${Fmt.money(liq)} · investito ${Fmt.pct(if (nw > 0) k.total / nw else null, 1, signed = false)}")
                }
            }
        }
        item {
            SurfaceCard(Modifier.fillMaxWidth(), padding = PaddingValues(10.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChipRow(Interval.entries.map { it.key to it.label }, st.interval.key, { key -> Interval.entries.first { it.key == key }.let(model::setInterval) })
                    ChipRow(st.interval.allRanges.map { it to RANGE_LABEL.getValue(it) }, st.range, model::setRange)
                }
                Box(Modifier.fillMaxWidth().height(if ((st.chartPayload?.contains("\"rsi\"") == true) || (st.chartPayload?.contains("\"macd\"") == true)) 380.dp else 300.dp)) {
                    ChartView(st.chartPayload, st.chartVersion, live.lastBar, onError = { chartError = it }, modifier = Modifier.fillMaxSize())
                    if (st.chartLoading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipRow(listOf("candle" to "Candele", "line" to "Linea"), if (st.candles) "candle" else "line", { model.setCandles(it == "candle") })
                    Box(Modifier.weight(1f))
                    Muted("Storico reale")
                    AppSwitch(checked = st.realValue, onCheckedChange = model::setReal, enabled = !st.interval.intraday)
                }
                st.chartNote?.let { Muted(it) }
                chartError?.let { Text("Errore del grafico: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Muted("Indicatori, marker e livelli si modificano nella PWA e compaiono qui.")
            }
        }
        item { Kpis(live) }
        item { Eyebrow("Posizioni", Modifier.padding(top = 4.dp)) }
        items(live.rows) { r ->
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(r.p.symbol, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Muted(
                            if (r.p.isMarket) "${Fmt.qty(r.p.qty)} × ${Fmt.price(r.price)} · ${r.p.name}" else r.p.name,
                            maxLines = 1,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(Fmt.money(r.value, "USD"), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        if (r.p.isMarket) Text(Fmt.pct(r.dayPct), style = MaterialTheme.typography.bodySmall, color = signColor(r.dayPct))
                        else Muted(Fmt.pct(r.weight, 1, signed = false) + " del totale")
                    }
                }
            }
        }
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

@Composable
private fun Kpis(live: LiveView) {
    val pnl = live.pnl
    val irr = live.irr
    val twr = live.twr
    val bench = live.bench
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                "P&L totale",
                Fmt.signedMoney(pnl?.total),
                Modifier.weight(1f),
                sub = pnl?.base?.let { Fmt.pct(pnl.total / it, 1) },
                valueColor = signColor(pnl?.total),
            )
            StatTile(
                "XIRR annuo",
                irr?.rate?.let { Fmt.pct(it, 1) } ?: live.briefMwr?.let { Fmt.pct(it, 1) } ?: "—",
                Modifier.weight(1f),
                sub = live.briefMwr?.let { "brief " + Fmt.pct(it, 1) },
            )
            StatTile(
                "TWR vs bench.",
                bench?.let { (if (it.diff >= 0) "+" else Fmt.MINUS) + Fmt.number(kotlin.math.abs(it.diff * 100), 1) + " pt" } ?: twr?.let { Fmt.pct(it.annual ?: it.total, 1) } ?: "—",
                Modifier.weight(1f),
                sub = twr?.let { "TWR " + Fmt.pct(it.annual ?: it.total, 1) + (bench?.annual?.let { b -> " · " + Fmt.pct(b, 1) } ?: "") },
                valueColor = signColor(bench?.diff),
            )
        }
        if (pnl != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (part in pnl.parts.take(3)) {
                    StatTile(part.label, Fmt.signedMoney(part.value), Modifier.weight(1f), valueColor = signColor(part.value))
                }
            }
        }
    }
}
