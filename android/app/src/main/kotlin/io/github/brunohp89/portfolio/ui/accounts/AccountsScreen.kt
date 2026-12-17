package io.github.brunohp89.portfolio.ui.accounts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import io.github.brunohp89.portfolio.data.userMessage
import io.github.brunohp89.portfolio.ui.BankAvatar
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.MainActivity
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.data.Account
import io.github.brunohp89.portfolio.data.ManualAccount
import io.github.brunohp89.portfolio.data.WalletResponse
import io.github.brunohp89.portfolio.notify.PeriodicCheck
import io.github.brunohp89.portfolio.ui.ErrorLine
import io.github.brunohp89.portfolio.ui.Eyebrow
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.ui.Muted
import io.github.brunohp89.portfolio.ui.ScreenHeader
import io.github.brunohp89.portfolio.ui.SettingsButton
import io.github.brunohp89.portfolio.ui.StatusDot
import io.github.brunohp89.portfolio.ui.WarnBox
import io.github.brunohp89.portfolio.ui.signColor
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import java.text.Collator
import java.time.Instant
import java.util.Locale

/** One row of the list: a /wallet account or a manual one (no detail). */
private data class Row(val id: String, val name: String, val currency: String, val balance: Double, val account: Account?, val manual: ManualAccount?)

private data class Group(val title: String, val rows: List<Row>)

/** Net liquidity in USD: /wallet totals plus the manual accounts, EUR at /wallet's rate. */
fun liquidityUsd(w: WalletResponse): Double? {
    val rate = w.fx?.rate
    var total = w.totals?.usd ?: run {
        if (rate == null) return null
        (w.totals?.byCurrency?.get("USD") ?: 0.0) + (w.totals?.byCurrency?.get("EUR") ?: 0.0) * rate
    }
    for (m in w.manual.orEmpty()) {
        total += when (m.currency) {
            "USD" -> m.amount
            "EUR" -> if (rate != null) m.amount * rate else return null
            else -> 0.0
        }
    }
    return total
}

private fun groups(w: WalletResponse): List<Group> {
    val collator = Collator.getInstance(Locale.ITALY).apply { strength = Collator.PRIMARY }
    val sort: (List<Row>) -> List<Row> = { rows -> rows.sortedWith { a, b -> collator.compare(a.name, b.name) } }
    val rows = w.accounts.map { Row(it.id, it.name, it.currency, it.balance, it, null) }
    val manual = w.manual.orEmpty().map { Row("manual:" + it.id, it.name, it.currency, it.amount, null, it) }
    val cards = rows.filter { it.account?.type == "CreditCard" }
    val loans = rows.filter { it.account?.type == "Loan" }
    val cash = rows.filter { it.account?.type == "Cash" } + manual
    val bank = rows - cards.toSet() - loans.toSet() - cash.toSet()
    return listOf(
        Group("Conti correnti e risparmio", sort(bank)),
        Group("Carte di credito", sort(cards)),
        Group("Prestiti", sort(loans)),
        Group("Contanti e conti manuali", sort(cash)),
    ).filter { it.rows.isNotEmpty() }
}

