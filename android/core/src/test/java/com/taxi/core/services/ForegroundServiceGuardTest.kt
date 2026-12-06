package com.taxi.core.services

import com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision
import com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision
import com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H3a: verifies foreground-service start/stop race safety, permission revocation between start and
 * onStartCommand, logout during start, second startForegroundService promotion, and location FGS
 * precheck rules shared by both apps.
 */
class ForegroundServiceGuardTest {

    private class FakeService(val name: String = "DriverPresenceLocationService") {
        var promoteCalls = 0
        var stopSelfCalls = 0
    }

    @Test
    fun startThenImmediateStopDefersUntilPromotedThenPromotesAndStopsSelfWithoutStopService() {
        var now = 1_000L
        val guard = ForegroundServiceLifecycleGuard<FakeService>(clockMs = { now })
        val service = FakeService()
        val events = mutableListOf<String>()

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        assertTrue(guard.hasPendingStart())

        // stop() arrives before onCreate/onStartCommand runs: must NEVER authorize stopService().
        assertEquals(StopAction.DeferUntilPromoted, guard.requestStop())
        assertTrue(guard.isStopRequested())

        // Android delivers onCreate + onStartCommand: must promote FIRST, then stopSelf().
        guard.onServiceCreated(service, promotedInOnCreate = false)
        val decision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 1,
            promote = {
                service.promoteCalls += 1
                events += "startForeground"
                true
            },
            isStillEligible = {
                events += "eligibilityCheck"
                true
            }
        )

        assertEquals(CommandDecision.STOP_SELF, decision)
        assertEquals(1, service.promoteCalls)
        assertEquals(listOf("startForeground", "eligibilityCheck"), events)
        assertTrue(guard.isPromoted())
        assertFalse(guard.hasPendingStart())

