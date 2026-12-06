package com.chris.mingalarpar.repository

import android.net.Uri
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.CommandArtifactIdentity
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import com.taxi.core.feature.finance.domain.AdminCommissionAccount
import com.taxi.core.feature.finance.domain.AdminCommissionApprover
import com.taxi.core.feature.finance.domain.AdminCommissionClearRequest
import com.taxi.core.feature.finance.domain.AdminCommissionDashboard
import com.taxi.core.feature.finance.domain.AdminCommissionRequestStatus
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRequest
import com.taxi.core.feature.finance.domain.CashWithdrawalStatus
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.exceptions.AppwriteException
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

interface FinanceV2Repository {
    suspend fun loadCashWithdrawals(): Result<List<CashWithdrawalRequest>>

    suspend fun submitCashWithdrawal(draft: CashWithdrawalDraft): Result<String>

    suspend fun reviewCashWithdrawal(
        requestId: String,
        approve: Boolean,
        payoutAttachment: String,
        reviewerUserId: String,
        reviewerName: String
    ): Result<String>

    suspend fun loadAdminCommission(): Result<AdminCommissionDashboard>

    suspend fun requestAdminCommissionClear(
        amount: Int,
        requesterUserId: String,
        requesterName: String
    ): Result<String>

    suspend fun approveAdminCommissionClear(
        requestId: String,
        adminUserId: String,
        adminName: String
    ): Result<String>
}

object AppwriteFinanceV2Repository : FinanceV2Repository {
    private val reviewFlight = KeyedSingleFlight(AppCoroutineScopes.io)
    override suspend fun loadCashWithdrawals(): Result<List<CashWithdrawalRequest>> = runCatching {
        val result = V39BusinessApi.call(
            action = "LIST_CASH_WITHDRAWALS",
            payload = JSONObject().put("limit", 500)
        )
        result.optJSONArray("withdrawals").orEmptyObjects().map(::cashWithdrawal)
    }

    override suspend fun submitCashWithdrawal(draft: CashWithdrawalDraft): Result<String> = runCatching {
        val amount = draft.amountText.toIntOrNull() ?: error("ငွေပမာဏ မမှန်ပါ")
        val kpayNumber = draft.kpayNumber.filter(Char::isDigit)
        val result = V39BusinessApi.financial(
            action = "SUBMIT_CASH_WITHDRAWAL",
            payload = JSONObject()
                .put("amount", amount)
                .put("kpayNumber", kpayNumber),
            intent = "cash-withdrawal:$amount:$kpayNumber"
        )
        val requestId = result.optString("requestId")
        "Wallet ငွေထုတ် Request တင်ပြီးပါပြီ${requestId.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()}"
    }

    override suspend fun reviewCashWithdrawal(
        requestId: String,
        approve: Boolean,
        payoutAttachment: String,
        reviewerUserId: String,
        reviewerName: String
    ): Result<String> = runCatching {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        reviewFlight.run("${owner.epoch}:withdrawal:$requestId:$approve") {
            SessionEventGate.requireCurrent(owner.epoch)
            val payload = JSONObject()
                .put("requestId", requestId)
                .put("decision", if (approve) "approve" else "reject")
            if (approve) {
                val payoutFileId = uploadPayoutImage(payoutAttachment, requestId, owner.epoch)
                payload.put("payoutFileId", payoutFileId)
            } else {
                // Actor identity is supplied by the server, not a caller-controlled label.
                payload.put("rejectReason", "Rejected by staff")
            }
            SessionEventGate.requireCurrent(owner.epoch)
            val result = V39BusinessApi.financial("REVIEW_CASH_WITHDRAWAL", payload,
                "withdrawal-review:$requestId:$approve:${payload.optString("payoutFileId")}")
            val expected = if (approve) "APPROVED" else "REJECTED"
            check(result.optString("status").equals(expected, ignoreCase = true)) {
                "ဤ Request ကို အခြား Staff က ${result.optString("status")} အဖြစ် ဆောင်ရွက်ပြီးဖြစ်သည်။"
            }
        }
        if (approve) "ငွေထုတ် Request ကို အတည်ပြုပြီးပါပြီ" else "Request ကိုပယ်ချပြီး Wallet ငွေထုတ်လက်ကျန်သို့ ပြန်ထည့်ပြီးပါပြီ"
    }

    override suspend fun loadAdminCommission(): Result<AdminCommissionDashboard> = runCatching {
        val result = V39BusinessApi.call(
            action = "LOAD_ADMIN_COMMISSION",
            payload = JSONObject().put("limit", 500)
        )
        val accountJson = result.optJSONObject("account") ?: JSONObject()
        AdminCommissionDashboard(
            account = AdminCommissionAccount(
                availableBalance = accountJson.optInt("balance", 0),
                lifetimeEarned = accountJson.optInt("lifetimeEarned", 0),
                lifetimeCleared = accountJson.optInt("lifetimeCleared", 0),
                updatedAt = accountJson.optLong("updatedAt", 0L)
            ),
            requests = result.optJSONArray("requests").orEmptyObjects().map(::adminClearRequest)
        )
    }

    override suspend fun requestAdminCommissionClear(
        amount: Int,
        requesterUserId: String,
        requesterName: String
    ): Result<String> = runCatching {
        val result = V39BusinessApi.financial(
            action = "REQUEST_ADMIN_COMMISSION_CLEAR",
            payload = JSONObject()
                .put("amount", amount),
            intent = "admin-commission-clear:$amount"
        )
        val required = result.optInt("requiredApproverCount", 0)
        "Admin Commission clear request တင်ပြီးပါပြီ။ Admin $required ယောက် Approve လိုအပ်ပါသည်။"
    }

