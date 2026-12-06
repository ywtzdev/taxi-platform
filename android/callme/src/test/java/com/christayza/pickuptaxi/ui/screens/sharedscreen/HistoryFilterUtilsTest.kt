package com.christayza.pickuptaxi.ui.screens.sharedscreen

import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class HistoryFilterUtilsTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    private fun completedOrder(
        id: String = "order-1",
        displayId: String = "App-M015",
        driverId: String = "0154",
        phone: String = "09000000100",
        carNo: String = "DD/3365",
        cost: Int = 12200,
        timestamp: Long = 1_000_000L
    ) = RideOrder(
        id = id,
        status = "completed",
        acceptedBy = phone,
        acceptedById = driverId,
        acceptedByName = "Ko Aung Mon",
        carNo = carNo,
        cost = cost,
        timestamp = timestamp,
        visibleOrderId = displayId,
        orderDisplayIdV2 = displayId,
        isManualTrip = false,
        isDongOrder = false,
        isAdminOrder = true
    )

    private fun trip(
        id: String = "trip-1",
        displayId: String = "App-M015",
        driverId: String = "0154",
        phone: String = "09000000100",
        carNo: String = "DD/3365",
        cost: Int = 12200,
        timestamp: Long = 1_000_000L + 22 * 60 * 1000L
    ) = TripRecord(
        id = id,
        driverPhone = phone,
        driverName = "Ko Aung Mon",
        driverId = driverId,
        carNo = carNo,
        cost = cost,
        timestamp = timestamp,
        visibleOrderId = displayId,
        orderDisplayIdV2 = displayId,
        isManualTrip = false,
        isDongOrder = false,
        isAdminOrder = true,
        distance = 3.9388246650696
    )

    @Test
    fun matchingFinalizedTripReplacesCompletedRideOrderInHistory() {
        val order = completedOrder()
        val finalTrip = trip()

        val merged = mergeHistoryRecordsWithoutCompletedOrderDuplicates(
            listOf(order),
            listOf(finalTrip)
        )

        assertEquals(1, merged.size)
        assertSame(finalTrip, merged.single())
    }

    @Test
    fun sameDailyResetDisplayIdDoesNotHideDifferentDriverTrip() {
        val order = completedOrder(driverId = "0154")
        val otherDriverTrip = trip(
            driverId = "0106",
            phone = "09000000104",
            carNo = "9D3075"
        )

        val merged = mergeHistoryRecordsWithoutCompletedOrderDuplicates(
            listOf(order),
            listOf(otherDriverTrip)
        )

        assertEquals(2, merged.size)
    }

    @Test
    fun sameDisplayIdOutsideMatchWindowDoesNotCollapseAnotherDay() {
        val order = completedOrder(timestamp = 1_000_000L)
        val nextCycleTrip = trip(
            timestamp = 1_000_000L + 72 * 60 * 60 * 1000L
        )

        val merged = mergeHistoryRecordsWithoutCompletedOrderDuplicates(
            listOf(order),
            listOf(nextCycleTrip)
        )

        assertEquals(2, merged.size)
    }

    @Test
    fun nonCompletedLifecycleOrderRemainsVisible() {
        val order = completedOrder().copy(status = "cancelled")
        val finalTrip = trip()

        val merged = mergeHistoryRecordsWithoutCompletedOrderDuplicates(
            listOf(order),
            listOf(finalTrip)
        )

        assertEquals(2, merged.size)
    }

    @Test
    fun matchingRequiresSameFareWhenBothSidesHaveFinalFare() {
        val order = completedOrder(cost = 12200)
        val unrelatedTrip = trip(cost = 18000)

        val merged = mergeHistoryRecordsWithoutCompletedOrderDuplicates(
            listOf(order),
            listOf(unrelatedTrip)
        )

        assertEquals(2, merged.size)
    }
}
