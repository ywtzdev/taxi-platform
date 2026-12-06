package com.chris.mingalarpar.feature.orders.domain

import com.taxi.core.models.RideOrder

data class AcceptOrderCommand(
    val orderId: String,
    val driverPhone: String,
    val driverId: String,
    val driverName: String,
    val carNo: String,
    val isBanned: Boolean = false
)

data class OrderActionResult(
    val success: Boolean,
    val message: String? = null
)

/** Android/domain boundary. Appwrite wire values stay inside repositories. */
interface OrderMutationGateway {
    suspend fun accept(command: AcceptOrderCommand): OrderActionResult
    suspend fun updateStatus(orderId: String, newStatus: String): Boolean
    suspend fun freeze(orderId: String): Boolean
    suspend fun cancelWithFees(orderId: String): Boolean
    suspend fun markDistanceThreshold(orderId: String): Boolean
    suspend fun complete(orderId: String, finalCost: Int): Boolean
}

interface OrderNotificationGateway {
    suspend fun publishFrozen(visibleOrderId: String, creatorPhone: String)
    suspend fun publishCancellationNotice(order: RideOrder, cancelerName: String)
    suspend fun publishCancelledPush(
        order: RideOrder,
        cancelerName: String,
        cancelerPhone: String
    )
}