    override suspend fun approveAdminCommissionClear(
        requestId: String,
        adminUserId: String,
        adminName: String
    ): Result<String> = runCatching {
        val result = V39BusinessApi.financial(
            action = "APPROVE_ADMIN_COMMISSION_CLEAR",
            payload = JSONObject().put("requestId", requestId),
            intent = "approve-admin-commission:$requestId"
        )
        if (result.optBoolean("completed", false)) {
            "Admin အားလုံး Approve ပြီး Commission clear ပြီးပါပြီ"
        } else {
            "Approve ပေးပြီးပါပြီ (${result.optInt("approvedCount")}/${result.optInt("requiredCount")})"
        }
    }

    private suspend fun uploadPayoutImage(uriText: String, requestId: String, epoch: String): String = withContext(Dispatchers.IO) {
        require(uriText.isNotBlank()) { "Payout screenshot မရွေးရသေးပါ" }
        SessionEventGate.requireCurrent(epoch)
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        val context = AppwriteClient.appContext
        val uri = Uri.parse(uriText)
        val resolver = context.contentResolver
        val mime = resolver.getType(uri).orEmpty().ifBlank { "image/jpeg" }
        require(mime.startsWith("image/")) { "Payout attachment သည် image ဖြစ်ရမည်" }
        val extension = when {
            mime.contains("png") -> ".png"
            mime.contains("webp") -> ".webp"
            else -> ".jpg"
        }
        val temp = File.createTempFile("callmetaxi_payout_", extension, context.cacheDir)
        try {
            resolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Screenshot ဖိုင်ကိုဖတ်မရပါ" }
                temp.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        SessionEventGate.requireCurrent(epoch)
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 15_000_000L) { "Screenshot file size မမှန်ပါ" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(temp.length() in 1..15_000_000L) { "Screenshot file size မမှန်ပါ" }
            val digest = temp.inputStream().use { input ->
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                val bytes = ByteArray(32 * 1024)
                while (true) { val size = input.read(bytes); if (size < 0) break; hash.update(bytes, 0, size) }
                hash.digest().joinToString("") { "%02x".format(it) }
            }
            val fileId = CommandArtifactIdentity.payoutId(AppwriteClient.ENDPOINT, owner.userId, requestId, digest)
            SessionEventGate.requireCurrent(epoch)
            try {
                AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, fileId, InputFile.fromFile(temp))
            } catch (error: AppwriteException) {
                if (error.code != 409) throw error
                val existing = AppwriteClient.storage.getFile(AppwriteClient.BUCKET_ID, fileId)
                check(existing.signature == digest && existing.sizeOriginal == temp.length()) {
                    "Payout upload identity mismatch"
                }
            }
            SessionEventGate.requireCurrent(epoch)
            fileId
        } finally {
            temp.delete()
        }
    }

    private fun cashWithdrawal(json: JSONObject): CashWithdrawalRequest = CashWithdrawalRequest(
        id = json.optString("\$id").ifBlank { json.optString("id") },
        requesterName = json.optString("requesterName"),
        requesterUserId = json.optString("requesterUserId"),
        requesterPhone = json.optString("requesterPhone"),
        amount = json.optInt("amount", 0),
        kpayNumber = json.optString("kpayNumber"),
        status = when (json.optString("status").uppercase()) {
            "APPROVED" -> CashWithdrawalStatus.APPROVED
            "REJECTED" -> CashWithdrawalStatus.REJECTED
            else -> CashWithdrawalStatus.PENDING
        },
        requestedAt = json.optLong("requestedAt", 0L),
        payoutSlipUrl = json.optString("payoutUrl"),
        processedByName = json.optString("processedByName"),
        processedAt = json.optLong("processedAt", 0L)
    )

    private fun adminClearRequest(json: JSONObject): AdminCommissionClearRequest =
        AdminCommissionClearRequest(
            id = json.optString("\$id").ifBlank { json.optString("id") },
            amount = json.optInt("amount", 0),
            requestedById = json.optString("requestedById"),
            requestedByName = json.optString("requestedByName"),
            requestedAt = json.optLong("requestedAt", 0L),
            status = when (json.optString("status").uppercase()) {
                "COMPLETED" -> AdminCommissionRequestStatus.COMPLETED
                "CANCELLED" -> AdminCommissionRequestStatus.CANCELLED
                else -> AdminCommissionRequestStatus.PENDING_APPROVAL
            },
            approvers = json.optJSONArray("approvers").orEmptyObjects().map { approval ->
                AdminCommissionApprover(
                    userId = approval.optString("adminUserId"),
                    name = approval.optString("adminName"),
                    approved = approval.optBoolean("approved", false)
                )
            },
            completedAt = json.optLong("completedAt", 0L)
        )
}

object FinanceV2RepositoryProvider {
    @Volatile
    private var repository: FinanceV2Repository = AppwriteFinanceV2Repository

    fun current(): FinanceV2Repository = repository

    fun install(repository: FinanceV2Repository) {
        this.repository = repository
    }

    fun reset() {
        repository = AppwriteFinanceV2Repository
    }
}

private fun JSONArray?.orEmptyObjects(): List<JSONObject> {
    if (this == null) return emptyList()
    return buildList {
        for (index in 0 until length()) optJSONObject(index)?.let(::add)
    }
}
