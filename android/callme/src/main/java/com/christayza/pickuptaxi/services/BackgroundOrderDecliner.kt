package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

import android.content.Context
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Query

object BackgroundOrderDecliner {
    suspend fun decline(context: Context, orderId: String): Result<String> {
        if (orderId.isBlank()) return Result.failure(IllegalArgumentException("Order ID မရှိပါ။"))
        val owner = SessionEventGate.snapshot()
            ?: return Result.failure(IllegalStateException("Login ပြန်ဝင်ရန်လိုပါသည်။"))
        val phone = owner.phone
        if (phone.isBlank()) return Result.failure(IllegalStateException("Login ပြန်ဝင်ရန်လိုပါသည်။"))

        return runCatching {
            val user = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(Query.equal("phone", phone), Query.limit(1))
            ).documents.firstOrNull() ?: error("User account မတွေ့ပါ။")
            val userId = user.data["userId"]?.toString().orEmpty()

            val order = AppwriteClient.databases.getDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ORDERS,
                documentId = orderId
            )
            val status = order.data["status"]?.toString().orEmpty().lowercase()
            if (status !in setOf("", "pending", "available", "active", "new")) {
                error("ဤ Order ကို အခြားသူ လက်ခံပြီး သို့မဟုတ် ပိတ်ပြီးပါပြီ။")
            }
            val excluded = (order.data["excludedDriverIds"] as? List<*>)
                .orEmpty()
                .mapNotNull { it?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .toMutableSet()
            excluded.add(phone)
            if (userId.isNotBlank()) excluded.add(userId)

            SessionEventGate.requireCurrent(owner.epoch)
            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                action = "DECLINE_ORDER_FOR_DRIVER",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            "ဤ Order ကို သင့်စာရင်းမှ ဖယ်ရှားပြီးပါပြီ။"
        }
    }

}
