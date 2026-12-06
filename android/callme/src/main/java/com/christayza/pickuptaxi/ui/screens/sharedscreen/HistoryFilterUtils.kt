package com.christayza.pickuptaxi.ui.screens.sharedscreen

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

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

private const val HISTORY_COMPLETED_TRIP_MATCH_WINDOW_MS = 48L * 60L * 60L * 1000L
private const val HISTORY_COMPLETED_TRIP_CLOCK_SKEW_MS = 10L * 60L * 1000L
private val TRAILING_DIGITS_REGEX = Regex("(\\d{1,3})$")

/**
 * History combines lifecycle RideOrder rows and finalized TripRecord rows.
 * A completed App Order therefore has two backend records by design. For UI
 * history, prefer the finalized TripRecord (real car / km / fare / receipt)
 * and hide only the matching completed RideOrder lifecycle row.
 *
 * Matching is deliberately stronger than visible Order ID alone because V2
 * counters reset by day. We also require driver identity, trip type, fare/car
 * compatibility and a bounded time relationship.
 */
fun mergeHistoryRecordsWithoutCompletedOrderDuplicates(
    orders: List<RideOrder>,
    trips: List<TripRecord>
): List<Any> {
    val visibleOrders = orders.filter { !it.iceOrder && it.status != "frozen" }
    if (trips.isEmpty()) return visibleOrders

    val tripsByDisplayId = HashMap<String, MutableList<TripRecord>>(trips.size)
    for (trip in trips) {
        val tripDisplayId = normalizedHistoryDisplayId(
            v2 = trip.orderDisplayIdV2,
            legacy = trip.visibleOrderId,
            isManual = trip.isManualTrip,
            isDong = trip.isDongOrder
        )
        if (tripDisplayId.isNotBlank()) {
            tripsByDisplayId.getOrPut(tripDisplayId) { mutableListOf() }.add(trip)
        }
    }
    if (tripsByDisplayId.isEmpty()) return visibleOrders + trips

    val remainingOrders = visibleOrders.filterNot { order ->
        if (!order.status.equals("completed", ignoreCase = true)) {
            false
        } else {
            val orderDisplayId = normalizedHistoryDisplayId(
                v2 = order.orderDisplayIdV2,
                legacy = order.visibleOrderId,
                isManual = order.isManualTrip,
                isDong = order.isDongOrder
            )
            val candidates = if (orderDisplayId.isNotBlank()) tripsByDisplayId[orderDisplayId] else null
            candidates?.any { trip -> isSameCompletedHistoryTrip(order, trip) } == true
        }
    }
    return remainingOrders + trips
}

internal fun isSameCompletedHistoryTrip(order: RideOrder, trip: TripRecord): Boolean {
    if (!order.status.equals("completed", ignoreCase = true)) return false

    val orderDisplayId = normalizedHistoryDisplayId(
        v2 = order.orderDisplayIdV2,
        legacy = order.visibleOrderId,
        isManual = order.isManualTrip,
        isDong = order.isDongOrder
    )
    val tripDisplayId = normalizedHistoryDisplayId(
        v2 = trip.orderDisplayIdV2,
        legacy = trip.visibleOrderId,
        isManual = trip.isManualTrip,
        isDong = trip.isDongOrder
    )
    if (orderDisplayId.isBlank() || orderDisplayId != tripDisplayId) return false

    if (order.isManualTrip != trip.isManualTrip) return false
    if (order.isDongOrder != trip.isDongOrder) return false
    if (order.isAdminOrder != trip.isAdminOrder) return false

    val driverIdMatch = order.acceptedById.trim().isNotBlank() &&
            trip.driverId.trim().isNotBlank() &&
            order.acceptedById.trim().equals(trip.driverId.trim(), ignoreCase = true)
    val phoneMatch = normalizeHistoryPhone(order.acceptedBy).isNotBlank() &&
            normalizeHistoryPhone(order.acceptedBy) == normalizeHistoryPhone(trip.driverPhone)
    if (!driverIdMatch && !phoneMatch) return false

    val orderCar = normalizeHistoryCar(order.carNo)
    val tripCar = normalizeHistoryCar(trip.carNo)
    if (orderCar.isNotBlank() && tripCar.isNotBlank() && orderCar != tripCar) return false

    val orderFare = if (order.isDongOrder) order.dongPrice else order.cost
    val tripFare = if (trip.isDongOrder) trip.dongPrice else trip.cost
    if (orderFare > 0 && tripFare > 0 && orderFare != tripFare) return false

    val orderTime = if (order.isScheduled && order.scheduledAt > 0L) {
        order.scheduledAt
    } else {
        order.timestamp
    }
    val tripTime = when {
        trip.timestamp > 0L -> trip.timestamp
        trip.endTime > 0L -> trip.endTime
        trip.startTime > 0L -> trip.startTime
        else -> 0L
    }
    if (orderTime > 0L && tripTime > 0L) {
        val delta = tripTime - orderTime
        if (delta < -HISTORY_COMPLETED_TRIP_CLOCK_SKEW_MS ||
            delta > HISTORY_COMPLETED_TRIP_MATCH_WINDOW_MS
        ) return false
    }

    return true
}

private fun normalizedHistoryDisplayId(
    v2: String,
    legacy: String,
    isManual: Boolean,
    isDong: Boolean
): String {
    OrderDisplayId.canonicalOrNull(v2)?.let { return it.uppercase() }
    OrderDisplayId.canonicalOrNull(legacy)?.let { return it.uppercase() }

    val number = TRAILING_DIGITS_REGEX
        .find(legacy.trim())
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
    if (number != null && number in 1..999) {
        return OrderDisplayId.canonical(
            isManual = isManual,
            isDong = isDong,
            number = number
        ).uppercase()
    }

    return v2.trim().ifBlank { legacy.trim() }.uppercase()
}

private fun normalizeHistoryPhone(value: String): String = value.filter(Char::isDigit)

private fun normalizeHistoryCar(value: String): String =
    value.trim().uppercase().filter(Char::isLetterOrDigit)

