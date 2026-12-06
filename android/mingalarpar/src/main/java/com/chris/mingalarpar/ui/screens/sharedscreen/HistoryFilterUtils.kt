package com.chris.mingalarpar.ui.screens.sharedscreen

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord

/**
 * A reusable in-memory filter function for History Orders.
 * Can be used across Admin, SuperAdmin, and Monitor History screens.
 */
fun filterHistoryRecords(items: List<Any>, query: String): List<Any> {
    if (query.isBlank()) return items

    val q = query.lowercase().trim()

    return items.filter { item ->
        when (item) {
            is RideOrder -> {
                OrderDisplayId.forOrder(item).lowercase().contains(q) ||
                        item.visibleOrderId.lowercase().contains(q) ||
                        item.id.lowercase().contains(q) ||
                        item.acceptedByName.lowercase().contains(q) ||
                        item.acceptedById.lowercase().contains(q) ||
                        item.creatorName.lowercase().contains(q) ||
                        item.creatorId.lowercase().contains(q) ||
                        item.customerPhone.lowercase().contains(q)
            }
            is TripRecord -> {
                OrderDisplayId.forTrip(item).lowercase().contains(q) ||
                        item.visibleOrderId.lowercase().contains(q) ||
                        item.id.lowercase().contains(q) ||
                        item.driverName.lowercase().contains(q) ||
                        item.driverId.lowercase().contains(q) ||
                        item.driverPhone.lowercase().contains(q)
            }
            else -> false
        }
    }
}