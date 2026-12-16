package io.github.brunohp89.portfolio.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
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
import androidx.compose.ui.graphics.drawscope.clipRect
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


// ---------- shared interaction: window, period chips, gestures, read-out ----------

private val MONTHS_IT = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")

/** ISO day of a key: "2026-12-14", "2026-12" (month) or "2026" (year); null for other keys. */
private fun keyDay(k: String): java.time.LocalDate? = runCatching {
    when {
        k.length >= 10 -> java.time.LocalDate.parse(k.take(10))
        k.length == 7 -> java.time.LocalDate.parse("$k-01")
        k.length == 4 -> java.time.LocalDate.parse("$k-01-01")
        else -> null
    }
}.getOrNull()

/** The visible part of a chart (indices, fractional), the chosen period and the selected index. */
private class ChartWindow(val n: Int, initialFrom: Float) {
    var from by mutableStateOf(initialFrom)
    var to by mutableStateOf((n - 1).toFloat())
    var period by mutableStateOf("")
    var sel by mutableStateOf<Int?>(null)
    val i0 get() = floor(from).toInt().coerceIn(0, n - 1)
    val i1 get() = ceil(to).toInt().coerceIn(i0, n - 1)
}

private val PERIOD_DAYS = mapOf("1M" to 31L, "3M" to 92L, "6M" to 183L, "1A" to 366L, "3A" to 1096L)

private fun ChartWindow.setPeriod(p: String, keys: List<String>) {
    period = p; sel = null
    to = (n - 1).toFloat()
    val days = PERIOD_DAYS[p]
    val last = keyDay(keys.last())
    from = if (days == null || last == null) 0f else {
        val cut = last.minusDays(days)
        keys.indexOfFirst { k -> keyDay(k)?.let { !it.isBefore(cut) } == true }.coerceAtLeast(0).toFloat()
    }
    // A window narrower than a few points is not useful: keep at least 3
    if (to - from < 2f) from = (to - 2f).coerceAtLeast(0f)
}

