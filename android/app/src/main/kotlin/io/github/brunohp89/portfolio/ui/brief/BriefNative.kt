package io.github.brunohp89.portfolio.ui.brief

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.ui.ChipRow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.Segmented
import io.github.brunohp89.portfolio.ui.StatTile
import io.github.brunohp89.portfolio.ui.SurfaceCard
import io.github.brunohp89.portfolio.ui.charts.BarChart
import io.github.brunohp89.portfolio.ui.charts.FanChart
import io.github.brunohp89.portfolio.ui.charts.HBars
import io.github.brunohp89.portfolio.ui.charts.HistogramChart
import io.github.brunohp89.portfolio.ui.charts.Legend
import io.github.brunohp89.portfolio.ui.charts.LineChart
import io.github.brunohp89.portfolio.ui.charts.LineSeries
import io.github.brunohp89.portfolio.ui.charts.StackedBarChart
import io.github.brunohp89.portfolio.ui.charts.WaterfallChart
import io.github.brunohp89.portfolio.ui.signColor
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.min

// ---------- lenient JSON access (the brief's data, written by the plugin) ----------

internal fun JsonElement?.o(): JsonObject? = this as? JsonObject
internal fun JsonElement?.a(): List<JsonElement> = (this as? JsonArray) ?: emptyList()
internal fun JsonElement?.d(): Double? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
internal fun JsonElement?.s(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal fun JsonElement?.b(): Boolean = (this as? JsonPrimitive)?.booleanOrNull ?: false
internal operator fun JsonElement?.get(k: String): JsonElement? = (this as? JsonObject)?.get(k)
internal fun JsonElement?.dl(): List<Double?> = a().map { it.d() }
internal fun JsonElement?.sl(): List<String> = a().mapNotNull { it.s() }
/** Element i of an array, or null (never throws). */
internal fun JsonElement?.at(i: Int): JsonElement? = a().getOrNull(i)

private fun usd(v: Double?, dec: Int = 0) = Fmt.money(v, "USD", dec)
private fun sUsd(v: Double?, dec: Int = 0) = Fmt.signedMoney(v, "USD", dec)
private fun pct(v: Double?, dec: Int = 1) = Fmt.pct(v, dec)
private fun pctU(v: Double?, dec: Int = 1) = Fmt.pct(v, dec, signed = false)
private val MONTHS = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")
private fun dayLabel(iso: String) = runCatching { LocalDate.parse(iso.take(10)).let { "${it.dayOfMonth} ${MONTHS[it.monthValue - 1]} ${it.year}" } }.getOrDefault(iso)
private fun monthLabel(iso: String) = runCatching { "${MONTHS[iso.substring(5, 7).toInt() - 1]} ${iso.take(4)}" }.getOrDefault(iso)

/** A collapsible section card. */
@Composable
private fun Section(title: String, startOpen: Boolean = true, content: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    SurfaceCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(painterResource(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right), contentDescription = if (open) "Comprimi" else "Espandi", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** "Show all" toggle for long lists. */
@Composable
private fun <T> Expandable(items: List<T>, first: Int, row: @Composable (T) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    for (x in if (all) items else items.take(first)) row(x)
    if (items.size > first) TextButton(onClick = { all = !all }) { Text(if (all) "Mostra meno" else "Mostra tutti (${items.size})") }
}

@Composable
private fun KV(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = valueColor)
    }
}

@Composable
private fun TableRow(cells: List<String>, weights: List<Float>, header: Boolean = false, colors: List<Color?> = emptyList()) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        cells.forEachIndexed { i, c ->
            Text(
                c,
                modifier = Modifier.weight(weights.getOrElse(i) { 1f }),
                style = if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
                color = colors.getOrNull(i) ?: if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (i == 0) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.End,
            )
        }
    }
}

/** The whole native brief, as LazyColumn items. */
fun LazyListScope.briefSections(d: JsonObject) {
    val sum = d["summary"]
    val eur = d["eur"].o()
    val charts = d["charts"]
    item(key = "kpis") { KpiSection(sum, eur, d["history_stats"]) }
    charts["timeline"]?.let { item(key = "timeline") { TimelineSection(it, d["history_stats"]) } }
    charts["dod"]?.let { item(key = "dod") { DodSection(it) } }
    d["calendar"].o()?.let { item(key = "calendar") { CalendarSection(it) } }
    if (d["benchmarks"].a().isNotEmpty()) item(key = "bench") { BenchSection(charts["bench"], d["benchmarks"].a()) }
    d["waterfall"]?.let { item(key = "waterfall") { WaterfallSection(it) } }
    d["contributions"].o()?.let { c -> item(key = "contrib") { ContribSection(c, charts["contrib"]) } }
    d["lots"].o()?.let { l -> item(key = "lots") { LotsSection(l) } }
    if (d["positions"].a().isNotEmpty()) item(key = "positions") { PositionsSection(d["positions"].a()) }
    if (d["allocation"].a().isNotEmpty()) item(key = "alloc") { AllocationSection(d["allocation"].a(), sum["total"].d()) }
    charts["income"]?.let { item(key = "income") { IncomeSection(it) } }
    d["geo"].o()?.let { g -> item(key = "geo") { GeoSection(g, sum["total"].d()) } }
    d["risk"].o()?.let { r -> item(key = "risk") { RiskSection(r, charts["hist"], sum["total"].d()) } }
    d["projection"].o()?.let { p -> item(key = "proj") { ProjectionSection(p, charts["fan"], sum) } }
    if (d["closed"].a().isNotEmpty()) item(key = "closed") { ClosedSection(d["closed"].a()) }
    if (d["cds"].a().isNotEmpty()) item(key = "cds") { CdSection(d["cds"].a()) }
    if (d["crypto"].a().isNotEmpty()) item(key = "crypto") { CryptoSection(d["crypto"].a()) }
    d["notes"].o()?.let { n -> item(key = "notes") { NotesSection(n) } }
}

