package com.christayza.pickuptaxi.feature.orders.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderCancellationPolicyTest {
    @Test
    fun arrivalAndDepartureLockAppliesToEveryone() {
        assertTrue(OrderCancellationPolicy.isArrivalOrDepartureLocked("in_progress"))
        assertTrue(OrderCancellationPolicy.isArrivalOrDepartureLocked("accepted", distanceOver100m = true))
        assertTrue(OrderCancellationPolicy.isArrivalOrDepartureLocked("accepted", hasArrivalOrDepartureChat = true))
        assertTrue(OrderCancellationPolicy.isArrivalOrDepartureLocked("transferred", transferRideStage = "arrived"))
        assertTrue(OrderCancellationPolicy.isArrivalOrDepartureLocked("transferred", transferRideStage = "departed"))
        assertFalse(OrderCancellationPolicy.isArrivalOrDepartureLocked("accepted"))
        assertFalse(OrderCancellationPolicy.isArrivalOrDepartureLocked("pending"))
        assertFalse(OrderCancellationPolicy.isArrivalOrDepartureLocked("transferred", transferRideStage = "approaching"))
    }

    @Test
    fun canCancelAllowedUntilArrivalOrDepartureIncludingTransferred() {
        assertTrue(OrderCancellationPolicy.canCancelOrder("pending", isManualTrip = false))
        assertTrue(OrderCancellationPolicy.canCancelOrder("accepted", isManualTrip = false))
        assertTrue(OrderCancellationPolicy.canCancelOrder("transferred", isManualTrip = false, transferId = "t1", transferStatus = "pending"))
        assertTrue(OrderCancellationPolicy.canCancelOrder("transferred", isManualTrip = false, transferId = "t1", transferStatus = "accepted"))

        assertFalse(OrderCancellationPolicy.canCancelOrder("in_progress", isManualTrip = false))
        assertFalse(OrderCancellationPolicy.canCancelOrder("accepted", isManualTrip = false, hasArrivalOrDepartureChat = true))
        assertFalse(OrderCancellationPolicy.canCancelOrder("transferred", isManualTrip = false, transferId = "t1", transferStatus = "accepted", transferRideStage = "arrived"))
        assertFalse(OrderCancellationPolicy.canCancelOrder("transferred", isManualTrip = false, transferId = "t1", transferStatus = "in_progress"))
        assertFalse(OrderCancellationPolicy.canCancelOrder("accepted", isManualTrip = true))
        assertFalse(OrderCancellationPolicy.canCancelOrder("completed", isManualTrip = false))
        assertFalse(OrderCancellationPolicy.canCancelOrder("cancelled", isManualTrip = false))
    }

    @Test
    fun staffCancelAlsoLockedAfterArrivalOrDeparture() {
        assertTrue(OrderCancellationPolicy.canStaffSwipeCancel("Admin", "accepted"))
        assertTrue(OrderCancellationPolicy.canStaffSwipeCancel("Monitor", "active"))
        assertTrue(OrderCancellationPolicy.canStaffSwipeCancel("Super Admin", "pending"))
        assertFalse(OrderCancellationPolicy.canStaffSwipeCancel("SuperAdmin", "in_progress"))
        assertFalse(OrderCancellationPolicy.canStaffSwipeCancel("Admin", "accepted", hasArrivalOrDepartureChat = true))
        assertFalse(OrderCancellationPolicy.canStaffSwipeCancel("Driver", "accepted"))
        assertFalse(OrderCancellationPolicy.canStaffSwipeCancel("Admin", "completed"))
    }

    @Test
    fun financeChoiceRequiredForBothDriverAndStaffOnAcceptedLocalAndTransferredOrders() {
        assertTrue(OrderCancellationPolicy.requiresFinanceChoice("accepted", isManualTrip = false, hasAcceptedDriver = true))
        assertTrue(OrderCancellationPolicy.requiresFinanceChoice("transferred", isManualTrip = false, hasAcceptedDriver = true, transferId = "t1", transferStatus = "accepted"))
        assertTrue(OrderCancellationPolicy.canStaffCancelWithFinance("Driver", "accepted", false, true))
        assertTrue(OrderCancellationPolicy.canStaffCancelWithFinance("Admin", "accepted", false, true))

        assertFalse(OrderCancellationPolicy.requiresFinanceChoice("pending", isManualTrip = false, hasAcceptedDriver = false))
        assertFalse(OrderCancellationPolicy.requiresFinanceChoice("in_progress", isManualTrip = false, hasAcceptedDriver = true))
        assertFalse(OrderCancellationPolicy.requiresFinanceChoice("accepted", isManualTrip = true, hasAcceptedDriver = true))
        assertFalse(OrderCancellationPolicy.requiresFinanceChoice("accepted", isManualTrip = false, hasAcceptedDriver = true, hasArrivalOrDepartureChat = true))
    }
}
