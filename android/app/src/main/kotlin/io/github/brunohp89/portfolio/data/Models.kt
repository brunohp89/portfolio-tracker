package io.github.brunohp89.portfolio.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** One JSON configuration for every Worker answer: unknown fields are ignored, so new Worker fields never break the app. */
val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    isLenient = true
}

// ---------- /wallet ----------

@Serializable
data class WalletResponse(
    val ok: Boolean = false,
    val generatedAt: String? = null,
    val dataChangedAt: String? = null,
    val syncInProgress: Boolean? = null,
    val pendingIncluded: Boolean = false,
    val fx: Fx? = null,
    val plaid: PlaidInfo? = null,
    val wallet: WalletStatus? = null,
    val accounts: List<Account> = emptyList(),
    val totals: Totals? = null,
    val credit: CreditTotal? = null,
    val manual: List<ManualAccount>? = null,
)

@Serializable
data class Fx(val rate: Double? = null, val asOf: String? = null, val source: String? = null)

@Serializable
data class PlaidInfo(val configured: Boolean = false, val items: List<PlaidItem> = emptyList(), val pendingDays: Int? = null)

@Serializable
data class PlaidItem(
    val itemId: String = "",
    val institution: String? = null,
    val ok: Boolean = true,
    val error: ApiError? = null,
    val lastSync: String? = null,
    val txUpdatedAt: String? = null,
    val health: Health? = null,
    val balanceLive: Boolean = false,
    val txRefreshRequested: Boolean = false,
    val txRefreshThrottled: Boolean = false,
    val txRefreshUnconfirmed: Boolean = false,
    val txRefreshError: ApiError? = null,
    val liveLate: Boolean = false,
)

@Serializable
data class Health(
    val broken: Boolean = false,
    val reason: String? = null,
    val code: String? = null,
    val message: String? = null,
    val since: String? = null,
    val consentExpiresAt: String? = null,
)

@Serializable
data class ApiError(val code: String? = null, val message: String? = null)

@Serializable
data class WalletStatus(val ok: Boolean = true, val error: ApiError? = null, val staleSince: String? = null)

@Serializable
data class Account(
    val id: String,
    val name: String,
    val type: String? = null,
    val currency: String = "USD",
    val source: String = "wallet",
    val institution: String? = null,
    val mask: String? = null,
    val bankSync: Boolean = false,
    val balance: Double = 0.0,
    val postedBalance: Double? = null,
    val pending: Pending? = null,
    val lastRecordDate: String? = null,
    val credit: Credit? = null,
    val lastSync: String? = null,
    val txUpdatedAt: String? = null,
    val health: Health? = null,
    val balanceLive: Boolean = false,
    val itemId: String? = null,
    val originalName: String? = null,
    /** Opening balance of each New York day, last 15 days (Plaid accounts; from the Worker). */
    val history: List<BalancePoint> = emptyList(),
)

@Serializable
data class BalancePoint(val d: String = "", val b: Double = 0.0)

@Serializable
data class Pending(
    val known: Boolean = false,
    val amount: Double = 0.0,
    val listed: Double = 0.0,
    val unlisted: Double = 0.0,
    val count: Int = 0,
    val check: String? = null,
    /** Listed pending that the bank's balance already counts (not added again). */
    val included: Double = 0.0,
)

@Serializable
data class Credit(val owed: Double = 0.0, val limit: Double? = null, val available: Double? = null, val utilizationPct: Double? = null)

@Serializable
data class Totals(val byCurrency: Map<String, Double> = emptyMap(), val usd: Double? = null, val eur: Double? = null)

@Serializable
data class CreditTotal(val owed: Double = 0.0, val limit: Double = 0.0, val utilizationPct: Double? = null)

@Serializable
data class ManualAccount(val id: String, val name: String, val amount: Double = 0.0, val currency: String = "USD")

// ---------- /accounts/transactions ----------

