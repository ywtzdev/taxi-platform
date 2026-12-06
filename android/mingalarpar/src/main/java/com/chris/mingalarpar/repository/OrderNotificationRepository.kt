package com.chris.mingalarpar.repository

import com.chris.mingalarpar.feature.orders.domain.OrderNotificationGateway
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps notification/chat side effects out of OrderViewModel.
 * Primary order mutations must never be rolled back by notification failure.
 */
class OrderNotificationRepository : OrderNotificationGateway {
    override suspend fun publishFrozen(visibleOrderId: String, creatorPhone: String) {
        // SET_ORDER_FREEZE commits the notification/outbox together with the order.
        // Retain the gateway for older use cases, but never forge client system docs.
    }

    override suspend fun publishCancellationNotice(order: RideOrder, cancelerName: String) {
        // CANCEL_ORDER owns canonical identities, recipient ACLs and durable fanout.
    }

    override suspend fun publishCancelledPush(
        order: RideOrder,
        cancelerName: String,
        cancelerPhone: String
    ) {
        // Durable push delivery is server-owned; no duplicate Android fanout.
    }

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
        val owner = SessionEventGate.snapshot() ?: return null
        val cacheKey = "${owner.epoch}|$orderId"
        val now = System.currentTimeMillis()
        cache[cacheKey]?.takeIf { now - it.loadedAt < CACHE_TTL_MS }?.let {
            SessionEventGate.requireCurrent(owner.epoch)
            return it.order
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                SessionEventGate.requireCurrent(owner.epoch)
                val document = AppwriteClient.databases.getDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    documentId = orderId
                )
                OrderDocumentMapper.fromWire(document.data, document.id).also { order ->
                    SessionEventGate.requireCurrent(owner.epoch)
                    cache[cacheKey] = CacheEntry(order, System.currentTimeMillis())
                }
            }.getOrNull()
        }
    }

    fun remember(order: RideOrder) {
        val owner = SessionEventGate.snapshot() ?: return
        SessionEventGate.requireCurrent(owner.epoch)
        if (order.id.isNotBlank()) {
            if (cache.size >= 512) cache.clear()
            cache["${owner.epoch}|${order.id}"] = CacheEntry(order, System.currentTimeMillis())
        }
    }
}

