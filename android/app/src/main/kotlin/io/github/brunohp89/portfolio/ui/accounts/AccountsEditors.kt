package io.github.brunohp89.portfolio.ui.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.data.Institution
import io.github.brunohp89.portfolio.data.ManualAccount
import io.github.brunohp89.portfolio.data.PlaidItem
import io.github.brunohp89.portfolio.data.userMessage
import io.github.brunohp89.portfolio.ui.ChipRow
import io.github.brunohp89.portfolio.ui.ErrorLine
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.StatusDot
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlinx.coroutines.launch

/**
 * Amount typed the Italian way, as in the PWA: the comma is the only decimal separator and dots may
 * only group thousands ("1250,50", "1.250,50"); a leading minus for debts. Null when not valid.
 */
fun parseItalianAmount(text: String): Double? {
    val t = text.replace(Regex("[\\s€$]"), "").replace(Regex("^[−–]"), "-")
    if (!Regex("^-?(\\d{1,3}(\\.\\d{3})+|\\d+)(,\\d+)?$").matches(t)) return null
    return t.replace(".", "").replace(',', '.').toDoubleOrNull()?.let { Math.round(it * 100) / 100.0 }
}

private fun amountText(v: Double) = Fmt.number(v, 2).replace(Fmt.MINUS, "-").replace(".", "")

/** Add or edit a manual account (shared with every device through the Worker). */
@Composable
fun ManualAccountDialog(existing: ManualAccount?, onSave: (ManualAccount) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var amount by remember { mutableStateOf(existing?.let { amountText(it.amount) } ?: "") }
    var currency by remember { mutableStateOf(existing?.currency ?: "USD") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Nuovo conto manuale" else "Modifica conto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Nome") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(amount, { amount = it; error = null }, label = { Text("Importo") }, placeholder = { Text("1.250,50") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    // Decimal keypads have no minus key: this flips the sign (debts).
                    OutlinedButton(onClick = { amount = if (amount.trim().startsWith("-")) amount.trim().removePrefix("-") else "-" + amount.trim() }) { Text("±") }
                }
                ChipRow(listOf("USD" to "USD", "EUR" to "EUR"), currency, { currency = it })
                Muted("Virgola per i decimali, ad esempio 1250,50 o 1.250,50. Negativo per un debito. Visibile su tutti i dispositivi.")
                error?.let { ErrorLine(it) }
                if (onDelete != null) {
                    if (!confirmDelete) TextButton(onClick = { confirmDelete = true }) { Text("Elimina conto", color = MaterialTheme.colorScheme.error) }
                    else TextButton(onClick = onDelete) { Text("Conferma eliminazione", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val v = parseItalianAmount(amount)
                if (v == null) { error = "Importo non valido: usa la virgola per i decimali, ad esempio 1250,50"; return@TextButton }
                val id = existing?.id ?: (System.currentTimeMillis().toString(36) + (1000..9999).random().toString(36))
                onSave(ManualAccount(id, name.replace(Regex("\\s+"), " ").trim().ifEmpty { "Conto manuale" }, v, currency))
            }) { Text("Salva") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/** Custom name of an account for every device; empty restores the bank's name. */
@Composable
fun RenameDialog(current: String, original: String?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rinomina conto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nome") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Muted("Vale su tutti i dispositivi." + (original?.let { " Nome della banca: $it. Lascia vuoto per ripristinarlo." } ?: " Lascia vuoto per ripristinare il nome della banca."))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Salva") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/** Plaid section: linked banks with their state, Riconnetti, link a new bank, institution search. */
@Composable
fun PlaidSection(items: List<PlaidItem>, onReconnect: (String) -> Unit, onLink: () -> Unit, onSearch: suspend (String) -> List<Institution>) {
    var confirmLink by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val m = PortfolioThemeExtras.market
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Eyebrow("Banche collegate con Plaid", Modifier.padding(top = 8.dp))
        for (it in items) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val broken = it.health?.broken == true || (!it.ok && it.error != null)
                StatusDot(if (broken) m.warn else m.up)
                Column(Modifier.weight(1f)) {
                    Text(it.institution ?: "Banca", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                    Muted(
                        if (broken) (it.health?.message ?: it.error?.message ?: "Da ricollegare")
                        else "Sync " + Fmt.whenShort(it.lastSync) + (it.health?.consentExpiresAt?.let { c -> " · consenso fino al " + Fmt.whenShort(c) } ?: ""),
                    )
                }
                TextButton(onClick = { onReconnect(it.itemId) }) { Text("Riconnetti", color = if (broken) m.warn else MaterialTheme.colorScheme.primary) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirmLink = true }) { Text("Collega una banca") }
            OutlinedButton(onClick = { searching = true }) { Text("Cerca istituto") }
        }
        Muted("Riconnetti rifà solo il login di una banca già collegata e non consuma Item del piano Plaid.")
    }
    if (confirmLink) {
        AlertDialog(
            onDismissRequest = { confirmLink = false },
            title = { Text("Collegare una nuova banca?") },
            text = { Text("Usa uno dei 10 Item del piano Plaid, anche se poi la scolleghi. Per una banca già collegata usa Riconnetti. Prima verifica con \"Cerca istituto\" che Plaid la supporti.") },
            confirmButton = { TextButton(onClick = { confirmLink = false; onLink() }) { Text("Collega") } },
            dismissButton = { TextButton(onClick = { confirmLink = false }) { Text("Annulla") } },
        )
    }
    if (searching) InstitutionSearchDialog(onSearch, onDismiss = { searching = false })
}

/** Read-only lookup of Plaid's institution list, with the products each institution supports. */
@Composable
private fun InstitutionSearchDialog(onSearch: suspend (String) -> List<Institution>, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Institution>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun go() {
        if (q.trim().length < 2) return
        scope.launch {
            busy = true; error = null
            runCatching { onSearch(q.trim()) }.onSuccess { results = it }.onFailure { error = it.userMessage() }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cerca istituto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(q, { q = it }, label = { Text("Nome della banca") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { go() }))
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                error?.let { ErrorLine(it) }
                results?.let { list ->
                    if (list.isEmpty()) Muted("Nessun istituto trovato.")
                    for (i in list) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(i.name, style = MaterialTheme.typography.bodyMedium)
                            Muted((if ("transactions" in i.products) "Movimenti supportati" else "Movimenti NON supportati") + (if (i.oauth) " · login sul sito della banca (OAuth)" else ""))
                        }
                    }
                }
                Muted("Sola lettura: non collega niente e non usa Item.")
            }
        },
        confirmButton = { TextButton(onClick = { go() }) { Text("Cerca") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } },
    )
}

@Suppress("unused")
private fun Modifier.clickableIf(on: Boolean, f: () -> Unit) = if (on) this.clickable(onClick = f) else this
