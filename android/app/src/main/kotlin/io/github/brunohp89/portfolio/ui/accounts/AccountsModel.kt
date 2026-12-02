package io.github.brunohp89.portfolio.ui.accounts

import io.github.brunohp89.portfolio.data.AccountTransactions
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.Cache
import io.github.brunohp89.portfolio.data.WalletResponse
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.data.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailState(val loading: Boolean = true, val data: AccountTransactions? = null, val error: String? = null)

data class AccountsState(
    val wallet: WalletResponse? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** Last answer came from the local copy, not from the network. */
    val fromCache: Boolean = false,
    val loadedAt: Long = 0,
    val forcing: Boolean = false,
    val forceNote: String? = null,
    val open: Map<String, DetailState> = emptyMap(),
    val logos: Map<String, io.github.brunohp89.portfolio.data.BankLogo> = emptyMap(),
)

/**
 * Balances from GET /wallet, the same source as the PWA: on open, on return to the foreground after
 * [STALE_MS], and on "Aggiorna ora" (at most once a minute, a second read 90 s later for Plaid's
 * asynchronous transaction refresh, as the PWA does).
 */
class AccountsModel(private val scope: CoroutineScope, private val api: WorkerApi, private val cache: Cache) {
    private val _state = MutableStateFlow(AccountsState())
    val state: StateFlow<AccountsState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var lastForceAt = 0L

    init {
        cache.get(CACHE_KEY)?.let { text ->
            runCatching { AppJson.decodeFromString<WalletResponse>(text) }.getOrNull()?.let { w ->
                _state.update { it.copy(wallet = w, fromCache = true) }
            }
        }
        cache.get("logos")?.let { t -> runCatching { AppJson.decodeFromString<io.github.brunohp89.portfolio.data.LogosResponse>(t) }.getOrNull()?.let { l -> _state.update { it.copy(logos = l.logos) } } }
        load()
        loadLogos()
    }

    private fun loadLogos() {
        scope.launch {
            runCatching { api.logos() }.getOrNull()?.let { (l, text) ->
                cache.put("logos", text)
                _state.update { it.copy(logos = l.logos) }
            }
        }
    }

    suspend fun searchInstitutions(q: String) = api.searchInstitutions(q)

    /** Chooses (or clears, with null) the bank shown for an account. */
    fun setLogo(accountId: String, institutionId: String?) {
        scope.launch {
            runCatching { api.setLogo(accountId, institutionId) }.getOrNull()?.let { l -> _state.update { it.copy(logos = l.logos) } }
        }
    }

    fun loadIfStale() {
        if (System.currentTimeMillis() - _state.value.loadedAt > STALE_MS) load()
    }

    fun load(fresh: Boolean = false) {
        loadJob?.cancel()
        loadJob = scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val (w, text) = api.wallet(fresh)
                cache.put(CACHE_KEY, text)
                _state.update { it.copy(wallet = w, loading = false, fromCache = false, loadedAt = System.currentTimeMillis()) }
                // Reload what is open, so the detail matches the new balance.
                _state.value.open.keys.forEach { loadDetail(it) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    /** "Aggiorna ora": forces a read from the banks. */
    fun forceRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastForceAt < FORCE_MIN_MS) {
            _state.update { it.copy(forceNote = "Aggiornato meno di un minuto fa: riprova tra poco.") }
            return
        }
        lastForceAt = now
        scope.launch {
            _state.update { it.copy(forcing = true, forceNote = null) }
            load(fresh = true)
            loadJob?.join()
            val items = _state.value.wallet?.plaid?.items.orEmpty()
            val note = when {
                items.any { it.liveLate } -> "Alcune banche rispondono lentamente: i saldi arrivano tra poco."
                items.any { it.txRefreshRequested } -> "Movimenti richiesti alle banche: rileggo tra 90 secondi."
                else -> null
            }
            _state.update { it.copy(forcing = false, forceNote = note) }
            if (items.any { it.txRefreshRequested || it.liveLate }) {
                delay(90_000)
                load(fresh = true)
            }
        }
    }

    fun toggle(id: String) {
        if (_state.value.open.containsKey(id)) {
            _state.update { it.copy(open = it.open - id) }
        } else {
            _state.update { it.copy(open = it.open + (id to DetailState())) }
            loadDetail(id)
        }
    }

    private fun loadDetail(id: String) {
        if (id.startsWith("manual:")) return
        scope.launch {
            val result = runCatching { api.accountTransactions(id) }
            _state.update { s ->
                if (!s.open.containsKey(id)) s
                else s.copy(open = s.open + (id to DetailState(loading = false, data = result.getOrNull(), error = result.exceptionOrNull()?.userMessage())))
            }
        }
    }

    companion object {
        private const val CACHE_KEY = "wallet"
        private const val STALE_MS = 10 * 60 * 1000L
        private const val FORCE_MIN_MS = 60 * 1000L
    }
}
