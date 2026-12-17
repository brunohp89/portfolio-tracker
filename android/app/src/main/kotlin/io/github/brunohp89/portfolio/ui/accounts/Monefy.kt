package io.github.brunohp89.portfolio.ui.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.data.WalletResponse
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.SurfaceCard
import java.text.Collator
import java.util.Locale

/**
 * "Valore Monefy" as the PWA computes it (loader.js renderMonefy): a plain sum with NO currency
 * conversion. Each account's balance is added in its own currency as a bare number, manual accounts
 * included (those named exactly DCA or HSA count as negative, here only), plus the broker's deposits
 * minus withdrawals in dollars (its external flows in the snapshot). The total mixes currencies on
 * purpose, so it has no currency symbol.
 */
object Monefy {
    data class Line(val name: String, val amount: Double, val currency: String)
    data class Result(val rows: List<Line>, val brokerNet: Double, val total: Double, val inTransit: Double = 0.0)

    private val NEGATIVE = setOf("DCA", "HSA")

    /**
     * Null when the wallet or the broker's flows are missing (the PWA hides the section then).
     * [inTransit]: broker deposits the bank has not taken yet (USD, minus withdrawals not yet credited),
     * which both the bank balance and the broker's net deposits hold: taken off once.
     */
    fun compute(w: WalletResponse?, brokerFlows: List<Pair<String, Double>>?, inTransit: Double = 0.0): Result? {
        if (w == null || brokerFlows == null) return null
        val manual = w.manual.orEmpty().map { Line(it.name, if (it.name in NEGATIVE) -kotlin.math.abs(it.amount) else it.amount, it.currency) }
        val collator = Collator.getInstance(Locale.ITALIAN).apply { strength = Collator.SECONDARY }
        val rows = (w.accounts.map { Line(it.name, it.balance, it.currency) } + manual).sortedWith { a, b -> collator.compare(a.name, b.name) }
        val net = brokerFlows.sumOf { it.second }
        val total = Math.round((rows.sumOf { it.amount } + net - inTransit) * 100) / 100.0
        return Result(rows, net, total, inTransit)
    }

    fun plain(v: Double): String = String.format(Locale.US, "%,.2f", v)
}

@Composable
fun MonefyCard(r: Monefy.Result, brokerName: String) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Valore Monefy", Modifier.weight(1f))
            Text(Monefy.plain(r.total), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
        }
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (l in r.rows) Part(l.name, Fmt.money(l.amount, l.currency, 2))
            Part("Versamenti netti $brokerName", Fmt.money(r.brokerNet, "USD", 2))
            if (r.inTransit != 0.0) Part(if (r.inTransit > 0) "In transito (già nei versamenti, non ancora addebitato)" else "In arrivo (già uscito, non ancora accreditato)", Fmt.money(-r.inTransit, "USD", 2))
            HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Part("Somma (senza conversioni)", Monefy.plain(r.total), strong = true)
        }
        Muted("Somma dei saldi dei conti, ciascuno nella sua valuta senza conversioni, più i versamenti netti del broker in USD.", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Part(label: String, value: String, strong: Boolean = false) {
    val color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = color)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = color)
    }
}
