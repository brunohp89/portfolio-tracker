package io.github.brunohp89.portfolio.data

import android.content.Context
import android.content.SharedPreferences
import io.github.brunohp89.portfolio.security.Vault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class ThemeChoice(val label: String) { DARK("Scuro"), LIGHT("Chiaro"), SYSTEM("Come il sistema") }

/** User preferences, observable from Compose. */
data class Settings(
    val theme: ThemeChoice = ThemeChoice.DARK,
    val blockScreenshots: Boolean = true,
    val notifyTransactions: Boolean = true,
    /** Expenses at or below this amount (absolute, account currency) are not notified; 0 = all. */
    val notifyMinAmount: Double = 0.0,
    val notifyConnectors: Boolean = true,
    val notifyBrief: Boolean = true,
    val notifyUpdates: Boolean = true,
    /** Portfolio value once a day, after the NYSE close. */
    val notifyDailyValue: Boolean = true,
    val hideAmountsOnLockScreen: Boolean = true,
    val finnhubEnabled: Boolean = true,
    /** Time zone of charts and dates (IANA id); empty = the phone's (the PWA's "Fuso orario"). */
    val timeZone: String = "",
    /** Yahoo proxy URL used instead of the snapshot's; empty = the snapshot's. */
    val proxyOverride: String = "",
    /** Finnhub key used instead of the snapshot's; empty = the snapshot's. */
    val finnhubKeyOverride: String = "",
    /** Seconds between Yahoo polls with the market open (at least 10, as in the PWA). */
    val pollSec: Int = 30,
)

/** Connection to the Worker: URL, sealed device tokens and their ids. Nothing here is readable without the Keystore. */
data class Connection(
    val baseUrl: String,
    val fullTokenSealed: String,
    val fullDeviceId: String,
    val notifyTokenSealed: String,
    val notifyDeviceId: String,
)

/**
 * Preferences and the connection, in SharedPreferences (excluded from every backup by the manifest's
 * data extraction rules). Tokens are stored sealed by [Vault].
 */
class Store(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("portfolio", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(readSettings().also { io.github.brunohp89.portfolio.core.AppZone.set(it.timeZone) })
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private fun readSettings() = Settings(
        theme = runCatching { ThemeChoice.valueOf(prefs.getString("theme", null) ?: "DARK") }.getOrDefault(ThemeChoice.DARK),
        blockScreenshots = prefs.getBoolean("blockScreenshots", true),
        notifyTransactions = prefs.getBoolean("notifyTransactions", true),
        notifyMinAmount = prefs.getFloat("notifyMinAmount", 0f).toDouble(),
        notifyConnectors = prefs.getBoolean("notifyConnectors", true),
        notifyBrief = prefs.getBoolean("notifyBrief", true),
        notifyUpdates = prefs.getBoolean("notifyUpdates", true),
        notifyDailyValue = prefs.getBoolean("notifyDailyValue", true),
        hideAmountsOnLockScreen = prefs.getBoolean("hideAmountsOnLockScreen", true),
        finnhubEnabled = prefs.getBoolean("finnhubEnabled", true),
        timeZone = prefs.getString("timeZone", "") ?: "",
        proxyOverride = prefs.getString("proxyOverride", "") ?: "",
        finnhubKeyOverride = prefs.getString("finnhubKeyOverride", "") ?: "",
        pollSec = prefs.getInt("pollSec", 30).coerceAtLeast(10),
    )

    fun updateSettings(change: (Settings) -> Settings) {
        val s = change(_settings.value)
        prefs.edit()
            .putString("theme", s.theme.name)
            .putBoolean("blockScreenshots", s.blockScreenshots)
            .putBoolean("notifyTransactions", s.notifyTransactions)
            .putFloat("notifyMinAmount", s.notifyMinAmount.toFloat())
            .putBoolean("notifyConnectors", s.notifyConnectors)
            .putBoolean("notifyBrief", s.notifyBrief)
            .putBoolean("notifyUpdates", s.notifyUpdates)
            .putBoolean("notifyDailyValue", s.notifyDailyValue)
            .putBoolean("hideAmountsOnLockScreen", s.hideAmountsOnLockScreen)
            .putBoolean("finnhubEnabled", s.finnhubEnabled)
            .putString("timeZone", s.timeZone)
            .putString("proxyOverride", s.proxyOverride)
            .putString("finnhubKeyOverride", s.finnhubKeyOverride)
            .putInt("pollSec", s.pollSec.coerceAtLeast(10))
            .apply()
        io.github.brunohp89.portfolio.core.AppZone.set(s.timeZone)
        _settings.value = s
    }

    var connection: Connection?
        get() {
            val url = prefs.getString("baseUrl", null) ?: return null
            return Connection(
                baseUrl = url,
                fullTokenSealed = prefs.getString("fullToken", null) ?: return null,
                fullDeviceId = prefs.getString("fullDeviceId", "") ?: "",
                notifyTokenSealed = prefs.getString("notifyToken", null) ?: return null,
                notifyDeviceId = prefs.getString("notifyDeviceId", "") ?: "",
            )
        }
        set(c) {
            val e = prefs.edit()
            if (c == null) {
                listOf("baseUrl", "fullToken", "fullDeviceId", "notifyToken", "notifyDeviceId").forEach { e.remove(it) }
            } else {
                e.putString("baseUrl", c.baseUrl).putString("fullToken", c.fullTokenSealed).putString("fullDeviceId", c.fullDeviceId)
                    .putString("notifyToken", c.notifyTokenSealed).putString("notifyDeviceId", c.notifyDeviceId)
            }
            e.apply()
        }

    /** The read-only token for background checks, or null when not connected. */
    fun notifyToken(): String? = connection?.let { runCatching { String(Vault.openBackground(it.notifyTokenSealed)) }.getOrNull() }

    fun getString(key: String): String? = prefs.getString(key, null)
    fun putString(key: String, value: String?) = prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    fun getLong(key: String): Long = prefs.getLong(key, 0L)
    fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
}

/**
 * Last good answers (wallet, snapshot, brief...) so the app opens at once and works offline. Encrypted
 * with the background Keystore key and kept in noBackupFilesDir.
 */
class Cache(context: Context) {
    private val dir = File(context.noBackupFilesDir, "cache").apply { mkdirs() }

    fun put(name: String, text: String) {
        runCatching { File(dir, "$name.bin").writeText(Vault.sealBackground(text.toByteArray())) }
    }

    fun get(name: String): String? = runCatching {
        val f = File(dir, "$name.bin")
        if (f.exists()) String(Vault.openBackground(f.readText())) else null
    }.getOrNull()

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Names of the cached entries that start with [prefix]. */
    fun names(prefix: String): List<String> = dir.listFiles().orEmpty().map { it.name.removeSuffix(".bin") }.filter { it.startsWith(prefix) }

    fun remove(name: String) { File(dir, "$name.bin").delete() }
}