@Composable
private fun rememberWindow(keys: List<String>, initial: String?): ChartWindow {
    return remember(keys) { ChartWindow(keys.size, 0f).also { w -> if (initial != null && keys.isNotEmpty()) w.setPeriod(initial, keys) else w.period = "MAX" } }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PeriodChips(w: ChartWindow, keys: List<String>, choices: List<String>) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (p in choices) {
            val on = w.period == p
            Text(
                if (p == "MAX") "Max" else p,
                style = MaterialTheme.typography.labelMedium,
                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(999.dp))
                    .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                    .pointerInput(p, keys) { detectTapGestures { w.setPeriod(p, keys) } }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/** Read-out above a chart: the selection in colour, or a hint while nothing is selected. */
@Composable
private fun Readout(text: androidx.compose.ui.text.AnnotatedString?, zoomable: Boolean) {
    Box(Modifier.fillMaxWidth().heightIn(min = 18.dp)) {
        if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        else Text(if (zoomable) "Trascina di lato per leggere i valori · pizzica per lo zoom" else "Tocca o trascina di lato per leggere i valori",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "■ name value" in the series colour, for read-outs. */
private fun androidx.compose.ui.text.AnnotatedString.Builder.part(color: Color, name: String, value: String) {
    append("   ")
    withStyle(androidx.compose.ui.text.SpanStyle(color = color)) { append("■ ") }
    append("$name ")
    withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(value) }
}

/**
 * Gestures shared by the charts: a sideways drag moves the selection, a tap selects (again: clears),
 * two fingers zoom and pan when [zoomable]; an up-and-down drag is left to the page, which scrolls.
 * [index] maps an x position to an index; [left] is where the plot starts.
 */
private fun Modifier.chartGestures(w: ChartWindow, key: Any, zoomable: Boolean, index: (Float, Float) -> Int, left: Float): Modifier =
    this.pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val slop = 8.dp.toPx()
            var mode = 0 // 0 undecided, 1 select, 2 pinch, 3 page scroll
            var last = down.position
            do {
                val ev = awaitPointerEvent()
                val pressed = ev.changes.filter { it.pressed }
                if (pressed.size >= 2 && zoomable) {
                    mode = 2
                    val width = size.width - left
                    val zoom = ev.calculateZoom(); val pan = ev.calculatePan(); val c = ev.calculateCentroid()
                    val span = w.to - w.from
                    val at = ((c.x - left) / width).coerceIn(0f, 1f)
                    val anchor = w.from + at * span
                    val ns = (span / zoom).coerceIn(minOf(4f, (w.n - 1).toFloat()), (w.n - 1).toFloat())
                    var nf = anchor - at * ns - pan.x / width * ns
                    nf = nf.coerceIn(0f, (w.n - 1) - ns)
                    w.from = nf; w.to = nf + ns; w.period = ""
                    ev.changes.forEach { it.consume() }
                } else if (pressed.size == 1 && mode != 2) {
                    val ch = pressed[0]
                    val d = ch.position - down.position
                    if (mode == 0 && (abs(d.x) > slop || abs(d.y) > slop)) mode = if (abs(d.x) > abs(d.y)) 1 else 3
                    if (mode == 1) { w.sel = index(ch.position.x, size.width.toFloat()); ch.consume() }
                    last = ch.position
                }
            } while (ev.changes.any { it.pressed })
            if (mode == 0) { val i = index(last.x, size.width.toFloat()); w.sel = if (w.sel == i) null else i }
        }
    }

/** Date labels for a window: years over long spans, months over short ones, never closer than [minGap]. */
private fun DrawScope.dateLabels(tm: TextMeasurer, keys: List<String>, i0: Int, i1: Int, x: (Int) -> Float, yPos: Float, style: TextStyle, minGap: Float) {
    val days = keyDay(keys[i1])?.let { b -> keyDay(keys[i0])?.let { a -> java.time.temporal.ChronoUnit.DAYS.between(a, b) } } ?: 0L
    val short = days < 400
    var lastLab = ""; var lastX = -1e9f
    for (i in i0..i1) {
        val d = keyDay(keys[i]) ?: continue
        val lab = if (short) "${d.year}-${d.monthValue}" else "${d.year}"
        if (lab == lastLab) continue
        lastLab = lab
        val xx = x(i)
        if (xx - lastX < minGap) continue
        val text = if (short) MONTHS_IT[d.monthValue - 1] + (if (d.monthValue == 1) " " + (d.year % 100) else "") else "${d.year}"
        label(tm, text, xx, yPos, style, center = true)
        lastX = xx
    }
}

/**
 * Lines over a shared x axis ([keys], ISO dates), interactive: period chips (when [periods]), pinch to
 * zoom, a crosshair moved by dragging sideways with a dot on each series and a coloured read-out. The
 * value axis fits the visible window. [yFmt] formats axis labels and the read-out.
 */
@Composable
fun LineChart(
    keys: List<String>,
    series: List<LineSeries>,
    height: Dp = 220.dp,
    yFmt: (Double) -> String = ::compact,
    keyFmt: (String) -> String = { it },
    zeroBased: Boolean = false,
    periods: Boolean = true,
    zeroLine: Boolean = false,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val n = keys.size
    if (n < 2 || series.all { s -> s.values.all { it == null } }) { Muted("Nessun dato"); return }
    val w = rememberWindow(keys, null)
    if (periods) PeriodChips(w, keys, listOf("3M", "6M", "1A", "3A", "MAX"))
    val i0 = w.i0; val i1 = w.i1
    val visible = series.flatMap { s -> (i0..i1).mapNotNull { s.values.getOrNull(it) } }
    if (visible.isEmpty()) { Muted("Nessun dato nel periodo"); return }
    val lo0 = visible.min(); val hi0 = visible.max()
    val ticks = niceTicks(if ((zeroBased && w.period == "MAX") || zeroLine) min(0.0, lo0) else lo0, if (zeroLine) max(0.0, hi0) else hi0)
    val lo = ticks.first(); val hi = ticks.last().takeIf { it > lo } ?: (lo + 1)
    Readout(w.sel?.let { i -> androidx.compose.ui.text.buildAnnotatedString { append(keyFmt(keys[i])); for (s in series) part(s.color, s.name, s.values.getOrNull(i)?.let(yFmt) ?: "—") } }, true)
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { 52.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, keys, true, { x, width ->
        kotlin.math.round(w.from + ((x - left) / (width - left)).coerceIn(0f, 1f) * (w.to - w.from)).toInt().coerceIn(0, n - 1)
    }, left)) {
        val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val pw = size.width - left; val h = size.height - bottom - top
        val span = (w.to - w.from).coerceAtLeast(1e-3f)
        fun x(i: Int) = left + pw * (i - w.from) / span
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            if (t < lo || t > hi) continue
            drawLine(if (zeroLine && t == 0.0) ink.copy(alpha = 0.5f) else grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        dateLabels(tm, keys, i0, i1, ::x, size.height - bottom / 2, style, 44.dp.toPx())
        clipRect(left, 0f, size.width, size.height) {
            for (s in series.asReversed()) {
                val path = Path()
                var started = false
                for (i in i0..i1) {
                    val v = s.values.getOrNull(i)
                    if (v == null) { started = false; continue }
                    if (!started) { path.moveTo(x(i), y(v)); started = true } else path.lineTo(x(i), y(v))
                }
                if (s.fill) drawPath(Path().apply { addPath(path); lineTo(x(i1), y(lo)); lineTo(x(i0), y(lo)); close() }, s.color.copy(alpha = 0.12f))
                drawPath(path, s.color, style = Stroke(width = s.width.dp.toPx(), pathEffect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null, cap = StrokeCap.Round))
            }
            w.sel?.let { i ->
                drawLine(ink.copy(alpha = 0.6f), Offset(x(i), top), Offset(x(i), top + h), 1.5f)
                for (s in series) s.values.getOrNull(i)?.let { v ->
                    drawCircle(s.color, 4.5.dp.toPx(), Offset(x(i), y(v)))
                    drawCircle(Color.White, 2.dp.toPx(), Offset(x(i), y(v)))
                }
            }
        }
    }
}

/**
 * Vertical bars, one per key, coloured by sign. Interactive like [LineChart]: drag sideways to read a
 * bar, pinch to zoom; [periods] adds period chips (date keys), [initialPeriod] the first window.
 */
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
    periods: List<String> = emptyList(),
    initialPeriod: String? = null,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val n = keys.size
    if (n == 0 || values.all { it == null }) { Muted("Nessun dato"); return }
    val w = rememberWindow(keys, initialPeriod)
    val zoomable = n > 12
    if (periods.isNotEmpty()) PeriodChips(w, keys, periods)
    val i0 = w.i0; val i1 = w.i1
    val vis = (i0..i1).mapNotNull { values.getOrNull(it) }
    val ticks = niceTicks(min(0.0, vis.minOrNull() ?: 0.0), max(0.0, vis.maxOrNull() ?: 1.0))
    val lo = ticks.first(); val hi = ticks.last().takeIf { it > lo } ?: (lo + 1)
    Readout(w.sel?.let { i ->
        androidx.compose.ui.text.buildAnnotatedString {
            append(keyFmt(keys[i]) + "  ")
            val v = values.getOrNull(i)
            withStyle(androidx.compose.ui.text.SpanStyle(color = if (v == null) Color.Unspecified else barColor?.invoke(i, v) ?: if (v >= 0) up else down, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(v?.let(yFmt) ?: "—") }
        }
    }, zoomable)
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { 52.dp.toPx() }
    val count = { (w.to - w.from + 1f).coerceAtLeast(1f) }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, keys, zoomable, { x, width ->
        (w.from + ((x - left) / (width - left)).coerceIn(0f, 0.9999f) * count()).toInt().coerceIn(0, n - 1)
    }, left)) {
        val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val pw = size.width - left; val h = size.height - bottom - top
        val bw = pw / count()
        fun x0(i: Int) = left + (i - w.from) * bw
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        val dateKeys = keyDay(keys.first()) != null && keyDay(keys.last()) != null
        val zoomed = i0 > 0 || i1 < n - 1
        if (dateKeys && (zoomed || periods.isNotEmpty())) dateLabels(tm, keys, i0, i1, { i -> x0(i) + bw / 2 }, size.height - bottom / 2, style, 44.dp.toPx())
        clipRect(left, 0f, size.width, size.height) {
            for (i in i0..i1) {
                val v = values.getOrNull(i) ?: continue
                val t = y(max(v, 0.0)); val b = y(min(v, 0.0))
                val c = barColor?.invoke(i, v) ?: if (v >= 0) up else down
                drawRoundRect(if (w.sel == null || w.sel == i) c else c.copy(alpha = 0.45f), Offset(x0(i) + bw * 0.12f, t), Size(max(bw * 0.76f, 1f), max(b - t, 1.5f)), CornerRadius(2f, 2f))
                if (!(dateKeys && (zoomed || periods.isNotEmpty()))) xLabel(i, keys[i])?.let { label(tm, it, x0(i) + bw / 2, size.height - bottom / 2, style, center = true) }
            }
        }
    }
}

