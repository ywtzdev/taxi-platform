package com.taxi.core.repository

import com.taxi.core.core.domain.orderStatus
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import kotlin.math.abs

/**
 * Presentation filter for the staff Active Orders dialog ("လက်ရှိ Active Order များ").
 * Ensures finished, superseded, or abandoned manual ("လက်တား") RideOrders never
 * clutter the live active list while preserving every genuinely active order.
 */
object StaffActiveManualOrderPolicy {
    const val MAX_ACTIVE_MANUAL_AGE_MS = 12L * 60L * 60L * 1_000L
    const val SETTLED_START_TOLERANCE_MS = 10L * 60L * 1_000L

    fun filterActiveStaffOrders(
        allOrders: List<RideOrder>,
        allTrips: List<TripRecord>,
        serverSettledManualIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<RideOrder> {
        val activeNonManual = allOrders.filter { !it.isManualTrip && it.orderStatus.isActiveForCreatorPanel }

        val candidateManuals = allOrders
            .filter { it.isManualTrip && it.orderStatus.isActiveForCreatorPanel }
            .sortedByDescending { it.timestamp }

        val newestOrderTimestampByDriver = HashMap<String, Long>()
        for (order in allOrders) {
            val driverKey = driverKey(order.acceptedById, order.acceptedBy)
            if (driverKey.isEmpty()) continue
            val ts = order.timestamp
            val prev = newestOrderTimestampByDriver[driverKey]
            if (prev == null || ts > prev) {
                newestOrderTimestampByDriver[driverKey] = ts
            }
        }

        val keptManualDriverKeys = HashSet<String>()
        val activeManual = ArrayList<RideOrder>()

        for (order in candidateManuals) {
            if (order.id in serverSettledManualIds) continue
            if (isStaleManualOrder(order.timestamp, nowMs)) continue

            val driverKey = driverKey(order.acceptedById, order.acceptedBy)
            if (driverKey.isNotEmpty()) {
                val newestTs = newestOrderTimestampByDriver[driverKey] ?: 0L
                if (newestTs > order.timestamp) continue
                if (isSupersededByLocalTrip(order, allTrips)) continue
                if (!keptManualDriverKeys.add(driverKey)) continue
            }

            activeManual.add(order)
        }

        return (activeNonManual + activeManual).sortedByDescending { it.timestamp }
    }

    fun isStaleManualOrder(orderTimestampMs: Long, nowMs: Long): Boolean {
        if (orderTimestampMs <= 0L) return true
        return nowMs > orderTimestampMs && (nowMs - orderTimestampMs) > MAX_ACTIVE_MANUAL_AGE_MS
    }

    private fun isSupersededByLocalTrip(order: RideOrder, trips: List<TripRecord>): Boolean {
        val orderDriverId = order.acceptedById.trim()
        val orderDriverPhone = order.acceptedBy.trim()
        if (orderDriverId.isEmpty() && orderDriverPhone.isEmpty()) return false
        val displays = setOf(order.visibleOrderId.trim(), order.orderDisplayIdV2.trim())
            .filter { it.isNotEmpty() }
            .toSet()

        return trips.any { trip ->
            val sameDriver =
                (orderDriverId.isNotEmpty() && trip.driverId.trim() == orderDriverId) ||
                    (orderDriverPhone.isNotEmpty() && trip.driverPhone.trim() == orderDriverPhone)
            if (!sameDriver) return@any false

            val tripFinishedAfterOrderStart =
                (trip.endTime > order.timestamp) || (trip.timestamp > order.timestamp)
            if (tripFinishedAfterOrderStart) return@any true

            if (trip.isManualTrip && displays.isNotEmpty()) {
                val sameDisplay =
                    trip.visibleOrderId.trim() in displays || trip.orderDisplayIdV2.trim() in displays
                val startClose =
                    trip.startTime > 0L && abs(trip.startTime - order.timestamp) <= SETTLED_START_TOLERANCE_MS
                if (sameDisplay && startClose) return@any true
            }
            false
        }
    }

    private fun driverKey(driverId: String?, driverPhone: String?): String {
        val id = driverId?.trim().orEmpty()
        if (id.isNotEmpty()) return "id:$id"
        val phone = driverPhone?.trim().orEmpty()
        if (phone.isNotEmpty()) return "ph:$phone"
        return ""
    }
}
