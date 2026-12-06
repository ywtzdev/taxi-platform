package com.chris.mingalarpar.ui.components.orders

import com.taxi.core.models.RideOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.taxi.core.ui.components.orders.OrderCommissionDisplay
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class OrderCommissionDisplayTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test fun normalDriverOrderShowsExactDriverCommission() {
        assertEquals("Driver Commission: 500 Ks", OrderCommissionDisplay.text(RideOrder(serviceFee = 500)))
        assertEquals("Driver Commission: 1,000 Ks", OrderCommissionDisplay.text(RideOrder(serviceFee = 1000)))
        assertEquals("Driver Commission: 1,500 Ks", OrderCommissionDisplay.text(RideOrder(serviceFee = 1500)))
    }
    @Test fun adminAndAppCommissionsAreHidden() {
        assertNull(OrderCommissionDisplay.text(RideOrder(isAdminOrder = true, adminOrderCommission = 2000, serviceFee = 1000)))
        assertNull(OrderCommissionDisplay.text(RideOrder(customerPortalOrder = true, adminOrderCommission = 1000)))
        assertNull(OrderCommissionDisplay.text(RideOrder(appCommission = 500)))
    }
    @Test fun customCommissionWins() =
        assertEquals("Custom Commission: 3,000 Ks", OrderCommissionDisplay.text(RideOrder(serviceFee = 1000, customServiceFee = 3000)))
    @Test fun transferredOrderShowsDriverAndCustomOnly() {
        val t = RideOrder(transferDirection = "in", customServiceFee = 1000, transferCommissionKind = "DRIVER", transferCommissionKs = 1000)
        assertEquals("Driver Commission: 1,000 Ks", OrderCommissionDisplay.text(t))
        assertEquals("Custom Commission: 3,000 Ks", OrderCommissionDisplay.text(t.copy(transferCommissionKind = "CUSTOM", transferCommissionKs = 3000)))
        assertNull(OrderCommissionDisplay.text(t.copy(transferCommissionKind = "ADMIN", transferCommissionKs = 2000)))
        assertNull(OrderCommissionDisplay.text(RideOrder(transferDirection = "in")))
    }
    @Test fun noCommissionShowsNothing() = assertNull(OrderCommissionDisplay.text(RideOrder()))
}
