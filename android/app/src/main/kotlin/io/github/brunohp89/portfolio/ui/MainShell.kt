package io.github.brunohp89.portfolio.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.brunohp89.portfolio.MainActivity
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.app
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.notify.Notifier
import io.github.brunohp89.portfolio.notify.PeriodicCheck
import io.github.brunohp89.portfolio.ui.accounts.AccountsModel
import io.github.brunohp89.portfolio.ui.accounts.AccountsScreen
import io.github.brunohp89.portfolio.ui.brief.BriefModel
import io.github.brunohp89.portfolio.ui.brief.BriefScreen
import io.github.brunohp89.portfolio.ui.tracker.TrackerModel
import io.github.brunohp89.portfolio.ui.tracker.TrackerScreen

/** The four sections of the bottom bar. The tracker is the first page. */
enum class Section(val key: String, val label: String, @param:DrawableRes val icon: Int) {
    Tracker(PeriodicCheck.TAB_TRACKER, "Tracker", R.drawable.ic_tab_tracker),
    Accounts(PeriodicCheck.TAB_ACCOUNTS, "Conti", R.drawable.ic_tab_accounts),
    Brief(PeriodicCheck.TAB_BRIEF, "Brief", R.drawable.ic_tab_brief),
    Alerts("alerts", "Avvisi", R.drawable.ic_tab_alerts),
}

/** Screen state of an unlocked session. Built for one [WorkerApi]: a new unlock builds new models. */
class DataViewModel(application: Application) : AndroidViewModel(application) {
    private var api: WorkerApi? = null
    lateinit var accounts: AccountsModel
        private set
    lateinit var tracker: TrackerModel
        private set
    lateinit var brief: BriefModel
        private set
    val update = UpdateModel(viewModelScope, application)

    fun attach(api: WorkerApi) {
        if (this.api === api) return
        this.api = api
        // A new unlock: the previous session's price feeds must not keep running.
        if (this::tracker.isInitialized) tracker.stop()
        val app = getApplication<Application>().app
        accounts = AccountsModel(viewModelScope, api, app.cache)
        tracker = TrackerModel(viewModelScope, api, app)
        brief = BriefModel(viewModelScope, api, app)
    }

    override fun onCleared() {
        if (this::tracker.isInitialized) tracker.stop()
        super.onCleared()
    }
}

@Composable
fun MainShell(activity: MainActivity, api: WorkerApi, onDisconnect: () -> Unit) {
    val vm: DataViewModel = viewModel()
    vm.attach(api)
    var current by rememberSaveable { mutableStateOf(Section.Tracker) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val requested by activity.requestedTab.collectAsState()
    LaunchedEffect(requested) {
        val r = requested ?: return@LaunchedEffect
        Section.entries.firstOrNull { it.key == r }?.let { current = it; settingsOpen = false }
        activity.requestedTab.value = null
    }
    LaunchedEffect(Unit) { vm.update.check() }
    // Plaid Link result (new bank or reconnection), delivered by the activity's launcher.
    LaunchedEffect(Unit) {
        activity.plaidResult.collect { r ->
            if (r != null) {
                activity.plaidResult.value = null
                current = Section.Accounts
                vm.accounts.onPlaidResult(activity.app, r)
            }
        }
    }
    // Android 13+ shows notifications only after the user allows them: ask once, after pairing.
    val context = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val store = context.app.store
        if (!Notifier.canPost(context) && store.getString("notifications.asked") == null) {
            store.putString("notifications.asked", "1")
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.accounts.loadIfStale()
        vm.tracker.resume()
        vm.brief.loadIfStale()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.tracker.pause() }
    val alerts by LocalContext.current.app.alerts.items.collectAsState()
    val unread = alerts.count { !it.read }

    BackHandler(enabled = settingsOpen) { settingsOpen = false }
    BackHandler(enabled = !settingsOpen && current != Section.Tracker) { current = Section.Tracker }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!settingsOpen) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Section.entries.forEach { section ->
                        NavigationBarItem(
                            selected = section == current,
                            onClick = { current = section },
                            icon = {
                                if (section == Section.Alerts && unread > 0) {
                                    BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.error) { Text(if (unread > 99) "99+" else unread.toString()) } }) {
                                        Icon(painterResource(section.icon), contentDescription = null)
                                    }
                                } else {
                                    Icon(painterResource(section.icon), contentDescription = null)
                                }
                            },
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
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val openSettings = { settingsOpen = true }
            if (settingsOpen) {
                SettingsScreen(api, vm.update, vm.tracker, onBack = { settingsOpen = false }, onDisconnect = onDisconnect)
            } else {
                when (current) {
                    Section.Tracker -> TrackerScreen(vm.tracker, vm.update, vm.accounts, openSettings)
                    Section.Accounts -> AccountsScreen(vm.accounts, vm.tracker, openSettings)
                    Section.Brief -> BriefScreen(vm.brief, vm.tracker, openSettings)
                    Section.Alerts -> AlertsScreen(openSettings)
                }
            }
        }
    }
}
