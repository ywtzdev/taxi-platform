package com.chris.mingalarpar.utils

import org.junit.Assert.*
import org.junit.Test
import com.chris.mingalarpar.utils.TaxiMotionGeometry as G

class TaxiMotionGeometryTest {
    private val a=G.Point(16.8,96.1)
    private val corner=G.Point(16.801,96.1)
    private val b=G.Point(16.801,96.101)
    @Test fun confirmedRouteTurnsAtTheCornerInsteadOfCuttingAcrossIt() {
        val path=G.roadPath(a,b,listOf(a,corner,b))!!
        val first=G.at(path,.25);val last=G.at(path,.75)
        assertEquals(a.lng,first.lng,0.000001);assertEquals(b.lat,last.lat,0.000001)
        assertEquals(a,G.at(path,0.0));assertEquals(b,G.at(path,1.0))
    }
    @Test fun unrelatedOrReverseRoutesAreNotInvented() {
        assertNull(G.roadPath(a,b,listOf(G.Point(17.0,97.0),G.Point(17.1,97.1))))
        assertNull(G.roadPath(b,a,listOf(a,corner,b)))
        assertNull(G.roadPath(a,b,emptyList()))
    }
    @Test fun renderingNeverExtrapolatesPastTheConfirmedFix() {
        assertEquals(a,G.at(listOf(a,b),-1.0));assertEquals(b,G.at(listOf(a,b),2.0))
    }
    @Test fun bearingsTakeTheShortTurnAcrossNorth() {
        assertEquals(2f,G.angle(359f,1f),.001f);assertEquals(-2f,G.angle(1f,359f),.001f)
        assertEquals(359f,G.degrees(-1f),.001f)
    }
    @Test fun reconnectAndLargeJumpsSnapRatherThanFabricatingAJourney() {
        assertTrue(G.mustSnap(1001.0,1000));assertTrue(G.mustSnap(20.0,180001))
        assertFalse(G.mustSnap(20.0,1000));assertEquals(800L,G.durationMs(1));assertEquals(6000L,G.durationMs(30000))
        assertEquals(15000L,G.durationMs(15000,G.STAFF_TRACKING_MAX_GLIDE_MS))
        assertEquals(15000L,G.durationMs(30000,G.STAFF_TRACKING_MAX_GLIDE_MS))
    }
    @Test fun invalidGpsIsRejected() {
        assertFalse(G.valid(G.Point(Double.NaN,96.0)));assertFalse(G.valid(G.Point(91.0,96.0)))
    }
}
