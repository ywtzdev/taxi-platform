package com.chris.mingalarpar.core.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class OrderTransitionPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun normalOrderLifecycleIsAllowed() {
        assertTrue(OrderTransitionPolicy.canTransition(OrderStatus.PENDING, OrderStatus.ACCEPTED))
        assertTrue(OrderTransitionPolicy.canTransition(OrderStatus.ACCEPTED, OrderStatus.IN_PROGRESS))
        assertTrue(OrderTransitionPolicy.canTransition(OrderStatus.IN_PROGRESS, OrderStatus.COMPLETED))
    }

    @Test
    fun terminalOrderCannotRegress() {
        assertFalse(OrderTransitionPolicy.canTransition(OrderStatus.COMPLETED, OrderStatus.PENDING))
        assertFalse(OrderTransitionPolicy.canTransition(OrderStatus.CANCELLED, OrderStatus.ACCEPTED))
        assertFalse(OrderTransitionPolicy.canTransition(OrderStatus.FROZEN, OrderStatus.IN_PROGRESS))
    }

    @Test
    fun sameStatusIsIdempotentForSafeRetry() {
        assertTrue(OrderTransitionPolicy.canTransition(OrderStatus.ACCEPTED, OrderStatus.ACCEPTED))
        assertTrue(OrderTransitionPolicy.canTransition(OrderStatus.COMPLETED, OrderStatus.COMPLETED))
    }
}
