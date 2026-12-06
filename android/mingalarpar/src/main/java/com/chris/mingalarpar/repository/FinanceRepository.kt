package com.chris.mingalarpar.repository

import android.graphics.Bitmap
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.PendingCommandKeys
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import io.appwrite.Query
import io.appwrite.models.InputFile
import io.appwrite.exceptions.AppwriteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import com.taxi.core.models.TopUpRecord

object FinanceRepository {
    private val flight = KeyedSingleFlight(AppCoroutineScopes.io)

    suspend fun submitBankDeposit(userId: String, phone: String, amount: Int, driverName: String,
        slipBitmap: Bitmap, accountRole: String = "Driver"): Result<String> = withContext(Dispatchers.IO) {
        val owner = SessionEventGate.snapshot() ?: return@withContext Result.failure(IllegalStateException("Login ပြန်ဝင်ပါ။"))
        if (owner.userId != userId.trim() || owner.phone != phone.trim() || amount <= 0)
            return@withContext Result.failure(IllegalArgumentException("Deposit identity / amount မမှန်ပါ။"))
        val bytes = try {
            ByteArrayOutputStream().use { stream ->
                check(!slipBitmap.isRecycled && slipBitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)) {
                    "Receipt image မဖတ်နိုင်ပါ။"
                }
                stream.toByteArray()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return@withContext Result.failure(error)
        }
        val intent = "deposit:$amount:${PendingCommandKeys.digest(bytes)}"
        flight.run("financial:${owner.epoch}:$intent") {
            var temp: File? = null
            try {
                SessionEventGate.requireCurrent(owner.epoch)
                val key = PendingCommandKeys.acquire(intent)
                val fileId = "dep_" + PendingCommandKeys.digest(key.value.toByteArray()).take(32)
                temp = File.createTempFile("receipt", ".jpg", AppwriteClient.appContext.cacheDir).apply { writeBytes(bytes) }
                try {
                    AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, fileId, InputFile.fromFile(temp))
                } catch (error: AppwriteException) {
                    if (error.code != 409) throw error
                    val existing = AppwriteClient.storage.getFile(AppwriteClient.BUCKET_ID, fileId)
                    check(existing.signature == PendingCommandKeys.digest(bytes) && existing.sizeOriginal == bytes.size.toLong()) {
                        "Receipt upload identity mismatch"
                    }
                }
                SessionEventGate.requireCurrent(owner.epoch)
                val result = V39BusinessApi.call("WALLET_DEPOSIT_SUBMIT", JSONObject()
                    .put("amount", amount).put("paymentMethod", "KBZPay").put("slipFileId", fileId)
                    .put("operationKey", key.value), expectedSessionEpoch = owner.epoch)
                PendingCommandKeys.complete(key)
                Result.success(result.getString("message"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Result.failure(error) }
            finally { temp?.delete() }
        }
    }

    suspend fun applyRedeemCode(code: String, userPhone: String, userId: String): Result<String> =
        withContext(Dispatchers.IO) {
            val owner = SessionEventGate.snapshot() ?: return@withContext Result.failure(IllegalStateException("Login ပြန်ဝင်ပါ။"))
            val normalized = code.trim().uppercase()
            flight.run("redeem:${owner.epoch}:$normalized") {
                try {
                    require(owner.phone == userPhone.trim() && owner.userId == userId.trim()) { "Account identity changed" }
                    val account = AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS,
                        listOf(Query.equal("phone", owner.phone), Query.limit(1))).documents.single()
                    SessionEventGate.requireCurrent(owner.epoch)
                    val customer = account.data["role"]?.toString().equals("Customer", true)
                    val key = PendingCommandKeys.acquire("redeem:${PendingCommandKeys.digest(normalized.toByteArray())}")
                    val result = V39BusinessApi.call(if (customer) "CUSTOMER_WALLET_REDEEM_CODE" else "DRIVER_REDEEM_APPLY",
                        JSONObject().put("code", normalized).put("operationKey", key.value), expectedSessionEpoch = owner.epoch)
                    PendingCommandKeys.complete(key)
                    Result.success("${result.getInt("amount")} Ks ဖြည့်သွင်းအောင်မြင်ပါသည်။ 🎉")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Result.failure(error) }
            }
        }

