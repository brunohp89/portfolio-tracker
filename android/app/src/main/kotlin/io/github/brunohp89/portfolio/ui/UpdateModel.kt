package io.github.brunohp89.portfolio.ui

import android.content.Context
import io.github.brunohp89.portfolio.update.Release
import io.github.brunohp89.portfolio.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateState(
    val checking: Boolean = false,
    val release: Release? = null,
    val checkedAt: Long = 0,
    val progress: Float? = null,
    val error: String? = null,
    val upToDate: Boolean = false,
)

/** "Aggiornamento disponibile": checks GitHub Releases on open, downloads and starts the installer. */
class UpdateModel(private val scope: CoroutineScope, private val context: Context) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    fun check(manual: Boolean = false) {
        if (_state.value.checking) return
        if (!manual && System.currentTimeMillis() - _state.value.checkedAt < 30 * 60 * 1000L) return
        scope.launch {
            _state.update { it.copy(checking = true, error = null, upToDate = false) }
            val r = runCatching { Updater.newer() }
            _state.update {
                it.copy(
                    checking = false,
                    checkedAt = System.currentTimeMillis(),
                    release = r.getOrNull(),
                    upToDate = r.isSuccess && r.getOrNull() == null,
                    error = if (manual) r.exceptionOrNull()?.message else null,
                )
            }
        }
    }

    fun install() {
        val release = _state.value.release ?: return
        if (!Updater.canInstall(context)) {
            Updater.askInstallPermission(context)
            return
        }
        if (_state.value.progress != null) return
        scope.launch {
            _state.update { it.copy(progress = 0f, error = null) }
            try {
                val apk = Updater.download(context, release) { p -> _state.update { it.copy(progress = p) } }
                _state.update { it.copy(progress = null) }
                Updater.install(context, apk)
            } catch (e: Exception) {
                _state.update { it.copy(progress = null, error = e.message ?: "Download non riuscito") }
            }
        }
    }
}