        guard.onServiceDestroyed(service)
        assertFalse(guard.isRunningOrPending())
    }

    @Test
    fun permissionRevokedBetweenStartAndOnStartCommandPromotesOrFailsSafelyAndStopsSelf() {
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        val service = FakeService()
        var hasLocationPermission = true

        // Precheck passes when permission is granted and app is foreground.
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 35,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = hasLocationPermission
            )
        )
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))

        // Permission revoked before onStartCommand runs.
        hasLocationPermission = false
        guard.onServiceCreated(service, promotedInOnCreate = false)

        // Case A (API 26–33): promote succeeds, re-check sees missing permission -> STOP_SELF.
        val api33Decision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 1,
            promote = {
                service.promoteCalls += 1
                true
            },
            isStillEligible = { hasLocationPermission }
        )
        assertEquals(1, service.promoteCalls)
        assertEquals(CommandDecision.STOP_SELF, api33Decision)
        guard.onServiceDestroyed(service)

        // Case B (API 34+): promote throws SecurityException (caught inside guard) -> STOP_SELF without crash.
        val guard35 = ForegroundServiceLifecycleGuard<FakeService>()
        val service35 = FakeService()
        assertEquals(StartDecision.LAUNCH_FGS, guard35.beginStart(eligible = true))
        guard35.onServiceCreated(service35, promotedInOnCreate = false)
        val api35Decision = guard35.onStartCommandPromoteFirst(
            service = service35,
            startId = 2,
            promote = {
                service35.promoteCalls += 1
                throw SecurityException("Location permission revoked")
            },
            isStillEligible = { false }
        )
        assertEquals(1, service35.promoteCalls)
        assertEquals(CommandDecision.STOP_SELF, api35Decision)
    }

    @Test
    fun logoutDuringStartDefersStopPromotesFirstThenStopsSelfBecauseSessionClosed() {
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        val service = FakeService()
        var sessionActive = true

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = sessionActive))

        // Logout closes the session and requests service stop while startForegroundService is in flight.
        sessionActive = false
        assertEquals(StopAction.DeferUntilPromoted, guard.requestStop())

        // Service starts up: must STILL promote first (without requiring sessionActive), then stopSelf.
        guard.onServiceCreated(service, promotedInOnCreate = false)
        val decision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 7,
            promote = {
                service.promoteCalls += 1
                true
            },
            isStillEligible = { sessionActive }
        )

        assertEquals(1, service.promoteCalls)
        assertEquals(CommandDecision.STOP_SELF, decision)
    }

    @Test
    fun secondStartForegroundServiceOnRunningServiceAlwaysPromotesAgainAndDefersStopUntilHandled() {
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        val service = FakeService("IncomingOrderOverlayService")

        // First startForegroundService()
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = true))
        guard.onServiceCreated(service, promotedInOnCreate = true)
        assertEquals(
            CommandDecision.PROCEED,
            guard.onStartCommandPromoteFirst(service, startId = 1, promote = {
                service.promoteCalls += 1
                true
            }, isStillEligible = { true })
        )
        assertEquals(1, service.promoteCalls)

        // Second startForegroundService() arrives while running, immediately followed by stop().
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = true))
        assertEquals(StopAction.DeferUntilPromoted, guard.requestStop())

        // Second onStartCommand MUST promote again to satisfy Android's second startForegroundService() promise.
        val secondDecision = guard.onStartCommandPromoteFirst(service, startId = 2, promote = {
            service.promoteCalls += 1
            true
        }, isStillEligible = { true })
        assertEquals(2, service.promoteCalls)
        assertEquals(CommandDecision.STOP_SELF, secondDecision)
    }

    @Test
    fun locationFgsPrecheckBlocksMissingPermissionAndBackgroundStartOnApi31Plus() {
        // Missing permission -> always blocked on every API level.
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 29,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = true,
                hasLocationPermission = false
            )
        )
        // Background on API 31–35 without another location FGS -> blocked.
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 31,
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = true
            )
        )
        assertFalse(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 35,
                isAppForeground = false,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = true
            )
        )
        // Foreground with permission -> allowed.
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 35,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = true
            )
        )
    }

    @Test
    fun startLaunchFailureClearsPendingFlagAndStopAfterActivePromotionReturnsStopSelf() {
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        guard.onStartLaunchFailed()
        assertFalse(guard.hasPendingStart())
        assertEquals(StopAction.NoOp, guard.requestStop())

        // Normal lifecycle: start -> promote -> stop returns StopSelf(service).
        val service = FakeService()
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        guard.onServiceCreated(service, promotedInOnCreate = true)
        assertEquals(
            CommandDecision.PROCEED,
            guard.onStartCommandPromoteFirst(service, startId = 1, promote = { true }, isStillEligible = { true })
        )
        assertEquals(StopAction.StopSelf(service, startId = 1), guard.requestStop())
        assertTrue(guard.isStopping())
    }

    @Test
    fun stopThenStartBeforeOnDestroyLaunchesFgsAndKeepsServiceRunningAndPromoted() {
        // Case A: AMS keeps the same service instance alive because stopSelf(1) is superseded by startId=2.
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        val service = FakeService("DriverPresenceLocationService")

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))
        guard.onServiceCreated(service, promotedInOnCreate = true)
        assertEquals(
            CommandDecision.PROCEED,
            guard.onStartCommandPromoteFirst(service, startId = 1, promote = { service.promoteCalls += 1; true }, isStillEligible = { true })
        )
        assertEquals(service, guard.activePromotedService())

        val stopAction = guard.requestStop()
        assertEquals(StopAction.StopSelf(service, startId = 1), stopAction)
        assertTrue(guard.isStopping())
        assertEquals(null, guard.activePromotedService())
        assertTrue(guard.shouldExecuteStop(service, startId = 1))

        // Service invoked stopSelf(1), but onDestroy() has not executed yet; start() arrives in that window.
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))
        assertTrue(guard.hasPendingStart())
        assertFalse(guard.shouldExecuteStop(service, startId = 1))

        // Android delivers onStartCommand(startId = 2) on the kept-alive instance: promotes again and proceeds.
        val restartDecision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 2,
            promote = { service.promoteCalls += 1; true },
            isStillEligible = { true }
        )
        assertEquals(CommandDecision.PROCEED, restartDecision)
        assertEquals(2, service.promoteCalls)
        assertEquals(2, guard.latestStartId())
        assertTrue(guard.isPromoted())
        assertFalse(guard.isStopping())
        assertEquals(service, guard.activePromotedService())

        // Case B: AMS destroys old instance after stopSelf(2) while new start() is already in flight, then creates fresh svc2.
        assertEquals(StopAction.StopSelf(service, startId = 2), guard.requestStop())
        assertTrue(guard.isStopping())
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))
        assertTrue(guard.hasPendingStart())

        // Old instance finishes onDestroy(): must clear activeService WITHOUT dropping the in-flight start promise.
        assertTrue(guard.onServiceDestroyed(service))
        assertTrue(guard.hasPendingStart())

        val replacement = FakeService("DriverPresenceLocationService#2")
        guard.onServiceCreated(replacement, promotedInOnCreate = false)
        val replacementDecision = guard.onStartCommandPromoteFirst(
            service = replacement,
            startId = 1,
            promote = { replacement.promoteCalls += 1; true },
            isStillEligible = { true }
        )
        assertEquals(CommandDecision.PROCEED, replacementDecision)
        assertEquals(1, replacement.promoteCalls)
        assertTrue(guard.isPromoted())
        assertFalse(guard.isStopping())
        assertEquals(replacement, guard.activePromotedService())
    }

    @Test
    fun stalePostedStopSelfIsSkippedWhenNewStartSupersedesItAndLaunchFailureRestoresStopping() {
        val guard = ForegroundServiceLifecycleGuard<FakeService>()
        val service = FakeService("AppRunningService")

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        guard.onServiceCreated(service, promotedInOnCreate = true)
        assertEquals(
            CommandDecision.PROCEED,
            guard.onStartCommandPromoteFirst(service, startId = 3, promote = { true }, isStillEligible = { true })
        )

        assertEquals(StopAction.StopSelf(service, startId = 3), guard.requestStop())
        assertTrue(guard.isStopping())
        assertTrue(guard.shouldExecuteStop(service, startId = 3))

        // New start supersedes before the posted stop runnable executes.
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
        assertFalse(guard.shouldExecuteStop(service, startId = 3))

        // If the startForegroundService launch throws, stopping state is restored so the next retry can still launch.
        guard.onStartLaunchFailed()
        assertTrue(guard.isStopping())
        assertFalse(guard.hasPendingStart())
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))
    }
}
