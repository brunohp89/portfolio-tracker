package io.github.brunohp89.portfolio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.app
import io.github.brunohp89.portfolio.notify.Alert
import io.github.brunohp89.portfolio.notify.AlertType
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun AlertsScreen(onSettings: () -> Unit) {
    val log = LocalContext.current.app.alerts
    LaunchedEffect(Unit) { log.reload() }
    val all by log.items.collectAsState()
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = all.filter { filter == null || it.type.name == filter }
    val zone = io.github.brunohp89.portfolio.core.AppZone.zone
    val byDay = shown.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            ScreenHeader("Avvisi") {
                if (all.any { !it.read }) TextButton(onClick = log::markAllRead) { Text("Segna come letti") }
                SettingsButton(onSettings)
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ChipRow(listOf("" to "Tutti") + AlertType.entries.map { it.name to it.label }, filter ?: "", { filter = it.ifEmpty { null } })
            }
        }
        if (shown.isEmpty()) {
            item {
                Muted("Nessun avviso. Qui compaiono movimenti nuovi, connettori da sistemare, il brief pronto e gli aggiornamenti dell'app.", Modifier.padding(top = 16.dp))
            }
        }
        for ((day, list) in byDay) {
            item(key = "d-$day") {
                val today = LocalDate.now(zone)
                Eyebrow(if (day == today) "Oggi" else if (day == today.minusDays(1)) "Ieri" else Fmt.weekday(day), Modifier.padding(top = 8.dp))
            }
            items(list, key = { it.id }) { AlertRow(it) }
        }
    }
}

@Composable
private fun AlertRow(a: Alert) {
    val m = PortfolioThemeExtras.market
    val (icon, bg, fg) = when {
        a.type == AlertType.CONNECTOR -> Triple(R.drawable.ic_warning, m.warnSoft, m.warn)
        a.type == AlertType.BRIEF -> Triple(R.drawable.ic_tab_brief, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary)
        a.type == AlertType.UPDATE -> Triple(R.drawable.ic_download, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary)
        (a.amount ?: 0.0) > 0 -> Triple(R.drawable.ic_arrow_up, m.upSoft, m.up)
        else -> Triple(R.drawable.ic_tab_accounts, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(a.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Muted(Fmt.time(Instant.ofEpochMilli(a.at)))
                }
                if (a.body.isNotBlank()) Muted(a.body)
            }
            if (!a.read) Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
    }
}
