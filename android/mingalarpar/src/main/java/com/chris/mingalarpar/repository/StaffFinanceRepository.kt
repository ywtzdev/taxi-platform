package com.chris.mingalarpar.repository

import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.RedeemCodeModel
import com.taxi.core.models.TopUpRecord
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Staff finance over the existing finance collections (deposits, redeem codes).
 * Keeps app-side role/UI decisions in one place; money changes are server-authorized.
 */
object StaffFinanceRepository {
    data class DashboardData(
        val records: List<TopUpRecord>,
        val redeemCodes: List<RedeemCodeModel>,
        val redeemWalletHistory: List<Map<String, Any>>
    )

    // Finance screen owns the visible state because Realtime payloads are applied there.
    // The repository owns only server cursors + full-repair cadence. This avoids a stale
    // repository cache from re-introducing a row that Realtime already deleted in the UI.
    private val dashboardSyncMutex = Mutex()
    private var topUpUpdatedAtCursor: String? = null
    private var redeemUpdatedAtCursor: String? = null
    private var walletUpdatedAtCursor: String? = null
    private var lastDashboardFullSnapshotAt = 0L

    private const val DASHBOARD_FULL_REPAIR_MS = 7_200_000L
    private const val DASHBOARD_LIMIT = 1000
    private const val PENDING_DEPOSIT_PAGE_LIMIT = 100
    private const val PENDING_DEPOSIT_MAX_PAGES = 100

    // Realtime events already contain the changed document. These pure mappers let
    // the UI apply that payload directly instead of re-downloading three 1000-row
    // finance collections after every deposit/redeem/history mutation.
    fun topUpFromPayload(id: String, data: Map<String, Any>): TopUpRecord = TopUpRecord(
        id = id,
        userId = data["userId"] as? String ?: "",
        driverPhone = data["driverPhone"] as? String ?: "",
        amount = (data["amount"] as? Number)?.toInt() ?: 0,
        paymentMethod = data["paymentMethod"] as? String ?: "",
        slipUrl = data["slipUrl"] as? String ?: "",
        timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
        status = data["status"] as? String ?: "completed",
        type = data["type"] as? String ?: "deposit",
        processedById = data["processedById"] as? String ?: ""
    )

    fun redeemFromPayload(
        data: Map<String, Any>,
        fallbackCreatedByName: String = "အမည်မသိ"
    ): RedeemCodeModel {
        val createdById = data["createdBy"] as? String ?: ""
        val storedName = data["createdByName"] as? String ?: ""
        return RedeemCodeModel(
            code = data["code"] as? String ?: "",
            amount = (data["amount"] as? Number)?.toInt() ?: 0,
            status = data["status"] as? String ?: "active",
            usedBy = data["usedBy"] as? String ?: "",
            timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
            createdById = createdById,
            createdByName = storedName.trim().ifBlank { fallbackCreatedByName }
        )
    }

    fun walletHistoryFromPayload(id: String, data: Map<String, Any>): Map<String, Any> =
        data + ("\$id" to id)

    private val topUpSelectFields = listOf(
        "userId", "driverPhone", "amount", "paymentMethod",
        "slipUrl", "timestamp", "status", "type", "processedById"
    )

    private val redeemSelectFields = listOf(
        "code", "amount", "status", "usedBy",
        "timestamp", "createdBy", "createdByName"
    )

    private val walletSelectFields = listOf(
        "userId", "amount", "type", "description", "timestamp"
    )