@Composable
private fun KpiSection(s: JsonElement?, e: JsonObject?, h: JsonElement?) {
    var cur by rememberSaveable { mutableStateOf("usd") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (e != null) Segmented(listOf("usd" to "USD", "eur" to "EUR"), cur, { cur = it }, Modifier.fillMaxWidth())
        val tiles: List<Triple<String, String, Pair<String?, Double?>>> = if (cur == "usd" || e == null) listOf(
            Triple("Valore del portafoglio", usd(s["total"].d()), ("Ultimo giorno " + pct(h["last_ret"].d(), 2) + " al netto dei flussi") to h["last_ret"].d()),
            Triple("P&L totale", sUsd(s["total_pnl"].d()), (pct(ratio(s["total_pnl"].d(), s["net_contrib"].d())) + " su " + usd(s["net_contrib"].d()) + " versati · MWR " + pctU(s["mwr_total"].d()) + "/anno") to null),
            Triple("P&L aperto", sUsd(s["unrealized"].d()), "Non realizzato" to null),
            Triple("P&L chiuso", sUsd(s["realized"].d()), "Su ${s["n_realized"].d()?.toInt() ?: 0} linee vendute o scadute" to null),
            Triple("Dividendi e interessi", sUsd((s["dividends"].d() ?: 0.0) + (s["interest"].d() ?: 0.0)), ("Dividendi " + usd(s["dividends"].d()) + " · Interessi " + usd(s["interest"].d())) to null),
            Triple("Commissioni", sUsd(-(s["fees"].d() ?: 0.0)), ("Wrap ≈ " + pctU(s["wrap_fee_rate"].d(), 2) + "/anno") to null),
            Triple("VaR 95% 1g / 30g", usd(s["var95_1d"].d()) + " / " + usd(s["var95_30d"].d()), ("Parametrico " + usd(s["pvar95_1d"].d()) + " / " + usd(s["pvar95_30d"].d())) to null),
            Triple("Mediana gen " + (s["target_year"].s() ?: ""), usd(s["median"]["p50"].d()), (medianNote(s["median"])) to null),
        ) else listOf(
            Triple("Valore del portafoglio", Fmt.money(e["value"].d(), "EUR"), ("Ultimo giorno " + pct(e["last_ret"].d(), 2) + " · 1 € = " + Fmt.number(e["rate"].d(), 4) + " $") to e["last_ret"].d()),
            Triple("P&L totale", Fmt.signedMoney(e["total_pnl"].d(), "EUR"), (pct(ratio(e["total_pnl"].d(), e["contrib"].d())) + " su " + Fmt.money(e["contrib"].d(), "EUR") + " versati" + (e["mwr"].d()?.let { " · MWR " + pctU(it) + "/anno" } ?: "")) to null),
            Triple("P&L aperto", Fmt.signedMoney(e["unrealized"].d(), "EUR"), "Al cambio di ogni acquisto" to null),
            Triple("P&L chiuso", Fmt.signedMoney(e["realized"].d(), "EUR"), ("Effetto cambio sulla liquidità " + Fmt.signedMoney(e["fx_cash"].d(), "EUR")) to null),
            Triple("Dividendi e interessi", Fmt.signedMoney((e["dividends"].d() ?: 0.0) + (e["interest"].d() ?: 0.0), "EUR"), null to null),
            Triple("Commissioni", Fmt.signedMoney(-(e["fees"].d() ?: 0.0), "EUR"), null to null),
            Triple("VaR 95% 1g / 30g", Fmt.money(e["var95"].d(), "EUR") + " / " + Fmt.money(e["var95_21d"].d(), "EUR"), "Incluso il rischio EUR/USD" to null),
            Triple("Mediana gen " + (s["target_year"].s() ?: ""), Fmt.money(e["ref_p50"].d(), "EUR"), "Al cambio di oggi" to null),
        )
        for (pair in tiles.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, value, sub) in pair) {
                    val color = if (label.startsWith("P&L") || label.startsWith("Dividendi")) signColor(value.let { if (it.startsWith("+")) 1.0 else if (it.startsWith(Fmt.MINUS)) -1.0 else 0.0 }) else MaterialTheme.colorScheme.onSurface
                    StatTile(label, value, Modifier.weight(1f), sub = sub.first, valueColor = color, subColor = if (sub.second != null) signColor(sub.second) else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val w = s["winners"].a(); val l = s["losers"].a()
        if (w.isNotEmpty()) Muted("Migliori aperte: " + w.joinToString(", ") { it.at(0).s() + " " + sUsd(it.at(1).d()) } + if (l.isNotEmpty()) " · peggiori: " + l.joinToString(", ") { it.at(0).s() + " " + sUsd(it.at(1).d()) } else "")
    }
}

private fun ratio(a: Double?, b: Double?) = if (a != null && b != null && b != 0.0) a / b else null

private fun medianNote(m: JsonElement?): String {
    val amount = m["amount"].d() ?: 0.0
    val band = "5–95%: " + usd(m["p5"].d()) + "–" + usd(m["p95"].d())
    return if (amount == 0.0) "$band · nessun nuovo versamento" else "Con ${usd(amount)}/mese · $band · senza nuovi versamenti ${usd(m["p50_flat"].d())}"
}

@Composable
private fun TimelineSection(t: JsonElement, h: JsonElement?) {
    val c = MaterialTheme.colorScheme
    Section("Valore nel tempo") {
        Legend(listOf("Valore" to c.primary, "Versati netti" to c.onSurfaceVariant))
        LineChart(t["keys"].sl(), listOf(LineSeries("Valore", t["value"].dl(), c.primary, fill = true), LineSeries("Versati", t["contrib"].dl(), c.onSurfaceVariant, 1.5f, dashed = true)), keyFmt = ::dayLabel, zeroBased = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("1 mese", pct(h["ret_1m"].d()), Modifier.weight(1f), valueColor = signColor(h["ret_1m"].d()))
            StatTile("YTD", pct(h["ret_ytd"].d()), Modifier.weight(1f), valueColor = signColor(h["ret_ytd"].d()))
            StatTile("1 anno", pct(h["ret_1y"].d()), Modifier.weight(1f), valueColor = signColor(h["ret_1y"].d()))
        }
        KV("TWR totale / annuo", pct(h["twr_total"].d()) + " / " + pct(h["twr_ann"].d()))
        KV("Volatilità annua", pctU(h["vol_ann"].d()))
        KV("1 settimana · 3 mesi", pct(h["ret_1w"].d()) + " · " + pct(h["ret_3m"].d()))
        h["best"].a().takeIf { it.size >= 2 }?.let { KV("Giorno migliore", dayLabel(it[0].s() ?: "") + " " + pct(it[1].d(), 2), PortfolioThemeExtras.market.up) }
        h["worst"].a().takeIf { it.size >= 2 }?.let { KV("Giorno peggiore", dayLabel(it[0].s() ?: "") + " " + pct(it[1].d(), 2), PortfolioThemeExtras.market.down) }
    }
}

@Composable
private fun DodSection(t: JsonElement) {
    var days by rememberSaveable { mutableStateOf("60") }
    val keys = t["keys"].sl(); val ret = t["ret"].dl()
    val k = days.toInt().coerceAtMost(keys.size)
    val m = PortfolioThemeExtras.market
    Section("Rendimento giorno su giorno", startOpen = false) {
        Muted("Al netto dei versamenti e prelievi.")
        ChipRow(listOf("20" to "20 g", "60" to "60 g", "250" to "1 anno"), days, { days = it })
        BarChart(keys.takeLast(k), ret.takeLast(k), m.up, m.down, yFmt = { Fmt.pct(it, 1) }, keyFmt = ::dayLabel)
    }
}

/** Calendar of daily returns, month by month (12 at a time, back to the start), coloured by size and sign; tap a day. */
@Composable
private fun CalendarSection(c: JsonObject) {
    Section("Calendario dei rendimenti", startOpen = false) { CalendarGrid(c) }
}

@Composable
internal fun CalendarGrid(c: JsonObject) {
    val series = listOf("total" to "Totale", "ameriprise" to "Broker", "crypto" to "Crypto").filter { c[it.first] != null }
    var which by rememberSaveable { mutableStateOf("total") }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf(0) }
    val start = runCatching { LocalDate.parse(c["start"].s()) }.getOrNull() ?: return
    val s = c[which]
    val ret = s["ret"].dl(); val pnl = s["pnl"].dl()
    fun at(d: LocalDate): Pair<Double?, Double?> { val i = (d.toEpochDay() - start.toEpochDay()).toInt(); return ret.getOrNull(i) to pnl.getOrNull(i) }
    val end = start.plusDays((ret.size - 1).toLong())
    val totalMonths = ((YearMonth.from(end).year - YearMonth.from(start).year) * 12 + YearMonth.from(end).monthValue - YearMonth.from(start).monthValue + 1).coerceAtLeast(1)
    val pages = (totalMonths + 11) / 12
    val last = YearMonth.from(end).minusMonths(12L * page)
    val months = (0 until 12).map { last.minusMonths(11L - it) }.filter { !it.isBefore(YearMonth.from(start)) }
    val m = PortfolioThemeExtras.market
    val neutral = MaterialTheme.colorScheme.surfaceContainerHigh
    if (series.size > 1) Segmented(series, which, { which = it; picked = null }, Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { page++ }, enabled = page < pages - 1) { Text("‹ Precedenti") }
        Text(months.firstOrNull()?.let { "${MONTHS[it.monthValue - 1]} ${it.year} – ${MONTHS[months.last().monthValue - 1]} ${months.last().year}" } ?: "",
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        TextButton(onClick = { page-- }, enabled = page > 0) { Text("Successivi ›") }
    }
    Muted(picked?.let { iso -> val (r, p) = at(LocalDate.parse(iso)); dayLabel(iso) + ": " + (r?.let { pct(it, 2) } ?: "mercato chiuso") + (p?.let { " · " + sUsd(it) } ?: "") } ?: "Tocca un giorno per vedere rendimento e P&L.")
    for (row in months.chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (ym in row) {
                val days = (1..ym.lengthOfMonth()).map { ym.atDay(it) }
                val mret = days.mapNotNull { at(it).first }.fold(1.0) { acc, r -> acc * (1 + r) } - 1
                val mpnl = days.mapNotNull { at(it).second }.sum()
                Column(Modifier.weight(1f)) {
                    Text("${MONTHS[ym.monthValue - 1]} ${ym.year % 100}", style = MaterialTheme.typography.labelSmall)
                    Text(pct(mret) + " · " + compact(mpnl), style = MaterialTheme.typography.labelSmall, color = signColor(mret), maxLines = 1)
                    Canvas(Modifier.fillMaxWidth().aspectRatio(7f / 6f).pointerInput(ym, which) {
                        detectTapGestures { o ->
                            val cw = size.width / 7f; val ch = size.height / 6f
                            val first = ym.atDay(1).dayOfWeek.value - 1
                            val idx = (o.y / ch).toInt() * 7 + (o.x / cw).toInt() - first + 1
                            if (idx in 1..ym.lengthOfMonth()) picked = ym.atDay(idx).toString()
                        }
                    }) {
                        val cw = size.width / 7f; val ch = size.height / 6f
                        val first = ym.atDay(1).dayOfWeek.value - 1
                        for (d in days) {
                            val pos = first + d.dayOfMonth - 1
                            val r = at(d).first
                            val color = when {
                                r == null -> neutral.copy(alpha = 0.35f)
                                r >= 0 -> lerp(neutral, m.up, (0.25f + min(1f, (r / 0.02).toFloat()) * 0.75f))
                                else -> lerp(neutral, m.down, (0.25f + min(1f, (abs(r) / 0.02).toFloat()) * 0.75f))
                            }
                            drawRoundRect(color, Offset((pos % 7) * cw + 1, (pos / 7) * ch + 1), Size(cw - 2, ch - 2), CornerRadius(3f, 3f))
                            if (d.toString() == picked) drawRoundRect(Color.White, Offset((pos % 7) * cw + 1, (pos / 7) * ch + 1), Size(cw - 2, ch - 2), CornerRadius(3f, 3f), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
                        }
                    }
                }
            }
        }
    }
    Muted("Colore più intenso = movimento più grande (pieno da ±2% in su). Grigio: mercato chiuso.")
}