/** Stacked bars (positive parts stacked, a negative part drawn below zero); interactive like [BarChart]. */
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
    periods: List<String> = emptyList(),
    initialPeriod: String? = null,
) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val n = keys.size
    if (n == 0) { Muted("Nessun dato"); return }
    val w = rememberWindow(keys, initialPeriod)
    val zoomable = n > 12
    if (periods.isNotEmpty()) PeriodChips(w, keys, periods)
    val i0 = w.i0; val i1 = w.i1
    val tops = (i0..i1).map { i -> stacks[i].filter { it > 0 }.sum() }
    val bots = (i0..i1).map { i -> stacks[i].filter { it < 0 }.sum() }
    val ticks = niceTicks(min(0.0, bots.minOrNull() ?: 0.0), max(1.0, tops.maxOrNull() ?: 1.0))
    val lo = ticks.first(); val hi = ticks.last()
    Readout(w.sel?.let { i ->
        androidx.compose.ui.text.buildAnnotatedString {
            append(keyFmt(keys[i]))
            names.indices.forEach { j -> val v = stacks[i].getOrElse(j) { 0.0 }; if (v != 0.0) part(if (v < 0 && negative != null) negative else colors[j % colors.size], names[j], yFmt(v)) }
            if (stacks[i].count { it != 0.0 } > 1) part(MaterialTheme.colorScheme.onSurfaceVariant, "Totale", yFmt(stacks[i].sum()))
        }
    }, zoomable)
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { 52.dp.toPx() }
    val count = { (w.to - w.from + 1f).coerceAtLeast(1f) }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, keys, zoomable, { x, width ->
        (w.from + ((x - left) / (width - left)).coerceIn(0f, 0.9999f) * count()).toInt().coerceIn(0, n - 1)
    }, left)) {
        val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val pw = size.width - left; val h = size.height - bottom - top
        val bw = pw / count()
        fun x0(i: Int) = left + (i - w.from) * bw
        fun y(v: Double) = top + h * (1 - ((v - lo) / (hi - lo))).toFloat()
        for (t in ticks) {
            drawLine(grid, Offset(left, y(t)), Offset(size.width, y(t)), 1f)
            label(tm, yFmt(t), left - 6.dp.toPx(), y(t), style, alignEnd = true)
        }
        val dateKeys = keyDay(keys.first()) != null && keyDay(keys.last()) != null && keys.first().length > 4
        val zoomed = i0 > 0 || i1 < n - 1
        if (dateKeys && (zoomed || periods.isNotEmpty())) dateLabels(tm, keys, i0, i1, { i -> x0(i) + bw / 2 }, size.height - bottom / 2, style, 44.dp.toPx())
        clipRect(left, 0f, size.width, size.height) {
            for (i in i0..i1) {
                val s = stacks[i]
                val bx = x0(i) + bw * 0.12f
                var base = 0.0
                var neg = 0.0
                s.forEachIndexed { j, v ->
                    if (v > 0) {
                        drawRect(colors[j % colors.size].let { if (w.sel == null || w.sel == i) it else it.copy(alpha = 0.45f) }, Offset(bx, y(base + v)), Size(max(bw * 0.76f, 1f), max(y(base) - y(base + v), 1f)))
                        base += v
                    } else if (v < 0) {
                        drawRect((negative ?: colors[j % colors.size]).let { if (w.sel == null || w.sel == i) it else it.copy(alpha = 0.45f) }, Offset(bx, y(neg)), Size(max(bw * 0.76f, 1f), max(y(neg + v) - y(neg), 1f)))
                        neg += v
                    }
                }
                if (!(dateKeys && (zoomed || periods.isNotEmpty()))) xLabel(i, keys[i])?.let { label(tm, it, x0(i) + bw / 2, size.height - bottom / 2, style, center = true) }
            }
        }
    }
}

