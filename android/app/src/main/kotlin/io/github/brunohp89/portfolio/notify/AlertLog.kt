package io.github.brunohp89.portfolio.notify

import android.content.Context
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.security.Vault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

enum class AlertType(val label: String) {
    TRANSACTION("Movimenti"),
    CONNECTOR("Connettori"),
    BRIEF("Brief"),
    UPDATE("Aggiornamenti"),
    VALUE("Valore"),
}

@Serializable
data class Alert(
    val id: String,
    val type: AlertType,
    val title: String,
    val body: String,
    val at: Long,
    val read: Boolean = false,
    /** Amount for transaction alerts: colours the icon (in or out). */
    val amount: Double? = null,
)

/**
 * History of every alert (the Avvisi screen), newest first, at most [MAX] entries. Encrypted on disk
 * with the background key, because it holds amounts and merchant names.
 */
class AlertLog(context: Context) {
    private val file = File(context.noBackupFilesDir, "alerts.bin")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Alert>> = _items.asStateFlow()

    private fun load(): List<Alert> = runCatching {
        if (!file.exists()) emptyList() else AppJson.decodeFromString<List<Alert>>(String(Vault.openBackground(file.readText())))
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(list: List<Alert>) {
        _items.value = list
        runCatching { file.writeText(Vault.sealBackground(AppJson.encodeToString(list).toByteArray())) }
    }

    @Synchronized
    fun add(alert: Alert) {
        // Another process (the background check) may have written meanwhile.
        val current = load()
        if (current.any { it.id == alert.id }) return
        save((listOf(alert) + current).take(MAX))
    }

    @Synchronized
    fun markAllRead() = save(load().map { it.copy(read = true) })

    @Synchronized
    fun reload() { _items.value = load() }

    @Synchronized
    fun clear() = save(emptyList())

    companion object {
        const val MAX = 300
    }
}