    private suspend fun mapRedeemRows(
        rows: List<Map<String, Any>>,
        previousNamesByCode: Map<String, String> = emptyMap()
    ): List<RedeemCodeModel> {
        val creatorIdsNeedingNames = rows.mapNotNull { data ->
            val code = (data["code"] as? String).orEmpty().trim()
            val storedName = (data["createdByName"] as? String).orEmpty().trim()
            val previousName = previousNamesByCode[code].orEmpty().trim()
            val creatorId = (data["createdBy"] as? String).orEmpty().trim()

            creatorId.takeIf {
                storedName.isBlank() &&
                    previousName.isBlank() &&
                    it.isNotBlank()
            }
        }.distinct()

        val userNameById = mutableMapOf<String, String>()
        val phoneByUserId = mutableMapOf<String, String>()

        creatorIdsNeedingNames.chunked(100).forEach { creatorIdChunk ->
            val userResults = AppwriteClient.databases.listDocuments(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_USERS,
                listOf(
                    Query.equal("userId", creatorIdChunk),
                    Query.limit(creatorIdChunk.size.coerceAtLeast(1)),
                    Query.select(listOf("userId", "phone", "name"))
                )
            )

            userResults.documents.forEach { doc ->
                val id = (doc.data["userId"] as? String).orEmpty().trim()
                val phone = (doc.data["phone"] as? String).orEmpty().trim()
                val name = (doc.data["name"] as? String).orEmpty().trim()
                if (id.isNotBlank()) {
                    phoneByUserId[id] = phone
                    if (name.isNotBlank()) userNameById[id] = name
                }
            }
        }

        val unresolvedPhones = phoneByUserId
            .filterKeys { it !in userNameById }
            .values
            .filter { it.isNotBlank() }
            .distinct()

        unresolvedPhones.chunked(100).forEach { phoneChunk ->
            val profileResults = AppwriteClient.databases.listDocuments(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_DRIVERS,
                listOf(
                    Query.equal("phone", phoneChunk),
                    Query.limit(phoneChunk.size.coerceAtLeast(1)),
                    Query.select(listOf("phone", "name"))
                )
            )

            val profileNameByPhone = profileResults.documents.associate { doc ->
                (doc.data["phone"] as? String).orEmpty() to
                    (doc.data["name"] as? String).orEmpty().trim()
            }

            phoneByUserId.forEach { (userId, phone) ->
                val profileName = profileNameByPhone[phone].orEmpty()
                if (profileName.isNotBlank()) {
                    userNameById.putIfAbsent(userId, profileName)
                }
            }
        }

        return rows.map { data ->
            val code = data["code"] as? String ?: ""
            val creatorId = data["createdBy"] as? String ?: ""
            val previousName = previousNamesByCode[code].orEmpty()

            redeemFromPayload(
                data = data,
                fallbackCreatedByName = previousName.ifBlank {
                    userNameById[creatorId].orEmpty().ifBlank { "အမည်မသိ" }
                }
            )
        }
    }

    // Pending approvals are an actionable queue, not history. Fetch them separately
    // with the existing status+timestamp index so a 1000-row history cap can never
    // hide a real request. Cursor pagination also protects future volume growth.
    private suspend fun loadPendingDepositQueuePaged(): List<TopUpRecord> {
        val records = mutableListOf<TopUpRecord>()
        var cursorAfter: String? = null
        repeat(PENDING_DEPOSIT_MAX_PAGES) {
            val queries = mutableListOf(
                Query.equal("status", "pending"),
                Query.orderDesc("timestamp"),
                Query.limit(PENDING_DEPOSIT_PAGE_LIMIT),
                Query.select(topUpSelectFields)
            )
            cursorAfter?.let { queries.add(Query.cursorAfter(it)) }
            val page = AppwriteClient.databases.listDocuments(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_TOPUPS,
                queries
            )
            val pageRows = page.documents.map { doc -> topUpFromPayload(doc.id, doc.data) }
            records += pageRows.filter { row -> com.chris.mingalarpar.feature.finance.domain.FinanceRecordClassifier.isPendingDriverWalletDeposit(row) }
            if (page.documents.size < PENDING_DEPOSIT_PAGE_LIMIT) return records
            cursorAfter = page.documents.lastOrNull()?.id ?: return records
        }
        throw IllegalStateException("Pending deposit queue exceeded safe pagination bound")
    }