@Composable
private fun BenchSection(chart: JsonElement?, rows: List<JsonElement>) {
    val c = MaterialTheme.colorScheme
    val palette = listOf(c.primary, PortfolioThemeExtras.market.warn, c.onSurfaceVariant, PortfolioThemeExtras.market.up)
    Section("Confronto con un benchmark") {
        if (chart != null) {
            val series = chart["series"].a().mapIndexed { i, s -> LineSeries(s["name"].s() ?: "", s["values"].dl(), palette[i % palette.size], if (i == 0) 2.2f else 1.5f) }
            Legend(series.map { it.name to it.color })
            LineChart(chart["keys"].sl(), series, keyFmt = ::dayLabel, zeroBased = true)
        }
        Muted("Stessi flussi di cassa del conto, investiti nel benchmark.")
        TableRow(listOf("Portafoglio", "Oggi", "1 anno", "TWR/anno", "MWR"), listOf(2.2f, 1.3f, 1f, 1.1f, 1f), header = true)
        for (r in rows) {
            TableRow(listOf(r["name"].s() ?: "", usd(r["value_today"].d()), pct(r["y1"].d()), pct(r["ann"].d()), pct(r["mwr"].d())), listOf(2.2f, 1.3f, 1f, 1.1f, 1f))
            r["gap"].d()?.let { Muted("   conto meno benchmark: " + sUsd(it) + (if (r["reference"].b()) " · riferimento a pari rischio" else "") + (r["vol"].d()?.let { v -> " · vol " + pctU(v) } ?: "")) }
        }
    }
}

