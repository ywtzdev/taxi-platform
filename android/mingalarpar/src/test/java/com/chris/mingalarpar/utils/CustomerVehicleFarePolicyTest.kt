package com.chris.mingalarpar.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import com.taxi.core.utils.FareEngine

class CustomerVehicleFarePolicyTest {
    private val pricing = FareEngine.PricingSnapshot(5000, 1000, 100, "day", emptyMap())
    @Test fun selectedVehicleFeeIsLockedExactlyOnceAcrossRestoreAndFinish() {
        for (vehicle in listOf("EV", "FIELDER", "EV_FIELDER")) {
            val locked = CustomerVehicleFarePolicy.lockMeterPricing(pricing, true, vehicle)
            assertEquals(6000, locked.startFare)
            assertEquals(locked, CustomerVehicleFarePolicy.lockMeterPricing(locked.copy(), true, vehicle))
            val breakdown = FareEngine.calculate(0.0, 0, emptyMap(), locked)
            assertEquals(6000, breakdown.startFare)
            assertEquals(6000, breakdown.meterSubtotal)
            assertEquals(0, breakdown.extraFare)
        }
    }
    @Test fun othersAndOperatorOrdersRetainBasePricing() {
        assertEquals(pricing, CustomerVehicleFarePolicy.lockMeterPricing(pricing, true, "OTHERS"))
        assertEquals(pricing, CustomerVehicleFarePolicy.lockMeterPricing(pricing, false, "EV"))
    }
}
