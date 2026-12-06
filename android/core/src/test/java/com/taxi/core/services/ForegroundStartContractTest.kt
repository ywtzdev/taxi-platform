package com.taxi.core.services

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision
import com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundStartContractTest {

    private class StubService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    private class RecordingPlatform(
        override val sdkInt: Int,
        private val failShort: Throwable? = null,
        private val failPlain: Throwable? = null,
        private val foregroundType: Int = 0
    ) : ForegroundStartContract.Platform {
        override fun currentForegroundType(service: Service): Int = foregroundType

        val calls = mutableListOf<String>()
        val loggedErrors = mutableListOf<Throwable>()
        var lastNotificationId: Int = -1
        var lastNotification: Notification? = null

        override fun startShortService(
            service: Service,
            notificationId: Int,
            notification: Notification
        ) {
            calls += "shortService:$notificationId"
            lastNotificationId = notificationId
            lastNotification = notification
            failShort?.let { throw it }
        }

        override fun startPlain(
            service: Service,
            notificationId: Int,
            notification: Notification
        ) {
            calls += "plain:$notificationId"
            lastNotificationId = notificationId
            lastNotification = notification
            failPlain?.let { throw it }
        }

        override fun logError(tag: String, message: String, error: Throwable) {
            loggedErrors += error
        }
    }

    @After
    fun tearDown() {
        ForegroundStartContract.resetForTest()
    }

    @Test
    fun satisfyUsesShortServiceOnApi34AndAbove() {
        val platform = RecordingPlatform(sdkInt = 34)
        ForegroundStartContract.platformForTest = platform
        val service = StubService()
        val notification = Notification()

        assertTrue(ForegroundStartContract.satisfy(service, 4108, notification))
        assertEquals(listOf("shortService:4108"), platform.calls)
        assertSame(notification, platform.lastNotification)
        assertTrue(platform.loggedErrors.isEmpty())
    }

    @Test
    fun satisfyUsesPlainStartForegroundBelowApi34() {
        val platform = RecordingPlatform(sdkInt = 33)
        ForegroundStartContract.platformForTest = platform
        val service = StubService()
        val notification = Notification()

        assertTrue(ForegroundStartContract.satisfy(service, 9102, notification))
        assertEquals(listOf("plain:9102"), platform.calls)
        assertSame(notification, platform.lastNotification)
        assertTrue(platform.loggedErrors.isEmpty())
    }

    @Test
    fun satisfySwallowsFailureAndLogsError() {
        val failure = IllegalStateException("ForegroundServiceStartNotAllowedException")
        val platform = RecordingPlatform(sdkInt = 35, failShort = failure)
        ForegroundStartContract.platformForTest = platform
        val service = StubService()

        assertFalse(ForegroundStartContract.satisfy(service, 1, Notification()))
        assertEquals(listOf("shortService:1"), platform.calls)
        assertEquals(listOf(failure), platform.loggedErrors)
    }

    @Test
    fun promoteOrSatisfyDoesNotCallContractWhenPrimarySucceeds() {
        val platform = RecordingPlatform(sdkInt = 35)
        ForegroundStartContract.platformForTest = platform
        val service = StubService()
        val primaryNotification = Notification()
        var primaryPromoted: Notification? = null

        val promoted = ForegroundStartContract.promoteOrSatisfy(
            service = service,
            notificationId = 9103,
            channelId = "overlay_service_channel",
            smallIconRes = android.R.drawable.ic_dialog_info,
            canPromotePrimary = { true },
            buildNotification = { primaryNotification },
            promotePrimary = { primaryPromoted = it }
        )

        assertTrue(promoted)
        assertSame(primaryNotification, primaryPromoted)
        assertTrue("Contract helper must not be called when primary promote succeeds", platform.calls.isEmpty())
    }

    @Test
    fun promoteOrSatisfyCallsContractOnPermissionMissingAndExceptionBeforeStopSelf() {
        val platform = RecordingPlatform(sdkInt = 35)
        ForegroundStartContract.platformForTest = platform
        val guard = ForegroundServiceLifecycleGuard<StubService>()
        val service = StubService()
        val trace = mutableListOf<String>()
        val notification = Notification()

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        val missingPermissionDecision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 1,
            promote = {
                ForegroundStartContract.promoteOrSatisfy(
                    service = service,
                    notificationId = 1,
                    channelId = "running_channel",
                    smallIconRes = android.R.drawable.ic_dialog_info,
                    canPromotePrimary = { false },
                    buildNotification = { notification },
                    promotePrimary = { trace += "primary" }
                ).also { promoted ->
                    if (!promoted) trace += "promoteReturnedFalse"
                }
            },
            isStillEligible = { true }
        )
        if (missingPermissionDecision == CommandDecision.STOP_SELF) {
            trace += "stopSelf"
        }

        assertEquals(CommandDecision.STOP_SELF, missingPermissionDecision)
        assertEquals(listOf("shortService:1"), platform.calls)
        assertSame(notification, platform.lastNotification)
        assertEquals(listOf("promoteReturnedFalse", "stopSelf"), trace)

        // Exception during primary promotion also triggers contract helper before stopSelf.
        platform.calls.clear()
        val guard2 = ForegroundServiceLifecycleGuard<StubService>()
        assertEquals(StartDecision.LAUNCH_FGS, guard2.beginStart(eligible = true))
        val exceptionDecision = guard2.onStartCommandPromoteFirst(
            service = service,
            startId = 2,
            promote = {
                ForegroundStartContract.promoteOrSatisfy(
                    service = service,
                    notificationId = 91301,
                    channelId = "announcement_channel",
                    smallIconRes = android.R.drawable.ic_dialog_info,
                    buildNotification = { notification },
                    promotePrimary = { throw SecurityException("denied") }
                )
            },
            isStillEligible = { true }
        )

        assertEquals(CommandDecision.STOP_SELF, exceptionDecision)
        assertEquals(listOf("shortService:91301"), platform.calls)
    }

    @Test
    fun promoteOrSatisfyUsesMinimalNotificationWhenPrimaryBuilderThrows() {
        val platform = RecordingPlatform(sdkInt = 34)
        ForegroundStartContract.platformForTest = platform
        val fallbackNotification = Notification()
        var capturedChannel = ""
        ForegroundStartContract.minimalNotificationFactoryForTest = { _, channelId, _ ->
            capturedChannel = channelId
            fallbackNotification
        }

        val promoted = ForegroundStartContract.promoteOrSatisfy(
            service = StubService(),
            notificationId = 97001,
            channelId = "overlay_service_channel",
            smallIconRes = android.R.drawable.ic_dialog_info,
            buildNotification = { throw IllegalStateException("PendingIntent failed") },
            promotePrimary = { error("must not be called") }
        )

        assertFalse(promoted)
        assertEquals("overlay_service_channel", capturedChannel)
        assertEquals(listOf("shortService:97001"), platform.calls)
        assertSame(fallbackNotification, platform.lastNotification)
    }

    @Test
    fun satisfyNeverReplacesTheTypeOfAnAlreadyForegroundService() {
        // e.g. AppRunningService running as location during a trip; a later onStartCommand's
        // primary promotion fails. Flipping it to shortService would get it stopped by onTimeout.
        val platform = RecordingPlatform(sdkInt = 34, foregroundType = 0x00000008)
        ForegroundStartContract.platformForTest = platform
        val notification = Notification()

        val satisfied = ForegroundStartContract.satisfy(StubService(), 7, notification)

        assertEquals(true, satisfied)
        assertEquals(emptyList<String>(), platform.calls)
    }

    @Test
    fun promoteOrSatisfyKeepsRunningServiceWhenPrimaryFailsAgain() {
        val platform = RecordingPlatform(sdkInt = 34, foregroundType = 0x40000002)
        ForegroundStartContract.platformForTest = platform

        val promoted = ForegroundStartContract.promoteOrSatisfy(
            service = StubService(),
            notificationId = 9,
            channelId = "c",
            smallIconRes = 0,
            buildNotification = { Notification() },
            promotePrimary = { throw SecurityException("while-in-use location denied in background") }
        )

        assertEquals(false, promoted)
        assertEquals(emptyList<String>(), platform.calls)
    }
}
