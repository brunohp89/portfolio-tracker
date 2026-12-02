package io.github.brunohp89.portfolio.ui.brief

import android.content.Intent
import androidx.core.content.FileProvider
import io.github.brunohp89.portfolio.PortfolioApplication
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.BriefSummary
import io.github.brunohp89.portfolio.data.WorkerApi
import io.github.brunohp89.portfolio.data.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.File

data class BriefState(
    val html: String? = null,
    val htmlVersion: String? = null,
    val summary: BriefSummary? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val loadedAt: Long = 0,
    val xlsxBusy: Boolean = false,
    val xlsxError: String? = null,
    /** Every section of the brief as data (portfolio_brief_data.json), when the brief writes it. */
    val data: kotlinx.serialization.json.JsonObject? = null,
    val dataMissing: Boolean = false,
)

/**
 * The daily brief: the full page (GET /brief, cached and revalidated with its ETag) and, when the
 * brief writes it, a small summary (GET /brief/summary) for the native header.
 */
class BriefModel(private val scope: CoroutineScope, private val api: WorkerApi, private val app: PortfolioApplication) {
    private val _state = MutableStateFlow(BriefState())
    val state: StateFlow<BriefState> = _state.asStateFlow()

    init {
        val html = app.cache.get("brief")
        val summary = app.cache.get("briefSummary")?.let { runCatching { AppJson.decodeFromString<BriefSummary>(it) }.getOrNull() }
        val data = app.cache.get("briefData")?.let { runCatching { AppJson.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() }
        _state.update { it.copy(html = html, htmlVersion = app.store.getString("brief.etag"), summary = summary, data = data) }
        load()
    }

    fun loadIfStale() {
        if (System.currentTimeMillis() - _state.value.loadedAt > 15 * 60_000L) load()
    }

    fun load() {
        scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                try {
                    val res = api.briefData(if (_state.value.data != null) app.store.getString("briefData.etag") else null)
                    if (res != null) {
                        val obj = AppJson.parseToJsonElement(res.first) as? kotlinx.serialization.json.JsonObject
                        if (obj != null) {
                            app.cache.put("briefData", res.first)
                            app.store.putString("briefData.etag", res.second)
                            _state.update { it.copy(data = obj, dataMissing = false) }
                        }
                    }
                } catch (e: io.github.brunohp89.portfolio.data.WorkerException) {
                    if (e.status == 404) _state.update { it.copy(dataMissing = true) } else throw e
                }
                val summary = runCatching { api.briefSummary() }.getOrNull()
                if (summary != null) app.cache.put("briefSummary", AppJson.encodeToString(summary))
                val res = api.brief(if (_state.value.html != null) _state.value.htmlVersion else null)
                if (res != null) {
                    app.cache.put("brief", res.first)
                    app.store.putString("brief.etag", res.second)
                    _state.update { it.copy(html = res.first, htmlVersion = res.second) }
                }
                _state.update { it.copy(summary = summary ?: it.summary, loading = false, loadedAt = System.currentTimeMillis()) }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    /** Downloads the workbook and opens it with the phone's spreadsheet app. */
    fun openXlsx() {
        if (_state.value.xlsxBusy) return
        scope.launch {
            _state.update { it.copy(xlsxBusy = true, xlsxError = null) }
            try {
                val dir = File(app.cacheDir, "exports").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val file = api.briefXlsx(File(dir, "Portfolio_Brief.xlsx"))
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                val view = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                app.startActivity(Intent.createChooser(view, "Apri il foglio del brief").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                _state.update { it.copy(xlsxBusy = false) }
            } catch (e: Exception) {
                _state.update { it.copy(xlsxBusy = false, xlsxError = if (e is android.content.ActivityNotFoundException) "Nessuna app per aprire file .xlsx" else e.userMessage()) }
            }
        }
    }
}
