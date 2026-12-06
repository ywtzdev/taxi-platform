package com.chris.mingalarpar.repository

import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import org.junit.Assert.assertEquals
import org.junit.Test
import com.taxi.core.repository.StaffActiveManualOrderPolicy
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class StaffActiveManualOrderPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }


    private fun manualOrder(
        id: String,
        displayId: String,
        driverId: String,
        timestamp: Long,
        status: String = "in_progress"
    ) = RideOrder(
        id = id,
        status = status,
        acceptedById = driverId,
        acceptedBy = "09$driverId",
        isManualTrip = true,
        visibleOrderId = displayId,
        orderDisplayIdV2 = displayId,
        timestamp = timestamp
    )

    private fun appOrder(
        id: String,
        driverId: String = "",
        timestamp: Long,
        status: String = "pending"
    ) = RideOrder(
        id = id,
        status = status,
        acceptedById = driverId,
        acceptedBy = if (driverId.isBlank()) "" else "09$driverId",
        isManualTrip = false,
        timestamp = timestamp
    )

    @Test
    fun hidesSettledStaleAndSupersededManualOrdersWhileKeepingLiveManualAndAppOrders() {
        val now = 2_000_000_000L
        val liveManual = manualOrder("m-live", "Man-M005", "0523", now - 30 * 60_000L)
        val olderSameDriverManual = manualOrder("m-old-same", "Man-M030", "0523", now - 90 * 60_000L)
        val serverSettledManual = manualOrder("m-srv-settled", "Man-M001", "0001", now - 60 * 60_000L)
        val localTripSettledManual = manualOrder("m-local-settled", "Man-M028", "0010", now - 120 * 60_000L)
        val staleAbandonedManual = manualOrder("m-stale", "Man-M007", "0006", now - 13 * 60 * 60_000L)
        val supersededByNewerAppOrder = manualOrder("m-superseded-app", "Man-M014", "0900", now - 180 * 60_000L)
        val newerCompletedAppOrder = appOrder("app-newer", "0900", now - 60 * 60_000L, status = "completed")
        val pendingAppOrder = appOrder("app-pending", "", now - 5 * 60_000L, status = "pending")

        val trips = listOf(
            TripRecord(
                id = "t-1",
                driverId = "0010",
                driverPhone = "090010",
                isManualTrip = true,
                orderDisplayIdV2 = "Man-M028",
                startTime = localTripSettledManual.timestamp + 2_000L,
                endTime = localTripSettledManual.timestamp + 20 * 60_000L,
                timestamp = localTripSettledManual.timestamp + 20 * 60_000L,
                cost = 9000
            )
        )

        val result = StaffActiveManualOrderPolicy.filterActiveStaffOrders(
            allOrders = listOf(
                liveManual,
                olderSameDriverManual,
                serverSettledManual,
                localTripSettledManual,
                staleAbandonedManual,
                supersededByNewerAppOrder,
                newerCompletedAppOrder,
                pendingAppOrder
            ),
            allTrips = trips,
            serverSettledManualIds = setOf("m-srv-settled"),
            nowMs = now
        )

        assertEquals(listOf("app-pending", "m-live"), result.map { it.id })
    }

    @Test
    fun keepsOnlyNewestActiveManualOrderPerDriverWhenTwoExist() {
        val now = 2_000_000_000L
        val first = manualOrder("m-1", "Man-M010", "0059", now - 2 * 60 * 60_000L)
        val second = manualOrder("m-2", "Man-M012", "0059", now - 15 * 60_000L)

        val result = StaffActiveManualOrderPolicy.filterActiveStaffOrders(
            allOrders = listOf(first, second),
            allTrips = emptyList(),
            nowMs = now
        )

        assertEquals(listOf("m-2"), result.map { it.id })
    }
}