@Serializable
data class AccountTransactions(
    val ok: Boolean = false,
    val id: String = "",
    val source: String = "",
    val currency: String? = null,
    val asOf: String? = null,
    val balance: Double? = null,
    val posted: Double? = null,
    val pending: Double? = null,
    val unlisted: Double? = null,
    val windowDays: Int? = null,
    val transactions: List<Transaction>? = null,
)

@Serializable
data class Transaction(
    val id: String? = null,
    val pendingId: String? = null,
    val date: String = "",
    val name: String = "",
    val amount: Double = 0.0,
    val status: String = "posted",
    val transfer: Boolean = false,
)

// ---------- /transactions/recent ----------

@Serializable
data class RecentTransactions(
    val ok: Boolean = false,
    val since: String? = null,
    val wallet: WalletStatus? = null,
    val transactions: List<RecentTransaction> = emptyList(),
)

@Serializable
data class RecentTransaction(
    val id: String? = null,
    val pendingId: String? = null,
    val source: String = "",
    val accountId: String = "",
    val account: String = "",
    val currency: String = "USD",
    val date: String = "",
    val name: String = "",
    val amount: Double = 0.0,
    val status: String = "posted",
    val transfer: Boolean = false,
) {
    /** Stable key even for a transaction read before the Worker sent ids. */
    val key: String get() = id ?: "$accountId|$date|$name|$amount|$status"
}

// ---------- /check, /labels, /app/* ----------

@Serializable
data class CheckResponse(val ok: Boolean = false, val snapshot: DriveFile? = null, val brief: DriveFile? = null)

@Serializable
data class DriveFile(val id: String = "", val name: String = "", val modifiedTime: String = "")

@Serializable
data class LabelsResponse(val ok: Boolean = false, val labels: Labels = Labels())

@Serializable
data class Labels(val broker: String? = null, val brokerKey: String? = null)

@Serializable
data class PairResponse(val ok: Boolean = false, val deviceId: String = "", val scope: String = "full", val token: String = "")

@Serializable
data class DevicesResponse(val ok: Boolean = false, val devices: List<Device> = emptyList())

@Serializable
data class Device(val id: String, val name: String = "", val scope: String = "full", val createdAt: String? = null)

@Serializable
data class IndicatorsResponse(val ok: Boolean = false, val indicators: List<JsonElement> = emptyList())

@Serializable
data class DrawingsResponse(val ok: Boolean = false, val drawings: JsonElement? = null)

// ---------- /brief/summary (written by the brief, optional) ----------

@Serializable
data class BriefSummary(
    val asof: String? = null,
    val generatedAt: String? = null,
    val headline: String? = null,
    val paragraphs: List<String> = emptyList(),
    val value: Double? = null,
    val dayChange: Double? = null,
    val dayChangePct: Double? = null,
    val mwr: Double? = null,
    val twr: Double? = null,
    val benchmarkTwr: Double? = null,
    val es95: Double? = null,
    val var95: Double? = null,
    val projection: Projection? = null,
    val allocation: List<AllocationSlice> = emptyList(),
)

@Serializable
data class Projection(val date: String? = null, val value: Double? = null, val scenario: String? = null)

@Serializable
data class AllocationSlice(val label: String, val weight: Double)

// ---------- /institutions/logos, /plaid/institutions ----------

@Serializable
data class BankLogo(val name: String? = null, val color: String? = null, val logo: String? = null)

@Serializable
data class LogosResponse(val ok: Boolean = false, val logos: Map<String, BankLogo> = emptyMap())

@Serializable
data class Institution(val id: String, val name: String, val products: List<String> = emptyList(), val oauth: Boolean = false)

@Serializable
data class InstitutionsResponse(val ok: Boolean = false, val institutions: List<Institution> = emptyList())

@Serializable
data class ManualListResponse(val ok: Boolean = false, val accounts: List<ManualAccount> = emptyList())