@Composable
fun AccountsScreen(model: AccountsModel, tracker: io.github.brunohp89.portfolio.ui.tracker.TrackerModel, onSettings: () -> Unit) {
    val st by model.state.collectAsState()
    val tst by tracker.state.collectAsState()
    val uri = LocalUriHandler.current
    val w = st.wallet
    var pickLogoFor by remember { mutableStateOf<Row?>(null) }
    var renameFor by remember { mutableStateOf<Row?>(null) }
    var manualEdit by remember { mutableStateOf<io.github.brunohp89.portfolio.data.ManualAccount?>(null) }
    var manualNew by remember { mutableStateOf(false) }
    val note by model.actionNote.collectAsState()
    val activity = androidx.compose.ui.platform.LocalContext.current.findMainActivity()
    renameFor?.let { row ->
        RenameDialog(row.name, row.account?.originalName, onSave = { n -> model.rename(row.id, n); renameFor = null }, onDismiss = { renameFor = null })
    }
    if (manualNew || manualEdit != null) {
        val ex = manualEdit
        ManualAccountDialog(ex, onSave = { a -> model.saveManual(a); manualNew = false; manualEdit = null },
            onDelete = ex?.let { { model.deleteManual(it.id, it.name); manualEdit = null } }, onDismiss = { manualNew = false; manualEdit = null })
    }
    pickLogoFor?.let { row ->
        LogoPicker(row.name, onSearch = model::searchInstitutions, onPick = { id -> model.setLogo(row.id, id); pickLogoFor = null }, onDismiss = { pickLogoFor = null })
    }
    // Money already in the broker's figures that the bank has not taken yet: counted once everywhere
    val dismissed by model.dismissedTransit.collectAsState()
    val transit = remember(tst.snapshot, st.recent, st.wallet, dismissed) {
        io.github.brunohp89.portfolio.data.InTransit.find(tst.snapshot?.flows, st.recent, java.time.LocalDate.now(), st.wallet?.accounts, dismissed)
    }
    val transitAdj = io.github.brunohp89.portfolio.data.InTransit.adjustment(transit)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenHeader("Conti") {
                OutlinedButton(onClick = model::forceRefresh, enabled = !st.forcing, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(36.dp)) {
                    if (st.forcing || st.loading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    else Icon(painterResource(R.drawable.ic_refresh), contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  Aggiorna ora", style = MaterialTheme.typography.labelMedium)
                }
                SettingsButton(onSettings)
            }
        }
        if (w == null) {
            item {
                if (st.error != null) ErrorLine(st.error!!) { model.load() }
                else Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            return@LazyColumn
        }
        item {
            Summary(w, st, transitAdj)
            for (t in transit) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (t.amount > 0) "In transito verso Ameriprise " else "In arrivo da Ameriprise ") + Fmt.money(kotlin.math.abs(t.amount), "USD") + " (" + t.date.substring(8, 10) + "/" + t.date.substring(5, 7) + ")" +
                        (if (t.amount > 0) ": già nel conto Ameriprise e tolto dal totale; la banca non l'ha ancora addebitato" else ": uscito da Ameriprise e aggiunto al totale; la banca non l'ha ancora accreditato"),
                    style = MaterialTheme.typography.bodySmall, color = pendingColor(), modifier = Modifier.weight(1f),
                )
                // When the bank has applied it in a way the data does not show (another amount, split in two)
                TextButton(onClick = { model.dismissTransit(t.key) }) { Text(if (t.amount > 0) "Già addebitato" else "Già accreditato", style = MaterialTheme.typography.labelMedium) }
            }
        }
        val broken = PeriodicCheck.brokenConnectors(w, Instant.now())
        items(broken.entries.toList(), key = { "warn-" + it.key }) { (key, text) ->
            val (title, body) = text.split('\n', limit = 2).let { it[0] to it.getOrNull(1) }
            val itemId = key.removePrefix("plaid:")
            WarnBox(title, body, if (key.startsWith("plaid:")) "Riconnetti" else null,
                if (key.startsWith("plaid:")) ({ if (activity != null) model.startPlaid(activity, itemId) else uri.openUri(MainActivity.PWA_URL) }) else null)
        }
        if (st.error != null) item { ErrorLine(st.error!!) { model.load() } }
        if (st.forceNote != null) item { Muted(st.forceNote!!) }
        note?.let { n -> item(key = "note") { Row(verticalAlignment = Alignment.CenterVertically) { Muted(n, Modifier.weight(1f)); TextButton(onClick = model::clearNote) { Text("OK") } } } }
        for (g in groups(w)) {
            item(key = "h-" + g.title) { Eyebrow(g.title, Modifier.padding(top = 4.dp)) }
            items(g.rows, key = { it.id }) { row ->
                AccountRow(row, st.open[row.id], st.logos[row.id], onClick = { if (row.account != null) model.toggle(row.id) else row.manual?.let { manualEdit = it } },
                    onPickLogo = { pickLogoFor = row }, onRename = { renameFor = row })
            }
        }
        val brokerFlows = tst.snapshot?.flows?.get(tst.labels.brokerKey ?: "broker")
        Monefy.compute(w, brokerFlows, transitAdj)?.let { r -> item(key = "monefy") { MonefyCard(r, tst.labels.broker ?: "broker") } }
        w.credit?.let { c ->
            item {
                Muted("Utilizzo complessivo delle carte: ${Fmt.money(c.owed)} su ${Fmt.money(c.limit)} (${Fmt.pct((c.utilizationPct ?: 0.0) / 100, 1, signed = false)})")
            }
        }
        item {
            OutlinedButton(onClick = { manualNew = true }) { Text("Aggiungi conto manuale") }
        }
        w.plaid?.takeIf { it.configured }?.let { p ->
            item(key = "plaid") {
                PlaidSection(p.items, onReconnect = { id -> if (activity != null) model.startPlaid(activity, id) },
                    onLink = { if (activity != null) model.startPlaid(activity, null) }, onSearch = model::searchInstitutions)
            }
        }
        item { Legend() }
    }
}

