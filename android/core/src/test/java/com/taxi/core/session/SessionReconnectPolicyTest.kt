package com.taxi.core.session

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionReconnectPolicyTest {

    @Test
    fun bannerShownOnlyWhenSavedLoginGateClosedNoHardRejectAndTransientFailureOnNonAuthRoute() {
        assertTrue(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = true,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
        assertTrue(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = true,
                currentRoute = "CUSTOMER_HOME"
            )
        )
        // Healthy initial online launch (no failure yet): hidden.
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = false,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
        // Gate active: hidden.
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = true,
                hasSignInRequired = false,
                transientRestoreFailure = true,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
        // Hard reject pending: hidden.
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = true,
                transientRestoreFailure = true,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
        // Auth route: hidden.
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = true,
                currentRoute = "LOGIN"
            )
        )
    }

    @Test
    fun reconnectLoopWakesImmediatelyWhenNetworkAvailableIncrements() = runBlocking {
        val networkVersion = MutableStateFlow(0L)
        var gateActive = false
        var attempts = 0

        val job = async {
            SessionReconnectPolicy.runForegroundReconnectLoop(
                networkAvailableVersion = networkVersion,
                isSessionGateActive = { gateActive },
                hasSignInRequired = { false },
                onAttemptRestore = {
                    attempts++
                    gateActive = true
                    true
                },
                backoffStepsMs = longArrayOf(60_000L) // Long backoff proves network signal woke it early.
            )
        }

        delay(40L)
        assertEquals(0, attempts)
        val beforeMs = System.currentTimeMillis()
        networkVersion.value = 1L
        job.await()
        val elapsedMs = System.currentTimeMillis() - beforeMs

        assertTrue(gateActive)
        assertEquals(1, attempts)
        assertTrue("Expected immediate network wakeup, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun reconnectLoopStopsImmediatelyOnHardReject() = runBlocking {
        val networkVersion = MutableStateFlow(0L)
        var signInRequired = false
        var attempts = 0

        SessionReconnectPolicy.runForegroundReconnectLoop(
            networkAvailableVersion = networkVersion,
            isSessionGateActive = { false },
            hasSignInRequired = { signInRequired },
            onAttemptRestore = {
                attempts++
                signInRequired = true
                false
            },
            backoffStepsMs = longArrayOf(10L, 20L)
        )

        assertEquals(1, attempts)
        assertTrue(signInRequired)
    }

    @Test
    fun backoffScheduleIsBounded() {
        assertEquals(2_500L, SessionReconnectPolicy.nextBackoffMs(0))
        assertEquals(5_000L, SessionReconnectPolicy.nextBackoffMs(1))
        assertEquals(10_000L, SessionReconnectPolicy.nextBackoffMs(2))
        assertEquals(15_000L, SessionReconnectPolicy.nextBackoffMs(3))
        assertEquals(15_000L, SessionReconnectPolicy.nextBackoffMs(10))
    }
}
