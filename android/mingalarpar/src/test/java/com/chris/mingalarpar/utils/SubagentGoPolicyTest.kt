package com.chris.mingalarpar.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentGoPolicyTest {
    @Test fun waitingWarningUsesOneHundredMeters() {
        assertEquals(100.0, SubagentGoPolicy.WAITING_MOVEMENT_WARNING_METERS, 0.0)
    }

    @Test fun appDepartureUsesOneTenthKilometer() {
        assertEquals(0.1, SubagentGoPolicy.APP_DEPARTURE_DISTANCE_KM, 0.0)
    }

    @Test fun creatorCancelLocksAtTripDeparture() {
        assertTrue(SubagentGoPolicy.tripDeparted("in_progress"))
        assertTrue(SubagentGoPolicy.tripDeparted("started"))
        assertFalse(SubagentGoPolicy.tripDeparted("accepted"))
    }

    @Test fun frozenPolicyRecognizesStatusAndIceFlag() {
        assertTrue(SubagentGoPolicy.isFrozen("frozen", false))
        assertTrue(SubagentGoPolicy.isFrozen("pending", true))
        assertFalse(SubagentGoPolicy.isFrozen("pending", false))
    }

    @Test fun priorityStaffRolesAreExact() {
        assertTrue(SubagentGoPolicy.isPriorityStaff("SuperAdmin"))
        assertTrue(SubagentGoPolicy.isPriorityStaff("Admin"))
        assertTrue(SubagentGoPolicy.isPriorityStaff("Monitor"))
        assertFalse(SubagentGoPolicy.isPriorityStaff("Driver"))
        assertFalse(SubagentGoPolicy.isPriorityStaff("Customer"))
    }

    @Test fun staffCreatedGlobalIsHiddenFromDriversDuringStaffWave() {
        assertFalse(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "STAFF",
                ownOrder = false,
                viewerIsStaff = false
            )
        )
        assertTrue(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "STAFF",
                ownOrder = false,
                viewerIsStaff = true
            )
        )
    }

    @Test fun staffCreatedGlobalFailClosesBeforeStaffWaveIsStamped() {
        assertFalse(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "",
                ownOrder = false,
                viewerIsStaff = false
            )
        )
        assertFalse(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "",
                ownOrder = false,
                viewerIsStaff = true
            )
        )
    }

    @Test fun staffCreatedGlobalOpensAtGlobalReadyAndCreatorAlwaysSeesOwn() {
        assertTrue(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "GLOBAL_READY",
                ownOrder = false,
                viewerIsStaff = false
            )
        )
        assertTrue(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = true,
                dispatchWave = "STAFF",
                ownOrder = true,
                viewerIsStaff = false
            )
        )
    }

    @Test fun smartCurrentOrdersFailClosedUntilThisUserHasDurableOffer() {
        assertFalse(SubagentGoPolicy.smartCurrentOrderVisible(1, false, false, false))
        assertTrue(SubagentGoPolicy.smartCurrentOrderVisible(1, false, false, true))
    }

    @Test fun smartCurrentOrdersKeepCreatorVisibleButHideOfflineReceiver() {
        assertTrue(SubagentGoPolicy.smartCurrentOrderVisible(1, true, true, false))
        assertFalse(SubagentGoPolicy.smartCurrentOrderVisible(1, false, true, true))
        assertTrue(SubagentGoPolicy.smartCurrentOrderVisible(0, false, true, false))
    }

    @Test fun ordinaryGlobalRemainsImmediatelyVisible() {
        assertTrue(
            SubagentGoPolicy.globalCurrentOrderVisible(
                isStaffCreated = false,
                dispatchWave = "",
                ownOrder = false,
                viewerIsStaff = false
            )
        )
    }
}
