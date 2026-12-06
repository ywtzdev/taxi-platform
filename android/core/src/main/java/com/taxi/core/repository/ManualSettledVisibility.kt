package com.taxi.core.repository

import com.taxi.core.backend.Appwrite
import com.taxi.core.backend.Collections
import com.taxi.core.brand.Brand
import com.taxi.core.models.RideOrder
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Presentation-only verification against TripRecord so already-settled manual
 * RideOrders never linger in the staff Active Orders view. Never mutates DB or wallets.
 */
object ManualSettledVisibility {
    suspend fun provedSettledIds(orders: List<RideOrder>): Set<String> = withContext(Dispatchers.IO) {
        val permits = Semaphore(4)
        coroutineScope {
            orders.asSequence()
                .filter { it.isManualTrip && it.id.isNotBlank() }
                .distinctBy { it.id }
                .take(100)
                .map { order ->
                    async {
                        permits.withPermit {
                            try {
                                if (hasSettledOrLaterTrip(order)) order.id else null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Network error must never hide a genuinely active trip.
                                null
                            }
                        }
                    }
                }
                .toList()
                .awaitAll()
                .filterNotNull()
                .toSet()
        }
    }

    private suspend fun hasSettledOrLaterTrip(order: RideOrder): Boolean {
        val driverId = order.acceptedById.trim()
        if (driverId.isBlank() || order.timestamp <= 0L) return false
        val displays = setOf(order.visibleOrderId.trim(), order.orderDisplayIdV2.trim())
            .filter { it.isNotBlank() }
            .toSet()
        val selected = listOf(
            "driverId", "isManualTrip", "cost", "startTime", "endTime",
            "timestamp", "visibleOrderId", "orderDisplayIdV2"
        )
        val page = Appwrite.databases.listDocuments(
            databaseId = Brand.config.appwriteDatabaseId,
            collectionId = Collections.COL_TRIPS,
            queries = listOf(
                Query.equal("driverId", driverId),
                Query.greaterThanEqual("timestamp", order.timestamp - StaffActiveManualOrderPolicy.SETTLED_START_TOLERANCE_MS),
                Query.orderAsc("timestamp"),
                Query.select(selected),
                Query.limit(10)
            )
        )
        return page.documents.any { document ->
            val trip = document.data
            val start = (trip["startTime"] as? Number)?.toLong() ?: 0L
            val end = (trip["endTime"] as? Number)?.toLong() ?: 0L
            val ts = (trip["timestamp"] as? Number)?.toLong() ?: 0L
            val cost = (trip["cost"] as? Number)?.toDouble() ?: -1.0
            if (cost < 0.0 || !cost.isFinite()) return@any false

            // A driver can only drive one trip at a time: any settled TripRecord
            // completing after this manual order started proves this manual order ended.
            if (end > order.timestamp || ts > order.timestamp) return@any true

            val sameDisplay = displays.isNotEmpty() && listOf(trip["visibleOrderId"], trip["orderDisplayIdV2"])
                .any { it is String && it.trim() in displays }
            val startClose = start > 0L && abs(start - order.timestamp) <= StaffActiveManualOrderPolicy.SETTLED_START_TOLERANCE_MS
            trip["isManualTrip"] == true && sameDisplay && startClose
        }
    }
}
