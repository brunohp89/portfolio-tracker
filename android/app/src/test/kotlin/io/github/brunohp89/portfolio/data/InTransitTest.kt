package io.github.brunohp89.portfolio.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class InTransitTest {
    private val today = LocalDate.parse("2026-12-16")
    private fun tx(date: String, amount: Double, status: String = "posted", id: String = "$date$amount") =
        RecentTransaction(id = id, accountId = "usaa-k", account = "USAA K", date = date, name = "AMERIPRISE", amount = amount, status = status)

    @Test fun depositNotYetAtTheBankIsInTransit() {
        val items = InTransit.find(mapOf("ameriprise" to listOf("2026-12-16" to 7000.0)), listOf(tx("2026-12-15", -25.0)), today)
        assertEquals(listOf(InTransit.Item("2026-12-16", 7000.0)), items)
        assertEquals(7000.0, InTransit.adjustment(items), 0.0)
    }

    @Test fun depositTakenByTheBankIsNot() {
        assertEquals(emptyList<InTransit.Item>(), InTransit.find(mapOf("ameriprise" to listOf("2026-12-16" to 7000.0)), listOf(tx("2026-12-17", -7000.0, "pending")), today))
    }

    @Test fun withdrawalNotYetCreditedCountsBack() {
        val items = InTransit.find(mapOf("ameriprise" to listOf("2026-12-15" to -3000.0)), emptyList(), today)
        assertEquals(-3000.0, InTransit.adjustment(items), 0.0)
    }

    @Test fun oldFlowsCryptoAndUnknownBankDataChangeNothing() {
        val flows = mapOf("ameriprise" to listOf("2026-08-07" to 15000.0), "crypto" to listOf("2026-12-15" to 500.0))
        assertEquals(emptyList<InTransit.Item>(), InTransit.find(flows, emptyList(), today))
        assertEquals(emptyList<InTransit.Item>(), InTransit.find(mapOf("ameriprise" to listOf("2026-12-16" to 7000.0)), null, today))
    }

    @Test fun oneBankDebitAnswersOneDeposit() {
        val items = InTransit.find(mapOf("ameriprise" to listOf("2026-12-15" to 1000.0, "2026-12-16" to 1000.0)), listOf(tx("2026-12-16", -1000.0)), today)
        assertEquals(1, items.size)
    }
}
