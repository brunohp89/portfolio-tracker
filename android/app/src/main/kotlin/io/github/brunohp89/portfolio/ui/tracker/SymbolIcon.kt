package io.github.brunohp89.portfolio.ui.tracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunohp89.portfolio.core.Position
import io.github.brunohp89.portfolio.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Company logos for stock positions: Finnhub's company profile (with the snapshot's Finnhub key,
 * or the one set in Settings) names the logo, which is downloaded once, shrunk and kept in the
 * app's cache. Symbols without a logo (ETFs and funds, mostly) are asked again after a week.
 */
object SymbolLogos {
    private val mem = ConcurrentHashMap<String, ImageBitmap>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val gate = Semaphore(3) // Finnhub's free plan: 60 calls a minute
    private const val RETRY_MS = 7 * 86_400_000L
    private val json = Json { ignoreUnknownKeys = true }

    fun cached(symbol: String): ImageBitmap? = mem[symbol]

    suspend fun load(context: Context, symbol: String, key: String?): ImageBitmap? {
        mem[symbol]?.let { return it }
        if (!Regex("^[A-Z0-9.\\-]{1,12}$").matches(symbol)) return null
        return locks.getOrPut(symbol) { Mutex() }.withLock {
            mem[symbol]?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "logos").apply { mkdirs() }
                val png = File(dir, "$symbol.png")
                val none = File(dir, "$symbol.none")
                if (png.exists()) return@withContext BitmapFactory.decodeFile(png.path)?.asImageBitmap()?.also { mem[symbol] = it }
                if (none.exists() && System.currentTimeMillis() - none.lastModified() < RETRY_MS) return@withContext null
                if (key.isNullOrBlank()) return@withContext null
                val bmp = runCatching { gate.withPermit { fetch(symbol, key) } }.getOrNull()
                if (bmp == null) { none.writeText(""); return@withContext null }
                png.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                none.delete()
                bmp.asImageBitmap().also { mem[symbol] = it }
            }
        }
    }

    private fun fetch(symbol: String, key: String): Bitmap? {
        val url = "https://finnhub.io/api/v1/stock/profile2".toHttpUrl().newBuilder().addQueryParameter("symbol", symbol).addQueryParameter("token", key).build()
        val profile = Http.client.newCall(Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) return null
            json.parseToJsonElement(res.body.string()) as? JsonObject
        } ?: return null
        val logo = (profile["logo"] as? JsonPrimitive)?.content?.takeIf { it.startsWith("https://") } ?: return null
        val bytes = Http.client.newCall(Request.Builder().url(logo).build()).execute().use { res ->
            if (!res.isSuccessful) return null
            res.body.bytes()
        }
        // Logos come at 1000 px: decode at about 128 px
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 128) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/**
 * Icon of a position: the company logo when there is one; the real Bitcoin and Ether symbols;
 * otherwise a generic icon for its kind (ETF, mutual fund, gold, CD, cash).
 */
@Composable
fun SymbolIcon(p: Position, finnhubKey: String?, size: Dp = 32.dp) {
    val context = LocalContext.current
    var logo by remember(p.symbol) { mutableStateOf(SymbolLogos.cached(p.symbol)) }
    val wantsLogo = p.kind == "equity" && !isEtf(p)
    if (wantsLogo) LaunchedEffect(p.symbol, finnhubKey) { if (logo == null) logo = SymbolLogos.load(context, p.symbol, finnhubKey) }
    val l = logo
    when {
        l != null -> {
            // A square logo with its own colored background (NVIDIA, American Express) fills the circle;
            // a transparent or white one keeps the white disc it needs on the dark theme.
            val bleed = remember(l) { fullBleed(l) }
            if (bleed) Image(l, contentDescription = p.symbol, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
            else Box(Modifier.size(size).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Image(l, contentDescription = p.symbol, contentScale = ContentScale.Fit, modifier = Modifier.size(size).padding(size * 0.12f))
            }
        }
        p.kind == "crypto" && p.symbol == "BTC" -> BitcoinIcon(size)
        p.kind == "crypto" && p.symbol == "ETH" -> EtherIcon(size)
        else -> GenericIcon(p, size)
    }
}

/** True when the logo's four corners are opaque and not white: a square logo on its own background. */
private fun fullBleed(img: ImageBitmap): Boolean = runCatching {
    val b = img.asAndroidBitmap()
    val w = b.width - 1; val h = b.height - 1
    listOf(0 to 0, w to 0, 0 to h, w to h).all { (x, y) ->
        val c = b.getPixel(x, y)
        android.graphics.Color.alpha(c) > 250 &&
            minOf(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c)) < 235
    }
}.getOrDefault(false)

