package com.taxi.core.utils

import com.taxi.core.core.logging.AppLog
import com.taxi.core.models.RideOrder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class OrderSyncEvent(val orderId: String, val eventType: String)

object OrderEventBus {
    private val _syncEvents = MutableSharedFlow<OrderSyncEvent>(extraBufferCapacity = 50)
    val syncEvents = _syncEvents.asSharedFlow()

    private val _optimisticOrders = MutableSharedFlow<RideOrder>(extraBufferCapacity = 10)
    val optimisticOrders = _optimisticOrders.asSharedFlow()

    fun triggerOrderSync(orderId: String, eventType: String) {
        AppLog.d("EVENT_BUS", "Order refresh emitted")
        _syncEvents.tryEmit(OrderSyncEvent(orderId, eventType))
    }

    fun emitOptimisticOrder(order: RideOrder) {
        _optimisticOrders.tryEmit(order)
    }
}