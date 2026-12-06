package com.chris.mingalarpar.services

import android.content.Context
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query

object BackgroundOrderDecliner {
    suspend fun decline(context: Context, orderId: String): Result<String> {
        if (orderId.isBlank()) return Result.failure(IllegalArgumentException("Order ID မရှိပါ။"))
        val phone = savedPhone(context)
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

            com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                action = "DECLINE_ORDER_FOR_DRIVER",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            "ဤ Order ကို သင့်စာရင်းမှ ဖယ်ရှားပြီးပါပြီ။"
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
