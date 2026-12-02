package io.github.brunohp89.portfolio

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.brunohp89.portfolio.data.ThemeChoice
import io.github.brunohp89.portfolio.notify.Notifier
import io.github.brunohp89.portfolio.ui.AppRoot
import io.github.brunohp89.portfolio.ui.theme.PortfolioTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Single activity. A FragmentActivity because BiometricPrompt needs one. The app locks itself when it
 * has been in the background for [LOCK_AFTER_MS].
 */
class MainActivity : FragmentActivity() {
    private val session: SessionViewModel by viewModels()

    /** Tab requested by a notification tap, consumed by the UI. */
    val requestedTab = MutableStateFlow<String?>(null)

    /** Result of Plaid Link, consumed by the Conti screen. Registered at creation, as the SDK requires,
     * so a result that arrives after the bank's OAuth page (even after a process restart) is delivered. */
    val plaidResult = MutableStateFlow<com.plaid.link.result.LinkResult?>(null)
    val plaidLauncher = registerForActivityResult(com.plaid.link.OpenPlaidLink()) { plaidResult.value = it }

    private val lockObserver = object : DefaultLifecycleObserver {
        private var backgroundSince = 0L
        override fun onStop(owner: LifecycleOwner) { backgroundSince = System.currentTimeMillis() }
        override fun onStart(owner: LifecycleOwner) {
            if (backgroundSince != 0L && System.currentTimeMillis() - backgroundSince >= LOCK_AFTER_MS) session.lock()
            backgroundSince = 0L
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestedTab.value = intent?.getStringExtra(Notifier.EXTRA_TAB)
        ProcessLifecycleOwner.get().lifecycle.addObserver(lockObserver)
        val store = app.store
        setContent {
            val settings by store.settings.collectAsState()
            LaunchedEffect(settings.blockScreenshots) {
                if (settings.blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            val dark = when (settings.theme) {
                ThemeChoice.DARK -> true
                ThemeChoice.LIGHT -> false
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
            }
            PortfolioTheme(darkTheme = dark) {
                AppRoot(this, session)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_TAB)?.let { requestedTab.value = it }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lockObserver)
        super.onDestroy()
    }

    companion object {
        const val LOCK_AFTER_MS = 5 * 60 * 1000L
        const val PWA_URL = "https://brunohp89.github.io/portfolio-tracker/"
    }
}
