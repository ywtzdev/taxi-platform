package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import com.christayza.pickuptaxi.feature.orders.domain.OrderNotificationGateway
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

/**
 * Keeps notification/chat side effects out of OrderViewModel.
 * Primary order mutations must never be rolled back by notification failure.
 */
class OrderNotificationRepository : OrderNotificationGateway {
    override suspend fun publishFrozen(visibleOrderId: String, creatorPhone: String) {
        if (creatorPhone.isNotEmpty()) {
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_CHATS,
                ID.unique(),
                systemNotification(
                    channelId = creatorPhone,
                    text = "CANCEL_NOTI|$visibleOrderId|System|$creatorPhone"
                )
            )
        }

        AppwriteClient.databases.createDocument(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_CHATS,
            ID.unique(),
            systemNotification(
                channelId = "global",
                text = "CANCEL_NOTI|$visibleOrderId|System|$creatorPhone"
            )
        )
    }

    override suspend fun publishCancellationNotice(order: RideOrder, cancelerName: String) {
        AppwriteClient.databases.createDocument(
            AppwriteClient.DATABASE_ID,
            AppwriteClient.COL_CHATS,
            ID.unique(),
            systemNotification(
                channelId = "global",
                type = "alert",
                text = "CANCEL_NOTI|${OrderDisplayId.forOrder(order)}|$cancelerName|${order.acceptedBy}"
            )
        )

        if (order.acceptedBy.isNotEmpty()) {
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_CHATS,
                ID.unique(),
                supportMessage(
                    channelId = order.acceptedBy,
                    text = "❌ အသိပေးချက်: ${OrderDisplayId.forOrder(order)} ကို $cancelerName မှ ဖျက်သိမ်းလိုက်ပါပြီ။"
                )
            )
        }

        if (order.createdBy.isNotEmpty()) {
            AppwriteClient.databases.createDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_CHATS,
                ID.unique(),
                supportMessage(
                    channelId = order.createdBy,
                    text = "❌ အသိပေးချက်: ${OrderDisplayId.forOrder(order)} ကို $cancelerName မှ ဖျက်သိမ်းလိုက်ပါပြီ။"
                )
            )
        }
    }

    private fun systemNotification(
        channelId: String,
        text: String,
        type: String = "silent"
    ): Map<String, Any> = mapOf(
        "customId" to UUID.randomUUID().toString(),
        "chatCategory" to "system_notifications",
        "type" to type,
        "channelId" to channelId,
        "senderId" to "system",
        "senderName" to "System",
        "senderPhone" to "Admin",
        "text" to text,
        "timestamp" to System.currentTimeMillis()
    )

    private fun supportMessage(channelId: String, text: String): Map<String, Any> = mapOf(
        "customId" to UUID.randomUUID().toString(),
        "chatCategory" to "support_chats",
        "channelId" to channelId,
        "senderId" to "system",
        "senderName" to "System Auto Message",
        "senderPhone" to "Admin",
        "senderRole" to "Admin",
        "text" to text,
        "type" to "text",
        "timestamp" to System.currentTimeMillis()
    )
}

/**
 * One-document fallback for archived chat/history screens.
 * Active orders continue to come from the shared realtime order stream; only an order that is
 * absent from that bounded snapshot triggers this read.
 */
object OrderDetailsRepository {
    private const val CACHE_TTL_MS = 5 * 60 * 1_000L

    private data class CacheEntry(val order: RideOrder, val loadedAt: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()

    suspend fun getOrder(orderId: String): RideOrder? {
        if (orderId.isBlank()) return null
        val now = System.currentTimeMillis()
        cache[orderId]?.takeIf { now - it.loadedAt < CACHE_TTL_MS }?.let { return it.order }

        return withContext(Dispatchers.IO) {
            runCatching {
                val document = AppwriteClient.databases.getDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    documentId = orderId
                )
                OrderDocumentMapper.fromWire(document.data, document.id).also { order ->
                    cache[orderId] = CacheEntry(order, System.currentTimeMillis())
                }
            }.getOrNull()
        }
    }

    fun remember(order: RideOrder) {
        if (order.id.isNotBlank()) {
            cache[order.id] = CacheEntry(order, System.currentTimeMillis())
        }
    }
}

