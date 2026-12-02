package io.github.brunohp89.portfolio

import io.github.brunohp89.portfolio.core.Metrics
import io.github.brunohp89.portfolio.core.Position
import io.github.brunohp89.portfolio.core.PriceSource
import io.github.brunohp89.portfolio.core.Scope
import io.github.brunohp89.portfolio.core.SnapshotParser
import io.github.brunohp89.portfolio.data.AccountTransactions
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.LabelsResponse
import io.github.brunohp89.portfolio.data.RecentTransactions
import io.github.brunohp89.portfolio.data.WalletResponse
import io.github.brunohp89.portfolio.notify.PeriodicCheck
import io.github.brunohp89.portfolio.ui.accounts.liquidityUsd
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * Parses real Worker answers saved locally (never committed): set REAL_DIR to a folder with
 * wallet.json, snapshot.json, labels.json, recent.json and tx_plaid.json. Skipped otherwise (CI).
 * Prints counts only, never amounts.
 */
class RealDataSmokeTest {
    private val dir = System.getenv("REAL_DIR")?.let(::File)

    @Test
    fun parsesRealAnswers() {
        assumeTrue(dir != null && File(dir, "wallet.json").exists())
        val w = AppJson.decodeFromString<WalletResponse>(File(dir, "wallet.json").readText())
        assertTrue(w.ok && w.accounts.isNotEmpty())
        assertTrue("liquidity", liquidityUsd(w) != null)
        val broken = PeriodicCheck.brokenConnectors(w, Instant.now())
        println("wallet: ${w.accounts.size} accounts, ${w.manual?.size ?: 0} manual, ${w.plaid?.items?.size ?: 0} Plaid items, broken=${broken.keys}")

        val recent = AppJson.decodeFromString<RecentTransactions>(File(dir, "recent.json").readText())
        println("recent: ${recent.transactions.size} transactions, ${recent.transactions.count { it.id != null }} with id, keys unique=${recent.transactions.map { it.key }.toSet().size == recent.transactions.size}")

        val tx = AppJson.decodeFromString<AccountTransactions>(File(dir, "tx_plaid.json").readText())
        println("detail: ${tx.transactions?.size} transactions, source=${tx.source}")

        val labels = AppJson.decodeFromString<LabelsResponse>(File(dir, "labels.json").readText()).labels
        val snap = SnapshotParser.parse(File(dir, "snapshot.json").readText())
        println("snapshot: ${snap.positions.size} positions, history ${snap.history?.dates?.size} days, flows ${snap.flows?.keys?.size} accounts, benchmark ${snap.benchmark != null}, trades ${snap.trades?.size}")
        val monefy = io.github.brunohp89.portfolio.ui.accounts.Monefy.compute(w, snap.flows?.get(labels.brokerKey ?: "broker"))
        println("monefy: ${monefy?.total} rows=${monefy?.rows?.size} net=${monefy?.brokerNet}")
        for (scope in Scope.entries) {
            // The custom view gets the first market symbol, as a user would pick one.
            val custom = if (scope == Scope.CUSTOM) setOfNotNull(snap.positions.firstOrNull { it.isMarket }?.symbol) else emptySet()
            val m = Metrics(snap, scope, labels.broker ?: "Broker", labels.brokerKey ?: "broker", PriceSource { p: Position -> p.price }, custom = custom)
            val k = m.kpis()
            val twr = m.twr()
            println("$scope: positions=${m.positions.size} value>0=${k.value > 0} irr=${m.irr()?.rate != null} twr=${twr != null} bench=${twr?.let { m.bench(it, emptyMap()) } != null} real=${m.realHistory()?.size} trades=${m.scopeTrades().size}")
            assertTrue(k.value > 0)
        }
    }
}
