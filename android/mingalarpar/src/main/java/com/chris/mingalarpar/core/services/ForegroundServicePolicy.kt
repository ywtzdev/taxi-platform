package com.chris.mingalarpar.core.services

/** Delegates to the shared `:core` policy so existing callers and tests stay intact. */
object ForegroundServicePolicy {
    fun canStartLocationFgs(
        sdkInt: Int,
        isAppForeground: Boolean,
        isTargetAlreadyRunning: Boolean,
        isOtherLocationFgsRunning: Boolean,
        hasLocationPermission: Boolean = true
    ): Boolean = com.taxi.core.services.ForegroundServicePolicy.canStartLocationFgs(
        sdkInt = sdkInt,
        isAppForeground = isAppForeground,
        isTargetAlreadyRunning = isTargetAlreadyRunning,
        isOtherLocationFgsRunning = isOtherLocationFgsRunning,
        hasLocationPermission = hasLocationPermission
    )

    fun shouldCallStopService(
        hasActiveInstance: Boolean,
        isStartPending: Boolean
    ): Boolean = com.taxi.core.services.ForegroundServicePolicy.shouldCallStopService(
        hasActiveInstance = hasActiveInstance,
        isStartPending = isStartPending
    )
}
