package com.taxi.core.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared offline/reconnecting policy for restoring a closed session gate while staying on home.
 *
 * Wakes immediately whenever [networkAvailableVersion] increments (even while the session gate is
 * closed and gated sync publishes are suppressed), and otherwise retries on a bounded foreground
 * backoff schedule until either the session gate activates or a hard-reject triggers LOGIN.
 */
object SessionReconnectPolicy {
    val BACKOFF_STEPS_MS: LongArray = longArrayOf(2_500L, 5_000L, 10_000L, 15_000L)

    private val AUTH_EXCLUDED_ROUTES = setOf(
        "SPLASH",
        "LOGIN",
        "WELCOME",
        "GET_STARTED",
        "PERMISSION_INTRO",
        "REGISTER",
        "CUSTOMER_REGISTER",
        "DRIVER_REGISTER",
        "ACCOUNT_TYPE",
        "REGISTRATION_TERMS",
        "GUIDE_TERMS",
        "SOFTWARE_TERMS",
        "CHANGE_PASSWORD"
    )

    fun isAuthRoute(route: String): Boolean = route.trim() in AUTH_EXCLUDED_ROUTES

    fun shouldAttemptRestore(
        hasSavedLogin: Boolean,
        sessionGateActive: Boolean,
        hasSignInRequired: Boolean,
        isForeground: Boolean,
        currentRoute: String
    ): Boolean = hasSavedLogin && !sessionGateActive && !hasSignInRequired && isForeground && !isAuthRoute(currentRoute)

    fun shouldShowReconnectingBanner(
        hasSavedLogin: Boolean,
        sessionGateActive: Boolean,
        hasSignInRequired: Boolean,
        transientRestoreFailure: Boolean,
        currentRoute: String
    ): Boolean = hasSavedLogin && !sessionGateActive && !hasSignInRequired && transientRestoreFailure && !isAuthRoute(currentRoute)

    fun nextBackoffMs(attemptIndex: Int): Long =
        BACKOFF_STEPS_MS[attemptIndex.coerceIn(0, BACKOFF_STEPS_MS.lastIndex)]

    suspend fun runForegroundReconnectLoop(
        networkAvailableVersion: StateFlow<Long>,
        isSessionGateActive: () -> Boolean,
        hasSignInRequired: () -> Boolean,
        onAttemptRestore: suspend () -> Boolean,
        backoffStepsMs: LongArray = BACKOFF_STEPS_MS
    ) {
        require(backoffStepsMs.isNotEmpty()) { "backoffStepsMs must not be empty" }
        var attempt = 0
        var lastSeenNetworkVersion = networkAvailableVersion.value
        while (!isSessionGateActive() && !hasSignInRequired()) {
            val waitDuration = backoffStepsMs[attempt.coerceIn(0, backoffStepsMs.lastIndex)]
            val wokeByNetwork = if (waitDuration <= 0L) {
                val current = networkAvailableVersion.value
                if (current != lastSeenNetworkVersion) current else null
            } else {
                withTimeoutOrNull(waitDuration) {
                    networkAvailableVersion.first { it != lastSeenNetworkVersion }
                }
            }
            if (wokeByNetwork != null) {
                lastSeenNetworkVersion = wokeByNetwork
                attempt = 0
            } else {
                attempt = (attempt + 1).coerceAtMost(backoffStepsMs.lastIndex)
            }
            if (isSessionGateActive() || hasSignInRequired()) break
            val succeeded = try {
                onAttemptRestore()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (succeeded || isSessionGateActive() || hasSignInRequired()) break
        }
    }
}
