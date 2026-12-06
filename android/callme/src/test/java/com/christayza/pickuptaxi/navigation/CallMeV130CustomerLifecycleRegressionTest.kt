package com.christayza.pickuptaxi.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallMeV130CustomerLifecycleRegressionTest {
    @Test fun historicalCompletedRideWithoutActiveWitnessNeverReplays() {
        for (distance in listOf(false, true)) {
            assertNull(CustomerLifecycleEventPolicy.nextSound("completed", distance, false, emptySet()))
            assertNull(CustomerLifecycleEventPolicy.nextSound("active", distance, false, emptySet()))
        }
    }

    @Test fun departureRequiresCustomerHundredMetreFlag() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("active", false, true, emptySet()))
        assertEquals("departed", CustomerLifecycleEventPolicy.nextSound("active", true, true, emptySet()))
    }

    @Test fun cancellationCannotEmitDepartureEvenAfterDistanceThreshold() {
        for (status in listOf("cancelled", "canceled", "frozen", "deleted", "expired", "rejected")) {
            assertNull("cancelled ride: $status", CustomerLifecycleEventPolicy.nextSound(status, true, true, emptySet()))
        }
    }

    @Test fun completionIsIndependentOfDepartureDistanceAndDoesNotPlayDepartureFirst() {
        for (distance in listOf(false, true)) {
            assertEquals("completed", CustomerLifecycleEventPolicy.nextSound("completed", distance, true, emptySet()))
            assertEquals("completed", CustomerLifecycleEventPolicy.nextSound("completed", distance, true, setOf("departed")))
        }
    }

    @Test fun eachLifecycleEventIsDeduplicatedIndependently() {
        assertNull(CustomerLifecycleEventPolicy.nextSound("active", true, true, setOf("departed")))
        assertNull(CustomerLifecycleEventPolicy.nextSound("completed", true, true, setOf("completed")))
        assertNull(CustomerLifecycleEventPolicy.nextSound("completed", false, true, setOf("departed", "completed")))
    }
}
