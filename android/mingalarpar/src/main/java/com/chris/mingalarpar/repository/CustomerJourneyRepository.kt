package com.chris.mingalarpar.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.PendingCommandKeys
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.exceptions.AppwriteException
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** MINGALARPAR_CUSTOMER_JOURNEY_V1: server-authorized, bounded Customer reads/writes. */
object CustomerJourneyRepository {
    suspend fun walletHistory(kind: String, cursor: String = ""): JSONObject = V39BusinessApi.call(
        "CUSTOMER_WALLET_HISTORY", JSONObject().put("kind", kind).put("cursor", cursor).put("limit", 30)
    )

    suspend fun trips(cursor: String = ""): JSONObject = V39BusinessApi.call(
        "CUSTOMER_TRIPS", JSONObject().put("cursor", cursor).put("limit", 30)
    )

    suspend fun detail(orderId: String): JSONObject = V39BusinessApi.call(
        "CUSTOMER_TRIP_DETAIL", JSONObject().put("orderId", orderId)
    )

    suspend fun submitDeposit(amount: Int, method: String, fileId: String, operationKey: String): JSONObject =
        V39BusinessApi.financial("CUSTOMER_BANK_DEPOSIT", JSONObject().put("amount", amount)
            .put("paymentMethod", method).put("fileId", fileId),
            "customer-bank-deposit:$amount:$method:$fileId")

    /** Decode/compress off the UI thread, cap input and dimensions, always close streams. */
    suspend fun uploadReceipt(context: Context, uri: Uri, fileId: String): Unit = withContext(Dispatchers.IO) {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                SessionEventGate.requireCurrent(owner.epoch)
                val count = input.read(buffer)
                if (count < 0) break
                require(out.size() + count <= 8 * 1024 * 1024) { "Receipt image must be 8 MB or smaller" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: error("Receipt image cannot be opened; select it again")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid image" }
        require(bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000L) { "Receipt image dimensions are too large" }
        var sample = 1
        while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: error("Cannot decode image")
        val file = File.createTempFile("customer_receipt_", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)) }
            SessionEventGate.requireCurrent(owner.epoch)
            try {
                AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, fileId, InputFile.fromFile(file))
            } catch (error: AppwriteException) {
                if (error.code != 409) throw error
                val existing = AppwriteClient.storage.getFile(AppwriteClient.BUCKET_ID, fileId)
                check(existing.signature == PendingCommandKeys.digest(file.readBytes()) && existing.sizeOriginal == file.length()) {
                    "Receipt upload identity mismatch"
                }
            }
            SessionEventGate.requireCurrent(owner.epoch)
        } finally {
            bitmap.recycle()
            file.delete()
        }
        Unit
    }

    fun rows(json: JSONObject, key: String = "rows"): List<JSONObject> {
        val array = json.optJSONArray(key) ?: JSONArray()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

}
