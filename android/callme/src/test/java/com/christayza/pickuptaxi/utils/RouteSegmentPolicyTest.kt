package com.christayza.pickuptaxi.utils
import org.junit.Test
import org.junit.Assert.*
class RouteSegmentPolicyTest {
    @Test fun realGapNeverReconnectsThePreviousSegment() {
        var route = RouteSegmentPolicy.append(emptyList<List<Int>>(),1,false,10)
        route = RouteSegmentPolicy.append(route,2,false,10)
        route = RouteSegmentPolicy.append(route,9,true,10)
        route = RouteSegmentPolicy.append(route,10,false,10)
        assertEquals(listOf(listOf(1,2),listOf(9,10)),route)
    }
    @Test fun longBackgroundTripHasBoundedTotalMemoryAcrossManyGaps() {
        var route = emptyList<List<Int>>()
        repeat(10000) { n -> route = RouteSegmentPolicy.append(route,n,n%7==0,200) }
        assertEquals(200,route.sumOf{it.size})
        assertEquals(9999,route.last().last())
        for(segment in route)for(pair in segment.zipWithNext())assertEquals(1,pair.second-pair.first)
    }
    @Test fun missingGpsDoesNotInventACrossGapRoad() {
        assertFalse(RouteSegmentPolicy.hasFixGap(1_000_000_000L,16_000_000_000L,1,2))
        assertTrue(RouteSegmentPolicy.hasFixGap(1_000_000_000L,17_000_000_000L,1,2))
        assertTrue(RouteSegmentPolicy.hasFixGap(0,1_000_000_000L,1,2))
        assertTrue(RouteSegmentPolicy.hasFixGap(0,0,1000,17000))
    }
    @Test fun invalidCapacityIsRejected() {
        try { RouteSegmentPolicy.append(emptyList<List<Int>>(),1,false,0);fail("capacity") } catch(expected: IllegalArgumentException) { }
    }
}
