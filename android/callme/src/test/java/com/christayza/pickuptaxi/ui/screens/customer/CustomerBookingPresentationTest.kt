package com.christayza.pickuptaxi.ui.screens.customer

import com.taxi.core.models.RideOrder
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class CustomerBookingPresentationTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    private fun own(id: String = "order-1", status: String = "pending") = RideOrder(id = id, creatorId = "CID1", customerPortalOrder = true, status = status)
    @Test fun acknowledgedBookingAppearsBeforeSharedFeedArrives() {
        val ack = CustomerBookingPresentation.acknowledge(own(), "order-1", "order-1", "pending", "CID1")
        val visible = CustomerBookingPresentation.merge(emptyList(), ack, "CID1")
        assertEquals(1, visible.size)
        assertTrue(CustomerBookingPresentation.active(visible.single(), "CID1"))
    }
    @Test fun wrongAcknowledgedIdAndForeignCustomerAreRejected() {
        try { CustomerBookingPresentation.acknowledge(own(), "order-1", "different", "pending", "CID1"); fail() } catch (_: IllegalArgumentException) { }
        try { CustomerBookingPresentation.acknowledge(own(), "order-1", "order-1", "pending", "CID2"); fail() } catch (_: IllegalArgumentException) { }
        assertTrue(CustomerBookingPresentation.merge(listOf(own()), null, "CID2").isEmpty())
    }
    @Test fun authoritativeAcceptedRowReplacesAckWithoutDuplicate() {
        val rows = CustomerBookingPresentation.merge(listOf(own(status = "connected").copy(acceptedBy = "driver-phone")), own(), "CID1")
        assertEquals(1, rows.size); assertEquals("driver-phone", rows.single().acceptedBy)
    }
    @Test fun completedOrCancelledServerRowCannotBeResurrectedByPendingAck() {
        for (status in listOf("completed", "cancelled", "expired", "frozen")) {
            val row = CustomerBookingPresentation.merge(listOf(own(status = status)), own(), "CID1").single()
            assertFalse(CustomerBookingPresentation.active(row, "CID1"))
        }
    }
    @Test fun blankIdentityAndUnacknowledgedRowsNeverBecomeActive() {
        assertFalse(CustomerBookingPresentation.active(own(), ""))
        assertFalse(CustomerBookingPresentation.active(own().copy(customerPortalOrder = false), "CID1"))
    }
}