@Composable
private fun WaterfallSection(w: JsonElement) {
    val m = PortfolioThemeExtras.market
    val steps = w.a().map { Triple(it.at(0).s() ?: "", it.at(1).d() ?: 0.0, it.at(2).s() == "base") }
    Section("Da dove viene il P&L") {
        WaterfallChart(steps, MaterialTheme.colorScheme.primary, m.up, m.down, fmt = { compact(it) })
        for ((l, v, base) in steps) KV(l, if (base) usd(v) else sUsd(v), if (base) MaterialTheme.colorScheme.onSurface else signColor(v))
    }
}

private fun compact(v: Double) = io.github.brunohp89.portfolio.ui.charts.compact(v)

@Composable
private fun ContribSection(c: JsonObject, chart: JsonElement?) {
    val col = MaterialTheme.colorScheme
    val m = PortfolioThemeExtras.market
    Section("Contributi", startOpen = false) {
        KV("Totale investito (banca + crypto)", usd(c["total_usd"].d()) + " · " + Fmt.money(c["total_eur"].d(), "EUR"))
        KV("Broker / crypto", usd(c["ameriprise_usd"].d()) + " / " + usd(c["crypto_usd"].d()))
        KV("Dalla banca / verso la banca", usd(c["gross_in_usd"].d()) + " / " + usd(c["withdrawn_usd"].d()))
        KV("Quest'anno", usd(c["ytd_usd"].d()) + " · " + Fmt.money(c["ytd_eur"].d(), "EUR"))
        KV("Media mensile / annua", usd(c["avg_month_usd"].d()) + " / " + usd(c["avg_year_usd"].d()))
        KV("Ultimi 12 mesi", usd(c["l12_usd"].d()))
        c["plan"].o()?.let { p -> KV("Quest'anno vs piano", sUsd(p["ytd_gap"].d()), signColor(p["ytd_gap"].d())) }
        c["eff_rate"].d()?.let { KV("Cambio medio dei versamenti", "1 € = " + Fmt.number(it, 4) + " $ (oggi " + Fmt.number(c["rate_now"].d(), 4) + ")") }
        if (chart != null) {
            val keys = chart["keys"].sl()
            val am = chart["am"].dl(); val cr = chart["cr"].dl()
            Legend(listOf("Banca → broker" to col.primary, "Crypto" to m.warn, "Broker → banca" to m.down))
            StackedBarChart(keys, keys.indices.map { listOf(am[it] ?: 0.0, cr[it] ?: 0.0) }, listOf(col.primary, m.warn), listOf("Broker", "Crypto"),
                keyFmt = ::monthLabel, negative = m.down, xLabel = { i, k -> if (k.substring(5, 7) == "01" || i == 0) k.take(4) else null })
        }
        TableRow(listOf("Anno", "Dalla banca", "Verso banca", "Crypto", "Netto"), listOf(1f, 1.2f, 1.1f, 1f, 1.1f), header = true)
        for (y in c["years"].a()) TableRow(listOf(y["period"].s() ?: "", usd(y["am_in"].d()), usd(y["am_out"].d()), usd(y["cr"].d()), usd(y["net"].d())), listOf(1f, 1.2f, 1.1f, 1f, 1.1f))
        Text("Tutti i flussi", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
        Expandable(c["flows"].a().reversed(), 8) { f ->
            TableRow(listOf(dayLabel(f["date"].s() ?: ""), f["what"].s() ?: "", sUsd(f["usd"].d(), 2)), listOf(1.1f, 1.8f, 1.1f), colors = listOf(null, null, signColor(f["usd"].d())))
        }
    }
}

@Composable
private fun LotsSection(l: JsonObject) {
    val m = PortfolioThemeExtras.market
    val s = l["summary"]
    val lots = l["lots"].a()
    Section("Rendimento per versamento", startOpen = false) {
        KV("Versamenti seguiti", "${s["n"].d()?.toInt()} (${s["n_ameriprise"].d()?.toInt()} broker, ${s["n_crypto"].d()?.toInt()} crypto)")
        KV("In guadagno", "${s["n_up"].d()?.toInt()} su ${s["n_with_pct"].d()?.toInt()}")
        KV("Versato / valore oggi", usd(s["deposited"].d()) + " / " + usd(s["value"].d()))
        KV("Liquidità non investita", usd(s["cash"].d()))
        BarChart(lots.map { it["date"].s() ?: "" }, lots.map { it["pct"].d() }, m.up, m.down, yFmt = { Fmt.pct(it, 0) }, keyFmt = ::dayLabel,
            xLabel = { i, k -> if (i == 0 || k.take(4) != (lots.getOrNull(i - 1)?.get("date").s() ?: "").take(4)) k.take(4) else null })
        Expandable(lots.reversed(), 6) { x ->
            Column(Modifier.padding(vertical = 4.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(dayLabel(x["date"].s() ?: "") + " · " + (x["label"].s() ?: ""), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                    Text(pct(x["pct"].d()), style = MaterialTheme.typography.bodySmall, color = signColor(x["pct"].d()))
                }
                Muted("Versati ${usd(x["deposited"].d())} · oggi ${usd(x["value"].d())} · P&L ${sUsd(x["pnl"].d())}" + (x["irr"].d()?.let { " · " + pct(it) + "/anno" } ?: ""))
                Muted(x["composition"].s() ?: "")
            }
        }
    }
}

@Composable
private fun PositionsSection(rows: List<JsonElement>) {
    var sort by rememberSaveable { mutableStateOf("mv") }
    val sorted = when (sort) {
        "unreal" -> rows.sortedByDescending { it["unreal"].d() ?: 0.0 }
        "day" -> rows.sortedByDescending { abs(it["day_chg"].d() ?: 0.0) }
        else -> rows.sortedByDescending { it["mv"].d() ?: 0.0 }
    }
    Section("Posizioni", startOpen = false) {
        ChipRow(listOf("mv" to "Valore", "unreal" to "P&L", "day" to "Oggi"), sort, { sort = it })
        Expandable(sorted, 12) { r ->
            Column(Modifier.padding(vertical = 4.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r["symbol"].s() ?: "", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                        Muted((r["name"].s() ?: "") + " · " + (r["cls_label"].s() ?: ""), maxLines = 1)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(usd(r["mv"].d()), style = MaterialTheme.typography.bodyMedium)
                        Text(sUsd(r["unreal"].d()) + " (" + pct(r["unreal_pct"].d()) + ")", style = MaterialTheme.typography.bodySmall, color = signColor(r["unreal"].d()))
                    }
                }
                Muted("Oggi ${sUsd(r["day_chg"].d())} · 1 sett ${sUsd(r["chg_1w"].d())} · 1 mese ${sUsd(r["chg_1m"].d())}" +
                    ((r["dividends"].d() ?: 0.0).takeIf { it >= 0.5 }?.let { " · dividendi " + usd(it) } ?: "") + (r["px_note"].s()?.let { " · $it" } ?: ""))
            }
        }
    }
}

@Composable
private fun AllocationSection(items: List<JsonElement>, total: Double?) {
    Section("Allocazione") {
        HBars(items.map { val v = it.at(1).d() ?: 0.0; Triple(it.at(0).s() ?: "", v, usd(v) + " · " + pctU(ratio(v, total))) }, MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun IncomeSection(t: JsonElement) {
    val col = MaterialTheme.colorScheme
    val m = PortfolioThemeExtras.market
    val keys = t["keys"].sl()
    val div = t["div"].dl(); val cgd = t["cgd"].dl(); val int = t["int"].dl(); val fees = t["fees"].dl()
    Section("Proventi e commissioni per anno", startOpen = false) {
        Legend(listOf("Dividendi" to col.primary, "Distribuzioni" to m.up, "Interessi" to m.warn, "Commissioni" to m.down))
        StackedBarChart(keys, keys.indices.map { listOf(div[it] ?: 0.0, cgd[it] ?: 0.0, int[it] ?: 0.0, -(fees[it] ?: 0.0)) }, listOf(col.primary, m.up, m.warn, m.down),
            listOf("Div", "Distr", "Int", "Comm"), keyFmt = { it.take(4) }, xLabel = { _, k -> k.take(4) }, negative = m.down)
    }
}

@Composable
private fun GeoSection(g: JsonObject, total: Double?) {
    val countries = g["countries"].a()
    Section("Esposizione per paese", startOpen = false) {
        val us = countries.firstOrNull { it["code"].s() == "US" }?.get("share").d()
        if (us != null) KV("Stati Uniti / resto del mondo", pctU(us) + " / " + pctU(countries.sumOf { it["share"].d() ?: 0.0 } - us))
        KV("Non ripartito (fondi senza dettaglio)", usd(g["unallocated"].d()) + " · " + pctU(ratio(g["unallocated"].d(), total)))
        KV("Senza paese (oro, crypto)", usd(g["no_country"].d()) + " · " + pctU(ratio(g["no_country"].d(), total)))
        val top = countries.filter { (it["share"].d() ?: 0.0) >= 0.001 }
        HBars(top.take(15).map { Triple(it["name"].s() ?: "", it["mv"].d() ?: 0.0, pctU(it["share"].d(), 2)) }, MaterialTheme.colorScheme.primary)
        if (top.size > 15 || countries.size > top.size) {
            Expandable(countries.drop(15), 0) { c -> KV(c["name"].s() ?: "", usd(c["mv"].d()) + " · " + pctU(c["share"].d(), 2)) }
        }
        Muted("Per sede dell'emittente (rapporti N-PORT della SEC per i fondi), non per dove fanno i ricavi.")
    }
}

@Composable
private fun RiskSection(r: JsonObject, hist: JsonElement?, total: Double?) {
    val m = PortfolioThemeExtras.market
    Section("Rischio: Value at Risk") {
        TableRow(listOf("Orizzonte", "Storico 95%", "Param. 95%", "Storico 99%"), listOf(1.4f, 1.1f, 1.1f, 1.1f), header = true)
        for (row in r["table"].a()) {
            TableRow(listOf(row.at(0).s() ?: "", usd(row.at(1).d()), usd(row.at(2).d()), row.at(3).d()?.let { usd(it) } ?: "—"), listOf(1.4f, 1.1f, 1.1f, 1.1f))
        }
        KV("Expected shortfall 95% a 1 giorno", usd(r["hist_es95_1d"].d()))
        KV("Volatilità annua", pctU((r["vol_ann_pct"].d() ?: 0.0).let { if (it > 1) it / 100 else it }))
        r["worst_day"].o()?.let { KV("Giorno peggiore simulato", dayLabel(it["date"].s() ?: "") + " " + sUsd(it["pnl"].d()), m.down) }
        Muted("${r["n_days"].d()?.toInt() ?: 0} giorni di borsa sulle posizioni di oggi.")
        if (hist != null) {
            Text("Distribuzione del P&L giornaliero", style = MaterialTheme.typography.labelMedium)
            HistogramChart(hist["counts"].a().map { it.d()?.toInt() ?: 0 }, hist["edges"].dl().map { it ?: 0.0 }, hist["var"].d(), MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), m.down, m.warn)
        }
        Text("Cosa determina il VaR", style = MaterialTheme.typography.labelMedium)
        HBars(r["component"].a().map { val v = it["cvar"].d() ?: 0.0; Triple(it["symbol"].s() ?: "", maxOf(v, 0.0), usd(v) + " · " + pctU(it["share"].d()) + " · vol " + pctU(it["vol_ann"].d(), 0)) }, m.warn)
    }
}

@Composable
private fun ProjectionSection(p: JsonObject, fan: JsonElement?, s: JsonElement?) {
    val col = MaterialTheme.colorScheme
    Section("Proiezione a gennaio " + (s["target_year"].s() ?: "")) {
        if (fan != null) {
            Muted("Senza nuovi versamenti: mediana, 25–75% e 5–95%.")
            FanChart(fan["keys"].sl(), fan["band"].a().map { it.dl() }, col.primary.copy(alpha = 0.15f), col.primary.copy(alpha = 0.3f), col.primary)
        }
        TableRow(listOf("Scenario", "Mediana", "5%", "95%", "Reale"), listOf(1.8f, 1.1f, 1f, 1.1f, 1f), header = true)
        for (sc in p["scenarios"].a()) {
            TableRow(
                listOf((if (sc["reference"].b()) "• " else "") + (sc["label"].s() ?: ""), compact(sc["pct"]["p50"].d() ?: 0.0), compact(sc["pct"]["p5"].d() ?: 0.0), compact(sc["pct"]["p95"].d() ?: 0.0), compact(sc["real_p50"].d() ?: 0.0)),
                listOf(1.8f, 1.1f, 1f, 1.1f, 1f),
            )
        }
        p["fee_cost"].d()?.let { KV("Costo delle commissioni sulla mediana", usd(it)) }
        p["mix"].s()?.let { Muted("Mix usato: $it") }
        Muted("• = scenario di riferimento. Reale = al netto dell'inflazione (" + pctU(p["inflation"].d()) + "/anno).")
    }
}

@Composable
private fun ClosedSection(rows: List<JsonElement>) {
    Section("Posizioni chiuse", startOpen = false) {
        TableRow(listOf("Titolo", "Incassato", "Costo", "P&L"), listOf(1.1f, 1.2f, 1.2f, 1.1f), header = true)
        Expandable(rows, 10) { r ->
            TableRow(listOf(r["symbol"].s() ?: "", usd(r["proceeds"].d()), usd(r["cost"].d()), sUsd(r["pnl"].d())), listOf(1.1f, 1.2f, 1.2f, 1.1f), colors = listOf(null, null, null, signColor(r["pnl"].d())))
        }
    }
}

@Composable
private fun CdSection(rows: List<JsonElement>) {
    Section("Scala dei CD", startOpen = false) {
        TableRow(listOf("Scadenza", "Nominale", "Maturati", "Valore"), listOf(1.3f, 1.1f, 1f, 1.1f), header = true)
        for (c in rows) {
            TableRow(listOf(dayLabel(c["maturity"].s() ?: ""), usd(c["face"].d()), usd(c["accrued"].d()), usd(c["value"].d())), listOf(1.3f, 1.1f, 1f, 1.1f))
            Muted(c["name"].s() ?: "")
        }
        KV("Totale", usd(rows.sumOf { it["value"].d() ?: 0.0 }) + " (maturati " + usd(rows.sumOf { it["accrued"].d() ?: 0.0 }) + ")")
    }
}

@Composable
private fun CryptoSection(rows: List<JsonElement>) {
    Section("Wallet crypto", startOpen = false) {
        for (c in rows) {
            KV((c["symbol"].s() ?: "") + " · " + (c["account"].s() ?: ""), Fmt.qty(c["qty"].d()))
            Muted("Ricevute il " + dayLabel(c["date"].s() ?: "") + " a " + usd(c["unit_cost"].d(), 2) + " l'una" + (c["address"].s()?.let { " · $it" } ?: ""))
        }
    }
}

@Composable
private fun NotesSection(n: JsonObject) {
    Section("Dati e metodo", startOpen = false) {
        val warnings = n["warnings"].sl()
        Text("Avvisi", style = MaterialTheme.typography.labelMedium)
        if (warnings.isEmpty()) Muted("Nessuno.") else warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = PortfolioThemeExtras.market.warn) }
        Text("Note sui dati", style = MaterialTheme.typography.labelMedium)
        n["data"].sl().forEach { Muted("• $it") }
        n["reconciliation"].s()?.let { Muted(it) }
        n["files"].o()?.let { f -> Muted("Export letti: " + f.entries.joinToString(", ") { (k, v) -> "$k (${v.d()?.toInt()} righe)" }) }
    }
}

/** A chart of the brief drawn natively, by the key the page gives it ([cur] picks the currency where it matters). */
@Composable
internal fun BriefChart(key: String, d: JsonObject, cur: String?) {
    val charts = d["charts"]
    val c = MaterialTheme.colorScheme
    val m = PortfolioThemeExtras.market
    val total = d["summary"]["total"].d()
    when (key) {
        "timeline" -> charts["timeline"]?.let { t ->
            val pal = briefPalette()
            Legend(listOf("Valore del portafoglio" to pal.getValue("s1"), "Contributi netti" to c.onSurfaceVariant))
            LineChart(t["keys"].sl(), listOf(LineSeries("Valore", t["value"].dl(), pal.getValue("s1"), fill = true), LineSeries("Versati", t["contrib"].dl(), c.onSurfaceVariant, 1.5f, dashed = true)), keyFmt = ::dayLabel, zeroBased = true)
        }
        "dod" -> charts["dod"]?.let { t ->
            var days by rememberSaveable { mutableStateOf((t["default_days"].d()?.toInt() ?: 60).toString()) }
            val keys = t["keys"].sl(); val ret = t["ret"].dl()
            val k = (days.toIntOrNull() ?: 60).coerceAtMost(keys.size)
            ChipRow(listOf("20" to "20 g", "60" to "60 g", "120" to "6 mesi", "250" to "1 anno"), days, { days = it })
            BarChart(keys.takeLast(k), ret.takeLast(k), m.up, m.down, yFmt = { Fmt.pct(it, 1) }, keyFmt = ::dayLabel)
        }
        "calendar" -> d["calendar"].o()?.let { CalendarGrid(it) }
        "bench" -> charts["bench"]?.let { chart ->
            // Same colours as the brief (account s1, benchmarks s2..s4) and its table swatches
            val pal = briefPalette()
            val colors = listOf("s1", "s2", "s3", "s4").map { pal.getValue(it) }
            val all = chart["series"].a().mapIndexed { i, s -> LineSeries(s["name"].s() ?: "", s["values"].dl(), colors[i % colors.size], if (i == 0) 2.4f else 1.6f) }
            var mode by rememberSaveable { mutableStateOf("gap") }
            ChipRow(listOf("gap" to "Conto meno benchmark", "value" to "Valore"), mode, { mode = it })
            if (mode == "value" || all.size < 2) {
                Legend(all.map { it.name to it.color })
                LineChart(chart["keys"].sl(), all, keyFmt = ::dayLabel)
            } else {
                // The account's lead over each benchmark, day by day: above zero the account is ahead.
                val acc = all[0].values
                val gaps = all.drop(1).map { b -> LineSeries(b.name, acc.indices.map { i -> val a = acc[i]; val v = b.values.getOrNull(i); if (a != null && v != null) a - v else null }, b.color, 1.8f) }
                Legend(gaps.map { it.name to it.color })
                Muted("Sopra lo zero il conto è avanti rispetto al benchmark, sotto è indietro (stessi versamenti negli stessi giorni).")
                LineChart(chart["keys"].sl(), gaps, keyFmt = ::dayLabel, yFmt = { v -> (if (v >= 0) "+" else Fmt.MINUS) + compact(abs(v)) }, zeroLine = true)
            }
        }
        "waterfall" -> d["waterfall"]?.let { w ->
            val steps = w.a().map { Triple(it.at(0).s() ?: "", it.at(1).d() ?: 0.0, it.at(2).s() == "base") }
            WaterfallChart(steps, c.primary, m.up, m.down, fmt = { compact(it) })
        }
        "contrib" -> charts["contrib"]?.let { chart ->
            val keys = chart["keys"].sl()
            val eur = cur == "eur"
            val am = chart[if (eur) "am_eur" else "am"].dl(); val cr = chart[if (eur) "cr_eur" else "cr"].dl()
            val pal = briefPalette()
            Legend(listOf("Da banca ad Ameriprise" to pal.getValue("s1"), "Crypto investite" to pal.getValue("s2"), "Da Ameriprise a banca" to m.down))
            StackedBarChart(keys, keys.indices.map { listOf(am[it] ?: 0.0, cr[it] ?: 0.0) }, listOf(pal.getValue("s1"), pal.getValue("s2")), listOf("Broker", "Crypto"),
                keyFmt = ::monthLabel, negative = m.down, xLabel = { i, k -> if (k.substring(5, 7) == "01" || i == 0) k.take(4) else null })
        }
        "lots" -> d["lots"].o()?.let { l ->
            val lots = l["lots"].a()
            val field = if (cur == "eur") "pct_eur" else "pct"
            BarChart(lots.map { it["date"].s() ?: "" }, lots.map { it[field].d() }, m.up, m.down, yFmt = { Fmt.pct(it, 0) }, keyFmt = ::dayLabel,
                xLabel = { i, k -> if (i == 0 || k.take(4) != (lots.getOrNull(i - 1)?.get("date").s() ?: "").take(4)) k.take(4) else null })
        }
        "alloc" -> d["allocation"].a().takeIf { it.isNotEmpty() }?.let { items ->
            HBars(items.map { val v = it.at(1).d() ?: 0.0; Triple(it.at(0).s() ?: "", v, usd(v) + " · " + pctU(ratio(v, total))) }, c.primary)
        }
        "income" -> charts["income"]?.let { t ->
            val keys = t["keys"].sl()
            val div = t["div"].dl(); val cgd = t["cgd"].dl(); val int = t["int"].dl(); val fees = t["fees"].dl()
            val pal = briefPalette()
            Legend(listOf("Dividendi" to pal.getValue("s1"), "Distribuzioni di plusvalenze" to pal.getValue("s2"), "Interessi" to pal.getValue("s3"), "Commissioni" to pal.getValue("fee")))
            StackedBarChart(keys, keys.indices.map { listOf(div[it] ?: 0.0, cgd[it] ?: 0.0, int[it] ?: 0.0, -(fees[it] ?: 0.0)) }, listOf(pal.getValue("s1"), pal.getValue("s2"), pal.getValue("s3"), pal.getValue("fee")),
                listOf("Div", "Distr", "Int", "Comm"), keyFmt = { it.take(4) }, xLabel = { _, k -> k.take(4) }, negative = pal.getValue("fee"))
        }
        "hist" -> charts["hist"]?.let { hist ->
            HistogramChart(hist["counts"].a().map { it.d()?.toInt() ?: 0 }, hist["edges"].dl().map { it ?: 0.0 }, hist["var"].d(), c.primary.copy(alpha = 0.7f), m.down, m.warn)
            Muted("Barre rosse: giorni oltre il VaR 95%. Linea: VaR 95% a 1 giorno.")
        }
        "var" -> d["risk"]["component"].a().takeIf { it.isNotEmpty() }?.let { comp ->
            HBars(comp.map { val v = it["cvar"].d() ?: 0.0; Triple(it["symbol"].s() ?: "", maxOf(v, 0.0), usd(v) + " · " + pctU(it["share"].d()) + " · vol " + pctU(it["vol_ann"].d(), 0)) }, m.warn)
        }
        "fan" -> charts["fan"]?.let { fan ->
            Muted("Senza nuovi versamenti: mediana, 25–75% e 5–95%.")
            FanChart(fan["keys"].sl(), fan["band"].a().map { it.dl() }, c.primary.copy(alpha = 0.15f), c.primary.copy(alpha = 0.3f), c.primary)
        }
        else -> {}
    }
}
