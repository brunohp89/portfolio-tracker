package io.github.brunohp89.portfolio.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.R

/** The four sections of the bottom bar. The tracker is the first page. */
enum class Section(val label: String, @param:DrawableRes val icon: Int, val comingIn: String) {
    Tracker("Tracker", R.drawable.ic_tab_tracker, "Valore live, grafico a candele, KPI e posizioni."),
    Accounts("Conti", R.drawable.ic_tab_accounts, "Saldi Plaid e Wallet, movimenti, in sospeso."),
    Brief("Brief", R.drawable.ic_tab_brief, "Sintesi del brief notturno, brief completo, PDF e XLSX."),
    Alerts("Avvisi", R.drawable.ic_tab_alerts, "Storico delle notifiche: movimenti, connettori, brief."),
}

@Composable
fun PortfolioApp() {
    var current by rememberSaveable { mutableStateOf(Section.Tracker) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Section.entries.forEach { section ->
                    NavigationBarItem(
                        selected = section == current,
                        onClick = { current = section },
                        icon = { Icon(painterResource(section.icon), contentDescription = null) },
                        label = { Text(section.label, style = MaterialTheme.typography.labelMedium) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        PlaceholderScreen(current, Modifier.padding(padding))
    }
}

@Composable
private fun PlaceholderScreen(section: Section, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(section.label, style = MaterialTheme.typography.headlineSmall)
        Text(section.comingIn, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Versione $version", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
