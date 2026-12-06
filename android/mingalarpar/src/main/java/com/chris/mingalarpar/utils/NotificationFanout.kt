package com.chris.mingalarpar.utils

import com.taxi.core.models.ChatMessage
import com.taxi.core.models.RideOrder

/**
 * Compatibility façade retained for existing Android call sites.
 *
 * Push fan-out is owned exclusively by the Appwrite event Function. The previous Android
 * implementation loaded every UserAccount document before calling a disabled client sender,
 * generating large read traffic without delivering a notification. These methods intentionally
 * perform no network work; primary order/chat mutations remain unchanged.
 */
@Suppress("UNUSED_PARAMETER")
object NotificationFanout {
    suspend fun notifyNewOrder(
        orderId: String,
        visibleOrderId: String,
        creatorPhone: String,
        creatorId: String,
        excludedDriverIds: Set<String>
    ) = Unit

    suspend fun notifyChat(
        category: String,
        channelId: String,
        message: ChatMessage
    ) = Unit

    suspend fun notifyOrderAccepted(
        order: RideOrder,
        driverName: String,
        driverPhone: String,
        driverId: String
    ) = Unit

    suspend fun notifyOrderFrozen(
        visibleOrderId: String,
        creatorPhone: String
    ) = Unit

    suspend fun notifyOrderCancelled(
        order: RideOrder,
        cancelerName: String,
        cancelerPhone: String
    ) = Unit

    suspend fun notifyRoles(
        roles: Set<String>,
        title: String,
        body: String,
        excludedPhone: String = ""
    ) = Unit

    suspend fun notifyPhone(
        phone: String,
        title: String,
        body: String
    ) = Unit
}
