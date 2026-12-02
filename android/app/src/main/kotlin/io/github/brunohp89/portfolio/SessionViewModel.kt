package io.github.brunohp89.portfolio

import android.app.Application
import android.os.Build
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.brunohp89.portfolio.data.Connection
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.data.userMessage
import io.github.brunohp89.portfolio.notify.PeriodicCheck
import io.github.brunohp89.portfolio.security.AuthResult
import io.github.brunohp89.portfolio.security.Biometric
import io.github.brunohp89.portfolio.security.Vault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface Session {
    /** No Worker connection yet: the connection screen. */
    data object NotConnected : Session

    /** Connected, token sealed: the lock screen. */
    data object Locked : Session

    /** Unlocked: the token lives in memory only, inside [api]. */
    data class Open(val api: WorkerApi) : Session
}

/** Connection, lock and unlock. Survives rotation; the token is dropped from memory when locking. */
class SessionViewModel(application: Application) : AndroidViewModel(application) {
    private val store = application.app.store
    private val _session = MutableStateFlow<Session>(if (store.connection == null) Session.NotConnected else Session.Locked)
    val session: StateFlow<Session> = _session.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun clearMessage() { _message.value = null }

    fun lock() {
        if (_session.value is Session.Open) _session.value = Session.Locked
    }

    fun unlock(activity: FragmentActivity) {
        val conn = store.connection ?: run { _session.value = Session.NotConnected; return }
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val cipher = try {
                    Vault.decryptCipher(Vault.Key.FULL, conn.fullTokenSealed)
                } catch (_: KeyPermanentlyInvalidatedException) {
                    forget()
                    _message.value = "Le impronte del telefono sono cambiate: per sicurezza il collegamento è stato cancellato. Ricollega l'app."
                    return@launch
                }
                when (val r = Biometric.authenticate(activity, "Sblocca Portfolio", null, cipher)) {
                    is AuthResult.Ok -> {
                        val token = String(Vault.open(r.cipher, conn.fullTokenSealed))
                        _session.value = Session.Open(WorkerApi(conn.baseUrl, token))
                        PeriodicCheck.runNow(getApplication())
                    }
                    is AuthResult.Failed -> if (!r.cancelled) _message.value = r.message
                }
            } catch (e: Exception) {
                _message.value = e.userMessage()
            } finally {
                _busy.value = false
            }
        }
    }

    /**
     * Pairs this phone with the Worker using the main token once: two device tokens are issued
     * (full, sealed behind the fingerprint; notify, read-only for background checks) and the main
     * token is forgotten.
     */
    fun connect(activity: FragmentActivity, baseUrl: String, mainToken: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val main = WorkerApi(baseUrl, mainToken.trim())
            var fullId: String? = null
            var notifyId: String? = null
            try {
                val name = Build.MODEL.ifBlank { "Android" }
                val full = main.pair(name, "full").also { fullId = it.deviceId }
                val notify = main.pair("$name (notifiche)", "notify").also { notifyId = it.deviceId }
                val notifySealed = Vault.sealBackground(notify.token.toByteArray())
                when (val r = Biometric.authenticate(activity, "Proteggi il collegamento", "Conferma con l'impronta per cifrare il token su questo telefono", Vault.encryptCipher(Vault.Key.FULL))) {
                    is AuthResult.Ok -> {
                        val fullSealed = Vault.seal(r.cipher, full.token.toByteArray())
                        store.connection = Connection(WorkerApi.normalizeBaseUrl(baseUrl), fullSealed, full.deviceId, notifySealed, notify.deviceId)
                        _session.value = Session.Open(WorkerApi(baseUrl, full.token))
                        PeriodicCheck.schedule(getApplication())
                        PeriodicCheck.runNow(getApplication())
                    }
                    is AuthResult.Failed -> {
                        revokeQuietly(main, fullId, notifyId)
                        _message.value = if (r.cancelled) "Collegamento annullato." else r.message
                    }
                }
            } catch (e: Exception) {
                revokeQuietly(main, fullId, notifyId)
                _message.value = e.userMessage()
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun revokeQuietly(main: WorkerApi, vararg ids: String?) {
        for (id in ids) if (id != null) runCatching { main.revoke(id) }
    }

    /** Revokes this phone's tokens on the Worker (best effort) and forgets everything local. */
    fun disconnect() {
        viewModelScope.launch {
            val current = _session.value
            val conn = store.connection
            if (current is Session.Open && conn != null) {
                runCatching { current.api.revoke(conn.fullDeviceId) }
                store.notifyToken()?.let { t -> runCatching { WorkerApi(conn.baseUrl, t).revoke(conn.notifyDeviceId) } }
            }
            forget()
        }
    }

    private fun forget() {
        val app = getApplication<Application>().app
        PeriodicCheck.cancel(app)
        app.store.connection = null
        app.cache.clear()
        app.alerts.clear()
        Vault.deleteAll()
        _session.value = Session.NotConnected
    }
}
