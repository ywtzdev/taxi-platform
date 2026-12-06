package com.chris.mingalarpar.ui.screens.customer

import com.taxi.core.models.RideOrder
import com.taxi.core.core.domain.OrderStatus
import com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchCenter
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchCenterSource
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class OrderTransferPresentationTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test fun transferredIsNotFrozenCancelledOrAcceptable() {
        val status = OrderStatus.fromWire("transferred")
        assertEquals(OrderStatus.TRANSFERRED, status)
        assertFalse(status.isTerminal); assertFalse(status.canBeAccepted)
        assertTrue(status.isActiveForCreatorPanel)
    }
    @Test fun identitiesRemainTenantQualified() {
        assertEquals("0084 (CallMe)", OrderTransferPresentation.identity("callme:0084"))
        assertEquals("0084 (Mingalarpar)", OrderTransferPresentation.identity("mingalarpar:0084"))
        assertEquals("0084", OrderTransferPresentation.identity("0084"))
    }
    @Test fun manualWalletAcceptedAndTransferredOrdersCannotBeOfferedAgain() {
        val base = RideOrder(id = "qa", status = "pending")
        assertTrue(OrderTransferPresentation.canOffer(base))
        for (order in listOf(base.copy(customerPortalOrder = true), base.copy(isManualTrip = true), base.copy(isScheduled = true),
            base.copy(paymentMethod = "WALLET"), base.copy(acceptedById = "1001"), base.copy(transferId = "existing")))
            assertFalse(OrderTransferPresentation.canOffer(order))
    }

    @Test fun buildTransferPayloadKeepsGlobalMinimalAndPopulatesDistanceMetadata() {
        val globalOrder = RideOrder(id = "ord-g1", status = "pending", dispatchType = "GLOBAL")
        val globalPayload = OrderTransferPresentation.buildTransferPayload(
            order = globalOrder,
            operationKey = "op-1",
            transferAsDistance = false,
            selectedCenter = null
        )
        assertEquals(mapOf("orderId" to "ord-g1", "operationKey" to "op-1"), globalPayload)

        val pickedCenter = SmartDispatchCenter(
            latitude = 16.8409,
            longitude = 96.1735,
            name = "Sule Pagoda",
            source = SmartDispatchCenterSource.SAVED_LOCATION,
            reference = "loc-sule"
        )
        val upgradedPayload = OrderTransferPresentation.buildTransferPayload(
            order = globalOrder,
            operationKey = "op-2",
            transferAsDistance = true,
            selectedCenter = pickedCenter
        )
        assertEquals("ord-g1", upgradedPayload["orderId"])
        assertEquals("op-2", upgradedPayload["operationKey"])
        assertEquals("DISTANCE", upgradedPayload["dispatchType"])
        assertEquals(16.8409, upgradedPayload["dispatchCenterLat"])
        assertEquals(96.1735, upgradedPayload["dispatchCenterLng"])
        assertEquals("Sule Pagoda", upgradedPayload["dispatchCenterName"])
        assertEquals("SAVED_LOCATION", upgradedPayload["dispatchCenterSource"])
        assertEquals("loc-sule", upgradedPayload["dispatchCenterRef"])

        val existingDistanceOrder = RideOrder(
            id = "ord-d1",
            status = "pending",
            dispatchType = "DISTANCE",
            dispatchCenterLat = 16.81,
            dispatchCenterLng = 96.15,
            dispatchCenterName = "Tamwe",
            dispatchCenterSource = "MAP_PIN",
            dispatchCenterRef = ""
        )
        val distancePayload = OrderTransferPresentation.buildTransferPayload(
            order = existingDistanceOrder,
            operationKey = "op-3",
            transferAsDistance = false,
            selectedCenter = null
        )
        assertEquals("DISTANCE", distancePayload["dispatchType"])
        assertEquals(16.81, distancePayload["dispatchCenterLat"])
        assertEquals(96.15, distancePayload["dispatchCenterLng"])
        assertEquals("Tamwe", distancePayload["dispatchCenterName"])
        assertEquals("MAP_PIN", distancePayload["dispatchCenterSource"])
        assertFalse(distancePayload.containsKey("dispatchCenterRef"))

        val fallbackPickupOrder = RideOrder(
            id = "ord-d2",
            status = "pending",
            dispatchType = "DISTANCE",
            pickupLat = 16.85,
            pickupLng = 96.18,
            pickupAddress = "Hledan Center"
        )
        val fallbackPayload = OrderTransferPresentation.buildTransferPayload(
            order = fallbackPickupOrder,
            operationKey = "op-4",
            transferAsDistance = true,
            selectedCenter = null
        )
        assertEquals("DISTANCE", fallbackPayload["dispatchType"])
        assertEquals(16.85, fallbackPayload["dispatchCenterLat"])
        assertEquals(96.18, fallbackPayload["dispatchCenterLng"])
        assertEquals("Hledan Center", fallbackPayload["dispatchCenterName"])
    }
}
