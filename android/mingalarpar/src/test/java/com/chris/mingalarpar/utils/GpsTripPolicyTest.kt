package com.chris.mingalarpar.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsTripPolicyTest {
    @Test fun acceptsDelayedBatchFixUpToTwoMinutes() {
        assertTrue(GpsTripPolicy.usableDeliveredFix(16.8, 96.1, true, 12f, 10_000L, 125_000L))
        assertFalse(GpsTripPolicy.usableDeliveredFix(16.8, 96.1, true, 12f, 10_000L, 131_000L))
    }

    @Test fun normalSegmentUsesMeasuredDistance() {
        val d = GpsTripPolicy.classifySegment(40.0, 2.0, 5f, 5f)
        assertEquals(GpsTripPolicy.Kind.NORMAL, d.kind)
        assertEquals(40.0, d.distanceMeters, 0.0001)
        assertFalse(d.breakRouteBeforeCurrent)
        assertTrue(d.advanceAnchor)
    }

    @Test fun gapUsesConservativeLowerBoundAndBreaksPolyline() {
        val d = GpsTripPolicy.classifySegment(300.0, 30.0, 10f, 15f)
        assertEquals(GpsTripPolicy.Kind.GAP_DISPLACEMENT, d.kind)
        assertEquals(300.0, d.distanceMeters, 0.0001)
        assertTrue(d.breakRouteBeforeCurrent)
        assertTrue(d.advanceAnchor)
    }

    @Test fun outOfOrderAndImpossibleJumpNeverAdvanceAnchor() {
        assertFalse(GpsTripPolicy.classifySegment(20.0, -1.0, 5f, 5f).advanceAnchor)
        val jump = GpsTripPolicy.classifySegment(400.0, 2.0, 5f, 5f)
        assertEquals(GpsTripPolicy.Kind.IMPOSSIBLE_JUMP, jump.kind)
        assertFalse(jump.advanceAnchor)
    }
}
