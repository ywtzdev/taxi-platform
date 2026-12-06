package com.chris.mingalarpar.navigation

import com.taxi.core.models.AppSettings
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.repository.OrderDocumentMapper
import com.chris.mingalarpar.utils.CommissionRules
import com.taxi.core.utils.CustomerContactPolicy
import com.taxi.core.utils.CustomerTrackingPresentation
import com.chris.mingalarpar.utils.LiveFareDisplayPolicy
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class MingalarCustomerPortIntegrationV1302Test {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test fun historicalAndCancelledOrdersCannotManufactureDepartureAudio() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("completed", true, false, emptySet()))
        assertNull(CustomerLifecycleEventPolicy.nextSound("cancelled", true, true, emptySet()))
        assertNull(CustomerLifecycleEventPolicy.nextSound("frozen", true, true, emptySet()))
        assertNull(CustomerLifecycleEventPolicy.nextSound("accepted", true, true, setOf("departed")))
        assertEquals("departed", CustomerLifecycleEventPolicy.nextSound("accepted", true, true, emptySet()))
        assertEquals("completed", CustomerLifecycleEventPolicy.nextSound("completed", true, true, setOf("departed")))
    }

    @Test fun assignedContactIsExactAndCannotContainDialCommands() {
        assertEquals("+959123456789", CustomerContactPolicy.dialPhone("+95 (9) 123-456-789"))
        assertNull(CustomerContactPolicy.dialPhone("09123456789;123"))
        assertNull(CustomerContactPolicy.dialPhone("tel:09123456789"))
        assertNull(CustomerContactPolicy.dialPhone("09123456789#"))
    }

    @Test fun customerMapLinkFallbackDoesNotOverrideGenuineCoordinatesOrAcceptHostSpoofing() {
        fun wire(link: String, lat: Double = 0.0, lng: Double = 0.0) = mapOf<String, Any>(
            "customerPortalOrder" to true, "mapLink" to link, "pickupLat" to lat, "pickupLng" to lng)
        val fallback = OrderDocumentMapper.fromWire(wire("https://maps.google.com/?q=16.8,96.2"), "exact-server-id")
        assertEquals(16.8, fallback.pickupLat, 0.0)
        assertEquals(96.2, fallback.pickupLng, 0.0)
        assertEquals("exact-server-id", fallback.id)
        assertEquals(17.0, OrderDocumentMapper.fromWire(wire("https://maps.google.com/?q=16.8,96.2", 17.0, 97.0), "o").pickupLat, 0.0)
        assertEquals(0.0, OrderDocumentMapper.fromWire(wire("https://maps.google.com.attacker.test/?q=16.8,96.2"), "o").pickupLat, 0.0)
        assertEquals(0.0, OrderDocumentMapper.fromWire(wire("https://user@maps.google.com/?q=16.8,96.2"), "o").pickupLat, 0.0)
        assertEquals(0.0, OrderDocumentMapper.fromWire(wire("https://maps.google.com/?q=91,96.2"), "o").pickupLat, 0.0)
    }

    @Test fun liveFarePresentationPreservesSubtotalBeforeOneKilometerAndPreventsOverflow() {
        assertEquals(1000, LiveFareDisplayPolicy.displayTotal(1000, 0.999, true, 500))
        assertEquals(1500, LiveFareDisplayPolicy.displayTotal(1000, 1.0, true, 500))
        assertEquals(1000, LiveFareDisplayPolicy.displayTotal(1000, 10.0, false, 500))
        assertEquals(Int.MAX_VALUE, LiveFareDisplayPolicy.displayTotal(Int.MAX_VALUE, 1.0, true, 500))
        assertFalse(CustomerTrackingPresentation.canCancel(true, true, false))
        assertFalse(CustomerTrackingPresentation.canCancel(true, false, true))
        assertTrue(CustomerTrackingPresentation.canCancel(true, false, false))
    }
    @Test fun customerCommissionDoesNotDependOnOperatorIdentityOrStaffOrderClassification() {
        val customer = RideOrder(id = "customer-order", customerPortalOrder = true, isAdminOrder = false,
            adminOrderCommission = 700, serviceFee = 0, customServiceFee = 0)
        assertEquals(700, LiveFareDisplayPolicy.creatorCommission("APP", customer, AppSettings(), "0001"))
        assertEquals(700, LiveFareDisplayPolicy.creatorCommission("APP", customer, AppSettings(), "0999"))
        assertEquals("Customer Admin Commission", CommissionRules.receiptCommissionLabel(false, 0, true))
        assertEquals("Driver Commission", CommissionRules.receiptCommissionLabel(false, 0))
        val staff = customer.copy(customerPortalOrder = false, isAdminOrder = true)
        assertEquals(700, LiveFareDisplayPolicy.creatorCommission("APP", staff, AppSettings(), "0001"))
    }

}
