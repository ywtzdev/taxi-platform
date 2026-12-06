package com.christayza.pickuptaxi.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomerLifecycleEventPolicyTest {
    @Test fun claimedAndAcceptedCustomerRidesUseLiveGps() {
        assertEquals(true, CustomerLifecycleEventPolicy.isAssignedRideStatus("claimed"))
        assertEquals(true, CustomerLifecycleEventPolicy.isAssignedRideStatus("accepted"))
        assertEquals(false, CustomerLifecycleEventPolicy.isAssignedRideStatus("completed"))
        assertEquals(false, CustomerLifecycleEventPolicy.isAssignedRideStatus("pending"))
    }
    @Test fun assignedSuperAdminStaysOutOfFleet() {
        assertEquals(false, com.christayza.pickuptaxi.repository.ActiveDriverPresenceRepository.isFleetVisibleRole("Super Admin"))
        assertEquals(true, com.christayza.pickuptaxi.repository.ActiveDriverPresenceRepository.isFleetVisibleRole("Driver"))
    }
    @Test fun noDepartureBeforeAuthoritative100m() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("in_progress", false, true, emptySet()))
        assertEquals("departed", CustomerLifecycleEventPolicy.nextSound("in_progress", true, true, emptySet()))
    }
    @Test fun departureAndEndPlayOncePerRide() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("in_progress", true, true, setOf("departed")))
        assertEquals("completed", CustomerLifecycleEventPolicy.nextSound("completed", true, true, setOf("departed")))
        assertNull(CustomerLifecycleEventPolicy.nextSound("completed", true, true, setOf("departed", "completed")))
    }
    @Test fun oldCompletedHistoryAndCancelledOrdersStaySilent() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("completed", true, false, emptySet()))
        assertNull(CustomerLifecycleEventPolicy.nextSound("cancelled", true, true, emptySet()))
    }
}
