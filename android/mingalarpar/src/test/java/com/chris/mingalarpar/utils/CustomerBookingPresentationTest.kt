package com.chris.mingalarpar.utils

import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.utils.CustomerContactPolicy
import com.taxi.core.utils.CustomerTrackingPresentation
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

/** Customer display policy does not decide dispatch, compensation or fixed fare money. */
class CustomerBookingPresentationTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test fun callerDialerUsesOnlyAssignedNumericPhone() {
        assertEquals("+959123456789", CustomerContactPolicy.dialPhone("+95 (9) 123-456-789"))
        assertEquals("09123456789", CustomerContactPolicy.dialPhone("09123456789"))
        listOf("", "CID-001", "tel:09123456789", "09;12345", "++959123456", "1234", "1234567890123456")
            .forEach { assertNull(CustomerContactPolicy.dialPhone(it)) }
    }

    @Test fun cancellationStopsAtArrivalAndDeparture() {
        assertTrue(CustomerTrackingPresentation.canCancel(false, false, false))
        assertTrue(CustomerTrackingPresentation.canCancel(true, false, false))
        assertFalse(CustomerTrackingPresentation.canCancel(true, true, false))
        assertFalse(CustomerTrackingPresentation.canCancel(true, false, true))
        assertFalse(CustomerTrackingPresentation.canCancel(true, true, true))
    }

    @Test fun driverHeadingRetainsCourseWhileStationary() {
        assertEquals(120f, CustomerTrackingPresentation.nextCourse(120f, 1f, 280f), 0.001f)
        assertEquals(280f, CustomerTrackingPresentation.nextCourse(120f, 4f, 280f), 0.001f)
        assertEquals(0f, CustomerTrackingPresentation.markerRotation(145f), 0.001f)
        assertEquals(359f, CustomerTrackingPresentation.normalizedDegrees(-1f), 0.001f)
    }

    @Test fun roadEtaUsesRemainingRouteAndRejectsInvalidPoints() {
        val start = CustomerTrackingPresentation.Point(16.8, 96.1)
        val middle = CustomerTrackingPresentation.Point(16.805, 96.1)
        val end = CustomerTrackingPresentation.Point(16.81, 96.1)
        val distance = CustomerTrackingPresentation.remainingRouteMeters(middle, listOf(start, end))!!
        assertTrue(distance in 550.0..565.0)
        assertEquals(2, CustomerTrackingPresentation.approximateEtaMinutes(distance))
        assertNull(CustomerTrackingPresentation.remainingRouteMeters(middle, listOf(start)))
        assertNull(CustomerTrackingPresentation.remainingRouteMeters(middle,
            listOf(start, CustomerTrackingPresentation.Point(Double.NaN, 96.1))))
        assertNull(CustomerTrackingPresentation.approximateEtaMinutes(Double.NaN))
        assertNull(CustomerTrackingPresentation.approximateEtaMinutes(-1.0))
    }
}
