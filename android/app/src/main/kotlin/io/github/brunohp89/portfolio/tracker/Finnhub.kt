package io.github.brunohp89.portfolio.tracker

import io.github.brunohp89.portfolio.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

data class CompanyProfile(
    val name: String, val country: String?, val exchange: String?, val industry: String?, val ipo: String?,
    /** Millions of USD, as Finnhub gives it. */
    val marketCapM: Double?, val web: String?,
)

data class Recommendation(val period: String, val strongBuy: Int, val buy: Int, val hold: Int, val sell: Int, val strongSell: Int) {
    val total: Int get() = strongBuy + buy + hold + sell + strongSell
}

data class Earnings(val date: String, val hour: String?, val epsEstimate: Double?, val revenueEstimate: Double?)

data class NewsItem(val headline: String, val source: String?, val time: Long, val url: String, val summary: String?)

/** What the position page shows besides the price: null parts are not available for the symbol. */
data class SymbolInfo(
    val profile: CompanyProfile? = null,
    val metrics: Map<String, Double> = emptyMap(),
    val recommendation: Recommendation? = null,
    val earnings: Earnings? = null,
    val news: List<NewsItem> = emptyList(),
    /** True when the news are crypto news in general, not about the symbol. */
    val generalNews: Boolean = false,
    /** Why the page has nothing from Finnhub (error, Finnhub off), shown instead of the sections. */
    val error: String? = null,
)

/**
 * Finnhub REST (free plan): company profile, key metrics, analysts, next earnings and news for
 * stocks; crypto news in general. ETFs and mutual funds have no profile on the free plan, so they get
 * nothing. Cached in memory: profile and metrics for a day, the rest for 30 minutes.
 */
class Finnhub(private val key: String) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, SymbolInfo>>()

    private suspend fun get(path: String): JsonElement = withContext(Dispatchers.IO) {
        val sep = if ('?' in path) '&' else '?'
        val req = Request.Builder().url("https://finnhub.io/api/v1/$path${sep}token=" + URLEncoder.encode(key, "UTF-8")).build()
        Http.client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Finnhub HTTP ${res.code}")
            json.parseToJsonElement(res.body.string())
        }
    }

    private fun JsonElement?.s(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonElement?.d(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    private fun JsonElement?.i(): Int = (this as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0

    suspend fun info(symbol: String, crypto: Boolean): SymbolInfo {
        val k = "$symbol|$crypto"
        val now = System.currentTimeMillis()
        cache[k]?.let { (at, v) -> if (now - at < 30 * 60_000) return v }
        val v = if (crypto) SymbolInfo(news = cryptoNews(), generalNews = true) else stock(symbol)
        // Only a full answer is kept: after a failure or an empty list the next opening asks again.
        if (v.news.isNotEmpty() || (!crypto && v.profile == null)) cache[k] = now to v
        return v
    }

    /** Throws on a failed request, so the page can say why instead of showing nothing. */
    private suspend fun cryptoNews(): List<NewsItem> = news(get("news?category=crypto")).take(10)

    private suspend fun stock(symbol: String): SymbolInfo = coroutineScope {
        val sym = URLEncoder.encode(symbol, "UTF-8")
        val p = get("stock/profile2?symbol=$sym") as? JsonObject ?: return@coroutineScope SymbolInfo()
        val name = p["name"].s() ?: return@coroutineScope SymbolInfo() // ETF, fund or unknown: nothing
        val profile = CompanyProfile(name, p["country"].s(), p["exchange"].s(), p["finnhubIndustry"].s(), p["ipo"].s(), p["marketCapitalization"].d(), p["weburl"].s())
        val today = LocalDate.now(ZoneOffset.UTC)
        val metricsCall = async {
            runCatching {
                ((get("stock/metric?symbol=$sym&metric=all") as? JsonObject)?.get("metric") as? JsonObject)
                    ?.mapNotNull { (key, v) -> v.d()?.let { key to it } }?.toMap()
            }.getOrNull().orEmpty()
        }
        val recCall = async {
            runCatching {
                ((get("stock/recommendation?symbol=$sym") as? JsonArray)?.firstOrNull() as? JsonObject)?.let { r ->
                    Recommendation(r["period"].s() ?: "", r["strongBuy"].i(), r["buy"].i(), r["hold"].i(), r["sell"].i(), r["strongSell"].i())
                }
            }.getOrNull()
        }
        val earnCall = async {
            runCatching {
                ((get("calendar/earnings?symbol=$sym&from=$today&to=${today.plusDays(120)}") as? JsonObject)?.get("earningsCalendar") as? JsonArray)
                    ?.mapNotNull { e -> (e as? JsonObject)?.let { Earnings(it["date"].s() ?: return@mapNotNull null, it["hour"].s(), it["epsEstimate"].d(), it["revenueEstimate"].d()) } }
                    ?.minByOrNull { it.date }
            }.getOrNull()
        }
        val newsCall = async {
            runCatching { news(get("company-news?symbol=$sym&from=${today.minusDays(7)}&to=$today")) }.getOrDefault(emptyList())
        }
        SymbolInfo(profile, metricsCall.await(), recCall.await(), earnCall.await(), relevant(newsCall.await(), symbol, name))
    }

    private fun news(e: JsonElement): List<NewsItem> = (e as? JsonArray).orEmpty().mapNotNull { x ->
        val o = x as? JsonObject ?: return@mapNotNull null
        NewsItem(o["headline"].s() ?: return@mapNotNull null, o["source"].s(), (o["datetime"] as? JsonPrimitive)?.longOrNull ?: 0L, o["url"].s() ?: return@mapNotNull null, o["summary"].s())
    }.sortedByDescending { it.time }.distinctBy { it.headline }

    /**
     * Finnhub's company news include stories about other companies: keep those that name the ticker
     * or the company (first word of its name), at most 10; the latest 10 when none does.
     */
    private fun relevant(all: List<NewsItem>, symbol: String, name: String): List<NewsItem> {
        val word = name.split(' ', ',', '.').firstOrNull { it.length >= 3 }
        val tick = Regex("\\b" + Regex.escape(symbol) + "\\b")
        val hits = all.filter { n ->
            val text = n.headline + " " + (n.summary ?: "")
            tick.containsMatchIn(text) || (word != null && text.contains(word, ignoreCase = true))
        }
        return (hits.ifEmpty { all }).take(10)
    }
}