@Composable
private fun Summary(w: WalletResponse, st: AccountsState, transitAdj: Double = 0.0) {
    val liq = liquidityUsd(w)?.let { it - transitAdj }
    val rate = w.fx?.rate
    val pending = w.accounts.mapNotNull { a -> a.pending?.takeIf { it.known && it.amount != 0.0 }?.let { if (a.currency == "USD") it.amount else if (a.currency == "EUR" && rate != null) it.amount * rate else null } }.sum()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Muted("Liquidità netta")
        Text(Fmt.money(liq, "USD"), style = MaterialTheme.typography.displayMedium.copy(fontSize = MaterialTheme.typography.displayMedium.fontSize * 0.82f))
        val parts = buildList {
            if (liq != null && rate != null) add("≈ " + Fmt.money(liq / rate, "EUR"))
            if (rate != null) add("EURUSD " + Fmt.number(rate, 4))
        }
        Muted(parts.joinToString(" · "))
        if (pending != 0.0) Text("In sospeso " + Fmt.signedMoney(pending, "USD"), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = pendingColor())
        val asOf = if (st.fromCache) "Copia salvata, aggiornamento in corso…" else w.generatedAt?.let { "Aggiornato " + Fmt.whenShort(it) }
        if (asOf != null) Muted(asOf)
        if (w.wallet?.ok == false) {
            Text(
                "Wallet non risponde: i conti letti solo da Wallet sono fermi" + (w.wallet.staleSince?.let { " al " + Fmt.whenShort(it) } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = PortfolioThemeExtras.market.warn,
            )
        }
    }
}

@Composable
private fun AccountRow(row: Row, detail: DetailState?, logo: io.github.brunohp89.portfolio.data.BankLogo?, onClick: () -> Unit, onPickLogo: () -> Unit, onRename: () -> Unit) {
    val a = row.account
    val m = PortfolioThemeExtras.market
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BankAvatar(logo, a?.institution ?: row.name)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourceTag(if (a == null) "M" else if (a.source == "plaid") "P" else if (a.bankSync) "W" else "M")
                    if (a?.balanceLive == true) StatusDot(m.up, 6)
                    Muted(syncText(a), maxLines = 1)
                }
                pendingText(a)?.let { Text(it, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = pendingColor()) }
            }
            Text(Fmt.money(row.balance, row.currency, 2), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = if (row.balance < 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface)
        }
        val credit = a?.credit
        if (credit?.limit != null && credit.limit > 0) {
            val pct = ((credit.utilizationPct ?: 0.0) / 100).coerceIn(0.0, 1.0).toFloat()
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Box(Modifier.fillMaxWidth(pct).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (pct > 0.3f) m.warn else MaterialTheme.colorScheme.primary))
            }
            Muted("${Fmt.pct(pct.toDouble(), 0, signed = false)} del limite di ${Fmt.money(credit.limit, row.currency)}", Modifier.padding(top = 4.dp, bottom = 8.dp))
        }
        if (detail != null) {
            Detail(detail, row.currency)
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Muted("Logo: " + (logo?.name ?: "nessuno"), Modifier.weight(1f))
                TextButton(onClick = onRename) { Text("Rinomina") }
                TextButton(onClick = onPickLogo) { Text("Logo") }
            }
        }
    }
}

/** Search Plaid's institution list (read only) and pick the bank whose logo an account shows. */
@Composable
private fun LogoPicker(accountName: String, onSearch: suspend (String) -> List<io.github.brunohp89.portfolio.data.Institution>, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf(accountName) }
    var results by remember { mutableStateOf<List<io.github.brunohp89.portfolio.data.Institution>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun search() {
        scope.launch {
            error = null
            results = null
            runCatching { onSearch(q) }.onSuccess { results = it }.onFailure { error = it.userMessage() }
        }
    }
    LaunchedEffect(Unit) { if (q.length >= 2) search() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Logo di $accountName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text("Cerca la banca") }, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
                error?.let { ErrorLine(it) }
                val list = results
                if (list == null && error == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                if (list != null && list.isEmpty()) Muted("Nessun istituto trovato")
                list?.forEach { inst ->
                    Text(inst.name, Modifier.fillMaxWidth().clickable { onPick(inst.id) }.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { search() }) { Text("Cerca") } },
        dismissButton = { TextButton(onClick = { onPick(null) }) { Text("Togli logo") } },
    )
}

