package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

import android.content.Context
import com.christayza.pickuptaxi.repository.OrderRepository
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate
import com.christayza.pickuptaxi.utils.AppwriteClient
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
        val owner = SessionEventGate.snapshot()
            ?: return Result.failure(IllegalStateException("Login ပြန်ဝင်ရန်လိုပါသည်။"))
        val phone = owner.phone
        if (phone.isBlank()) return Result.failure(IllegalStateException("Login ပြန်ဝင်ရန်လိုပါသည်။"))

        return runCatching {
            val order = AppwriteClient.databases.getDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ORDERS,
                documentId = orderId
            )
            val isLocked = order.data["isLocked"] as? Boolean ?: false
            if (isLocked) {
                error("Order Creator မှ Lock ထားပါသည်။ Unlock လုပ်မှ လက်ခံနိုင်ပါမည်။")
            }
            val audio = order.data["audioBase64"]?.toString().orEmpty()
            OrderAcceptGate.requireOutsidePopupReady(context, orderId, audio.isNotBlank())

            val users = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(Query.equal("phone", phone), Query.limit(1))
            )
            val user = users.documents.firstOrNull()
                ?: error("User account မတွေ့ပါ။")
            val role = user.data["role"]?.toString().orEmpty().replace(" ", "").lowercase()
            if (role == "superadmin") error("SuperAdmin သည် Order လက်ခံသူမဟုတ်ပါ။")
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

            SessionEventGate.requireCurrent(owner.epoch)
            suspendCancellableCoroutine { continuation ->
                OrderRepository().acceptOrder(
                    orderId = orderId,
                    driverPhone = phone,
                    driverId = userId,
                    driverName = driverName,
                    carNo = carNo
                ) { success, message ->
                    if (!continuation.isActive) return@acceptOrder
                    if (!SessionEventGate.isCurrent(owner.epoch)) {
                        continuation.resumeWith(Result.failure(IllegalStateException("SESSION_CLOSED")))
                        return@acceptOrder
                    }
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

}
