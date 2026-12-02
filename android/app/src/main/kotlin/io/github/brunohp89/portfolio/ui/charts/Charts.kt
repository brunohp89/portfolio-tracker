package io.github.brunohp89.portfolio.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunohp89.portfolio.ui.Muted
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Small native chart kit for the Brief: lines (with touch read-out), bars, stacked bars, waterfall,
 * fan, histogram, horizontal bars. Colours come from the theme; every chart shows its values on touch
 * or in labels, so colour is never the only cue.
 */

data class LineSeries(val name: String, val values: List<Double?>, val color: Color, val width: Float = 2f, val dashed: Boolean = false, val fill: Boolean = false)

/** "Nice" axis ticks between lo and hi (about n of them). */
fun niceTicks(lo: Double, hi: Double, n: Int = 4): List<Double> {
    if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return listOf(lo, hi)
    val raw = (hi - lo) / n
    val mag = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
    val start = floor(lo / step) * step
    val end = ceil(hi / step) * step
    val out = mutableListOf<Double>()
    var v = start
    while (v <= end + step / 2) { out += v; v += step }
    return out
}

/** Compact money for axes: 12k, 1,2M. */
fun compact(v: Double): String {
    val a = abs(v)
    val s = when {
        a >= 1e6 -> String.format(java.util.Locale.ITALY, "%.1fM", a / 1e6)
        a >= 1e3 -> String.format(java.util.Locale.ITALY, "%.0fk", a / 1e3)
        else -> String.format(java.util.Locale.ITALY, "%.0f", a)
    }
    return (if (v < 0) "−" else "") + "$" + s
}

@Composable
private fun axisStyle() = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun DrawScope.label(tm: TextMeasurer, text: String, x: Float, y: Float, style: TextStyle, alignEnd: Boolean = false, center: Boolean = false) {
    val r = tm.measure(text, style)
    val dx = when { alignEnd -> -r.size.width.toFloat(); center -> -r.size.width / 2f; else -> 0f }
    drawText(r, topLeft = Offset(x + dx, y - r.size.height / 2f))
}

