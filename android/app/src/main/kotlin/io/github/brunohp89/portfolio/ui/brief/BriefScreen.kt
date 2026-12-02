package io.github.brunohp89.portfolio.ui.brief

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.core.Scope
import io.github.brunohp89.portfolio.ui.ErrorLine
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.ScreenHeader
import io.github.brunohp89.portfolio.ui.SettingsButton
import io.github.brunohp89.portfolio.ui.StatTile
import io.github.brunohp89.portfolio.ui.SurfaceCard
import io.github.brunohp89.portfolio.ui.signColor
import io.github.brunohp89.portfolio.ui.tracker.TrackerModel
import java.time.LocalDate

@Composable
fun BriefScreen(model: BriefModel, tracker: TrackerModel, onSettings: () -> Unit) {
    val st by model.state.collectAsState()
    val tr by tracker.state.collectAsState()
    val live by tracker.live.collectAsState()
    var full by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val webRef = remember { arrayOfNulls<WebView>(1) }

    if (full && st.html != null) {
        BackHandler { full = false }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { full = false }) { Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = "Indietro") }
                Text("Brief completo", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { webRef[0]?.let { printPdf(context, it) } }) { Icon(painterResource(R.drawable.ic_download), contentDescription = "Salva in PDF") }
            }
            BriefWebView(st.html!!, Modifier.fillMaxSize()) { webRef[0] = it }
        }
        return
    }

    var briefCur by rememberSaveable { mutableStateOf("usd") }
    val s = st.summary
    val snap = tr.snapshot
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenHeader("Brief") { SettingsButton(onSettings) }
            val asof = st.data?.get("asof")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: s?.asof ?: snap?.asof
            if (asof != null) Muted("Brief del " + runCatching { Fmt.weekday(LocalDate.parse(asof.take(10))) }.getOrDefault(asof))
        }
        if (s != null && (s.headline != null || s.paragraphs.isNotEmpty())) {
            item {
                SurfaceCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                    Eyebrow("In sintesi")
                    s.headline?.let { Text(it, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)) }
                    for (p in s.paragraphs) Text(p, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        val native = st.data
        val page = native?.get("page") as? kotlinx.serialization.json.JsonObject
        if (native != null && page != null) briefPage(native, page, briefCur, { briefCur = it })
        else if (native != null) briefSections(native)
        if (native == null) item {
            // Key figures: from the brief's summary when present, else from the snapshot the brief wrote.
            val value = s?.value ?: snap?.history?.get("value")?.lastOrNull { it != null }
            val mwr = s?.mwr ?: snap?.mwr?.get("total")
            val twr = live.twr.takeIf { tr.scope == Scope.ALL }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("Valore alla chiusura", Fmt.money(value), Modifier.weight(1f), sub = s?.dayChangePct?.let { Fmt.pct(it) + " sul giorno" }, subColor = signColor(s?.dayChangePct))
                    StatTile("MWR annuo", Fmt.pct(mwr, 1, signed = false), Modifier.weight(1f), sub = (s?.twr ?: twr?.annual)?.let { "TWR " + Fmt.pct(it, 1) } )
                }
                if (s != null && (s.es95 != null || s.projection?.value != null)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile("ES 95% a 1 giorno", Fmt.money(s.es95), Modifier.weight(1f), sub = s.var95?.let { "VaR " + Fmt.money(it) })
                        StatTile("Proiezione " + (s.projection?.date?.take(4) ?: ""), Fmt.money(s.projection?.value), Modifier.weight(1f), sub = s.projection?.scenario)
                    }
                }
            }
        }
        if (native == null && !s?.allocation.isNullOrEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allocazione", style = MaterialTheme.typography.titleMedium)
                    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onSurfaceVariant, io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras.market.warn, MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        s!!.allocation.forEachIndexed { i, a -> Box(Modifier.weight(a.weight.toFloat().coerceAtLeast(0.001f)).height(10.dp).background(colors[i % colors.size])) }
                    }
                    for (a in s!!.allocation) Row { Text(a.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Muted(Fmt.pct(a.weight, 0, signed = false)) }
                }
            }
        }
        if (native == null) {
            item { Muted("La versione nativa completa del brief comparirà quando il brief inizierà a salvare i suoi dati (modifica al plugin da installare). Intanto apri il brief completo qui sotto.") }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { full = true }, enabled = st.html != null, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(if (native != null) "Apri la versione web del brief" else "Apri il brief completo") }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { full = true }, enabled = st.html != null, modifier = Modifier.weight(1f).height(44.dp)) { Text("PDF") }
                    OutlinedButton(onClick = model::openXlsx, enabled = !st.xlsxBusy, modifier = Modifier.weight(1f).height(44.dp)) {
                        if (st.xlsxBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("XLSX")
                    }
                }
                Muted("PDF: apri il brief completo e tocca l'icona in alto a destra, poi \"Salva come PDF\".")
                st.xlsxError?.let { ErrorLine(it) }
                st.error?.let { ErrorLine(it) { model.load() } }
                if (st.loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/**
 * The brief page as the brief wrote it. JavaScript on (its charts need it), no file access, no bridge
 * to the app; links open in the browser.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BriefWebView(html: String, modifier: Modifier, onReady: (WebView) -> Unit) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return true
                    }
                }
                loadDataWithBaseURL("https://brief.invalid/", html, "text/html", "utf-8", null)
                onReady(this)
            }
        },
    )
}

private fun Context.activity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Android's print dialog, where "Salva come PDF" writes the brief as a PDF. */
private fun printPdf(context: Context, web: WebView) {
    val activity = context.activity() ?: return
    val pm = activity.getSystemService(PrintManager::class.java) ?: return
    pm.print(
        "Portfolio Brief",
        web.createPrintDocumentAdapter("Portfolio_Brief"),
        PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build(),
    )
}

@Suppress("unused")
private fun openUrl(context: Context, url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
