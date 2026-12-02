package io.github.brunohp89.portfolio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** An answer the Worker refused, with its error code (e.g. "unauthorized", "no_snapshot"). */
class WorkerException(val status: Int, val code: String, message: String) : IOException(message)

/** Shared HTTP client: one connection pool for the Worker, Yahoo, Coinbase and GitHub. */
object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // /wallet can wait for slow banks (the PWA waits up to 40 s).
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
}

/**
 * Client of the portfolio-snapshot Worker. [token] is a device token (or, only while pairing,
 * the main token). Every call runs on the IO dispatcher.
 */
class WorkerApi(baseUrl: String, private val token: String) {
    private val base = normalizeBaseUrl(baseUrl)

    suspend fun wallet(fresh: Boolean = false): Pair<WalletResponse, String> =
        getText(if (fresh) "/wallet?fresh=1" else "/wallet").let { AppJson.decodeFromString<WalletResponse>(it) to it }

    suspend fun accountTransactions(id: String): AccountTransactions =
        AppJson.decodeFromString(getText("/accounts/transactions?id=" + java.net.URLEncoder.encode(id, "UTF-8")))

    suspend fun recentTransactions(days: Int): RecentTransactions =
        AppJson.decodeFromString(getText("/transactions/recent?days=$days"))

    suspend fun check(): CheckResponse = AppJson.decodeFromString(getText("/check"))

    suspend fun labels(): Labels = AppJson.decodeFromString<LabelsResponse>(getText("/labels")).labels

    suspend fun indicators(): String = getText("/indicators")

    suspend fun drawings(): String = getText("/drawings")

    suspend fun devices(): List<Device> = AppJson.decodeFromString<DevicesResponse>(getText("/app/devices")).devices

    /** Snapshot text, or null when [etag] still matches (304). Returns the new ETag too. */
    suspend fun snapshot(etag: String?): Pair<String, String?>? = conditional("/snapshot", etag)

    /** Brief page HTML, or null when [etag] still matches. */
    suspend fun brief(etag: String?): Pair<String, String?>? = conditional("/brief", etag)

    /** Brief data (every section, written by the brief), or null when [etag] still matches; 404 when absent. */
    suspend fun briefData(etag: String?): Pair<String, String?>? = conditional("/brief/data", etag)

    suspend fun briefSummary(): BriefSummary? = try {
        AppJson.decodeFromString<BriefSummary>(getText("/brief/summary"))
    } catch (e: WorkerException) {
        if (e.status == 404) null else throw e
    }

    /** Downloads the brief workbook (.xlsx) into [target]. */
    suspend fun briefXlsx(target: File): File = withContext(Dispatchers.IO) {
        Http.client.newCall(request("/brief/xlsx").build()).execute().use { res ->
            if (!res.isSuccessful) throw errorOf(res.code, res.body.string())
            target.outputStream().use { out -> res.body.byteStream().copyTo(out) }
        }
        target
    }

    suspend fun logos(): Pair<LogosResponse, String> = getText("/institutions/logos").let { AppJson.decodeFromString<LogosResponse>(it) to it }

    suspend fun setLogo(accountId: String, institutionId: String?): LogosResponse =
        AppJson.decodeFromString(post("/institutions/logos", buildJsonObject { put("accountId", accountId); put("institutionId", institutionId) }.toString()))

    suspend fun searchInstitutions(query: String): List<Institution> =
        AppJson.decodeFromString<InstitutionsResponse>(getText("/plaid/institutions?q=" + java.net.URLEncoder.encode(query, "UTF-8"))).institutions

    // ---------- edits (shared with the PWA through the Worker) ----------

    /** Saves the whole indicator list (shared with the PWA); answers the stored list. */
    suspend fun saveIndicators(list: kotlinx.serialization.json.JsonArray): String =
        post("/indicators", buildJsonObject { put("indicators", list) }.toString())

    /** One drawing change (add, remove, clear), the same operations the PWA sends; answers every drawing. */
    suspend fun drawingOp(op: JsonObject): String = post("/drawings", op.toString())


    /** Creates or updates a manual account; answers the whole list. */
    suspend fun manualUpsert(a: ManualAccount): List<ManualAccount> = AppJson.decodeFromString<ManualListResponse>(
        post("/accounts/manual", buildJsonObject {
            put("op", "upsert")
            put("account", buildJsonObject { put("id", a.id); put("name", a.name); put("amount", a.amount); put("currency", a.currency) })
        }.toString()),
    ).accounts

