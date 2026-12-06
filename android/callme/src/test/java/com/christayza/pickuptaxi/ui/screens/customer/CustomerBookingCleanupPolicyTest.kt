package com.christayza.pickuptaxi.ui.screens.customer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomerBookingCleanupPolicyTest {
    @Test fun bookingRequiresDestinationNoteOrFinishedVoice() {
        assertFalse(CustomerBookingCleanupPolicy.hasBookingDetails(false, "   ", false))
        assertTrue(CustomerBookingCleanupPolicy.hasBookingDetails(true, "", false))
        assertTrue(CustomerBookingCleanupPolicy.hasBookingDetails(false, "Gate 2", false))
        assertTrue(CustomerBookingCleanupPolicy.hasBookingDetails(false, "", true))
    }

    @Test fun oldPermissionCannotMutateNewSession() {
        assertTrue(CustomerBookingCleanupPolicy.ownsPermission("session-a", "session-a"))
        assertFalse(CustomerBookingCleanupPolicy.ownsPermission("session-a", "session-b"))
        assertFalse(CustomerBookingCleanupPolicy.ownsPermission(null, "session-b"))
        assertFalse(CustomerBookingCleanupPolicy.ownsPermission("", ""))
    }
    @Test fun onlyRealFreshCoordinatesBook() {
        assertTrue(CustomerBookingCleanupPolicy.usableFix(16.8, 96.1, 0))
        assertTrue(CustomerBookingCleanupPolicy.usableFix(0.0, 96.1, 60_000))
        for (age in listOf(-1L, 60_001L, Long.MAX_VALUE)) assertFalse(CustomerBookingCleanupPolicy.usableFix(16.8, 96.1, age))
        for (lat in listOf(Double.NaN, Double.POSITIVE_INFINITY, -90.1, 90.1)) assertFalse(CustomerBookingCleanupPolicy.usableFix(lat, 96.1, 0))
        for (lng in listOf(Double.NaN, Double.NEGATIVE_INFINITY, -180.1, 180.1)) assertFalse(CustomerBookingCleanupPolicy.usableFix(16.8, lng, 0))
        assertFalse(CustomerBookingCleanupPolicy.usableFix(0.0, 0.0, 0))
    }
    @Test fun onlySuccessfullyStoppedAudioTurnsGreen() {
        assertTrue(CustomerBookingCleanupPolicy.validAudio(true, 350, 512))
        assertFalse(CustomerBookingCleanupPolicy.validAudio(false, 1000, 2048))
        assertFalse(CustomerBookingCleanupPolicy.validAudio(true, 349, 2048))
        assertFalse(CustomerBookingCleanupPolicy.validAudio(true, 1000, 511))
        assertFalse(CustomerBookingCleanupPolicy.validAudio(true, 0, 0))
    }
}
