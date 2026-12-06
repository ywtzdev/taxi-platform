package com.christayza.pickuptaxi.ui.components.orders

import com.taxi.core.models.RideOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class OrderRepeatIgnorePolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }


    @Test
    fun decliningInitialRevisionDoesNotIgnoreRepeatedRevision() {
        val initial = RideOrder(
            id = "ord-repeat-1",
            status = "pending",
            alertRevision = 1,
            alertExpiresAt = 10_000L
        )
        val repeated = initial.copy(
            alertRevision = 2,
            alertExpiresAt = 200_000L
        )
        val ignored = mutableListOf<String>()

        ignored.add(OrderAlertPolicy.ignoreKey(initial))
        assertEquals("ord-repeat-1:1", OrderAlertPolicy.ignoreKey(initial))
        assertTrue(OrderAlertPolicy.isIgnored(ignored, initial))
        assertFalse(
            "Creator Repeat (alertRevision=2) must reappear even after driver ignored alertRevision=1",
            OrderAlertPolicy.isIgnored(ignored, repeated)
        )

        // Declining revision 2 ignores revision 2, while revision 3 reappears again
        ignored.add(OrderAlertPolicy.ignoreKey(repeated))
        assertTrue(OrderAlertPolicy.isIgnored(ignored, repeated))
        val repeatedAgain = repeated.copy(alertRevision = 3, alertExpiresAt = 400_000L)
        assertFalse(OrderAlertPolicy.isIgnored(ignored, repeatedAgain))
    }
}
