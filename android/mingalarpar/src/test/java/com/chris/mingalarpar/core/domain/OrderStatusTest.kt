package com.chris.mingalarpar.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class OrderStatusTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun wireValuesRemainDistinctAndProductionCompatible() {
        assertEquals(OrderStatus.PENDING, OrderStatus.fromWire("pending"))
        assertEquals(OrderStatus.AVAILABLE, OrderStatus.fromWire("available"))
        assertEquals(OrderStatus.ASSIGNED, OrderStatus.fromWire("assigned"))
        assertEquals(OrderStatus.IN_PROGRESS, OrderStatus.fromWire("in_progress"))
        assertEquals("accepted", OrderStatus.ACCEPTED.wireValue)
        assertTrue(OrderStatus.PENDING.canBeAccepted)
        assertFalse(OrderStatus.AVAILABLE.canBeAccepted)
    }

    @Test
    fun terminalAndCreatorPanelRulesRemainLocked() {
        assertTrue(OrderStatus.COMPLETED.isTerminal)
        assertTrue(OrderStatus.CANCELLED.isTerminal)
        assertTrue(OrderStatus.FROZEN.isTerminal)
        assertFalse(OrderStatus.ACCEPTED.isTerminal)
        assertTrue(OrderStatus.ASSIGNED.isActiveForCreatorPanel)
        assertTrue(OrderStatus.DRIVING.isActiveForCreatorPanel)
        assertFalse(OrderStatus.COMPLETED.isActiveForCreatorPanel)
    }
}
