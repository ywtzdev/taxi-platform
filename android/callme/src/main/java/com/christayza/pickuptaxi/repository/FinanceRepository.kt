package com.christayza.pickuptaxi.repository

import android.graphics.Bitmap
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

object FinanceRepository {

    suspend fun submitBankDeposit(userId: String, phone: String, amount: Int, driverName: String, slipBitmap: Bitmap, accountRole: String = "Driver"): Result<String> {
        require(userId.isNotBlank() && phone.isNotBlank()) {
            "Deposit identity မပြည့်စုံပါ။ userId/phone မရှိဘဲ ငွေသွင်း၍မရပါ။"
        }
        return withContext(Dispatchers.IO) {
            try {
                val tempFile = File.createTempFile("receipt", ".jpg")
                val stream = ByteArrayOutputStream()
                slipBitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)
                tempFile.writeBytes(stream.toByteArray())

                val uploadedFile = AppwriteClient.storage.createFile(
                    bucketId = AppwriteClient.BUCKET_ID,
                    fileId = ID.unique(),
                    file = InputFile.fromFile(tempFile)
                )

                val slipUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploadedFile.id}/view?project=${AppwriteClient.PROJECT_ID}"
                tempFile.delete()

                val customId = UUID.randomUUID().toString()
                val depositNotification = "💰 ငွေသွင်းလွှာအသစ်: ID-$userId ($phone) မှ $amount Ks ငွေသွင်းရန် တောင်းဆိုထားပါသည်။"
                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_TOPUPS,
                    documentId = ID.unique(),
                    data = mapOf(
                        "customId" to customId,
                        "userId" to userId,
                        "driverPhone" to phone,
                        "amount" to amount,
                        "paymentMethod" to "KBZPay",
                        "slipUrl" to slipUrl,
                        "timestamp" to System.currentTimeMillis(),
                        "type" to if (accountRole.equals("Customer", ignoreCase = true)) "customer_deposit" else "deposit", // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — CUSTOMER_DEPOSIT_TYPE
                        "status" to "pending"
                    )
                )

                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    documentId = ID.unique(),
                    data = mapOf(
                        "customId" to UUID.randomUUID().toString(),
                        "chatCategory" to "system_notifications",
                        "channelId" to "global",
                        "senderId" to userId,
                        "senderPhone" to phone,
                        "senderName" to com.taxi.core.utils.ChatSenderNamePolicy.normalize(driverName, "Driver"),
                        "text" to depositNotification,
                        "type" to "money_sound",
                        "timestamp" to System.currentTimeMillis()
                    )
                )
                Result.success("ငွေသွင်းလွှာ တင်ပြီးပါပြီ။ Admin အတည်ပြုချက်ကို စောင့်ဆိုင်းပေးပါ။")
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    // Redeem codes are applied and generated on the server in one transaction (balance, code status,
    // wallet history and the system notice together). The phone no longer writes balances itself.
    suspend fun applyRedeemCode(code: String, userPhone: String, userId: String): Result<String> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val result = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    "DRIVER_REDEEM_APPLY",
                    org.json.JSONObject().put("code", code.trim().uppercase())
                )
                result.optString("success").ifBlank { "${result.optInt("amount")} Ks ဖြည့်သွင်းအောင်မြင်ပါသည်။ 🎉" }
            }
        }
    }

    suspend fun generateRedeemCode(amount: Int, userPhone: String): Result<String> {
        return withContext(Dispatchers.IO) {
            runCatching {
                require(amount > 0) { "Redeem amount မမှန်ပါ" }
                val result = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    "DRIVER_REDEEM_GENERATE",
                    org.json.JSONObject()
                        .put("amount", amount)
                        .put("operationKey", com.christayza.pickuptaxi.core.backend.V39BusinessApi.operationKey("driver-redeem"))
                )
                result.optString("code").ifBlank { error("Redeem Code ထုတ်လုပ်မှု မအောင်မြင်ပါ") }
            }
        }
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