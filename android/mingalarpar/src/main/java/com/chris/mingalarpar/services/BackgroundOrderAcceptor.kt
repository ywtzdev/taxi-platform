package com.chris.mingalarpar.services

import android.content.Context
import com.chris.mingalarpar.repository.OrderRepository
import com.chris.mingalarpar.core.orders.OrderAcceptGate
import com.chris.mingalarpar.utils.AppwriteClient
import com.taxi.core.utils.DriverAvailability
import io.appwrite.Query
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

object BackgroundOrderAcceptor {
    suspend fun accept(context: Context, orderId: String): Result<String> {
        if (orderId.isBlank()) return Result.failure(IllegalArgumentException("Order ID မရှိပါ။"))
        if (DriverAvailability.isOffline(context)) {
            return Result.failure(IllegalStateException("Offline မုဒ်ဖွင့်ထားသဖြင့် Order လက်ခံ၍မရပါ။"))
        }
        val phone = savedPhone(context)
        if (phone.isBlank()) return Result.failure(IllegalStateException("Login ပြန်ဝင်ရန်လိုပါသည်။"))

        return runCatching {
            val order = AppwriteClient.databases.getDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ORDERS,
                documentId = orderId
            )
            val audio = order.data["audioBase64"]?.toString().orEmpty()
            OrderAcceptGate.requireReady(context, orderId, audio.isNotBlank())
            val users = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(Query.equal("phone", phone), Query.limit(1))
            )
            val user = users.documents.firstOrNull()
                ?: error("User account မတွေ့ပါ။")
            val userId = user.data["userId"]?.toString().orEmpty()
            if (userId.isBlank()) error("User ID မပြည့်စုံပါ။")

            val profiles = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_DRIVERS,
                queries = listOf(Query.equal("phone", phone), Query.limit(1))
            )
            val profile = profiles.documents.firstOrNull()
                ?: error("Driver profile မတွေ့ပါ။")
            val driverName = profile.data["name"]?.toString().orEmpty().ifBlank { phone }
            val carNo = profile.data["carNo"]?.toString().orEmpty()
            if (carNo.isBlank() || carNo == "-") error("ကားနံပါတ် မပြည့်စုံပါ။")

            suspendCancellableCoroutine { continuation ->
                OrderRepository().acceptOrder(
                    orderId = orderId,
                    driverPhone = phone,
                    driverId = userId,
                    driverName = driverName,
                    carNo = carNo
                ) { success, message ->
                    if (!continuation.isActive) return@acceptOrder
                    if (success) {
                        OrderAcceptGate.clear(context, orderId)
                        continuation.resume("Order ကို လက်ခံပြီးပါပြီ။")
                    }
                    else continuation.resumeWith(
                        Result.failure(IllegalStateException(message ?: "Order လက်ခံ၍မရပါ။"))
                    )
                }
            }
        }
    }

    private fun savedPhone(context: Context): String {
        val prefs = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { prefs.getString(it, "").orEmpty().trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }
}