    private suspend fun loadDashboardFullSnapshot(): DashboardData {
        val topUps = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_TOPUPS,
            listOf(
                Query.orderDesc("timestamp"),
                Query.limit(DASHBOARD_LIMIT),
                Query.select(topUpSelectFields)
            )
        )

        val redeemResults = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_REDEEMS,
            listOf(
                Query.limit(DASHBOARD_LIMIT),
                Query.select(redeemSelectFields)
            )
        )

        val walletHistoryResults = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            "WalletHistory",
            listOf(
                Query.equal("type", "redeem_code"),
                Query.limit(DASHBOARD_LIMIT),
                Query.select(walletSelectFields)
            )
        )

        val pendingDeposits = loadPendingDepositQueuePaged()
        val records = com.chris.mingalarpar.feature.finance.domain.FinanceRecordClassifier
            .retainPendingWhenBounding(
                topUps.documents.map { obj -> topUpFromPayload(obj.id, obj.data) } + pendingDeposits,
                DASHBOARD_LIMIT
            )

        val redeemCodes = mapRedeemRows(
            rows = redeemResults.documents.map { it.data }
        ).sortedByDescending { it.timestamp }

        val walletHistory = walletHistoryResults.documents
            .map { walletHistoryFromPayload(it.id, it.data) }
            .sortedByDescending { (it["timestamp"] as? Number)?.toLong() ?: 0L }

        topUpUpdatedAtCursor = topUps.documents
            .mapNotNull { it.updatedAt }
            .maxOrNull()
        redeemUpdatedAtCursor = redeemResults.documents
            .mapNotNull { it.updatedAt }
            .maxOrNull()
        walletUpdatedAtCursor = walletHistoryResults.documents
            .mapNotNull { it.updatedAt }
            .maxOrNull()

        lastDashboardFullSnapshotAt = System.currentTimeMillis()

        return DashboardData(
            records = records,
            redeemCodes = redeemCodes,
            redeemWalletHistory = walletHistory
        )
    }

    private suspend fun loadDashboardDelta(
        previous: DashboardData
    ): DashboardData {
        val topUpCursor = topUpUpdatedAtCursor
        val redeemCursor = redeemUpdatedAtCursor
        val walletCursor = walletUpdatedAtCursor

        if (
            topUpCursor.isNullOrBlank() ||
            redeemCursor.isNullOrBlank() ||
            walletCursor.isNullOrBlank()
        ) {
            return loadDashboardFullSnapshot()
        }

        val safeTopUpCursor: String = requireNotNull(topUpCursor)
        val safeRedeemCursor: String = requireNotNull(redeemCursor)
        val safeWalletCursor: String = requireNotNull(walletCursor)

        val topUpDelta = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_TOPUPS,
            listOf(
                Query.greaterThan("\$updatedAt", safeTopUpCursor),
                Query.orderAsc("\$updatedAt"),
                Query.limit(DASHBOARD_LIMIT),
                Query.select(topUpSelectFields)
            )
        )

        val redeemDelta = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_REDEEMS,
            listOf(
                Query.greaterThan("\$updatedAt", safeRedeemCursor),
                Query.orderAsc("\$updatedAt"),
                Query.limit(DASHBOARD_LIMIT),
                Query.select(redeemSelectFields)
            )
        )

        val walletDelta = AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            "WalletHistory",
            listOf(
                Query.equal("type", "redeem_code"),
                Query.greaterThan("\$updatedAt", safeWalletCursor),
                Query.orderAsc("\$updatedAt"),
                Query.limit(DASHBOARD_LIMIT),
                Query.select(walletSelectFields)
            )
        )

        // Never advance a capped cursor past unseen financial rows.
        if (
            topUpDelta.documents.size >= DASHBOARD_LIMIT ||
            redeemDelta.documents.size >= DASHBOARD_LIMIT ||
            walletDelta.documents.size >= DASHBOARD_LIMIT
        ) {
            return loadDashboardFullSnapshot()
        }

        val recordsById = previous.records
            .associateBy { it.id }
            .toMutableMap()

        topUpDelta.documents.forEach { doc ->
            recordsById[doc.id] = topUpFromPayload(doc.id, doc.data)
        }

        val previousNamesByCode = previous.redeemCodes
            .associate { it.code to it.createdByName }

        val deltaRedeemCodes = mapRedeemRows(
            rows = redeemDelta.documents.map { it.data },
            previousNamesByCode = previousNamesByCode
        )

        val redeemByCode = previous.redeemCodes
            .associateBy { it.code }
            .toMutableMap()

        deltaRedeemCodes.forEach { model ->
            redeemByCode[model.code] = model
        }

        val walletById = previous.redeemWalletHistory
            .mapNotNull { row ->
                row["\$id"]?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { id -> id to row }
            }
            .toMap()
            .toMutableMap()

        walletDelta.documents.forEach { doc ->
            walletById[doc.id] = walletHistoryFromPayload(doc.id, doc.data)
        }

        var newestTopUpCursor = safeTopUpCursor
        topUpDelta.documents.forEach { doc ->
            doc.updatedAt?.let { updatedAt ->
                if (updatedAt > newestTopUpCursor) newestTopUpCursor = updatedAt
            }
        }

        var newestRedeemCursor = safeRedeemCursor
        redeemDelta.documents.forEach { doc ->
            doc.updatedAt?.let { updatedAt ->
                if (updatedAt > newestRedeemCursor) newestRedeemCursor = updatedAt
            }
        }

        var newestWalletCursor = safeWalletCursor
        walletDelta.documents.forEach { doc ->
            doc.updatedAt?.let { updatedAt ->
                if (updatedAt > newestWalletCursor) newestWalletCursor = updatedAt
            }
        }

        topUpUpdatedAtCursor = newestTopUpCursor
        redeemUpdatedAtCursor = newestRedeemCursor
        walletUpdatedAtCursor = newestWalletCursor

        return DashboardData(
            records = com.chris.mingalarpar.feature.finance.domain.FinanceRecordClassifier
                .retainPendingWhenBounding(recordsById.values.toList(), DASHBOARD_LIMIT),
            redeemCodes = redeemByCode.values
                .sortedByDescending { it.timestamp }
                .take(DASHBOARD_LIMIT),
            redeemWalletHistory = walletById.values
                .sortedByDescending { (it["timestamp"] as? Number)?.toLong() ?: 0L }
                .take(DASHBOARD_LIMIT)
        )
    }

    suspend fun loadDashboard(
        previous: DashboardData? = null,
        forceFull: Boolean = false
    ): Result<DashboardData> = runCatching {
        withContext(Dispatchers.IO) {
            dashboardSyncMutex.withLock {
                val fullRepairDue =
                    System.currentTimeMillis() - lastDashboardFullSnapshotAt >=
                        DASHBOARD_FULL_REPAIR_MS

                if (forceFull || previous == null || fullRepairDue) {
                    loadDashboardFullSnapshot()
                } else {
                    loadDashboardDelta(previous)
                }
            }
        }
    }

    suspend fun reviewDriverWalletDeposit(
        record: TopUpRecord,
        approved: Boolean,
        reviewerUserId: String
    ): Result<Unit> = runCatching {
        require(record.userId.isNotBlank() && record.driverPhone.isNotBlank()) {
            "Deposit owner identity မပြည့်စုံပါ။ User ID / Phone မရှိသော ငွေသွင်းလွှာကို Approve/Reject မလုပ်နိုင်ပါ။"
        }

        require(reviewerUserId.isNotBlank()) { "Approver User ID မရှိပါ" }
        // Actor and target wallet are determined independently by the authenticated server.
        val result = V39BusinessApi.financial("REVIEW_WALLET_DEPOSIT", JSONObject()
            .put("requestId", record.id)
            .put("decision", if (approved) "approve" else "reject"),
            "deposit-review:${record.id}:$approved")
        val expected = if (approved) "completed" else "rejected"
        check(result.optString("status") == expected) {
            "ဤငွေသွင်းလွှာကို အခြား Staff က ${result.optString("status")} အဖြစ် ဆောင်ရွက်ပြီးဖြစ်သည်။"
        }
        Unit
    }

    suspend fun directWalletAdjustment(
        targetUserId: String,
        amount: Int,
        deposit: Boolean
    ): Result<Unit> = runCatching {
        require(targetUserId.isNotBlank()) { "User ID ထည့်ပါ" }
        require(amount > 0) { "ငွေပမာဏမှန်ကန်စွာထည့်ပါ" }
        require(BackendCapabilityRegistry.current().financeV2Enabled) {
            "Secure direct wallet backend is unavailable"
        }
        V39BusinessApi.financial(
            action = "DIRECT_TRANSFER",
            payload = JSONObject()
                .put("targetUserId", targetUserId.trim())
                .put("amount", amount)
                .put("direction", if (deposit) "deposit" else "withdraw"),
            intent = "direct-transfer:${targetUserId.trim()}:$amount:$deposit"
        )
        Unit
    }

    // Wire/source compatibility for older call sites.
    suspend fun directDriverWalletWithdrawal(targetUserId: String, amount: Int): Result<Unit> =
        directWalletAdjustment(targetUserId, amount, deposit = false)

    suspend fun generateRedeemCode(
        amount: Int,
        issuer: UserAccount?
    ): Result<String> = runCatching {
        require(amount > 0) { "Redeem amount မမှန်ပါ" }
        require(BackendCapabilityRegistry.current().financeV2Enabled) {
            "Secure redeem backend is unavailable"
        }
        // Only the authenticated server may mint value. A stale capability flag must
        // never revive the legacy client-side redeem-code creation path.
        val result = V39BusinessApi.financial(
            action = "GENERATE_REDEEM",
            payload = JSONObject().put("amount", amount),
            intent = "staff-generate-redeem:$amount"
        )
        result.getString("code")
    }

    suspend fun loadV39DirectTransferHistory(limit: Int = 500): Result<List<TopUpRecord>> = runCatching {
        if (!BackendCapabilityRegistry.current().financeV2Enabled) return@runCatching emptyList()
        val result = V39BusinessApi.call(
            action = "LIST_DIRECT_TRANSFERS",
            payload = JSONObject().put("limit", limit.coerceIn(1, 500))
        )
        val rows = result.optJSONArray("transfers") ?: return@runCatching emptyList()
        buildList {
            for (index in 0 until rows.length()) {
                val item = rows.optJSONObject(index) ?: continue
                val direction = item.optString("direction").uppercase()
                if (direction !in setOf("DEPOSIT", "WITHDRAW")) continue
                val deposit = direction == "DEPOSIT"
                add(
                    TopUpRecord(
                        id = item.optString("\$id").ifBlank { item.optString("operationKeyHash") },
                        userId = item.optString("targetUserId"),
                        driverPhone = item.optString("targetPhone"),
                        amount = item.optInt("amount", 0),
                        paymentMethod = "Direct Transfer • ${if (deposit) "Deposit" else "Withdraw"}",
                        slipUrl = "",
                        timestamp = item.optLong("timestamp", 0L),
                        status = "completed",
                        type = if (deposit) "direct_deposit" else "direct_withdrawal",
                        processedById = item.optString("processedById"),
                        processedByName = item.optString("processedByName"),
                        targetName = item.optString("targetName"),
                        walletType = item.optString("walletType")
                    )
                )
            }
        }.sortedByDescending { it.timestamp }
    }

}
