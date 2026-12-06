package com.christayza.pickuptaxi.core.orders

import org.junit.Assert.*
import org.junit.Test

class FakeOrderAcceptWindowTest {
    @Test fun earlyServerAcceptanceWaitsForAudioCountdownAndFullRandomInterval() {
        for (delay in listOf(1_000L, 2_000L, 3_000L)) {
            val window = FakeOrderAcceptWindow(delay)
            assertFalse(window.canPresentAccepted(999_999L, true))
            window.audioFinished(10_000L)
            assertEquals(3_000L, window.remainingCountdownMs(10_000L))
            assertEquals(2_000L, window.remainingCountdownMs(11_000L))
            assertEquals(1_000L, window.remainingCountdownMs(12_000L))
            assertEquals(0L, window.remainingCountdownMs(13_000L))
            assertFalse(window.canPresentAccepted(13_000L, true))
            assertFalse(window.canPresentAccepted(13_000L + delay - 1L, true))
            assertTrue(window.canPresentAccepted(13_000L + delay, true))
        }
    }

    @Test fun missingServerOutcomeNeverInventsAWinner() {
        val window = FakeOrderAcceptWindow(1_000L)
        window.audioFinished(0L)
        assertFalse(window.canPresentAccepted(50_000L, false))
        assertTrue(window.canPresentAccepted(50_000L, true))
    }

    @Test fun replayOrDuplicateCompletionDoesNotRelockOrReroll() {
        val window = FakeOrderAcceptWindow(3_000L)
        window.audioFinished(1_000L)
        window.audioFinished(9_000L)
        assertEquals(4_000L, window.unlockElapsedMs)
        assertEquals(3_000L, window.postUnlockDelayMs)
        assertEquals(0L, window.remainingCountdownMs(9_000L))
        assertTrue(window.canPresentAccepted(9_000L, true))
    }

    // CALLMETAXI_FAKE_ORDER_REALISM_V2: creator-chosen take time up to 30 s.
    @Test fun creatorChosenTakeTimeUpToThirtySecondsIsHonoured() {
        for (delay in listOf(4_000L, 10_000L, 30_000L)) {
            val window = FakeOrderAcceptWindow(delay)
            window.audioFinished(0L)
            assertEquals(delay, window.postUnlockDelayMs)
            assertFalse(window.canPresentAccepted(3_000L + delay - 1L, true))
            assertTrue(window.canPresentAccepted(3_000L + delay, true))
        }
        assertEquals(2_000L, FakeOrderAcceptWindow(31_000L).postUnlockDelayMs)
        assertEquals(2_000L, FakeOrderAcceptWindow(10_500L).postUnlockDelayMs)
    }

    @Test fun oldAndMalformedPayloadsGetBoundedCompatibilityDelay() {
        for (value in listOf(null, -1L, 0L, 999L, 1_500L, 3_001L, Long.MAX_VALUE)) {
            val window = FakeOrderAcceptWindow(value)
            window.audioFinished(100L)
            assertEquals(2_000L, window.postUnlockDelayMs)
            assertFalse(window.canPresentAccepted(5_099L, true))
            assertTrue(window.canPresentAccepted(5_100L, true))
        }
    }
}
