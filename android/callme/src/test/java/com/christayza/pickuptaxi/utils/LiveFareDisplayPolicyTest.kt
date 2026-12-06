package com.christayza.pickuptaxi.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveFareDisplayPolicyTest {
    @Test
    fun commissionAppearsExactlyAtOneKm() {
        assertEquals(7_000, LiveFareDisplayPolicy.displayTotal(7_000, 0.999, true, 300))
        assertEquals(7_300, LiveFareDisplayPolicy.displayTotal(7_000, 1.000, true, 300))
        assertEquals(7_300, LiveFareDisplayPolicy.displayTotal(7_000, 1.001, true, 300))
    }

    @Test
    fun stoppedTripNeverAddsLiveCommission() {
        assertEquals(7_000, LiveFareDisplayPolicy.displayTotal(7_000, 2.0, false, 300))
    }

    @Test
    fun negativeCommissionIsNeverAdded() {
        assertEquals(7_000, LiveFareDisplayPolicy.displayTotal(7_000, 1.0, true, -300))
    }
}