private fun isEtf(p: Position) = p.name.contains("ETF", ignoreCase = true) || p.name.contains("iShares") || p.name.startsWith("SPDR") ||
    p.cls.startsWith("Fondi") || p.cls == "Oro"

@Composable
private fun BitcoinIcon(size: Dp) {
    val tm = rememberTextMeasurer()
    Canvas(Modifier.size(size)) {
        drawCircle(Color(0xFFF7931A))
        val lay = tm.measure(AnnotatedString("₿"), TextStyle(fontSize = (this.size.minDimension * 0.62f / density).sp, fontWeight = FontWeight.Bold, color = Color.White))
        rotate(14f) { drawText(lay, topLeft = Offset((this.size.width - lay.size.width) / 2, (this.size.height - lay.size.height) / 2)) }
    }
}

@Composable
private fun EtherIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        drawCircle(Color(0xFF627EEA))
        val w = this.size.width; val h = this.size.height
        val cx = w / 2
        val top = h * 0.16f; val mid = h * 0.54f; val low = h * 0.62f; val bottom = h * 0.86f; val half = w * 0.2f
        // Upper octahedron: two faces, bottom wedge: two faces (the Ethereum glyph)
        drawPath(Path().apply { moveTo(cx, top); lineTo(cx - half, mid); lineTo(cx, mid + h * 0.06f); close() }, Color.White)
        drawPath(Path().apply { moveTo(cx, top); lineTo(cx + half, mid); lineTo(cx, mid + h * 0.06f); close() }, Color.White.copy(alpha = 0.75f))
        drawPath(Path().apply { moveTo(cx - half, low - h * 0.02f); lineTo(cx, low + h * 0.04f); lineTo(cx, bottom); close() }, Color.White)
        drawPath(Path().apply { moveTo(cx + half, low - h * 0.02f); lineTo(cx, low + h * 0.04f); lineTo(cx, bottom); close() }, Color.White.copy(alpha = 0.75f))
    }
}

@Composable
private fun GenericIcon(p: Position, size: Dp) {
    val scheme = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val bg = scheme.surfaceContainerHigh
    val fg = scheme.primary
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        drawCircle(bg)
        when {
            p.kind == "static" && (p.name.startsWith("CD") || p.symbol.length == 9) -> {
                // CD: a certificate
                drawRoundRect(fg, Offset(w * 0.24f, h * 0.3f), Size(w * 0.52f, h * 0.4f), CornerRadius(w * 0.05f), style = Stroke(w * 0.06f))
                drawLine(fg, Offset(w * 0.33f, h * 0.43f), Offset(w * 0.67f, h * 0.43f), w * 0.05f)
                drawLine(fg, Offset(w * 0.33f, h * 0.55f), Offset(w * 0.55f, h * 0.55f), w * 0.05f)
            }
            p.kind == "static" -> {
                val lay = tm.measure(AnnotatedString("$"), TextStyle(fontSize = (h * 0.55f / density).sp, fontWeight = FontWeight.Bold, color = fg))
                drawText(lay, topLeft = Offset((w - lay.size.width) / 2, (h - lay.size.height) / 2))
            }
            p.cls == "Oro" -> {
                drawCircle(Color(0xFFD4AF37), radius = w * 0.3f)
                drawCircle(Color(0xFFF0D879), radius = w * 0.2f)
            }
            p.kind == "fund" -> {
                // Mutual fund: a pie
                drawArc(fg, -90f, 250f, true, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f))
                drawArc(fg.copy(alpha = 0.45f), 160f, 110f, true, Offset(w * 0.27f, h * 0.21f), Size(w * 0.52f, h * 0.52f))
            }
            p.kind == "crypto" -> {
                val lay = tm.measure(AnnotatedString(p.symbol.take(3)), TextStyle(fontSize = (h * 0.28f / density).sp, fontWeight = FontWeight.Bold, color = fg))
                drawText(lay, topLeft = Offset((w - lay.size.width) / 2, (h - lay.size.height) / 2))
            }
            isEtf(p) -> {
                // ETF: a basket of bars
                val bw = w * 0.11f
                listOf(0.32f to 0.5f, 0.46f to 0.36f, 0.6f to 0.26f).forEach { (x, top) ->
                    drawRoundRect(fg, Offset(w * x - bw / 2 + w * 0.05f, h * top), Size(bw, h * (0.72f - top)), CornerRadius(bw / 3))
                }
            }
            else -> {
                val lay = tm.measure(AnnotatedString(p.symbol.take(1)), TextStyle(fontSize = (h * 0.45f / density).sp, fontWeight = FontWeight.Bold, color = fg))
                drawText(lay, topLeft = Offset((w - lay.size.width) / 2, (h - lay.size.height) / 2))
            }
        }
    }
}
