package io.github.brunohp89.portfolio.notify

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brunohp89.portfolio.app
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.RecentTransaction
import io.github.brunohp89.portfolio.data.Settings
import io.github.brunohp89.portfolio.data.Store
import io.github.brunohp89.portfolio.data.WalletResponse
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.data.WorkerException
import io.github.brunohp89.portfolio.ui.Fmt
import io.github.brunohp89.portfolio.update.Updater
import kotlinx.serialization.encodeToString
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Background check, every ~15 minutes while the phone has network (Android may stretch the
 * interval in battery saving). Reads the Worker with the read-only "notify" token and raises:
 * new transactions, broken connectors, a new brief, a new app version.
 */
class PeriodicCheck(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = ctx.app.store
        val conn = store.connection ?: return Result.success()
        val token = store.notifyToken() ?: return Result.success()
        val api = WorkerApi(conn.baseUrl, token)
        val settings = store.settings.value
        var failed = false
        val steps: List<suspend () -> Unit> = listOf(
            { checkTransactions(ctx, store, api, settings) },
            { checkConnectors(ctx, store, api, settings) },
            { checkBrief(ctx, store, api, settings) },
            { checkUpdate(ctx, store, settings) },
            { checkDailyValue(ctx, store, api, settings) },
        )
        for (step in steps) {
            try {
                step()
            } catch (e: WorkerException) {
                if (e.status == 401) return Result.success() // token revoked: nothing to retry
                failed = true
            } catch (_: Exception) {
                failed = true
            }
        }
        store.putLong(KEY_LAST_RUN, System.currentTimeMillis())
        return if (failed && runAttemptCount < 3) Result.retry() else Result.success()
    }

    // ---------- transactions ----------

    private suspend fun checkTransactions(ctx: Context, store: Store, api: WorkerApi, settings: Settings) {
        val recent = api.recentTransactions(days = 5).transactions
        val seen = loadSeen(store)
        val firstRun = store.getString(KEY_SEEN) == null
        // Before this version only ids were remembered: record the contents of what is there now
        // without notifying it again.
        val contentsKnown = store.getString(KEY_FP_READY) != null
        val fresh = mutableListOf<RecentTransaction>()
        // Wallet re-creates a bank's records at every sync of that bank, with new ids (Hype: about
        // every 8 hours), so a transaction is also recognised by its contents. The n-th identical
        // transaction of a day counts on its own, so two equal purchases still give two alerts.
        val occurrences = HashMap<String, Int>()
        for (t in recent) {
            val fp0 = fingerprint(t)
            val n = (occurrences[fp0] ?: 0) + 1
            occurrences[fp0] = n
            val fp = "$fp0#$n"
            val known = seen.containsKey(t.key) || seen.containsKey(fp) || !contentsKnown
            seen[t.key] = t.date
            seen[fp] = t.date
            if (known) continue
            // A posted transaction replacing a pending one already notified: no second alert.
            if (t.pendingId != null && seen.containsKey(t.pendingId)) continue
            if (t.status == "excluded") continue
            if (!firstRun) fresh += t
        }
        saveSeen(store, seen)
        store.putString(KEY_FP_READY, "1")
        if (firstRun || !settings.notifyTransactions) return
        val shown = fresh.filter { t -> t.amount > 0 || abs(t.amount) > settings.notifyMinAmount }
        if (shown.isEmpty()) return
        val publicText = if (settings.hideAmountsOnLockScreen) "Nuovo movimento" else null
        if (shown.size > MAX_SINGLE) {
            val body = shown.take(6).joinToString("\n") { line(it) } + if (shown.size > 6) "\n…" else ""
            Notifier.post(
                ctx,
                Alert("tx-batch-${shown.first().key}", AlertType.TRANSACTION, "${shown.size} nuovi movimenti", body, System.currentTimeMillis()),
                TAB_ACCOUNTS,
                if (publicText != null) "${shown.size} nuovi movimenti" else null,
            )
            return
        }
        for (t in shown) {
            val pending = if (t.status == "pending") " · in sospeso" else ""
            Notifier.post(
                ctx,
                Alert(
                    id = "tx-${t.key}",
                    type = AlertType.TRANSACTION,
                    title = Fmt.signedMoney(t.amount, t.currency, 2) + " · " + t.name.ifBlank { "Movimento" },
                    body = t.account + pending,
                    at = System.currentTimeMillis(),
                    amount = t.amount,
                ),
                TAB_ACCOUNTS,
                publicText,
            )
        }
    }

    /** Contents of a transaction: account, day, amount and description (case and spaces ignored). */
    private fun fingerprint(t: RecentTransaction) =
        "fp|" + t.accountId + "|" + t.date.take(10) + "|" + Math.round(t.amount * 100) + "|" + t.name.uppercase().replace(Regex("\\s+"), " ").trim()

    private fun line(t: RecentTransaction) = Fmt.signedMoney(t.amount, t.currency, 2) + " · " + t.name.ifBlank { "Movimento" } + " (" + t.account + ")"

    private fun loadSeen(store: Store): MutableMap<String, String> =
        runCatching { AppJson.decodeFromString<Map<String, String>>(store.getString(KEY_SEEN) ?: "{}").toMutableMap() }.getOrDefault(mutableMapOf())

    private fun saveSeen(store: Store, seen: Map<String, String>) {
        val cutoff = LocalDate.now().minusDays(40).toString()
        store.putString(KEY_SEEN, AppJson.encodeToString(seen.filterValues { it >= cutoff }))
    }

    // ---------- connectors ----------

    private suspend fun checkConnectors(ctx: Context, store: Store, api: WorkerApi, settings: Settings) {
        val (wallet, _) = api.wallet()
        val broken = brokenConnectors(wallet, Instant.now())
        val before = runCatching { AppJson.decodeFromString<Map<String, String>>(store.getString(KEY_BROKEN) ?: "{}") }.getOrDefault(emptyMap())
        store.putString(KEY_BROKEN, AppJson.encodeToString(broken))
        if (!settings.notifyConnectors) return
        for ((key, text) in broken) {
            if (before.containsKey(key)) continue
            val (title, body) = text.split('\n', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            Notifier.post(ctx, Alert("conn-$key-${LocalDate.now()}", AlertType.CONNECTOR, title, body, System.currentTimeMillis()), TAB_ACCOUNTS, null)
        }
        for ((key, text) in before) {
            if (broken.containsKey(key)) continue
            val title = text.substringBefore('\n').replace("da ricollegare", "di nuovo collegata").replace("non sincronizza", "sincronizza di nuovo")
            ctx.app.alerts.add(Alert("conn-ok-$key-${System.currentTimeMillis()}", AlertType.CONNECTOR, title, "Connettore ripristinato", System.currentTimeMillis()))
        }
    }

    // ---------- brief ----------

    private suspend fun checkBrief(ctx: Context, store: Store, api: WorkerApi, settings: Settings) {
        val brief = api.check().brief ?: return
        val previous = store.getString(KEY_BRIEF_VERSION)
        store.putString(KEY_BRIEF_VERSION, brief.modifiedTime)
        if (previous == null || previous == brief.modifiedTime || !settings.notifyBrief) return
        val summary = runCatching { api.briefSummary() }.getOrNull()
        val body = if (summary?.value != null) {
            listOfNotNull(
                Fmt.money(summary.value),
                summary.dayChangePct?.let { Fmt.pct(it) },
                summary.mwr?.let { "MWR " + Fmt.pct(it, 1, signed = false) },
            ).joinToString(" · ")
        } else {
            "Il brief di oggi è disponibile"
        }
        Notifier.post(ctx, Alert("brief-${brief.modifiedTime}", AlertType.BRIEF, "Brief pronto", body, System.currentTimeMillis()), TAB_BRIEF, "Brief pronto")
    }

    // ---------- daily portfolio value ----------

    /**
     * Once a day, at the first check after 16:10 New York time: the portfolio at the latest prices
     * (Yahoo through the snapshot's proxy, crypto included), the day's change and the net worth.
     */
    private suspend fun checkDailyValue(ctx: Context, store: Store, api: WorkerApi, settings: Settings) {
        if (!settings.notifyDailyValue) return
        val ny = java.time.ZonedDateTime.now(io.github.brunohp89.portfolio.core.Nyse.NY)
        if (ny.toLocalTime() < java.time.LocalTime.of(16, 10)) return
        val day = ny.toLocalDate().toString()
        if (store.getString(KEY_VALUE_DAY) == day) return
        val text = api.snapshot(null)?.first ?: return
        val snap = io.github.brunohp89.portfolio.core.SnapshotParser.parse(text)
        val market = io.github.brunohp89.portfolio.tracker.MarketData(settings.proxyOverride.ifBlank { null } ?: snap.proxy)
        val held = snap.positions.filter { it.isMarket && it.qty != 0.0 }
        val quotes = held.map { market.yahooSymbol(it) }.distinct().chunked(20).flatMap { runCatching { market.spark(it).entries }.getOrDefault(emptySet()) }.associate { it.key to it.value }
        if (held.isNotEmpty() && quotes.isEmpty()) return // no prices now: try at the next check
        var value = 0.0; var dayChange = 0.0; var prevValue = 0.0
        for (p in snap.positions) {
            if (!p.isMarket) { value += p.value; prevValue += p.value; continue }
            val q = quotes[market.yahooSymbol(p)]
            val px = q?.price ?: p.price
            value += p.qty * px
            val prev = q?.prev
            if (prev != null && prev > 0) { dayChange += p.qty * (px - prev); prevValue += p.qty * prev } else prevValue += p.qty * px
        }
        val wallet = runCatching { api.wallet().first }.getOrNull()
        val liq0 = wallet?.let { io.github.brunohp89.portfolio.ui.accounts.liquidityUsd(it) }
        // A transfer to the broker the bank has not taken yet would be counted twice
        val recent = runCatching { api.recentTransactions(days = 14).transactions }.getOrNull()
        val dismissed = io.github.brunohp89.portfolio.ui.accounts.AccountsModel.readDismissed(ctx.app.cache)
        val liq = liq0?.let { it - io.github.brunohp89.portfolio.data.InTransit.adjustment(io.github.brunohp89.portfolio.data.InTransit.find(snap.flows, recent, LocalDate.now(), wallet.accounts, dismissed)) }
        store.putString(KEY_VALUE_DAY, day)
        val body = listOfNotNull(
            "Oggi " + Fmt.signedMoney(dayChange) + " (" + Fmt.pct(if (prevValue != 0.0) dayChange / prevValue else 0.0) + ")",
            liq?.let { "Patrimonio " + Fmt.money(value + it) },
        ).joinToString(" · ")
        Notifier.post(ctx, Alert("value-$day", AlertType.VALUE, "Portafoglio " + Fmt.money(value), body, System.currentTimeMillis()), TAB_TRACKER, "Valore del portafoglio")
    }

    // ---------- app updates ----------

    private suspend fun checkUpdate(ctx: Context, store: Store, settings: Settings) {
        if (!settings.notifyUpdates) return
        val now = System.currentTimeMillis()
        if (now - store.getLong(KEY_UPDATE_AT) < Duration.ofHours(6).toMillis()) return
        store.putLong(KEY_UPDATE_AT, now)
        val release = Updater.newer() ?: return
        if (store.getString(KEY_UPDATE_NOTIFIED) == release.versionCode.toString()) return
        store.putString(KEY_UPDATE_NOTIFIED, release.versionCode.toString())
        Notifier.post(ctx, Alert("update-${release.versionCode}", AlertType.UPDATE, "Aggiornamento disponibile", "${release.name}: aprilo dall'app per installarlo", now), TAB_TRACKER, null)
    }

    companion object {
        private const val NAME = "portfolio-check"
        private const val NAME_NOW = "portfolio-check-now"
        const val KEY_LAST_RUN = "check.lastRun"
        private const val KEY_SEEN = "check.seenTx"
        private const val KEY_FP_READY = "check.seenTxContents"
        private const val KEY_BROKEN = "check.broken"
        private const val KEY_BRIEF_VERSION = "check.briefVersion"
        private const val KEY_VALUE_DAY = "check.valueDay"
        private const val KEY_UPDATE_AT = "check.updateAt"
        private const val KEY_UPDATE_NOTIFIED = "check.updateNotified"
        private const val MAX_SINGLE = 3
        const val TAB_TRACKER = "tracker"
        const val TAB_ACCOUNTS = "accounts"
        const val TAB_BRIEF = "brief"

        private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<PeriodicCheck>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** One check right away (app opened, settings changed). */
        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<PeriodicCheck>().setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME_NOW, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }

        /**
         * Connectors needing attention, key -> "title\nbody": Plaid banks Plaid reports broken, Wallet
         * failing, and Wallet bank-synced accounts not synced for more than 24 hours.
         */
        fun brokenConnectors(w: WalletResponse, now: Instant): Map<String, String> {
            val out = linkedMapOf<String, String>()
            w.plaid?.items?.forEach { item ->
                val name = item.institution ?: "Banca"
                val health = item.health
                if (health?.broken == true) {
                    val why = when (health.reason) {
                        "consent_expired" -> "Consenso Plaid scaduto"
                        "update_failing" -> "Plaid non riesce ad aggiornare i movimenti"
                        else -> health.message ?: health.code ?: "Plaid chiede di rifare il login"
                    }
                    out["plaid:${item.itemId}"] = "$name da ricollegare\n$why"
                } else if (!item.ok && item.error != null) {
                    out["plaid:${item.itemId}"] = "$name da ricollegare\n" + (item.error.message ?: item.error.code ?: "Errore Plaid")
                }
            }
            val ws = w.wallet
            if (ws != null && !ws.ok && ws.error?.code != "wallet_rate_limited") {
                out["wallet"] = "Wallet non sincronizza\n" + (ws.error?.message ?: "Errore Wallet")
            }
            for (a in w.accounts) {
                if (a.source != "wallet" || !a.bankSync) continue
                val last = a.lastSync?.let { Fmt.parseInstant(it) } ?: continue
                if (Duration.between(last, now).toHours() >= 24) {
                    out["wallet-sync:${a.id}"] = "${a.name} non sincronizza\nUltima sincronizzazione ${Fmt.whenShort(a.lastSync)}"
                }
            }
            return out
        }
    }
}
