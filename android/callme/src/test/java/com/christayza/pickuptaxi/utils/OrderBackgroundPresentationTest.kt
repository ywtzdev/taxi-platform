package com.christayza.pickuptaxi.utils
import org.junit.Assert.*
import org.junit.Test

class OrderBackgroundPresentationTest {
    @Test fun lockedPhoneUsesBackgroundEvenIfForegroundFlagIsStale() {
        assertFalse(OrderBackgroundPresentation.visibleForAudio(true,false,true))
        assertFalse(OrderBackgroundPresentation.visibleForAudio(true,true,true))
        assertFalse(OrderBackgroundPresentation.visibleForAudio(true,false,false))
    }
    @Test fun unlockedVisibleAppKeepsExistingForegroundAudioOwner() {
        assertTrue(OrderBackgroundPresentation.visibleForAudio(true,true,false))
    }
    @Test fun backgroundAppDoesNotTreatLitScreenAsItsOwnVisibleActivity() {
        assertFalse(OrderBackgroundPresentation.visibleForAudio(false,true,false))
    }
}