    suspend fun generateRedeemCode(amount: Int, userPhone: String): Result<String> = withContext(Dispatchers.IO) {
        val owner = SessionEventGate.snapshot() ?: return@withContext Result.failure(IllegalStateException("Login ပြန်ဝင်ပါ။"))
        flight.run("generate-redeem:${owner.epoch}:$amount") {
            try {
                require(owner.phone == userPhone.trim() && amount > 0) { "Account / amount မမှန်ပါ။" }
                val key = PendingCommandKeys.acquire("generate-redeem:$amount")
                val result = V39BusinessApi.call("DRIVER_REDEEM_GENERATE", JSONObject()
                    .put("amount", amount).put("operationKey", key.value), expectedSessionEpoch = owner.epoch)
                PendingCommandKeys.complete(key)
                Result.success(result.getString("code"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Result.failure(error) }
        }
    }

    suspend fun fetchDepositHistory(
        userId: String,
        userPhone: String
    ): List<TopUpRecord> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val normalizedUserId = userId.trim()
        val normalizedPhone = userPhone.trim()

        if (normalizedUserId.isBlank() && normalizedPhone.isBlank()) {
            return@withContext emptyList()
        }

        val byDocumentId = linkedMapOf<String, TopUpRecord>()
        val pageSize = 100

        suspend fun loadBy(field: String, value: String) {
            if (value.isBlank()) return

            var offset = 0
            while (true) {
                val page = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_TOPUPS,
                    queries = listOf(
                        io.appwrite.Query.equal(field, value),
                        io.appwrite.Query.limit(pageSize),
                        io.appwrite.Query.offset(offset)
                    )
                )

                page.documents.forEach { document ->
                    val data = document.data
                    val type = (data["type"] as? String).orEmpty()
                    val paymentMethod = (data["paymentMethod"] as? String).orEmpty()
                    val compactMethod = paymentMethod.lowercase().replace(" ", "")

                    val isDeposit = type.equals("deposit", ignoreCase = true)
                    val isDirectTransfer =
                        compactMethod.contains("directtransfer") ||
                        paymentMethod.contains("တိုက်ရိုက်", ignoreCase = true)

                    if (isDeposit && !isDirectTransfer) {
                        byDocumentId[document.id] = TopUpRecord(
                            id = document.id,
                            userId = (data["userId"] as? String).orEmpty(),
                            driverPhone = (data["driverPhone"] as? String).orEmpty(),
                            amount = (data["amount"] as? Number)?.toInt() ?: 0,
                            paymentMethod = paymentMethod,
                            slipUrl = (data["slipUrl"] as? String).orEmpty(),
                            timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
                            status = (data["status"] as? String).orEmpty().ifBlank { "pending" },
                            type = type.ifBlank { "deposit" }
                        )
                    }
                }

                val count = page.documents.size
                if (count < pageSize) break
                offset += count
            }
        }

        // Call Me parity + legacy completeness:
        // read both canonical User ID and phone, then de-duplicate by document ID.
        // This keeps old phone-only deposits visible alongside newer userId rows.
        if (normalizedUserId.isNotBlank()) {
            loadBy("userId", normalizedUserId)
        }
        if (normalizedPhone.isNotBlank()) {
            loadBy("driverPhone", normalizedPhone)
        }

        byDocumentId.values.sortedByDescending { it.timestamp }
    }

    suspend fun fetchRedeemHistory(userPhone: String): List<Map<String, Any>> {
        return withContext(Dispatchers.IO) {
            try {
                val result = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_REDEEMS,
                    queries = listOf(
                        Query.equal("createdBy", userPhone),
                        Query.orderDesc("timestamp")
                    )
                )
                result.documents.map { it.data }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
}
