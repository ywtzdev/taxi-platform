package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.RedeemCodeModel
import com.taxi.core.models.TopUpRecord
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.Document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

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
    private const val TOP_UP_PAGE_SIZE = 100
    private const val DASHBOARD_READ_TIMEOUT_MS = 45_000L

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

    // Cursor pagination is shared by the independent pending queue and update recovery.
    // No balance/status writes occur in these read helpers.
    private suspend fun readTopUpPages(
        filters: List<String>
    ): List<Document<Map<String, Any>>> = WalletRequestReadPolicy.readAll(
        pageSize = TOP_UP_PAGE_SIZE,
        idOf = { doc: Document<Map<String, Any>> -> doc.id }
    ) { cursor ->
        AppwriteClient.databases.listDocuments(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_TOPUPS,
            filters + listOf(Query.limit(TOP_UP_PAGE_SIZE), Query.select(topUpSelectFields)) +
                (cursor?.let { listOf(Query.cursorAfter(it)) } ?: emptyList())
        ).documents
    }

    private suspend fun readPendingTopUps(): List<Document<Map<String, Any>>> =
        readTopUpPages(listOf(Query.equal("status", "pending"), Query.orderDesc("timestamp")))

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

        // Commit only a completely read pending queue, never a capped history proxy.
        val pendingTopUps = readPendingTopUps()
        val records = WalletRequestReadPolicy.reconcile(
            topUps.documents.map { obj -> topUpFromPayload(obj.id, obj.data) },
            pendingTopUps.map { obj -> topUpFromPayload(obj.id, obj.data) }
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

        val topUpDelta = readTopUpPages(
            listOf(
                // Inclusive boundary + ID dedup prevents equal-timestamp updates being skipped.
                Query.greaterThanEqual("\$updatedAt", safeTopUpCursor),
                Query.orderAsc("\$updatedAt")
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
            redeemDelta.documents.size >= DASHBOARD_LIMIT ||
            walletDelta.documents.size >= DASHBOARD_LIMIT
        ) {
            return loadDashboardFullSnapshot()
        }

        val recordsById = previous.records
            .associateBy { it.id }
            .toMutableMap()

        topUpDelta.forEach { doc ->
            recordsById[doc.id] = topUpFromPayload(doc.id, doc.data)
        }

        // Pending is server-authoritative at every recovery, including missed deletes/reviews.
        val pendingTopUps = readPendingTopUps()
        val reconciledRecords = WalletRequestReadPolicy.reconcile(
            recordsById.values,
            pendingTopUps.map { doc -> topUpFromPayload(doc.id, doc.data) }
        )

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
        topUpDelta.forEach { doc ->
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
            records = reconciledRecords,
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
    ): Result<DashboardData> = try {
        Result.success(withContext(Dispatchers.IO) {
            withTimeout(DASHBOARD_READ_TIMEOUT_MS) {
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
        })
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(IllegalStateException("Finance စာရင်းဖတ်ချိန် ကျော်သွားပါပြီ။ Refresh ပြန်လုပ်ပါ"))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    suspend fun reviewDriverWalletDeposit(
        record: TopUpRecord,
        approved: Boolean,
        reviewerUserId: String
    ): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val normalizedReviewerUserId = reviewerUserId.trim()
            require(normalizedReviewerUserId.isNotBlank()) { "Approver User ID မပြည့်စုံပါ" }

            if (record.type.equals("customer_deposit", ignoreCase = true)) {
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "CUSTOMER_REVIEW_BANK_DEPOSIT",
                    payload = org.json.JSONObject()
                        .put("recordId", record.id)
                        .put("approved", approved)
                        .put(
                            "operationKey",
                            com.christayza.pickuptaxi.core.backend.V39BusinessApi.operationKey(
                                "customer-bank-review-${record.id}-${if (approved) "approve" else "reject"}"
                            )
                        )
                )
                return@withContext Unit
            }

            require(record.userId.isNotBlank() && record.driverPhone.isNotBlank()) {
                "Deposit owner identity မပြည့်စုံပါ။ User ID / Phone ကိုအတည်ပြုပြီးမှ Approve/Reject လုပ်ပါ။"
            }

            if (approved) {
                val userQuery = AppwriteClient.databases.listDocuments(
                    AppwriteClient.DATABASE_ID,
                    AppwriteClient.COL_USERS,
                    listOf(Query.equal("userId", record.userId), Query.limit(1), Query.select(listOf("balance", "customerTripBalance", "role")))
                )
                require(userQuery.documents.isNotEmpty()) { "User ကို ရှာမတွေ့ပါ" }
                val userDocument = userQuery.documents.first()
                val role = (userDocument.data["role"] as? String).orEmpty().replace(" ", "").lowercase()
                val field = if (role == "customer") "customerTripBalance" else "balance"
                val currentBalance = (userDocument.data[field] as? Number)?.toInt() ?: 0
                AppwriteClient.databases.updateDocument(
                    AppwriteClient.DATABASE_ID,
                    AppwriteClient.COL_USERS,
                    userDocument.id,
                    mapOf(field to currentBalance + record.amount)
                )
            }

            AppwriteClient.databases.updateDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_TOPUPS,
                record.id,
                mapOf(
                    "status" to if (approved) "completed" else "rejected",
                    "processedById" to normalizedReviewerUserId
                )
            )

            val message = if (approved) {
                "✅ အသိပေးချက်: သင့်၏ ငွေသွင်းလွှာ ${record.amount} Ks ကို Admin မှ အတည်ပြုလိုက်ပါပြီ။ သင့် Wallet သို့ ငွေဖြည့်သွင်းပြီးပါပြီ။"
            } else {
                "❌ အသိပေးချက်: သင့်၏ ငွေသွင်းလွှာ ${record.amount} Ks ကို Admin မှ ငြင်းပယ်လိုက်ပါသည်။ လိုအပ်ပါက Admin ထံ မေးမြန်းနိုင်ပါသည်။"
            }
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_CHATS,
                ID.unique(),
                mapOf(
                    "customId" to UUID.randomUUID().toString(),
                    "chatCategory" to "support_chats",
                    "channelId" to record.driverPhone,
                    "senderId" to "system",
                    "senderName" to "System Auto Message",
                    "senderPhone" to "Admin",
                    "senderRole" to "Admin",
                    "text" to message,
                    "type" to if (approved) "money_sound" else "alert",
                    "timestamp" to System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun directDriverWalletTransfer(
        targetUserId: String,
        amount: Int,
        deposit: Boolean
    ): Result<Unit> = runCatching {
        require(targetUserId.isNotBlank()) { "User ID ထည့်ပါ" }
        require(amount > 0) { "ငွေပမာဏမှန်ကန်စွာထည့်ပါ" }

        if (BackendCapabilityRegistry.current().financeV2Enabled) {
            V39BusinessApi.call(
                action = "DIRECT_TRANSFER",
                payload = JSONObject()
                    .put("targetUserId", targetUserId.trim())
                    .put("amount", amount)
                    .put("direction", if (deposit) "deposit" else "withdraw")
                    .put("operationKey", V39BusinessApi.operationKey("direct-transfer"))
            )
            return@runCatching
        }

        withContext(Dispatchers.IO) {
            val users = AppwriteClient.databases.listDocuments(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_USERS,
                listOf(Query.equal("userId", targetUserId.trim()), Query.limit(1), Query.select(listOf("balance", "phone")))
            )
            require(users.documents.isNotEmpty()) { "User ID ကို ရှာမတွေ့ပါ" }

            val account = users.documents.first()
            val currentBalance = (account.data["balance"] as? Number)?.toInt() ?: 0
            if (!deposit) require(currentBalance >= amount) { "Driver Wallet လက်ကျန်ငွေ မလုံလောက်ပါ" }
            val updatedBalance = if (deposit) currentBalance + amount else currentBalance - amount
            val phone = account.data["phone"] as? String ?: ""

            AppwriteClient.databases.updateDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_USERS,
                account.id,
                mapOf("balance" to updatedBalance)
            )

            val action = if (deposit) "Deposit" else "Withdraw"
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_TOPUPS,
                ID.unique(),
                mapOf(
                    "customId" to UUID.randomUUID().toString(),
                    "userId" to targetUserId.trim(),
                    "driverPhone" to phone,
                    "amount" to amount,
                    "paymentMethod" to "SuperAdmin Direct Transfer (Driver Wallet $action)",
                    "slipUrl" to "",
                    "timestamp" to System.currentTimeMillis(),
                    "type" to if (deposit) "deposit" else "withdraw",
                    "status" to "completed"
                )
            )
        }
    }

    suspend fun generateRedeemCode(
        amount: Int,
        issuer: UserAccount?
    ): Result<String> = runCatching {
        require(amount > 0) { "Redeem amount မမှန်ပါ" }
        if (BackendCapabilityRegistry.current().financeV2Enabled) {
            val result = V39BusinessApi.call(
                action = "GENERATE_REDEEM",
                payload = JSONObject()
                    .put("amount", amount)
                    .put("operationKey", V39BusinessApi.operationKey("generate-redeem"))
            )
            return@runCatching result.optString("code").ifBlank { "Redeem Code ထုတ်လုပ်ပြီးပါပြီ" }
        }
        withContext(Dispatchers.IO) {
            val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val randomPart = (1..8).map { chars.random() }.joinToString("")
            val code = "TAXI-${randomPart.substring(0, 4)}-${randomPart.substring(4)}"
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_REDEEMS,
                ID.unique(),
                mapOf(
                    "code" to code,
                    "amount" to amount,
                    "status" to "active",
                    "createdBy" to (issuer?.userId ?: ""),
                    "timestamp" to System.currentTimeMillis()
                )
            )
            code
        }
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
                add(
                    TopUpRecord(
                        id = item.optString("\$id").ifBlank { item.optString("operationKeyHash") },
                        userId = item.optString("targetUserId"),
                        driverPhone = item.optString("targetPhone"),
                        amount = item.optInt("amount", 0),
                        paymentMethod = "SuperAdmin Direct Transfer (Driver Wallet ${if (direction == "WITHDRAW") "Withdraw" else "Deposit"}) by ${item.optString("processedByName")}",
                        slipUrl = "",
                        timestamp = item.optLong("timestamp", 0L),
                        status = "completed",
                        type = if (direction == "WITHDRAW") "withdraw" else "deposit"
                    )
                )
            }
        }.sortedByDescending { it.timestamp }
    }

}
