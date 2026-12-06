package com.christayza.pickuptaxi.ui.screens.customer

import com.taxi.core.models.RideOrder
import com.taxi.core.core.domain.OrderStatus
import com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchCenter
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchCenterSource
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class OrderTransferPresentationTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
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

    @Test fun buildTransferPayloadForGlobalOrderOmitsDistanceFields() {
        val globalOrder = RideOrder(id = "ord-global", status = "pending", dispatchType = "GLOBAL")
        val payload = OrderTransferPresentation.buildTransferPayload(
            order = globalOrder,
            operationKey = "transfer:op-1",
            transferAsDistance = false,
            selectedCenter = null
        )
        assertEquals(
            mapOf("orderId" to "ord-global", "operationKey" to "transfer:op-1"),
            payload
        )
        assertTrue(OrderTransferPresentation.canConfirmTransfer(globalOrder, transferAsDistance = false, selectedCenter = null))
    }

    @Test fun buildTransferPayloadForExistingDistanceOrderPreservesCenterCoords() {
        val distanceOrder = RideOrder(
            id = "ord-dist-1",
            status = "pending",
            dispatchType = "DISTANCE",
            dispatchCenterLat = 16.8409,
            dispatchCenterLng = 96.1735,
            dispatchCenterName = "Sule Pagoda",
            dispatchCenterSource = "SAVED_LOCATION",
            dispatchCenterRef = "saved-01"
        )
        val payload = OrderTransferPresentation.buildTransferPayload(
            order = distanceOrder,
            operationKey = "transfer:op-2",
            transferAsDistance = false,
            selectedCenter = null
        )
        assertEquals("ord-dist-1", payload["orderId"])
        assertEquals("transfer:op-2", payload["operationKey"])
        assertEquals("DISTANCE", payload["dispatchType"])
        assertEquals(16.8409, payload["dispatchCenterLat"])
        assertEquals(96.1735, payload["dispatchCenterLng"])
        assertEquals("Sule Pagoda", payload["dispatchCenterName"])
        assertEquals("SAVED_LOCATION", payload["dispatchCenterSource"])
        assertEquals("saved-01", payload["dispatchCenterRef"])
        assertTrue(OrderTransferPresentation.canConfirmTransfer(distanceOrder, transferAsDistance = true, selectedCenter = null))
    }

    @Test fun buildTransferPayloadForExistingDistanceOrderFallsBackToPickupCoords() {
        val distanceFallback = RideOrder(
            id = "ord-dist-2",
            status = "pending",
            dispatchType = "distance",
            dispatchCenterLat = 0.0,
            dispatchCenterLng = 0.0,
            pickupLat = 16.8251,
            pickupLng = 96.1312,
            pickupAddress = "Hledan Junction"
        )
        val payload = OrderTransferPresentation.buildTransferPayload(
            order = distanceFallback,
            operationKey = "transfer:op-3",
            transferAsDistance = true,
            selectedCenter = null
        )
        assertEquals("DISTANCE", payload["dispatchType"])
        assertEquals(16.8251, payload["dispatchCenterLat"])
        assertEquals(96.1312, payload["dispatchCenterLng"])
        assertEquals("Hledan Junction", payload["dispatchCenterName"])
        assertTrue(OrderTransferPresentation.canConfirmTransfer(distanceFallback, transferAsDistance = true, selectedCenter = null))
    }

    @Test fun buildTransferPayloadForGlobalUpgradedToDistanceUsesPickedCenter() {
        val globalOrder = RideOrder(id = "ord-global-up", status = "pending", dispatchType = "GLOBAL")
        val picked = SmartDispatchCenter(
            latitude = 16.7794,
            longitude = 96.1544,
            name = "Junction City",
            source = SmartDispatchCenterSource.GOOGLE_MAPS_LINK,
            reference = "https://maps.app.goo.gl/example"
        )
        assertFalse(OrderTransferPresentation.canConfirmTransfer(globalOrder, transferAsDistance = true, selectedCenter = null))
        assertTrue(OrderTransferPresentation.canConfirmTransfer(globalOrder, transferAsDistance = true, selectedCenter = picked))

        val payload = OrderTransferPresentation.buildTransferPayload(
            order = globalOrder,
            operationKey = "transfer:op-4",
            transferAsDistance = true,
            selectedCenter = picked
        )
        assertEquals("ord-global-up", payload["orderId"])
        assertEquals("transfer:op-4", payload["operationKey"])
        assertEquals("DISTANCE", payload["dispatchType"])
        assertEquals(16.7794, payload["dispatchCenterLat"])
        assertEquals(96.1544, payload["dispatchCenterLng"])
        assertEquals("Junction City", payload["dispatchCenterName"])
        assertEquals("GOOGLE_MAPS_LINK", payload["dispatchCenterSource"])
        assertEquals("https://maps.app.goo.gl/example", payload["dispatchCenterRef"])
    }

    @Test fun distanceOrderMissingCoordsRequiresPickedCenter() {
        val missingCoordDistance = RideOrder(
            id = "ord-dist-empty",
            status = "pending",
            dispatchType = "DISTANCE",
            dispatchCenterLat = 0.0,
            dispatchCenterLng = 0.0,
            pickupLat = 0.0,
            pickupLng = 0.0
        )
        assertNull(OrderTransferPresentation.existingDistanceCoords(missingCoordDistance))
        assertFalse(OrderTransferPresentation.canConfirmTransfer(missingCoordDistance, transferAsDistance = true, selectedCenter = null))
        assertFalse(OrderTransferPresentation.canConfirmTransfer(missingCoordDistance, transferAsDistance = false, selectedCenter = null))

        val pin = SmartDispatchCenter(
            latitude = 16.8053,
            longitude = 96.1561,
            name = "Pinned Location",
            source = SmartDispatchCenterSource.MAP_PIN,
            reference = ""
        )
        assertTrue(OrderTransferPresentation.canConfirmTransfer(missingCoordDistance, transferAsDistance = true, selectedCenter = pin))
        val payload = OrderTransferPresentation.buildTransferPayload(
            order = missingCoordDistance,
            operationKey = "transfer:op-5",
            transferAsDistance = true,
            selectedCenter = pin
        )
        assertEquals("DISTANCE", payload["dispatchType"])
        assertEquals(16.8053, payload["dispatchCenterLat"])
        assertEquals(96.1561, payload["dispatchCenterLng"])
        assertEquals("MAP_PIN", payload["dispatchCenterSource"])
    }
}
