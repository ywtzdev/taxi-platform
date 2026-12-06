package com.christayza.pickuptaxi.ui.components.dialog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.ui.components.dialog.MapLatLngPoint
import com.taxi.core.ui.components.dialog.ReceiptMapCameraTarget
import com.taxi.core.ui.components.dialog.TripReceiptMapPolicy

class TripReceiptMapPolicyTest {

    @Test
    fun zoomInAndZoomOutStepPredictablyAndStayWithinBounds() {
        assertEquals(15.25f, TripReceiptMapPolicy.nextZoomIn(14f), 0.001f)
        assertEquals(12.75f, TripReceiptMapPolicy.nextZoomOut(14f), 0.001f)
        assertEquals(TripReceiptMapPolicy.MAX_ZOOM, TripReceiptMapPolicy.nextZoomIn(19.5f), 0.001f)
        assertEquals(TripReceiptMapPolicy.MIN_ZOOM, TripReceiptMapPolicy.nextZoomOut(3.5f), 0.001f)
    }

    @Test
    fun validRouteProducesBoundsAndZeroKmProducesSinglePoint() {
        val routeTarget = TripReceiptMapPolicy.resolveCameraTarget(
            routePoints = listOf(
                MapLatLngPoint(16.80, 96.15),
                MapLatLngPoint(16.85, 96.18)
            ),
            startLat = 16.80,
            startLng = 96.15,
            endLat = 16.85,
            endLng = 96.18
        )
        assertTrue(routeTarget is ReceiptMapCameraTarget.Bounds)
        val bounds = routeTarget as ReceiptMapCameraTarget.Bounds
        assertEquals(16.80, bounds.minLat, 0.0001)
        assertEquals(16.85, bounds.maxLat, 0.0001)
        assertEquals(96.15, bounds.minLng, 0.0001)
        assertEquals(96.18, bounds.maxLng, 0.0001)

        val singleSpot = TripReceiptMapPolicy.resolveCameraTarget(
            routePoints = emptyList(),
            startLat = 16.8409,
            startLng = 96.1735,
            endLat = 16.8409,
            endLng = 96.1735
        )
        assertTrue(singleSpot is ReceiptMapCameraTarget.SinglePoint)
        assertEquals(TripReceiptMapPolicy.SINGLE_POINT_ZOOM, (singleSpot as ReceiptMapCameraTarget.SinglePoint).zoom, 0.001f)
    }

    @Test
    fun invalidOrZeroCoordinatesFallBackSafelyToYangon() {
        assertFalse(TripReceiptMapPolicy.isValidCoordinate(0.0, 0.0))
        assertFalse(TripReceiptMapPolicy.isValidCoordinate(Double.NaN, 96.17))

        val fallback = TripReceiptMapPolicy.resolveCameraTarget(
            routePoints = emptyList(),
            startLat = 0.0,
            startLng = 0.0,
            endLat = 0.0,
            endLng = 0.0
        )
        assertTrue(fallback is ReceiptMapCameraTarget.SinglePoint)
        val pt = fallback as ReceiptMapCameraTarget.SinglePoint
        assertEquals(TripReceiptMapPolicy.FALLBACK_YANGON_LAT, pt.point.lat, 0.0001)
        assertEquals(TripReceiptMapPolicy.FALLBACK_YANGON_LNG, pt.point.lng, 0.0001)
    }
}