/** Waterfall: (label, value, isBase). Base bars start from the axis, the others float from the running total. Tap or drag sideways to read a step. */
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
    val keys = remember(steps) { steps.map { it.first } }
    val w = rememberWindow(keys, null)
    Readout(w.sel?.let { i ->
        val (l, ab, isBase) = bars[i]
        androidx.compose.ui.text.buildAnnotatedString {
            append(l + "  ")
            val v = if (isBase) ab.second else ab.second - ab.first
            withStyle(androidx.compose.ui.text.SpanStyle(color = if (isBase) base else if (v >= 0) up else down, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(fmt(v)) }
            if (!isBase) append("  ·  totale " + compact(ab.second))
        }
    }, false)
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, keys, false, { x, width ->
        (((x - left) / (width - left)).coerceIn(0f, 0.9999f) * bars.size).toInt()
    }, left)) {
        val bottom = 34.dp.toPx(); val top = 16.dp.toPx()
        val pw = size.width - left; val h = size.height - bottom - top
        val bw = pw / bars.size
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
            drawRoundRect(if (w.sel == null || w.sel == i) c else c.copy(alpha = 0.45f), Offset(x0, t), Size(bw * 0.72f, max(bt - t, 1.5f)), CornerRadius(3f, 3f))
            label(tm, fmt(if (isBase) b else b - a), x0 + bw * 0.36f, t - 7.dp.toPx(), style.copy(color = fg, fontSize = 9.sp), center = true)
            val short = l.split(" ").take(2).joinToString(" ")
            label(tm, short, x0 + bw * 0.36f, size.height - bottom / 2, style.copy(fontSize = 8.5.sp), center = true)
        }
        label(tm, "L'asse parte da ${compact(lo)}", left, 6.dp.toPx(), style)
    }
}

