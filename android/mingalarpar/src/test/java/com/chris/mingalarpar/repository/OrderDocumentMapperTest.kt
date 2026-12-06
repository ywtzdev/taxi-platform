package com.chris.mingalarpar.repository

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
}
