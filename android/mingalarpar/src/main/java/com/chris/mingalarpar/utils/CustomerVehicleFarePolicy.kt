package com.chris.mingalarpar.utils

import com.taxi.core.utils.FareEngine

/** The vehicle fee belongs to the locked start fare, never to mutable note/extra charges. */
object CustomerVehicleFarePolicy {
    // selectedSlotId already persists in MeterTripStateStore; the suffix guards duplicate locking.
    private const val LOCKED_FEE_SUFFIX = "|CUSTOMER_VEHICLE_1000_V1"

    fun surchargeKs(customerPortalOrder: Boolean, requestedVehicleClass: String): Int =
        if (customerPortalOrder && requestedVehicleClass.trim().uppercase() in setOf("EV", "FIELDER", "EV_FIELDER")) 1000 else 0

    fun lockMeterPricing(
        pricing: FareEngine.PricingSnapshot,
        customerPortalOrder: Boolean,
        requestedVehicleClass: String
    ): FareEngine.PricingSnapshot {
        if (pricing.selectedSlotId.endsWith(LOCKED_FEE_SUFFIX)) return pricing
        val surcharge = surchargeKs(customerPortalOrder, requestedVehicleClass)
        if (surcharge == 0) return pricing
        require(pricing.startFare <= 100_000_000 - surcharge) { "Vehicle fare exceeds limit" }
        return pricing.copy(startFare = pricing.startFare + surcharge, selectedSlotId = pricing.selectedSlotId + LOCKED_FEE_SUFFIX)
    }
}
