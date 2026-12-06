package com.christayza.pickuptaxi.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class OrderDocumentMapperTest {
    @Test
    fun mapsArchivedOrderInformationWithoutChangingWireNames() {
        val order = OrderDocumentMapper.fromWire(
            data = mapOf(
                "visibleOrderId" to "AppOD-1001",
                "customerPhone" to "09111111111",
                "createdBy" to "09222222222",
                "acceptedBy" to "09333333333",
                "pickupAddress" to "Start",
                "dropoffAddress" to "End",
                "audioBase64" to "audio",
                "status" to "completed",
                "cost" to 12500
            ),
            documentId = "order-1"
        )
        assertEquals("AppOD-1001", order.visibleOrderId)
        assertEquals("09111111111", order.customerPhone)
        assertEquals("09222222222", order.createdBy)
        assertEquals("09333333333", order.acceptedBy)
        assertEquals("Start", order.pickupAddress)
        assertEquals("End", order.dropoffAddress)
        assertEquals("audio", order.audioBase64)
        assertEquals("completed", order.status)
        assertEquals(12500, order.cost)
    }

    @Test
    fun customerPickupFallsBackToPersistedGoogleCoordinateLink() {
        val order = OrderDocumentMapper.fromWire(mapOf(
            "customerPortalOrder" to true,
            "mapLink" to "https://maps.google.com/?q=16.8663136,96.1430258"
        ), "customer-order")
        assertEquals(16.8663136, order.pickupLat, 0.0000001)
        assertEquals(96.1430258, order.pickupLng, 0.0000001)
    }

    @Test
    fun validWirePickupTakesPriorityOverMapLink() {
        val order = OrderDocumentMapper.fromWire(mapOf(
            "customerPortalOrder" to true, "pickupLat" to 16.8, "pickupLng" to 96.1,
            "mapLink" to "https://maps.google.com/?q=16.8663136,96.1430258"
        ), "customer-order")
        assertEquals(16.8, order.pickupLat, 0.0)
        assertEquals(96.1, order.pickupLng, 0.0)
    }

    @Test
    fun invalidAndUntrustedLinksDoNotCreatePickupCoordinates() {
        for (link in listOf("https://maps.google.com/?q=91,96", "https://maps.google.com/?q=0,0",
            "https://example.com/?q=16.8,96.1", "https://maps.google.com/?q=NaN,96",
            "https://maps.google.com/?q=16.8,96.1,extra")) {
            val order = OrderDocumentMapper.fromWire(mapOf("customerPortalOrder" to true, "mapLink" to link), "order")
            assertEquals(0.0, order.pickupLat, 0.0)
            assertEquals(0.0, order.pickupLng, 0.0)
        }
    }

    @Test
    fun encodedCoordinatesWorkAndDriverOrdersKeepExistingMapping() {
        val data = mapOf("mapLink" to "https://www.google.com/maps?q=16.8%2C96.1")
        val customer = OrderDocumentMapper.fromWire(data + ("customerPortalOrder" to true), "customer")
        assertEquals(16.8, customer.pickupLat, 0.0)
        assertEquals(96.1, customer.pickupLng, 0.0)
        val driver = OrderDocumentMapper.fromWire(data, "driver")
        assertEquals(0.0, driver.pickupLat, 0.0)
        assertEquals(0.0, driver.pickupLng, 0.0)
    }
}
