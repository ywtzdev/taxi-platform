package com.chris.mingalarpar.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripStatusTest {
    @Test
    fun lifecycleAliasesAreNormalizedAtTheBoundary() {
        assertEquals(TripStatus.ACTIVE, TripStatus.fromWire("in_progress"))
        assertEquals(TripStatus.WAITING, TripStatus.fromWire("wait"))
        assertEquals(TripStatus.COMPLETED, TripStatus.fromWire("finished"))
        assertTrue(TripStatus.COMPLETED.isTerminal)
        assertFalse(TripStatus.ACTIVE.isTerminal)
    }
}
