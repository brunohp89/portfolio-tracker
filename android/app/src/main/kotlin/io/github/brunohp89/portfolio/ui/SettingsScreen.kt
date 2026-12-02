package io.github.brunohp89.portfolio.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.BuildConfig
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.app
import io.github.brunohp89.portfolio.data.Device
import io.github.brunohp89.portfolio.data.ThemeChoice
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.notify.Notifier
import io.github.brunohp89.portfolio.notify.PeriodicCheck

@Composable
fun SettingsScreen(api: WorkerApi, update: UpdateModel, onBack: () -> Unit, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val store = context.app.store
    val s by store.settings.collectAsState()
    val up by update.state.collectAsState()
    var devices by remember { mutableStateOf<List<Device>?>(null) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var canNotify by remember { mutableStateOf(Notifier.canPost(context)) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canNotify = it }
    LaunchedEffect(api) { devices = runCatching { api.devices() }.getOrNull() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = "Indietro") }
            Text("Impostazioni", style = MaterialTheme.typography.headlineSmall)
        }

        Eyebrow("Aspetto")
        for (t in ThemeChoice.entries) {
            Row(Modifier.fillMaxWidth().clickable { store.updateSettings { it.copy(theme = t) } }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = s.theme == t, onClick = { store.updateSettings { it.copy(theme = t) } })
                Text(t.label)
            }
        }
        Toggle("Blocca screenshot e anteprima", "Nasconde l'app nelle app recenti e impedisce gli screenshot", s.blockScreenshots) { v -> store.updateSettings { it.copy(blockScreenshots = v) } }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Eyebrow("Notifiche")
        if (!canNotify) {
            WarnBox("Notifiche disattivate", "Android non permette ancora all'app di mostrarle", "Attiva", { askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) })
        }
        Toggle("Nuovi movimenti", if (s.notifyMinAmount <= 0) "Tutti i movimenti" else "Uscite sopra ${Fmt.money(s.notifyMinAmount)}, tutte le entrate", s.notifyTransactions) { v -> store.updateSettings { it.copy(notifyTransactions = v) } }
        if (s.notifyTransactions) {
            ChipRow(
                listOf("0" to "Tutti", "25" to "Uscite > $25", "100" to "Uscite > $100"),
                s.notifyMinAmount.toInt().toString(),
                { v -> store.updateSettings { it.copy(notifyMinAmount = v.toDouble()) } },
                Modifier.padding(start = 4.dp),
            )
        }
        Toggle("Connettori rotti", "Banca da ricollegare, Wallet non sincronizzato", s.notifyConnectors) { v -> store.updateSettings { it.copy(notifyConnectors = v) } }
        Toggle("Brief pronto", "Ogni notte, quando arriva il brief", s.notifyBrief) { v -> store.updateSettings { it.copy(notifyBrief = v) } }
        Toggle("Aggiornamenti dell'app", "Quando c'è una nuova versione", s.notifyUpdates) { v -> store.updateSettings { it.copy(notifyUpdates = v) } }
        Toggle("Importi nascosti col telefono bloccato", "Sulla schermata di blocco solo \"Nuovo movimento\"", s.hideAmountsOnLockScreen) { v -> store.updateSettings { it.copy(hideAmountsOnLockScreen = v) } }
        val last = store.getLong(PeriodicCheck.KEY_LAST_RUN)
        Muted(
            "Il controllo gira ogni 15 minuti circa" + (if (last > 0) ", l'ultimo " + Fmt.whenShort(java.time.Instant.ofEpochMilli(last).toString()) else "") +
                ". Se le notifiche arrivano in ritardo, imposta la batteria dell'app su \"Senza restrizioni\".",
        )
        TextButton(onClick = {
            context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }) { Text("Apri le impostazioni dell'app") }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Eyebrow("Prezzi")
        Toggle("Prezzi azionari live (Finnhub)", "Senza, i prezzi arrivano da Yahoo ogni 30 secondi", s.finnhubEnabled) { v -> store.updateSettings { it.copy(finnhubEnabled = v) } }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Eyebrow("Versione")
        Text("Portfolio ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
        when {
            up.release != null -> OutlinedButton(onClick = update::install) { Text(if (up.progress != null) "Download ${(up.progress!! * 100).toInt()}%" else "Installa ${up.release!!.name}") }
            up.checking -> Muted("Controllo in corso…")
            else -> OutlinedButton(onClick = { update.check(manual = true) }) { Text("Controlla aggiornamenti") }
        }
        if (up.upToDate) Muted("Hai l'ultima versione.")
        up.error?.let { ErrorLine(it) }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Eyebrow("Dispositivi collegati al Worker")
        val list = devices
        if (list == null) Muted("Elenco non disponibile")
        else if (list.isEmpty()) Muted("Nessun dispositivo")
        else for (d in list) {
            Muted("${d.name} · ${if (d.scope == "notify") "solo notifiche" else "completo"}" + (d.createdAt?.let { " · dal " + Fmt.whenShort(it) } ?: ""))
        }
        Muted("Se perdi il telefono, revoca i suoi token dalla PWA o chiedi a Claude: il token della PWA resta valido.")
        if (!confirmDisconnect) {
            OutlinedButton(onClick = { confirmDisconnect = true }, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Scollega questo telefono") }
        } else {
            WarnBox("Scollegare il telefono?", "I token di questo telefono vengono revocati e i dati locali cancellati. Per ricollegarlo serve il token della PWA.", "Scollega", onDisconnect)
            TextButton(onClick = { confirmDisconnect = false }) { Text("Annulla") }
        }
    }
}

@Composable
private fun Toggle(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (sub != null) Muted(sub)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
