package io.github.brunohp89.portfolio

import android.app.Application
import io.github.brunohp89.portfolio.data.Cache
import io.github.brunohp89.portfolio.data.Store
import io.github.brunohp89.portfolio.notify.AlertLog
import io.github.brunohp89.portfolio.notify.Notifier
import io.github.brunohp89.portfolio.notify.PeriodicCheck

/** Process-wide singletons. Small enough not to need a DI framework. */
class PortfolioApplication : Application() {
    lateinit var store: Store
        private set
    lateinit var cache: Cache
        private set
    lateinit var alerts: AlertLog
        private set

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        cache = Cache(this)
        alerts = AlertLog(this)
        Notifier.createChannels(this)
        if (store.connection != null) PeriodicCheck.schedule(this)
    }
}

val android.content.Context.app: PortfolioApplication get() = applicationContext as PortfolioApplication
