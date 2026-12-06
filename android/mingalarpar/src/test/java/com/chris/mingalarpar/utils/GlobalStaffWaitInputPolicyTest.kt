package com.chris.mingalarpar.utils

import org.junit.Assert.*
import org.junit.Test

class GlobalStaffWaitInputPolicyTest {
    @Test fun defaultDoesNotChangeDistance() {
        assertEquals(30, GlobalStaffWaitInputPolicy.storedOrDefault(null))
        assertEquals(15, DistanceIntervalInputPolicy.storedOrDefault(null))
        assertEquals(30, DistanceIntervalInputPolicy.MAX_SECONDS)
    }
    @Test fun validatesFullRangeAndMyanmar() {
        for (value in 1..120) assertEquals(value, GlobalStaffWaitInputPolicy.parse(value.toString()))
        assertEquals(30, GlobalStaffWaitInputPolicy.parse("၃၀"))
        assertEquals(120, GlobalStaffWaitInputPolicy.parse("၁၂၀"))
    }
    @Test fun rejectsFractionsSignsAndWrongTypes() {
        for (value in listOf("", "30.0", "-5", "+30", "3e1", "0", "121", "1 0"))
            assertNull(GlobalStaffWaitInputPolicy.parse(value))
        for (value in listOf(null, true, 3.5, Double.NaN, Double.POSITIVE_INFINITY, -1))
            assertEquals(30, GlobalStaffWaitInputPolicy.storedOrDefault(value))
    }
    @Test fun bothTimingKeysAreNotExtraCharges() {
        assertTrue(GlobalStaffWaitInputPolicy.isTimingKey(GlobalStaffWaitInputPolicy.KEY))
        assertTrue(GlobalStaffWaitInputPolicy.isTimingKey(GlobalStaffWaitInputPolicy.DISTANCE_KEY))
        assertFalse(GlobalStaffWaitInputPolicy.isTimingKey("Toll"))
    }
    @Test fun monitorDriverCustomerCannotUseSettingsUi() {
        assertTrue(GlobalStaffWaitInputPolicy.mayEdit("Admin"))
        assertTrue(GlobalStaffWaitInputPolicy.mayEdit("SuperAdmin"))
        for (role in listOf("Monitor", "Driver", "Customer", "Admin2", "", null))
            assertFalse(GlobalStaffWaitInputPolicy.mayEdit(role))
    }
}