private fun syncText(a: Account?): String {
    if (a == null) return "inserito a mano"
    if (a.source == "plaid") {
        val parts = mutableListOf<String>()
        parts += if (a.balanceLive) "live " + Fmt.whenShort(a.lastSync) else "sync " + Fmt.whenShort(a.lastSync)
        if (a.txUpdatedAt != null) parts += "mov. " + Fmt.whenShort(a.txUpdatedAt)
        return parts.joinToString(" · ")
    }
    return if (a.bankSync) "sync " + Fmt.whenShort(a.lastSync) else "inserito a mano in Wallet"
}

private fun pendingText(a: Account?): String? {
    val p = a?.pending ?: return null
    if (p.known && p.check == "included" && p.included != 0.0) return "in sospeso " + Fmt.signedMoney(p.included, a.currency, 2) + " · già nel saldo"
    if (!p.known || p.amount == 0.0) return null
    val mark = when (p.check) {
        "ok" -> " ✓"
        "differs" -> " ?"
        "inferred" -> " ≈"
        else -> ""
    }
    return "in sospeso " + Fmt.signedMoney(p.amount, a.currency, 2) + mark
}

@Composable
private fun SourceTag(t: String) {
    Text(
        t,
        modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Detail(d: DetailState, currency: String) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            d.loading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            d.error != null -> ErrorLine(d.error)
            else -> {
                val t = d.data ?: return@Column
                if (t.source == "plaid" && t.posted != null) {
                    Text(
                        androidx.compose.ui.text.buildAnnotatedString {
                            append("Contabilizzato ${Fmt.money(t.posted, currency, 2)} + ")
                            withStyle(androidx.compose.ui.text.SpanStyle(color = pendingColor(), fontWeight = FontWeight.Medium)) { append("in sospeso ${Fmt.signedMoney(t.pending, currency, 2)}") }
                            if ((t.unlisted ?: 0.0) != 0.0) append(" (≈ ${Fmt.money(t.unlisted, currency, 2)} dal disponibile)")
                            append(" = ${Fmt.money(t.balance, currency, 2)}")
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val list = t.transactions.orEmpty()
                if (list.isEmpty()) Muted("Nessun movimento recente")
                for (x in list) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(x.name.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val status = when (x.status) {
                                "pending" -> "in sospeso"
                                "excluded" -> "sostituito dal contabilizzato"
                                "uncleared" -> "non confermato"
                                else -> if (x.transfer) "trasferimento" else null
                            }
                            val held = x.status == "pending" || x.status == "hold"
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Muted(Fmt.whenShort(x.date))
                                if (held) {
                                    // As in the PWA: a gold badge and a gold amount for what is still pending
                                    Text(if (x.status == "hold") "dal disponibile" else "in sospeso", style = MaterialTheme.typography.labelSmall, color = pendingColor(),
                                        modifier = Modifier.border(1.dp, pendingColor(), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                                } else status?.let { Muted(it) }
                            }
                        }
                        Text(
                            Fmt.signedMoney(x.amount, t.currency ?: currency, 2),
                            style = MaterialTheme.typography.bodyMedium,
                            color = when {
                                x.status == "pending" || x.status == "hold" -> pendingColor()
                                x.status == "excluded" -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> signColor(x.amount)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Legend() {
    Muted("P = Plaid (saldo della banca, in sospeso incluso) · W = sincronizzazione Wallet · M = inserito a mano. " +
        "Pallino verde = saldo letto in tempo reale. ✓ la banca conferma il sospeso, ? non coincide, ≈ dedotto dal disponibile, \"già nel saldo\": la banca l'ha già scalato.")
}


/** The MainActivity behind a Compose context (Plaid Link needs it), or null. */
fun android.content.Context.findMainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is android.content.ContextWrapper -> baseContext.findMainActivity()
    else -> null
}

/** Pending amounts in the PWA's gold (#F0B429); a darker gold on the light theme, where that one is unreadable. */
@Composable
internal fun pendingColor(): androidx.compose.ui.graphics.Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) androidx.compose.ui.graphics.Color(0xFFF0B429) else androidx.compose.ui.graphics.Color(0xFF9A6700)