/** Read-out row shown above a chart while a finger is on it. */
@Composable
private fun ReadOut(text: String?) {
    Box(Modifier.fillMaxWidth().heightIn(min = 18.dp)) {
        if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * Lines over a shared x axis ([keys], ISO dates). Touch and drag to read every series at a day.
 * [yFmt] formats axis labels and the read-out.
 */
@Composable
fun LineChart(
    keys: List<String>,
    series: List<LineSeries>,
    height: Dp = 220.dp,
    yFmt: (Double) -> String = ::compact,
    keyFmt: (String) -> String = { it },
    zeroBased: Boolean = false,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    var sel by remember(keys) { mutableStateOf<Int?>(null) }
    val n = keys.size
    val all = series.flatMap { it.values.filterNotNull() }
    if (n < 2 || all.isEmpty()) { Muted("Nessun dato"); return }
    val ticks = niceTicks(if (zeroBased) min(0.0, all.min()) else all.min(), all.max())
    val lo = ticks.first(); val hi = ticks.last()
    ReadOut(sel?.let { i -> keyFmt(keys[i]) + "  " + series.joinToString("  ") { s -> s.name + " " + (s.values.getOrNull(i)?.let(yFmt) ?: "—") } })
    Canvas(
        Modifier.fillMaxWidth().height(height)
            .pointerInput(keys) {
                val left = 52.dp.toPx()
                fun idx(x: Float) = (((x - left) / (size.width - left)) * (n - 1)).toInt().coerceIn(0, n - 1)
                detectDragGestures(onDragStart = { sel = idx(it.x) }, onDragEnd = { }, onDragCancel = { sel = null }) { ch, _ -> sel = idx(ch.position.x) }
            }
            .pointerInput(keys) {
                val left = 52.dp.toPx()
                detectTapGestures { o -> sel = (((o.x - left) / (size.width - left)) * (n - 1)).toInt().coerceIn(0, n - 1) }
            },
    ) {
        val left = 52.dp.toPx(); val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        fun x(i: Int) = left + w * i / (n - 1)
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        // Year (or first/last) labels on the x axis.
        var lastYear = ""
        val step = max(1, n / 6)
        for (i in 0 until n) {
            val yr = keys[i].take(4)
            if (yr != lastYear && (i == 0 || keys[i - 1].take(4) != yr)) {
                if (i == 0 || i % step < n / 12 + 1) label(tm, yr, x(i), size.height - bottom / 2, style, center = i != 0)
                lastYear = yr
            }
        }
        for (s in series.asReversed()) {
            val path = Path()
            var started = false
            s.values.forEachIndexed { i, v ->
                if (v == null) { started = false; return@forEachIndexed }
                if (!started) { path.moveTo(x(i), y(v)); started = true } else path.lineTo(x(i), y(v))
            }
            if (s.fill) {
                val area = Path().apply { addPath(path); lineTo(x(n - 1), y(lo)); lineTo(x(0), y(lo)); close() }
                drawPath(area, s.color.copy(alpha = 0.12f))
            }
            drawPath(path, s.color, style = Stroke(width = s.width.dp.toPx(), pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null, cap = StrokeCap.Round))
        }
        sel?.let { i -> drawLine(grid.copy(alpha = 1f), Offset(x(i), top), Offset(x(i), top + h), 1.5f) }
    }
}

/** Vertical bars, one per key, coloured by sign; touch to read a bar. */
@Composable
fun BarChart(
    keys: List<String>,
    values: List<Double?>,
    up: Color,
    down: Color,
    height: Dp = 180.dp,
    yFmt: (Double) -> String = ::compact,
    keyFmt: (String) -> String = { it },
    xLabel: (Int, String) -> String? = { i, k -> if (i == 0 || i == keys.size - 1) keyFmt(k) else null },
    barColor: ((Int, Double) -> Color)? = null,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    var sel by remember(keys) { mutableStateOf<Int?>(null) }
    val vals = values.filterNotNull()
    if (keys.isEmpty() || vals.isEmpty()) { Muted("Nessun dato"); return }
    val ticks = niceTicks(min(0.0, vals.min()), max(0.0, vals.max()))
    val lo = ticks.first(); val hi = ticks.last()
    ReadOut(sel?.let { i -> keyFmt(keys[i]) + "  " + (values[i]?.let(yFmt) ?: "—") })
    Canvas(Modifier.fillMaxWidth().height(height).pointerInput(keys) {
        val left = 52.dp.toPx()
        val n = keys.size
        detectTapGestures { o -> sel = (((o.x - left) / (size.width - left)) * n).toInt().coerceIn(0, n - 1) }
    }.pointerInput(keys) {
        val left = 52.dp.toPx()
        val n = keys.size
        detectDragGestures(onDragStart = { sel = (((it.x - left) / (size.width - left)) * n).toInt().coerceIn(0, n - 1) }) { ch, _ ->
            sel = (((ch.position.x - left) / (size.width - left)) * n).toInt().coerceIn(0, n - 1)
        }
    }) {
        val left = 52.dp.toPx(); val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        val n = keys.size
        val bw = w / n
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        values.forEachIndexed { i, v ->
            if (v == null) return@forEachIndexed
            val x0 = left + i * bw + bw * 0.12f
            val t = y(max(v, 0.0)); val b = y(min(v, 0.0))
            val c = barColor?.invoke(i, v) ?: if (v >= 0) up else down
            drawRoundRect(if (sel == null || sel == i) c else c.copy(alpha = 0.45f), Offset(x0, t), Size(max(bw * 0.76f, 1f), max(b - t, 1.5f)), CornerRadius(2f, 2f))
            xLabel(i, keys[i])?.let { label(tm, it, x0 + bw * 0.38f, size.height - bottom / 2, style, center = true) }
        }
    }
}

/** Stacked bars (positive parts stacked, a negative part drawn below zero). */
@Composable
fun StackedBarChart(
    keys: List<String>,
    stacks: List<List<Double>>,
    colors: List<Color>,
    names: List<String>,
    height: Dp = 180.dp,
    yFmt: (Double) -> String = ::compact,
    keyFmt: (String) -> String = { it },
    xLabel: (Int, String) -> String? = { i, k -> if (i == 0 || i == keys.size - 1) keyFmt(k) else null },
    negative: Color? = null,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    var sel by remember(keys) { mutableStateOf<Int?>(null) }
    if (keys.isEmpty()) { Muted("Nessun dato"); return }
    val tops = stacks.map { s -> s.filter { it > 0 }.sum() }
    val bots = stacks.map { s -> s.filter { it < 0 }.sum() }
    val ticks = niceTicks(min(0.0, bots.minOrNull() ?: 0.0), max(1.0, tops.maxOrNull() ?: 1.0))
    val lo = ticks.first(); val hi = ticks.last()
    ReadOut(sel?.let { i -> keyFmt(keys[i]) + "  " + names.indices.joinToString("  ") { j -> names[j] + " " + yFmt(stacks[i].getOrElse(j) { 0.0 }) } })
    Canvas(Modifier.fillMaxWidth().height(height).pointerInput(keys) {
        val left = 52.dp.toPx(); val n = keys.size
        detectTapGestures { o -> sel = (((o.x - left) / (size.width - left)) * n).toInt().coerceIn(0, n - 1) }
    }) {
        val left = 52.dp.toPx(); val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        val n = keys.size
        val bw = w / n
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        stacks.forEachIndexed { i, s ->
            val x0 = left + i * bw + bw * 0.12f
            var base = 0.0
            var neg = 0.0
            s.forEachIndexed { j, v ->
                if (v > 0) {
                    drawRect(colors[j % colors.size].let { if (sel == null || sel == i) it else it.copy(alpha = 0.45f) }, Offset(x0, y(base + v)), Size(max(bw * 0.76f, 1f), max(y(base) - y(base + v), 1f)))
                    base += v
                } else if (v < 0) {
                    drawRect((negative ?: colors[j % colors.size]), Offset(x0, y(neg)), Size(max(bw * 0.76f, 1f), max(y(neg + v) - y(neg), 1f)))
                    neg += v
                }
            }
            xLabel(i, keys[i])?.let { label(tm, it, x0 + bw * 0.38f, size.height - bottom / 2, style, center = true) }
        }
    }
}

/** Waterfall: (label, value, isBase). Base bars start from the axis, the others float from the running total. */
@Composable
fun WaterfallChart(steps: List<Triple<String, Double, Boolean>>, base: Color, up: Color, down: Color, height: Dp = 220.dp, fmt: (Double) -> String) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val fg = MaterialTheme.colorScheme.onSurface
    if (steps.isEmpty()) return
    var run = 0.0
    val bars = steps.map { (l, v, b) -> if (b) { run = v; Triple(l, 0.0 to v, b) } else { val a = run; run += v; Triple(l, a to run, b) } }
    val hiV = bars.maxOf { max(it.second.first, it.second.second) }
    val loV = bars.filter { !it.third }.minOfOrNull { min(it.second.first, it.second.second) } ?: 0.0
    val ticks = niceTicks(loV * 0.9, hiV * 1.04)
    val lo = ticks.first(); val hi = ticks.last()
    Canvas(Modifier.fillMaxWidth().height(height)) {
        val left = 48.dp.toPx(); val bottom = 34.dp.toPx(); val top = 16.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        val bw = w / bars.size
        fun y(v: Double) = top + h * (1 - ((v.coerceIn(lo, hi) - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, compact(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        bars.forEachIndexed { i, (l, ab, isBase) ->
            val (a, b) = ab
            val x0 = left + i * bw + bw * 0.14f
            val t = y(max(a, b)); val bt = y(min(a, b))
            val c = if (isBase) base else if (b >= a) up else down
            drawRoundRect(c, Offset(x0, t), Size(bw * 0.72f, max(bt - t, 1.5f)), CornerRadius(3f, 3f))
            label(tm, fmt(if (isBase) b else b - a), x0 + bw * 0.36f, t - 7.dp.toPx(), style.copy(color = fg, fontSize = 9.sp), center = true)
            val short = l.split(" ").take(2).joinToString(" ")
            label(tm, short, x0 + bw * 0.36f, size.height - bottom / 2, style.copy(fontSize = 8.5.sp), center = true)
        }
        label(tm, "L'asse parte da ${compact(lo)}", left, 6.dp.toPx(), style)
    }
}

/** Projection fan: per year the 5th, 25th, 50th, 75th and 95th percentile. */
@Composable
fun FanChart(years: List<String>, band: List<List<Double?>>, outer: Color, inner: Color, median: Color, height: Dp = 220.dp) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    var sel by remember(years) { mutableStateOf<Int?>(null) }
    val n = years.size
    if (n < 2 || band.size != n || band.any { it.size < 5 }) { Muted("Nessun dato"); return }
    val hiV = band.maxOf { it.getOrNull(4) ?: 0.0 }
    val ticks = niceTicks(0.0, hiV)
    val hi = ticks.last()
    ReadOut(sel?.let { i -> "gen ${years[i].take(4)}: mediana ${compact(band[i][2] ?: 0.0)} · 25–75% ${compact(band[i][1] ?: 0.0)}–${compact(band[i][3] ?: 0.0)} · 5–95% ${compact(band[i][0] ?: 0.0)}–${compact(band[i][4] ?: 0.0)}" })
    Canvas(Modifier.fillMaxWidth().height(height).pointerInput(years) {
        val left = 52.dp.toPx()
        detectTapGestures { o -> sel = (((o.x - left) / (size.width - left)) * (n - 1) + 0.5f).toInt().coerceIn(0, n - 1) }
    }.pointerInput(years) {
        val left = 52.dp.toPx()
        detectDragGestures(onDragStart = { sel = (((it.x - left) / (size.width - left)) * (n - 1) + 0.5f).toInt().coerceIn(0, n - 1) }) { ch, _ ->
            sel = (((ch.position.x - left) / (size.width - left)) * (n - 1) + 0.5f).toInt().coerceIn(0, n - 1)
        }
    }) {
        val left = 52.dp.toPx(); val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val w = size.width - left; val h = size.height - bottom - top
        fun x(i: Int) = left + w * i / (n - 1)
        fun y(v: Double?) = top + h * (1 - ((v ?: 0.0) / hi)).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, compact(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        fun area(a: Int, b: Int, c: Color) {
            val p = Path()
            band.forEachIndexed { i, q -> if (i == 0) p.moveTo(x(i), y(q[a])) else p.lineTo(x(i), y(q[a])) }
            for (i in n - 1 downTo 0) p.lineTo(x(i), y(band[i][b]))
            p.close()
            drawPath(p, c)
        }
        area(0, 4, outer)
        area(1, 3, inner)
        val m = Path()
        band.forEachIndexed { i, q -> if (i == 0) m.moveTo(x(i), y(q[2])) else m.lineTo(x(i), y(q[2])) }
        drawPath(m, median, style = Stroke(2.dp.toPx()))
        for (i in 0 until n) if (i == 0 || i == n - 1 || (years[i].take(4).toIntOrNull() ?: 1) % 10 == 0) label(tm, years[i].take(4), x(i), size.height - bottom / 2, style, center = true)
        sel?.let { drawLine(grid, Offset(x(it), top), Offset(x(it), top + h), 1.5f) }
    }
}

/** Histogram of daily P&L with the VaR line. */
@Composable
fun HistogramChart(counts: List<Int>, edges: List<Double>, varLine: Double?, normal: Color, tail: Color, marker: Color, height: Dp = 170.dp) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    if (counts.isEmpty() || edges.size != counts.size + 1) { Muted("Nessun dato"); return }
    val mx = counts.max().coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(height)) {
        val bottom = 18.dp.toPx(); val top = 14.dp.toPx(); val pad = 8.dp.toPx()
        val w = size.width - 2 * pad; val h = size.height - bottom - top
        val lo = edges.first(); val hi = edges.last()
        fun x(v: Double) = pad + w * ((v - lo) / (hi - lo)).toFloat()
        counts.forEachIndexed { i, c ->
            if (c == 0) return@forEachIndexed
            val x0 = x(edges[i]) + 1; val x1 = x(edges[i + 1]) - 1
            val ht = h * c / mx
            drawRect(if (varLine != null && edges[i + 1] <= varLine) tail else normal, Offset(x0, top + h - ht), Size(max(x1 - x0, 1f), ht))
        }
        if (varLine != null) {
            drawLine(marker, Offset(x(varLine), top), Offset(x(varLine), top + h), 2f)
            label(tm, "VaR 95% " + compact(varLine), x(varLine) - 4.dp.toPx(), top - 4.dp.toPx(), style, alignEnd = true)
        }
        for (v in listOf(lo, 0.0, hi)) label(tm, compact(v), x(v), size.height - bottom / 2, style, center = true)
    }
}

/** Horizontal bars with a label and a value text; [fraction] in 0..1 of the widest bar. */
@Composable
fun HBars(items: List<Triple<String, Double, String>>, color: Color, maxValue: Double? = null) {
    val mx = maxValue ?: items.maxOfOrNull { abs(it.second) } ?: 1.0
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, v, text) in items) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Box(Modifier.fillMaxWidth((abs(v) / mx).toFloat().coerceIn(0f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
                }
            }
        }
    }
}

/** Legend row: coloured squares and names. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Legend(items: List<Pair<String, Color>>) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 2.dp)) {
        for ((name, c) in items) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(c))
                Text(name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
