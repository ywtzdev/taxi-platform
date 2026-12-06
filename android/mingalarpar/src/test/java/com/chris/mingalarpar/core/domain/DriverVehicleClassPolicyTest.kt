package com.chris.mingalarpar.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverVehicleClassPolicyTest {
    @Test
    fun onlyEvAndFielderAreAssignedVehicleClasses() {
        assertEquals("EV", DriverVehicleClassPolicy.normalize(" ev "))
        assertEquals("FIELDER", DriverVehicleClassPolicy.normalize("fielder"))
        assertNull(DriverVehicleClassPolicy.normalize(""))
        assertNull(DriverVehicleClassPolicy.normalize("RESET"))
    }

    @Test
    fun accountValueWinsAndProfileValueIsTheLegacyFallback() {
        assertEquals("EV", DriverVehicleClassPolicy.resolve("EV", "FIELDER"))
        assertEquals("FIELDER", DriverVehicleClassPolicy.resolve("", "FIELDER"))
        assertNull(DriverVehicleClassPolicy.resolve("", ""))
    }

    @Test
    fun resetValuesRequireASelectionBeforeDriverHome() {
        assertTrue(DriverVehicleClassPolicy.requiresSelection("", ""))
        assertFalse(DriverVehicleClassPolicy.requiresSelection("EV", ""))
        assertFalse(DriverVehicleClassPolicy.requiresSelection("", "FIELDER"))
    }
}
