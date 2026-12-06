package com.christayza.pickuptaxi.utils
import org.junit.Assert.*
import org.junit.Test

class TaxiMotionGeometryTest {
    private val a=TaxiMotionGeometry.Point(16.8,96.1)
    private val corner=TaxiMotionGeometry.Point(16.801,96.1)
    private val b=TaxiMotionGeometry.Point(16.801,96.101)
    @Test fun keepsRightAngleInsteadOfCuttingAcrossCorner() {
        val path=TaxiMotionGeometry.roadPath(a,b,listOf(a,corner,b))!!
        assertTrue(path.contains(corner))
        val halfway=TaxiMotionGeometry.at(path,0.5)
        assertTrue(halfway.lng<96.10005)
    }
    @Test fun remoteAndReverseRoutesAreRejected() {
        assertNull(TaxiMotionGeometry.roadPath(b,a,listOf(a,corner,b)))
        assertNull(TaxiMotionGeometry.roadPath(a,b,listOf(a.copy(lat=17.0),b.copy(lat=17.1))))
    }
    @Test fun endsExactlyAtVerifiedPointWithoutExtrapolation() {
        assertEquals(b,TaxiMotionGeometry.at(listOf(a,b),1.0))
        assertEquals(b,TaxiMotionGeometry.at(listOf(a,b),2.0))
        assertEquals(a,TaxiMotionGeometry.at(listOf(a,b),0.0))
    }
    @Test fun headingUsesShortestRotationAcrossNorth() {
        assertEquals(2f,TaxiMotionGeometry.angle(359f,1f),0.001f)
        assertEquals(-2f,TaxiMotionGeometry.angle(1f,359f),0.001f)
    }
    @Test fun zeroLengthAndInvalidGpsAreHandled() {
        assertEquals(a,TaxiMotionGeometry.at(listOf(a,a),0.5))
        assertNull(TaxiMotionGeometry.roadPath(a.copy(lat=Double.NaN),b,listOf(a,b)))
    }
    @Test fun staffTrackingGlideCapMatchesPublishIntervalWithoutStopAndGo() {
        assertEquals(800L, TaxiMotionGeometry.durationMs(100L))
        assertEquals(6_000L, TaxiMotionGeometry.durationMs(15_000L))
        assertEquals(15_000L, TaxiMotionGeometry.durationMs(15_000L, TaxiMotionGeometry.STAFF_TRACKING_MAX_GLIDE_MS))
        assertEquals(15_000L, TaxiMotionGeometry.durationMs(25_000L, TaxiMotionGeometry.STAFF_TRACKING_MAX_GLIDE_MS))
        assertTrue(TaxiMotionGeometry.mustSnap(1001.0, 1_000L))
        assertTrue(TaxiMotionGeometry.mustSnap(20.0, 180_001L))
        assertFalse(TaxiMotionGeometry.mustSnap(20.0, 15_000L))
    }
}
