package io.github.brunohp89.portfolio.data

import java.time.LocalDate
import kotlin.math.abs

/**
 * Money moving between a bank and the broker that both sides count at once. A deposit started at
 * the broker (an ACH pull) shows in the broker's export, and so in the brief's snapshot, days before
 * the bank takes it off the account: until then net worth would count it twice. A withdrawal can
 * leave the broker before the bank credits it, and would be missing.
 *
 * A broker flow of the last [WINDOW_DAYS] days is in transit until a bank transaction with the
 * opposite amount (to the cent, pending or posted, from 3 days before the flow) appears; each bank
 * transaction answers one flow only.
 */
object InTransit {
    const val WINDOW_DAYS = 10L

    /** A broker flow not yet seen at the bank: [amount] > 0 is a deposit to the broker. */
    data class Item(val date: String, val amount: Double)

    fun find(snapshotFlows: Map<String, List<Pair<String, Double>>>?, recent: List<RecentTransaction>?, today: LocalDate): List<Item> {
        if (snapshotFlows == null || recent == null) return emptyList() // cannot tell: change nothing
        val from = today.minusDays(WINDOW_DAYS).toString()
        // Broker flows only: the crypto rows are coins arriving in a wallet, not bank money.
        val flows = snapshotFlows.filterKeys { it != "crypto" }.values.flatten()
            .filter { (d, a) -> d >= from && abs(a) >= 0.01 }
            .sortedBy { it.first }
        val used = HashSet<String>()
        val out = ArrayList<Item>()
        for ((d, a) in flows) {
            val earliest = runCatching { LocalDate.parse(d.take(10)).minusDays(3).toString() }.getOrDefault(d)
            val match = recent.firstOrNull { t ->
                t.key !in used && t.status != "excluded" && t.currency == "USD" &&
                    abs(t.amount + a) < 0.005 && t.date.take(10) >= earliest
            }
            if (match != null) used += match.key else out += Item(d.take(10), a)
        }
        return out
    }

    /** What to take off net worth: the deposits counted twice minus the withdrawals not yet arrived. */
    fun adjustment(items: List<Item>): Double = items.sumOf { it.amount }
}
