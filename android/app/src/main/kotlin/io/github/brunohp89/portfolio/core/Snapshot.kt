package io.github.brunohp89.portfolio.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The tracker snapshot written by the Portfolio Brief (portfolio_tracker_snapshot.json), read
 * leniently: every field is optional, as in tracker.js. The broker's series and flows sit under a
 * private key ([brokerKey], from the Worker's /labels), never named in the code.
 */
data class Snapshot(
    val asof: String,
    val positions: List<Position>,
    val closed: List<ClosedLine>?,
    val realized: Double?,
    val income: Income?,
    val incomeBySymbol: Map<String, Pair<Double, Double>>,
    val contribNet: Double?,
    /** account key -> list of (date, amount); crypto rows are (date, symbol, amount) and keep the amount. */
    val flows: Map<String, List<Pair<String, Double>>>?,
    val benchmark: Benchmark?,
    val mwr: Map<String, Double>,
    val mwrAsof: String?,
    val history: History?,
    val proxy: String?,
    val finnhub: String?,
    /** Trades of the snapshot (buy, sell, reinvest, out, sent), null when the snapshot has none. */
    val trades: List<Trade>? = null,
    /**
     * Crypto purchases and withdrawals from the crypto flows ([date, symbol, USD amount]): the snapshot
     * has no crypto trades, so these are the only movements of BTC and ETH. Quantity from the optional
     * 4th field ([date, symbol, amount, quantity], brief plugin 0.14.1), else 0 (unknown).
     */
    val cryptoMoves: List<Trade> = emptyList(),
) {
    /** Movements of [symbol]: its trades, or for crypto its flows. Oldest first. */
    fun movesOf(symbol: String): List<Trade> =
        trades.orEmpty().filter { it.symbol == symbol }.ifEmpty { cryptoMoves.filter { it.symbol == symbol } }.sortedBy { it.date }
}

/** One trade: [date, symbol, kind, quantity, amount?] in the snapshot. */
data class Trade(val date: String, val symbol: String, val kind: String, val qty: Double, val amount: Double?)

data class Position(
    val symbol: String,
    val name: String,
    val cls: String,
    val account: String,
    /** crypto | equity | fund | static */
    val kind: String,
    val qty: Double,
    val price: Double,
    val prev: Double?,
    val value: Double,
    val cost: Double,
) {
    val isMarket: Boolean get() = kind != "static"
}

data class ClosedLine(val symbol: String, val qty: Double, val proceeds: Double, val cost: Double, val pnl: Double, val held: Boolean)

data class Income(val dividends: Double, val interest: Double, val fees: Double)

data class Benchmark(val name: String, val weights: Map<String, Double>, val asof: String?, val lastPx: Map<String, Double>, val vol: Double?)

/** Daily history: ISO dates and numeric series of the same length (null where unknown). */
data class History(val dates: List<String>, val series: Map<String, List<Double?>>) {
    operator fun get(key: String): List<Double?>? = series[key]
}

object SnapshotParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): Snapshot = fromJson(json.parseToJsonElement(text).jsonObject)

    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { p -> if (p.isString) p.content.toDoubleOrNull() else p.doubleOrNull }
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray

    fun fromJson(o: JsonObject): Snapshot {
        val positions = o.arr("positions").orEmpty().mapNotNull { e ->
            val p = e as? JsonObject ?: return@mapNotNull null
            val symbol = p["symbol"].str() ?: return@mapNotNull null
            Position(
                symbol = symbol,
                name = p["name"].str() ?: symbol,
                cls = p["cls"].str() ?: "",
                account = p["account"].str() ?: "",
                kind = p["kind"].str() ?: "equity",
                qty = p["qty"].num() ?: 0.0,
                price = p["price"].num() ?: 0.0,
                prev = p["prev"].num(),
                value = p["value"].num() ?: 0.0,
                cost = p["cost"].num() ?: 0.0,
            )
        }
        val closed = o.arr("closed")?.mapNotNull { e ->
            val c = e as? JsonObject ?: return@mapNotNull null
            ClosedLine(
                c["symbol"].str() ?: return@mapNotNull null,
                c["qty"].num() ?: 0.0,
                c["proceeds"].num() ?: 0.0,
                c["cost"].num() ?: 0.0,
                c["pnl"].num() ?: 0.0,
                (c["held"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
        val income = o.obj("income")?.let { Income(it["dividends"].num() ?: 0.0, it["interest"].num() ?: 0.0, it["fees"].num() ?: 0.0) }
        val ibs = o.obj("income_by_symbol")?.mapNotNull { (k, v) ->
            val x = v as? JsonObject ?: return@mapNotNull null
            k to ((x["div"].num() ?: 0.0) to (x["int"].num() ?: 0.0))
        }?.toMap().orEmpty()
        val flows = o.obj("flows")?.mapValues { (_, v) ->
            (v as? JsonArray).orEmpty().mapNotNull { row ->
                val r = row as? JsonArray ?: return@mapNotNull null
                val d = r.getOrNull(0).str() ?: return@mapNotNull null
                // Broker rows: [date, amount]; crypto rows: [date, symbol, amount].
                val a = (if (r.size >= 3) r[2] else r.getOrNull(1)).num() ?: return@mapNotNull null
                d to a
            }
        }
        val bm = o.obj("benchmark")?.let { b ->
            val weights = b.obj("weights")?.mapNotNull { (k, v) -> v.num()?.let { k to it } }?.toMap().orEmpty()
            if (weights.isEmpty()) null
            else Benchmark(
                b["name"].str() ?: weights.keys.joinToString("+"),
                weights,
                b["asof"].str(),
                b.obj("last_px")?.mapNotNull { (k, v) -> v.num()?.let { k to it } }?.toMap().orEmpty(),
                b["vol"].num(),
            )
        }
        val mwrObj = o.obj("mwr")
        val mwr = mwrObj?.mapNotNull { (k, v) -> if (k == "asof") null else v.num()?.let { k to it } }?.toMap().orEmpty()
        val history = o.obj("history")?.let { h ->
            val dates = h.arr("dates")?.map { it.str().orEmpty().take(10) } ?: return@let null
            val series = h.filterKeys { it != "dates" }.mapNotNull { (k, v) ->
                val a = v as? JsonArray ?: return@mapNotNull null
                k to a.map { it.num() }
            }.toMap()
            History(dates, series)
        }
        val config = o.obj("config")
        return Snapshot(
            asof = o["asof"].str() ?: "",
            positions = positions,
            closed = closed,
            realized = o["realized"].num(),
            income = income,
            incomeBySymbol = ibs,
            contribNet = o["contrib_net"].num(),
            flows = flows,
            benchmark = bm,
            mwr = mwr,
            mwrAsof = mwrObj?.get("asof").str(),
            history = history,
            proxy = config?.get("proxy").str(),
            finnhub = config?.get("finnhub").str(),
            cryptoMoves = (o.obj("flows")?.get("crypto") as? JsonArray).orEmpty().mapNotNull { row ->
                val r = row as? JsonArray ?: return@mapNotNull null
                if (r.size < 3) return@mapNotNull null
                val amount = r[2].num()?.takeIf { it != 0.0 } ?: return@mapNotNull null
                // The 4th field, the coin quantity, is written by the brief since plugin 0.14.1.
                val qty = r.getOrNull(3).num()?.let { kotlin.math.abs(it) } ?: 0.0
                Trade(r[0].str()?.take(10) ?: return@mapNotNull null, r[1].str() ?: return@mapNotNull null, if (amount > 0) "buy" else "out", qty, kotlin.math.abs(amount))
            },
            trades = (o["trades"] as? JsonArray)?.mapNotNull { row ->
                val r = row as? JsonArray ?: return@mapNotNull null
                Trade(
                    r.getOrNull(0).str()?.take(10) ?: return@mapNotNull null,
                    r.getOrNull(1).str() ?: return@mapNotNull null,
                    r.getOrNull(2).str() ?: "",
                    r.getOrNull(3).num() ?: 0.0,
                    r.getOrNull(4).num(),
                )
            },
        )
    }
}