/** Projection fan: per year the 5th, 25th, 50th, 75th and 95th percentile. Drag sideways to read a year. */
@Composable
fun FanChart(years: List<String>, band: List<List<Double?>>, outer: Color, inner: Color, median: Color, height: Dp = 220.dp) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val n = years.size
    if (n < 2 || band.size != n || band.any { it.size < 5 }) { Muted("Nessun dato"); return }
    val w = rememberWindow(years, null)
    val hiV = band.maxOf { it.getOrNull(4) ?: 0.0 }
    val ticks = niceTicks(0.0, hiV)
    val hi = ticks.last()
    Readout(w.sel?.let { i ->
        val q = band[i]
        androidx.compose.ui.text.buildAnnotatedString {
            append("gen ${years[i].take(4)}")
            part(median, "mediana", compact(q[2] ?: 0.0))
            part(inner.copy(alpha = 1f), "25–75%", compact(q[1] ?: 0.0) + "–" + compact(q[3] ?: 0.0))
            part(outer.copy(alpha = 0.6f), "5–95%", compact(q[0] ?: 0.0) + "–" + compact(q[4] ?: 0.0))
        }
    }, false)
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { 52.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, years, false, { x, width ->
        kotlin.math.round(((x - left) / (width - left)).coerceIn(0f, 1f) * (n - 1)).toInt()
    }, left)) {
        val bottom = 18.dp.toPx(); val top = 6.dp.toPx()
        val pw = size.width - left; val h = size.height - bottom - top
        fun x(i: Int) = left + pw * i / (n - 1)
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
        w.sel?.let { i ->
            drawLine(ink.copy(alpha = 0.6f), Offset(x(i), top), Offset(x(i), top + h), 1.5f)
            for (k in listOf(0, 1, 3, 4)) drawCircle(outer.copy(alpha = 1f), 2.5.dp.toPx(), Offset(x(i), y(band[i][k])))
            drawCircle(median, 4.5.dp.toPx(), Offset(x(i), y(band[i][2])))
            drawCircle(Color.White, 2.dp.toPx(), Offset(x(i), y(band[i][2])))
        }
    }
}

