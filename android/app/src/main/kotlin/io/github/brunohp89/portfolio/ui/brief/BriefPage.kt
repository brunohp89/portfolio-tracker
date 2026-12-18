package io.github.brunohp89.portfolio.ui.brief

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.ui.Segmented
import io.github.brunohp89.portfolio.ui.SurfaceCard
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.math.hypot

/*
 * The brief page as the brief itself shows it: brief_page.py (in the plugin) turns the HTML brief into
 * blocks (texts, figures, full tables, the world map), and this file draws them. Charts are drawn
 * natively from the brief's data (BriefChart). Blocks for one currency only follow the USD/EUR switch.
 */

/** The page: header with the KPI cards, then every section of the brief, in the brief's order. */
fun LazyListScope.briefPage(d: JsonObject, page: JsonObject, cur: String, setCur: (String) -> Unit) {
    val header = page["header"].o()
    item(key = "page-header") { PageHeader(header, cur, setCur) }
    page["sections"].a().forEachIndexed { i, s ->
        val title = s["title"].s() ?: ""
        item(key = "page-$i-$title") { PageSection(title, s["blocks"].a(), d, cur) }
    }
}

@Composable
internal fun PageHeader(h: JsonObject?, cur: String, setCur: (String) -> Unit) {
    if (h == null) return
    val kpis = h["kpis"].o()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        h["sub"].s()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        h["stamp"].s()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (kpis != null && kpis.containsKey("eur")) Segmented(listOf("usd" to "USD", "eur" to "EUR"), cur, setCur, Modifier.fillMaxWidth())
        val cards = (kpis?.get(cur) ?: kpis?.get("usd")).a()
        for (pair in cards.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in pair) {
                    SurfaceCard(Modifier.weight(1f), padding = PaddingValues(12.dp)) {
                        Text(k["l"].s() ?: "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(runs(k["v"]), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                        Text(k["s"].s() ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
        for (n in h["notes"].a()) if (visible(n, cur)) Block(n, null, cur)
    }
}

@Composable
internal fun PageSection(title: String, blocks: List<JsonElement>, d: JsonObject, cur: String) {
    var open by rememberSaveable(title) { mutableStateOf(true) }
    SurfaceCard(Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(painterResource(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right), contentDescription = if (open) "Comprimi" else "Espandi", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (b in blocks) if (visible(b, cur)) Block(b, d, cur)
        }
    }
}

private fun visible(b: JsonElement, cur: String) = b["cur"].s().let { it == null || it == cur }

@Composable
private fun Block(b: JsonElement, d: JsonObject?, cur: String) {
    when (b["t"].s()) {
        "p" -> {
            val cls = b["cls"].s() ?: ""
            val text = runs(b["runs"])
            if ("callout" in cls) {
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp))
            } else {
                Text(text, style = if ("small" in cls) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    color = if ("small" in cls) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
        }
        "h3" -> Text(b["text"].s() ?: "", style = MaterialTheme.typography.titleSmall)
        "stats" -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (r in b["rows"].a()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(r["k"].s() ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text(runs(r["v"]), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
        "table" -> WideTable(b)
        "details" -> {
            var open by rememberSaveable(b["summary"].s()) { mutableStateOf(false) }
            Column {
                Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(b["summary"].s() ?: "", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                if (open) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { for (x in b["blocks"].a()) if (visible(x, cur)) Block(x, d, cur) }
            }
        }
        "list" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (it in b["items"].a()) Row {
                Text("•  ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(runs(it), style = MaterialTheme.typography.bodySmall)
            }
        }
        "legend" -> GeoLegend(b["items"].a())
        "chart" -> if (d != null) BriefChart(b["key"].s() ?: "", d, b["cur"].s() ?: cur)
        "map" -> WorldMap(b)
    }
}

// ---------- text runs ----------

@Composable
private fun runs(r: JsonElement?): AnnotatedString {
    val m = PortfolioThemeExtras.market
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val geo = geoColors() + briefPalette()
    return buildAnnotatedString {
        for (run in r.a()) {
            val text = run.at(0).s() ?: ""
            val st = (run.at(1).s() ?: "").split(' ').toSet()
            val sw = st.firstOrNull { it.startsWith("sw:") }
            if (sw != null) {
                withStyle(SpanStyle(color = geo[sw.removePrefix("sw:")] ?: muted)) { append("■ ") }
                continue
            }
            val color = when {
                "pos" in st -> m.up
                "neg" in st -> m.down
                "muted" in st -> muted
                else -> Color.Unspecified
            }
            if ("sub" in st) append("\n")
            withStyle(SpanStyle(color = color, fontWeight = if ("strong" in st) FontWeight.SemiBold else null, fontSize = if ("sub" in st) 0.85.em else androidx.compose.ui.unit.TextUnit.Unspecified)) {
                append(text)
            }
        }
    }
}

private fun plain(cell: JsonElement?): String = cell["runs"].a().joinToString("") { it.at(0).s() ?: "" }

// ---------- tables ----------

/** A table with every column of the brief, scrolled sideways; tap a heading to sort by that column. */
@Composable
private fun WideTable(t: JsonElement) {
    val head = t["head"].a().map { it.a() }
    val body = t["rows"].a().map { it.a() }
    val foot = t["foot"].a().map { it.a() }
    val cols = (head + body + foot).maxOfOrNull { row -> row.sumOf { (it["span"].d()?.toInt() ?: 1) } } ?: 0
    if (cols == 0) return
    // Column widths from the longest line of each column (spanning cells left out).
    val widths: List<Dp> = remember(t) {
        val len = IntArray(cols)
        for (row in head + body + foot) {
            var c = 0
            for (cell in row) {
                val span = cell["span"].d()?.toInt() ?: 1
                if (span == 1 && c < cols) {
                    val longest = plain(cell).split('\n').maxOfOrNull { it.length } ?: 0
                    len[c] = maxOf(len[c], longest)
                }
                c += span
            }
        }
        len.map { (it * 6.8f + 14f).coerceIn(44f, 230f).dp }
    }
    val id = remember(t) { t.hashCode() }
    var sortCol by rememberSaveable(id) { mutableStateOf(-1) }
    var desc by rememberSaveable(id) { mutableStateOf(true) }
    val rows = remember(body, sortCol, desc) {
        if (sortCol < 0) body else {
            val key = { r: List<JsonElement> -> r.getOrNull(sortCol)?.let { sortKey(plain(it)) } }
            val numeric = body.all { r -> key(r)?.first != null || plain(r.getOrNull(sortCol)).let { it == "—" || it.isBlank() } }
            val cmp: Comparator<List<JsonElement>> = if (numeric) compareBy(nullsLast()) { r -> key(r)?.first?.let { if (desc) -it else it } }
            else compareBy { r -> plain(r.getOrNull(sortCol)).lowercase() }
            body.sortedWith(if (!numeric && desc) cmp.reversed() else cmp)
        }
    }
    var all by rememberSaveable(id) { mutableStateOf(false) }
    val shown = if (all || rows.size <= 25) rows else rows.take(25)
    val line = MaterialTheme.colorScheme.outlineVariant
    Column {
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Column {
                for (r in head) TRow(r, widths, header = true, onTap = { c -> if (body.size > 2) { if (sortCol == c) desc = !desc else { sortCol = c; desc = true } } }, sortCol = sortCol, desc = desc)
                HorizontalDivider(Modifier.width(widths.fold(0.dp) { a, w -> a + w }), color = line)
                for (r in shown) TRow(r, widths)
                if (foot.isNotEmpty()) {
                    HorizontalDivider(Modifier.width(widths.fold(0.dp) { a, w -> a + w }), color = line)
                    for (r in foot) TRow(r, widths, strong = true)
                }
            }
        }
        if (rows.size > 25) TextButton(onClick = { all = !all }) { Text(if (all) "Mostra meno" else "Mostra tutte (${rows.size})") }
    }
}

/** Number in a cell ("−$1,234", "12.5%", "0.2502") for sorting, or null for text. */
private fun sortKey(s: String): Pair<Double?, String> {
    val first = s.split('\n').first().trim()
    val n = first.replace('−', '-').replace(Regex("[$€,%+\\s]"), "").replace(Regex("[^0-9.\\-].*$"), "")
    return n.toDoubleOrNull() to first
}

@Composable
private fun TRow(cells: List<JsonElement>, widths: List<Dp>, header: Boolean = false, strong: Boolean = false, onTap: ((Int) -> Unit)? = null, sortCol: Int = -1, desc: Boolean = true) {
    Row(Modifier.padding(vertical = 4.dp)) {
        var c = 0
        for (cell in cells) {
            val span = cell["span"].d()?.toInt() ?: 1
            val w = (c until minOf(c + span, widths.size)).fold(0.dp) { a, i -> a + widths[i] }
            val col = c
            val numeric = cell["n"].b()
            val arrow = if (header && col == sortCol) (if (desc) " ↓" else " ↑") else ""
            Text(
                if (header) AnnotatedString(plain(cell) + arrow) else runs(cell["runs"]),
                modifier = Modifier.width(w).padding(horizontal = 4.dp).then(if (onTap != null) Modifier.clickable { onTap(col) } else Modifier),
                style = (if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall).copy(
                    fontFeatureSettings = "tnum", fontWeight = if (strong) FontWeight.SemiBold else null),
                color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textAlign = if (numeric) TextAlign.End else TextAlign.Start,
            )
            c += span
        }
    }
}

// ---------- world map ----------

/** The brief's own series colours (render.py --s1..--s5, --fee), light and dark, so charts, legends and table swatches agree. */
@Composable
internal fun briefPalette(): Map<String, Color> {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val hex = if (dark) mapOf("s1" to "#3987e5", "s2" to "#d95926", "s3" to "#199e70", "s4" to "#a07fe3", "s5" to "#e86a98", "fee" to "#7C8883")
    else mapOf("s1" to "#2a78d6", "s2" to "#eb6834", "s3" to "#1baf7a", "s4" to "#8a5cd1", "s5" to "#d6457a", "fee" to "#8A948F")
    return hex.mapValues { Color(android.graphics.Color.parseColor(it.value)) }
}

@Composable
private fun geoColors(): Map<String, Color> {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val hex = if (dark) listOf("#232825", "#1F3654", "#284E7D", "#346AAC", "#4687D8", "#77ABEC", "#AFD1FC")
    else listOf("#E6E9E7", "#D0E3FC", "#A6C7F1", "#74A7E8", "#4087DE", "#1B65B9", "#0E4786")
    return hex.mapIndexed { i, h -> "geo$i" to Color(android.graphics.Color.parseColor(h)) }.toMap()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeoLegend(items: List<JsonElement>) {
    val geo = geoColors()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (it in items) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(geo[it.at(0).s()] ?: Color.Gray, RoundedCornerShape(2.dp)))
            Text(" " + (it.at(1).s() ?: ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private class Shape(val path: Path?, val cx: Float, val cy: Float, val r: Float, val cls: String, val title: String?) {
    /** Hit test in view-box units (android Region on a scaled copy of the path). */
    fun contains(x: Float, y: Float): Boolean {
        if (path == null) return hypot(x - cx, y - cy) <= r + 3
        val p = android.graphics.Path(path.asAndroidPath())
        val m = android.graphics.Matrix().apply { setScale(4f, 4f) }
        p.transform(m)
        val b = android.graphics.RectF(); p.computeBounds(b, true)
        if (!b.contains(x * 4, y * 4)) return false
        val region = android.graphics.Region()
        region.setPath(p, android.graphics.Region(b.left.toInt() - 1, b.top.toInt() - 1, b.right.toInt() + 1, b.bottom.toInt() + 1))
        return region.contains((x * 4).toInt(), (y * 4).toInt())
    }
}

/** The brief's world map: countries coloured by exposure; tap a country for its value and positions. */
@Composable
private fun WorldMap(b: JsonElement) {
    val vb = b["viewBox"].dl().map { (it ?: 0.0).toFloat() }
    if (vb.size < 4 || vb[2] <= 0f || vb[3] <= 0f) return
    val shapes = remember(b) {
        b["shapes"].a().map { s ->
            val d = s["d"].s()
            Shape(d?.let { runCatching { PathParser().parsePathString(it).toPath() }.getOrNull() },
                (s["cx"].d() ?: 0.0).toFloat(), (s["cy"].d() ?: 0.0).toFloat(), (s["r"].d() ?: 0.0).toFloat(), s["c"].s() ?: "geo0", s["title"].s())
        }
    }
    val geo = geoColors()
    val stroke = MaterialTheme.colorScheme.surface
    val ink = MaterialTheme.colorScheme.onSurface
    var picked by remember(b) { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(vb[2] / vb[3]).pointerTaps { o, w ->
            val k = w / vb[2]
            val x = o.x / k + vb[0]; val y = o.y / k + vb[1]
            // dots first (small countries drawn on top), then the shapes
            val hit = shapes.indices.reversed().firstOrNull { shapes[it].title != null && shapes[it].path == null && shapes[it].contains(x, y) }
                ?: shapes.indices.firstOrNull { shapes[it].title != null && shapes[it].path != null && shapes[it].contains(x, y) }
            picked = hit
        }) {
            val k = size.width / vb[2]
            withTransform({ translate(-vb[0] * k, -vb[1] * k); scale(k, k, Offset.Zero) }) {
                for ((i, s) in shapes.withIndex()) {
                    val fill = geo[s.cls] ?: Color.Gray
                    if (s.path != null) {
                        drawPath(s.path, fill)
                        drawPath(s.path, if (i == picked) ink else stroke, style = Stroke(width = (if (i == picked) 1.6f else 0.4f)))
                    } else {
                        drawCircle(fill, s.r, Offset(s.cx, s.cy))
                        drawCircle(if (i == picked) ink else stroke, s.r, Offset(s.cx, s.cy), style = Stroke(width = if (i == picked) 1.6f else 0.6f))
                    }
                }
            }
        }
        Text(picked?.let { shapes[it].title } ?: "Tocca un paese per vedere valore e posizioni da cui arriva.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun Modifier.pointerTaps(onTap: (Offset, Float) -> Unit): Modifier =
    this.pointerInput(Unit) { detectTapGestures { o -> onTap(o, size.width.toFloat()) } }
