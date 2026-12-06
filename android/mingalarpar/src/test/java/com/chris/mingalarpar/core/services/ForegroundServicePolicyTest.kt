package com.chris.mingalarpar.core.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundServicePolicyTest {

    @Test
    fun android12And13BlockBackgroundLocationFgsStartWhenNoLocationFgsIsRunning() {
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 31,
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false
            )
        )
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 33, // Honor CMA-LX2 Android 13
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false
            )
        )
    }

    @Test
    fun android12PlusAllowsLocationFgsStartWhenForegroundOrOtherLocationFgsActive() {
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 33,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false
            )
        )
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 34,
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = true
            )
        )
    }

    @Test
    fun neverReissuesStartForegroundServiceWhenTargetAlreadyRunning() {
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 27, // Huawei DUB-LX1 Android 8.1
                isAppForeground = true,
                isTargetAlreadyRunning = true,
                isOtherLocationFgsRunning = false
            )
        )
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 33,
                isAppForeground = true,
                isTargetAlreadyRunning = true,
                isOtherLocationFgsRunning = true
            )
        )
    }

    @Test
    fun preAndroid12AllowsInitialStartWhenNotRunning() {
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 27,
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false
            )
        )
    }

    @Test
    fun neverCallsStopServiceWhileStartForegroundServiceIsPending() {
        assertFalse(
            ForegroundServicePolicy.shouldCallStopService(
                hasActiveInstance = false,
                isStartPending = true
            )
        )
        assertFalse(
            ForegroundServicePolicy.shouldCallStopService(
                hasActiveInstance = true,
                isStartPending = true
            )
        )
        assertFalse(
            ForegroundServicePolicy.shouldCallStopService(
                hasActiveInstance = false,
                isStartPending = false
            )
        )
        assertTrue(
            ForegroundServicePolicy.shouldCallStopService(
                hasActiveInstance = true,
                isStartPending = false
            )
        )
    }
}