/** Histogram of daily P&L with the VaR line. Tap or drag sideways to read a bar. */
@Composable
fun HistogramChart(counts: List<Int>, edges: List<Double>, varLine: Double?, normal: Color, tail: Color, marker: Color, height: Dp = 170.dp) {
    val tm = rememberTextMeasurer()
    val style = axisStyle()
    if (counts.isEmpty() || edges.size != counts.size + 1) { Muted("Nessun dato"); return }
    val mx = counts.max().coerceAtLeast(1)
    val total = counts.sum().coerceAtLeast(1)
    val keys = remember(counts) { counts.indices.map { it.toString() } }
    val w = rememberWindow(keys, null)
    Readout(w.sel?.let { i ->
        androidx.compose.ui.text.buildAnnotatedString {
            append("Tra ${compact(edges[i])} e ${compact(edges[i + 1])}  ")
            val inTail = varLine != null && edges[i + 1] <= varLine
            withStyle(androidx.compose.ui.text.SpanStyle(color = if (inTail) tail else normal, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) {
                append("${counts[i]} giorni (" + String.format(java.util.Locale.ITALY, "%.1f", 100.0 * counts[i] / total) + "%)")
            }
            if (inTail) append(" · oltre il VaR 95%")
        }
    }, false)
    val pad = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(height).chartGestures(w, keys, false, { x, width ->
        val lo = edges.first(); val hi = edges.last()
        val v = lo + ((x - pad) / (width - 2 * pad)).coerceIn(0f, 0.9999f) * (hi - lo)
        edges.indexOfLast { it <= v }.coerceIn(0, counts.size - 1)
    }, pad)) {
        val bottom = 18.dp.toPx(); val top = 14.dp.toPx()
        val pw = size.width - 2 * pad; val h = size.height - bottom - top
        val lo = edges.first(); val hi = edges.last()
        fun x(v: Double) = pad + pw * ((v - lo) / (hi - lo)).toFloat()
        counts.forEachIndexed { i, c ->
            if (c == 0) return@forEachIndexed
            val x0 = x(edges[i]) + 1; val x1 = x(edges[i + 1]) - 1
            val ht = h * c / mx
            val col = if (varLine != null && edges[i + 1] <= varLine) tail else normal
            drawRect(if (w.sel == null || w.sel == i) col else col.copy(alpha = col.alpha * 0.45f), Offset(x0, top + h - ht), Size(max(x1 - x0, 1f), ht))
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
