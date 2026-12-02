package io.github.brunohp89.portfolio.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max

/**
 * The Kotlin port must give the same numbers as tracker.js. expected.json comes from tracker.js's
 * own functions run on the synthetic snapshot.json (android/tools/golden.mjs); regenerate both
 * when tracker.js's formulas change.
 */
class MetricsGoldenTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource("golden/$name")!!.readText()
    private val snap = SnapshotParser.parse(resource("snapshot.json"))
    private val expected = Json.parseToJsonElement(resource("expected.json")).jsonObject
    private val now = expected["now"]!!.jsonPrimitive.long
    private val prices = expected["prices"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }
    private val dayRefs = expected["dayRefs"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }
    private val benchLive = expected["benchLive"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }

    private fun metrics(scope: Scope) = Metrics(snap, scope, "Brk", "brk", object : PriceSource {
        override fun price(p: Position) = prices[p.symbol] ?: p.price
        override fun dayRef(p: Position) = dayRefs[p.symbol]
    })

    private fun near(label: String, want: JsonElement?, got: Double?) {
        val w = (want as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
        if (w == null) { assertNull(label, got); return }
        assertTrue("$label: expected $w, got $got", got != null && abs(w - got) <= 1e-9 * max(1.0, abs(w)))
    }

    private fun check(scope: Scope, key: String) {
        val e = expected[key]!!.jsonObject
        val m = metrics(scope)
        val k = m.kpis()
        val ek = e["kpis"]!!.jsonObject
        near("$key value", ek["value"], k.value)
        near("$key day", ek["day"], k.day)
        near("$key dayPct", ek["dayPct"], k.dayPct)
        near("$key pnl", ek["pnl"], k.pnl)

        val irr = m.irr(now)
        val ei = e["irr"] as? JsonObject
        if (ei == null) assertNull(irr) else {
            near("$key irr", ei["r"], irr!!.rate)
            near("$key irr years", ei["years"], irr.years)
            near("$key irr net", ei["net"], irr.net)
            near("$key irr value", ei["value"], irr.value)
            assertEquals("$key irr first", ei["first"]!!.jsonPrimitive.contentOrNull, irr.first)
        }

        val twr = m.twr(now, ZoneOffset.UTC)
        val et = e["twr"] as? JsonObject
        if (et == null) assertNull(twr) else {
            near("$key twr total", et["total"], twr!!.total)
            near("$key twr ann", et["ann"], twr.annual)
            near("$key twr ytd", et["ytd"], twr.ytd)
            near("$key twr y1", et["y1"], twr.y1)
            near("$key twr step", et["step"], twr.step)
            assertEquals("$key twr first", et["first"]!!.jsonPrimitive.contentOrNull, twr.first)
        }

        val eb = e["bench"] as? JsonObject
        val bench = twr?.let { m.bench(it, benchLive, now, ZoneOffset.UTC) }
        if (eb == null) assertNull(bench) else {
            near("$key bench total", eb["total"], bench!!.total)
            near("$key bench ann", eb["ann"], bench.annual)
            near("$key bench ytd", eb["ytd"], bench.ytd)
            near("$key bench y1", eb["y1"], bench.y1)
            near("$key bench step", eb["step"], bench.step)
        }

        val ep = e["pnl"]!!.jsonObject
        val pnl = m.pnlParts()
        near("$key pnl total", ep["total"], pnl.total)
        near("$key pnl invested", ep["invested"], pnl.invested)
        assertEquals("$key pnl complete", ep["complete"]!!.jsonPrimitive.booleanOrNull, pnl.complete)
        val parts = ep["parts"]!!.jsonArray
        parts.forEachIndexed { i, p ->
            val arr = p.jsonArray
            near("$key part ${arr[0]}", arr[1], pnl.parts[i].value?.takeIf { it.isFinite() })
        }
    }

    @Test fun all() = check(Scope.ALL, "all")
    @Test fun broker() = check(Scope.BROKER, "broker")
    @Test fun crypto() = check(Scope.CRYPTO, "crypto")

    @Test
    fun aggregateMatches() {
        val s1 = SymbolSeries(2.0, listOf(Bar(0, 10.0, 11.0, 9.0, 10.5), Bar(3600, 10.5, 12.0, 10.0, 11.0), Bar(7200, 11.0, 11.5, 10.5, 11.2), Bar(18000, 11.2, 13.0, 11.0, 12.5)))
        val s2 = SymbolSeries(0.5, listOf(Bar(3600, 100.0, 101.0, 99.0, 100.5), Bar(10800, 100.5, 104.0, 100.0, 103.0), Bar(18000, 103.0, 103.0, 98.0, 99.0)))
        val got = aggregate(listOf(s1, s2), 500.0, 0) { t -> Math.floorDiv(t, 14_400L) * 14_400L }
        val want = expected["aggregate"]!! as JsonArray
        assertEquals(want.size, got.size)
        want.forEachIndexed { i, w ->
            val o = w.jsonObject
            assertEquals(o["t"]!!.jsonPrimitive.long, got[i].t)
            near("o$i", o["o"], got[i].o); near("h$i", o["h"], got[i].h); near("l$i", o["l"], got[i].l); near("c$i", o["c"], got[i].c)
        }
    }

    private fun checkEs(scope: Scope, key: String) {
        val closes = expected["esCloses"]!!.jsonObject.mapValues { (_, v) -> v.jsonObject.mapValues { it.value.jsonPrimitive.double } }
        val positions = metrics(scope).positions.filter { it.isMarket && closes.containsKey(it.symbol) && it.qty != 0.0 }
        val es = Risk.es(positions.map { it to closes.getValue(it.symbol) }, { p -> p.qty * (dayRefs[p.symbol] ?: p.prev ?: prices[p.symbol] ?: p.price) }, emptyList(), now / 1000)
        val e = expected[key]!!.jsonObject
        near("$key es", e["es"], es!!.es)
        near("$key var", e["var"], es.var95)
        near("$key base", e["base"], es.base)
        assertEquals(e["n"]!!.jsonPrimitive.long.toInt(), es.n)
        assertEquals(e["from"]!!.jsonPrimitive.contentOrNull, es.from)
        assertEquals(e["to"]!!.jsonPrimitive.contentOrNull, es.to)
    }

    @Test fun esAll() = checkEs(Scope.ALL, "es_all")
    @Test fun esCrypto() = checkEs(Scope.CRYPTO, "es_crypto")

    @Test
    fun xirrOfASimpleDoubling() {
        val day = 86_400_000.0
        val r = Metrics.xirr(listOf(0.0 to -100.0, 365.25 * day to 200.0))!!
        assertTrue("r=$r", abs(r - 1.0) < 1e-6)
    }
}
