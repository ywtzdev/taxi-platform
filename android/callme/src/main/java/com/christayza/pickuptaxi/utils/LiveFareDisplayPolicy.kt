package com.christayza.pickuptaxi.utils

import com.taxi.core.models.AppSettings
import com.taxi.core.models.RideOrder

/** CALLMETAXI_LIVE_SLIP_COMMISSION_DISPLAY_V1
 * Display-only policy. Meter/settlement state remains the fare subtotal authority.
 */
object LiveFareDisplayPolicy {
    const val COMMISSION_VISIBLE_FROM_KM: Double = 1.0

    fun creatorCommission(
        trackingType: String,
        activeOrder: RideOrder?,
        settings: AppSettings,
        driverUserId: String
    ): Int {
        val isManualTrip = trackingType.equals("MANUAL", ignoreCase = true)
        if (!isManualTrip && activeOrder == null) return 0

        val isAdminOrder = isManualTrip || activeOrder?.isAdminOrder == true
        val adminCommission = if (isManualTrip) {
            settings.adminOrderFee.coerceAtLeast(0)
        } else {
            activeOrder?.adminOrderCommission?.coerceAtLeast(0) ?: 0
        }
        val adminExempt = driverUserId in setOf("0001", "0002", "0003", "0004", "0005", "0006") && isAdminOrder
        val slipAdminCommission = if (adminExempt) 0 else adminCommission
        val driverCommission = activeOrder?.serviceFee?.coerceAtLeast(0) ?: 0
        val customCommission = activeOrder?.customServiceFee?.coerceAtLeast(0) ?: 0

        return CommissionRules.slipCreatorCommission(
            isManualTrip = isManualTrip,
            isAdminOrder = isAdminOrder,
            adminOrderCommission = slipAdminCommission,
            driverCommission = driverCommission,
            customCommission = customCommission
        )
    }

    fun displayTotal(
        fareSubtotal: Int,
        distanceKm: Double,
        isTracking: Boolean,
        creatorCommission: Int
    ): Int {
        val safeFare = fareSubtotal.coerceAtLeast(0)
        if (!isTracking || !distanceKm.isFinite() || distanceKm < COMMISSION_VISIBLE_FROM_KM) {
            return safeFare
        }
        return (safeFare.toLong() + creatorCommission.coerceAtLeast(0).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }
}
