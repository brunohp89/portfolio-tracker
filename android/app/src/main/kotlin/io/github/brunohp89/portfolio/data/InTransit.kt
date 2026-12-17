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
    data class Item(val date: String, val amount: Double) {
        /** Key under which the owner can mark it as already taken by the bank. */
        val key: String get() = date + "|" + Math.round(amount * 100)
    }

    /**
     * A flow is no longer in transit when (1) a bank transaction with the opposite amount is listed,
     * or (2) an account's balance moved by that amount beyond its listed transactions since an opening
     * balance of the flow's day or later ([accounts]' history: the bank applied it before Plaid lists
     * it), or (3) the owner marked it in [dismissed].
     */
    fun find(
        snapshotFlows: Map<String, List<Pair<String, Double>>>?,
        recent: List<RecentTransaction>?,
        today: LocalDate,
        accounts: List<Account>? = null,
        dismissed: Set<String> = emptySet(),
    ): List<Item> {
        if (snapshotFlows == null || recent == null) return emptyList() // cannot tell: change nothing
        val from = today.minusDays(WINDOW_DAYS).toString()
        // Broker flows only: the crypto rows are coins arriving in a wallet, not bank money.
        val flows = snapshotFlows.filterKeys { it != "crypto" }.values.flatten()
            .filter { (d, a) -> d >= from && abs(a) >= 0.01 }
            .sortedBy { it.first }
        val used = HashSet<String>()
        val usedAccounts = HashSet<String>()
        val out = ArrayList<Item>()
        for ((d, a) in flows) {
            val item = Item(d.take(10), a)
            if (item.key in dismissed) continue
            val earliest = runCatching { LocalDate.parse(d.take(10)).minusDays(3).toString() }.getOrDefault(d)
            val match = recent.firstOrNull { t ->
                t.key !in used && t.status != "excluded" && t.currency == "USD" &&
                    abs(t.amount + a) < 0.005 && t.date.take(10) >= earliest
            }
            if (match != null) { used += match.key; continue }
            val moved = accounts.orEmpty().firstOrNull { acc -> acc.id !in usedAccounts && balanceMoved(acc, recent, -a, d.take(10)) }
            if (moved != null) { usedAccounts += moved.id; continue }
            out += item
        }
        return out
    }

    /**
     * Whether [acc]'s balance moved by [change] (to within $1 or 0.5%) beyond the transactions listed
     * since one of its opening balances from the day before [day] on. Transactions dated on that
     * opening day may or may not be in it, so both readings are tried.
     */
    private fun balanceMoved(acc: Account, recent: List<RecentTransaction>, change: Double, day: String): Boolean {
        if (acc.currency != "USD" || acc.history.isEmpty()) return false
        val since = runCatching { LocalDate.parse(day).minusDays(1).toString() }.getOrDefault(day)
        val tol = maxOf(1.0, abs(change) * 0.005)
        val txs = recent.filter { it.accountId == acc.id && it.status != "excluded" }
        for (h in acc.history.filter { it.d >= since }) {
            val after = txs.filter { it.date.take(10) > h.d }.sumOf { it.amount }
            val onOrAfter = txs.filter { it.date.take(10) >= h.d }.sumOf { it.amount }
            for (listed in listOf(after, onOrAfter)) {
                if (abs((acc.balance - h.b - listed) - change) <= tol) return true
            }
        }
        return false
    }

    /** What to take off net worth: the deposits counted twice minus the withdrawals not yet arrived. */
    fun adjustment(items: List<Item>): Double = items.sumOf { it.amount }
}