    suspend fun manualDelete(id: String): List<ManualAccount> =
        AppJson.decodeFromString<ManualListResponse>(post("/accounts/manual", buildJsonObject { put("op", "delete"); put("id", id) }.toString())).accounts

    /** Custom display name of an account for every device; empty restores the bank's name. */
    suspend fun rename(id: String, name: String): String = post("/accounts/rename", buildJsonObject { put("id", id); put("name", name) }.toString())

    /** Link token for Plaid Link on Android (itemId = update mode, to re-authorise a linked bank). */
    suspend fun plaidLinkToken(itemId: String?, packageName: String): String {
        val body = buildJsonObject { if (itemId != null) put("itemId", itemId); put("androidPackageName", packageName) }
        val obj = AppJson.parseToJsonElement(post("/plaid/link-token", body.toString())).jsonObject
        return obj["linkToken"]?.jsonPrimitive?.contentOrNull ?: throw WorkerException(502, "plaid_error", "Il Worker non ha restituito il link token")
    }

    suspend fun plaidExchange(publicToken: String, institutionName: String?): String =
        post("/plaid/exchange", buildJsonObject { put("publicToken", publicToken); if (institutionName != null) put("institutionName", institutionName) }.toString())

    suspend fun pair(deviceName: String, scope: String): PairResponse =
        AppJson.decodeFromString(post("/app/pair", AppJson.encodeToString(mapOf("name" to deviceName, "scope" to scope))))

    suspend fun revoke(deviceId: String): String = post("/app/devices/revoke", AppJson.encodeToString(mapOf("id" to deviceId)))

    // ---------- plumbing ----------

    private fun request(path: String) = Request.Builder().url(base + path).header("Authorization", "Bearer $token")

    private suspend fun getText(path: String): String = withContext(Dispatchers.IO) {
        Http.client.newCall(request(path).get().build()).execute().use { res ->
            val body = res.body.string()
            if (!res.isSuccessful) throw errorOf(res.code, body)
            body
        }
    }

    private suspend fun conditional(path: String, etag: String?): Pair<String, String?>? = withContext(Dispatchers.IO) {
        val req = request(path).apply { if (etag != null) header("If-None-Match", etag) }.get().build()
        Http.client.newCall(req).execute().use { res ->
            if (res.code == 304) return@withContext null
            val body = res.body.string()
            if (!res.isSuccessful) throw errorOf(res.code, body)
            body to (res.header("X-File-Version") ?: res.header("ETag"))
        }
    }

    private suspend fun post(path: String, json: String): String = withContext(Dispatchers.IO) {
        val req = request(path).post(json.toRequestBody("application/json".toMediaType())).build()
        Http.client.newCall(req).execute().use { res ->
            val body = res.body.string()
            if (!res.isSuccessful) throw errorOf(res.code, body)
            body
        }
    }

    private fun errorOf(status: Int, body: String): WorkerException {
        val obj = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val code = obj["error"]?.jsonPrimitive?.contentOrNull ?: "http_$status"
        val message = obj["message"]?.jsonPrimitive?.contentOrNull ?: "Il Worker ha risposto $status"
        return WorkerException(status, code, message)
    }

    companion object {
        /** Accepts "name.workers.dev", "https://name.workers.dev/" and similar. */
        fun normalizeBaseUrl(raw: String): String {
            var u = raw.trim().trimEnd('/')
            if (u.isNotEmpty() && !u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) u = "https://$u"
            return u
        }
    }
}

/** User-facing Italian text for a failed call. */
fun Throwable.userMessage(): String = when (this) {
    is WorkerException -> when (code) {
        "unauthorized" -> "Il Worker non accetta più il token di questo telefono: ricollega l'app dalle impostazioni."
        "forbidden" -> "Operazione non permessa con questo token."
        "wallet_rate_limited" -> "Wallet ha chiesto di aspettare: riprova tra un minuto."
        else -> message ?: code
    }
    is java.net.UnknownHostException -> "Nessuna connessione a Internet."
    is java.net.SocketTimeoutException -> "Il server non ha risposto in tempo."
    else -> message ?: javaClass.simpleName
}
