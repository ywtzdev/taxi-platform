package com.christayza.pickuptaxi.services

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.christayza.pickuptaxi.feature.announcement.service.AnnouncementPlaybackService
import com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService
import com.christayza.pickuptaxi.feature.ridelocation.DriverSnapshotService
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.google.android.gms.location.Priority
import com.taxi.core.backend.AppwriteSdkErrorNormalizer
import com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision
import com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision
import com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction
import com.taxi.core.services.ForegroundServicePolicy
import com.taxi.core.services.ForegroundStartContract
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H3a (Call Me): verifies every foreground service guard handles:
 *  1. start -> immediate stop (defers stop until promoted, never stopService)
 *  2. permission revoked between start and onStartCommand
 *  3. logout during start (promotes first, then stops self)
 *  4. Crash #3 Appwrite Client.kt:501 non-numeric / missing JSON error code normalization
 */
class CallMeForegroundServiceH3aTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removed = LinkedHashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) staged[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) staged[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) staged[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) staged[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) staged[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) data.clear()
                removed.forEach(data::remove)
                data.putAll(staged)
                return true
            }
            override fun apply() { commit() }
        }
    }

    @Before
    fun setUp() {
        val prefs = InMemorySharedPreferences()
        SessionEventGate.resetForTest { prefs }
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0856", gen, role = "Driver"))
        resetAllGuards()
    }

    @After
    fun tearDown() {
        resetAllGuards()
        SessionEventGate.resetForTest(null)
        AppSyncCoordinator.setForeground(false)
    }

    private fun resetAllGuards() {
        ForegroundStartContract.resetForTest()
        DriverPresenceLocationService.resetTestHooks()
        DriverPresenceLocationService.isCurrentlyRunning = false
        AppRunningService.isCurrentlyForeground = false
        CustomerPickupLocationService.isCurrentlyRunning = false
        ActiveDriverPresenceManager.updateAssignedCustomerRide("", "")
        DriverPresenceLocationService.lifecycleGuard.resetForTest()
        AppRunningService.lifecycleGuard.resetForTest()
        FloatingWidgetService.lifecycleGuard.resetForTest()
        IncomingOrderOverlayService.lifecycleGuard.resetForTest()
        TestOrderOverlayService.lifecycleGuard.resetForTest()
        AnnouncementPlaybackService.lifecycleGuard.resetForTest()
        CustomerPickupLocationService.lifecycleGuard.resetForTest()
        DriverSnapshotService.lifecycleGuard.resetForTest()
    }

    private fun stubAppContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    @Test
    fun driverPresenceStartThenImmediateStopDefersAndPromotesBeforeStopSelf() {
        val guard = DriverPresenceLocationService.lifecycleGuard
        val dummyService = DriverPresenceLocationService()
        val trace = mutableListOf<String>()

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))
        assertEquals(StopAction.DeferUntilPromoted, guard.requestStop())

        guard.onServiceCreated(dummyService, promotedInOnCreate = false)
        val decision = guard.onStartCommandPromoteFirst(
            service = dummyService,
            startId = 1,
            promote = {
                trace += "promote"
                true
            },
            isStillEligible = {
                trace += "check"
                SessionEventGate.isActive()
            }
        )

        assertEquals(listOf("promote", "check"), trace)
        assertEquals(CommandDecision.STOP_SELF, decision)
    }

    @Test
    fun permissionRevokedBetweenStartAndOnStartCommandStopsCleanlyAfterPromoteAttempt() {
        val guard = DriverPresenceLocationService.lifecycleGuard
        val dummyService = DriverPresenceLocationService()

        // Precheck passes when foreground + permission granted on Android 15 (API 35).
        assertTrue(
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 35,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = true
            )
        )
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))

        // Permission revoked before onStartCommand runs.
        var promotedAttempted = false
        val decision = guard.onStartCommandPromoteFirst(
            service = dummyService,
            startId = 2,
            promote = {
                promotedAttempted = true
                false // API 34+ startForeground(LOCATION) rejected without location permission
            },
            isStillEligible = { false }
        )

        assertTrue(promotedAttempted)
        assertEquals(CommandDecision.STOP_SELF, decision)
        assertFalse(
            "Precheck must reject new location FGS starts once permission is missing",
            ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = 35,
                isAppForeground = true,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = false,
                hasLocationPermission = false
            )
        )
    }

    @Test
    fun logoutDuringStartDefersStopPromotesFirstThenStopsSelfOnSessionClosed() {
        val guard = DriverPresenceLocationService.lifecycleGuard
        val overlayGuard = IncomingOrderOverlayService.lifecycleGuard
        val presenceSvc = DriverPresenceLocationService()
        val overlaySvc = IncomingOrderOverlayService()

        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = SessionEventGate.isActive()))
        assertEquals(
            StartDecision.LAUNCH_FGS,
            overlayGuard.beginStart(eligible = SessionEventGate.isActive(), allowWhenAlreadyRunning = true)
        )

        // Logout closes session gate while both FGS launches are still in flight.
        SessionEventGate.close()
        assertEquals(StopAction.DeferUntilPromoted, guard.requestStop())
        assertEquals(StopAction.DeferUntilPromoted, overlayGuard.requestStop())

        var presencePromoted = false
        val presenceDecision = guard.onStartCommandPromoteFirst(
            service = presenceSvc,
            startId = 1,
            promote = { presencePromoted = true; true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertTrue(presencePromoted)
        assertEquals(CommandDecision.STOP_SELF, presenceDecision)

        var overlayPromoted = false
        val overlayDecision = overlayGuard.onStartCommandPromoteFirst(
            service = overlaySvc,
            startId = 1,
            promote = { overlayPromoted = true; true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertTrue(overlayPromoted)
        assertEquals(CommandDecision.STOP_SELF, overlayDecision)
    }

    @Test
    fun appwriteClient501ErrorJsonWithoutNumericCodeIsNormalizedSafely() {
        val normalized = JSONObject(
            AppwriteSdkErrorNormalizer.normalizeErrorJson(
                statusCode = 502,
                rawBody = """{"ok":false,"message":"Gateway timeout"}"""
            )
        )
        assertEquals(502, normalized.getInt("code"))
        assertEquals("Gateway timeout", normalized.getString("message"))
    }

    @Test
    fun runningDriverPresenceAssignRideSwitchesTo3sModeAndClearRideReturnsToIdleWithoutSecondFgs() {
        // Put coordinator in foreground before starting (session is closed briefly so setForeground has no side effects).
        SessionEventGate.close()
        AppSyncCoordinator.setForeground(true)
        assertTrue(SessionEventGate.activate("09123456789", "0856", SessionEventGate.generation(), role = "Driver"))

        val ctx = stubAppContext()
        val service = DriverPresenceLocationService()
        var fgsLaunchCount = 0
        val appliedSubscriptions = mutableListOf<DriverPresenceLocationService.LocationModeConfig>()
        val updatedNotifications = mutableListOf<DriverPresenceLocationService.LocationModeConfig>()

        DriverPresenceLocationService.sdkIntForTest = 35
        DriverPresenceLocationService.permissionCheckForTest = { true }
        DriverPresenceLocationService.mainPosterForTest = { block -> block() }
        DriverPresenceLocationService.fgsLauncherForTest = { _, _ -> fgsLaunchCount += 1 }
        DriverPresenceLocationService.locationSubscriberForTest = { cfg -> appliedSubscriptions += cfg }
        DriverPresenceLocationService.notificationUpdaterForTest = { cfg -> updatedNotifications += cfg }

        // 1. Initial start launches FGS and runs in 60–75 s idle mode.
        DriverPresenceLocationService.start(ctx)
        assertEquals(1, fgsLaunchCount)

        DriverPresenceLocationService.lifecycleGuard.onServiceCreated(service, promotedInOnCreate = true)
        DriverPresenceLocationService.isCurrentlyRunning = true
        val initialDecision = DriverPresenceLocationService.lifecycleGuard.onStartCommandPromoteFirst(
            service = service,
            startId = 1,
            promote = { true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertEquals(CommandDecision.PROCEED, initialDecision)
        service.startLowRateUpdates()

        assertEquals(1, appliedSubscriptions.size)
        assertFalse(appliedSubscriptions.last().assignedRide)
        assertEquals(DriverPresenceLocationService.MIN_INTERVAL_MS, appliedSubscriptions.last().minIntervalMs)
        assertEquals(DriverPresenceLocationService.INTERVAL_MS, appliedSubscriptions.last().intervalMs)
        assertEquals(Priority.PRIORITY_BALANCED_POWER_ACCURACY, appliedSubscriptions.last().priority)
        assertEquals(DriverPresenceLocationService.IDLE_NOTIFICATION_TEXT, service.activeModeConfig?.notificationText)

        // 2. Assign customer ride (even while app is in background) -> refreshes in-place to 3–5 s high-accuracy mode, NO second FGS.
        AppSyncCoordinator.setForeground(false)
        ActiveDriverPresenceManager.updateAssignedCustomerRide("ord-live-1", "09123456789")
        DriverPresenceLocationService.start(ctx)

        assertEquals(1, fgsLaunchCount)
        assertEquals(2, appliedSubscriptions.size)
        assertTrue(appliedSubscriptions.last().assignedRide)
        assertEquals(DriverPresenceLocationService.RIDE_MIN_INTERVAL_MS, appliedSubscriptions.last().minIntervalMs)
        assertEquals(DriverPresenceLocationService.RIDE_INTERVAL_MS, appliedSubscriptions.last().intervalMs)
        assertEquals(DriverPresenceLocationService.RIDE_MIN_INTERVAL_MS, appliedSubscriptions.last().platformMinIntervalMs)
        assertEquals(Priority.PRIORITY_HIGH_ACCURACY, appliedSubscriptions.last().priority)
        assertEquals(1, updatedNotifications.size)
        assertEquals(DriverPresenceLocationService.RIDE_NOTIFICATION_TEXT, updatedNotifications.last().notificationText)

        // 3. Clear ride -> refreshes in-place back to 60–75 s idle mode, STILL NO second FGS.
        ActiveDriverPresenceManager.updateAssignedCustomerRide("", "")
        DriverPresenceLocationService.start(ctx)

        assertEquals(1, fgsLaunchCount)
        assertEquals(3, appliedSubscriptions.size)
        assertFalse(appliedSubscriptions.last().assignedRide)
        assertEquals(DriverPresenceLocationService.MIN_INTERVAL_MS, appliedSubscriptions.last().minIntervalMs)
        assertEquals(DriverPresenceLocationService.INTERVAL_MS, appliedSubscriptions.last().intervalMs)
        assertEquals(Priority.PRIORITY_BALANCED_POWER_ACCURACY, appliedSubscriptions.last().priority)
        assertEquals(2, updatedNotifications.size)
        assertEquals(DriverPresenceLocationService.IDLE_NOTIFICATION_TEXT, updatedNotifications.last().notificationText)
    }

    @Test
    fun stopThenStartBeforeOnDestroyKeepsDriverPresenceRunningAndPromoted() {
        SessionEventGate.close()
        AppSyncCoordinator.setForeground(true)
        assertTrue(SessionEventGate.activate("09123456789", "0856", SessionEventGate.generation(), role = "Driver"))

        val ctx = stubAppContext()
        val service = DriverPresenceLocationService()
        var fgsLaunchCount = 0
        val stopSelfStartIds = mutableListOf<Int>()

        DriverPresenceLocationService.sdkIntForTest = 35
        DriverPresenceLocationService.permissionCheckForTest = { true }
        DriverPresenceLocationService.mainPosterForTest = { block -> block() }
        DriverPresenceLocationService.fgsLauncherForTest = { _, _ -> fgsLaunchCount += 1 }
        DriverPresenceLocationService.stopSelfInvokerForTest = { _, startId -> stopSelfStartIds += startId }

        // Start & promote with startId = 1.
        DriverPresenceLocationService.start(ctx)
        assertEquals(1, fgsLaunchCount)
        DriverPresenceLocationService.lifecycleGuard.onServiceCreated(service, promotedInOnCreate = true)
        DriverPresenceLocationService.isCurrentlyRunning = true
        assertEquals(
            CommandDecision.PROCEED,
            DriverPresenceLocationService.lifecycleGuard.onStartCommandPromoteFirst(
                service = service,
                startId = 1,
                promote = { true },
                isStillEligible = { SessionEventGate.isActive() }
            )
        )

        // stop() executes stopSelf(1) on main thread, but onDestroy() has NOT run yet (isCurrentlyRunning still true).
        DriverPresenceLocationService.stop(ctx)
        assertEquals(listOf(1), stopSelfStartIds)
        assertTrue(DriverPresenceLocationService.lifecycleGuard.isStopping())
        assertTrue(DriverPresenceLocationService.isCurrentlyRunning)

        // start() arrives before onDestroy(): must NOT be denied by isCurrentlyRunning / ALREADY_RUNNING.
        DriverPresenceLocationService.start(ctx)
        assertEquals(2, fgsLaunchCount)
        assertTrue(DriverPresenceLocationService.lifecycleGuard.hasPendingStart())

        // Android keeps service alive (startId = 2 supersedes stopSelf(1)): promotes again and proceeds.
        val decision = DriverPresenceLocationService.lifecycleGuard.onStartCommandPromoteFirst(
            service = service,
            startId = 2,
            promote = { true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertEquals(CommandDecision.PROCEED, decision)
        assertEquals(2, DriverPresenceLocationService.lifecycleGuard.latestStartId())
        assertTrue(DriverPresenceLocationService.lifecycleGuard.isPromoted())
        assertFalse(DriverPresenceLocationService.lifecycleGuard.isStopping())
        assertTrue(DriverPresenceLocationService.isCurrentlyRunning)
    }

    @Test
    fun everyCallMeServiceSatisfiesForegroundStartContractBeforeStopSelfOnPromoteFailure() {
        val trace = mutableListOf<String>()
        ForegroundStartContract.minimalNotificationFactoryForTest = { _, _, _ -> android.app.Notification() }
        ForegroundStartContract.satisfyObserverForTest = { service, notificationId, _ ->
            trace += "satisfy:${service::class.simpleName}:$notificationId"
            true
        }

        fun <S : android.app.Service> verifyPromoteFailure(
            service: S,
            guard: com.taxi.core.services.ForegroundServiceLifecycleGuard<S>,
            expectedNotificationId: Int,
            invokePromote: S.() -> Boolean
        ) {
            trace.clear()
            guard.resetForTest()
            assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = true))
            val decision = guard.onStartCommandPromoteFirst(
                service = service,
                startId = 7,
                promote = { service.invokePromote() },
                isStillEligible = { true }
            )
            if (decision == CommandDecision.STOP_SELF) {
                trace += "stopSelf:${service::class.simpleName}"
            }
            assertEquals(CommandDecision.STOP_SELF, decision)
            assertEquals(
                listOf(
                    "satisfy:${service::class.simpleName}:$expectedNotificationId",
                    "stopSelf:${service::class.simpleName}"
                ),
                trace
            )
        }

        verifyPromoteFailure(
            DriverPresenceLocationService(),
            DriverPresenceLocationService.lifecycleGuard,
            4107
        ) { startForegroundSafely() }
        verifyPromoteFailure(
            AppRunningService(),
            AppRunningService.lifecycleGuard,
            1
        ) { startForegroundServiceSafely() }
        verifyPromoteFailure(
            FloatingWidgetService(),
            FloatingWidgetService.lifecycleGuard,
            9103
        ) { startAsForeground() }
        verifyPromoteFailure(
            IncomingOrderOverlayService(),
            IncomingOrderOverlayService.lifecycleGuard,
            9102
        ) { startAsForeground("ord-1", enforceSession = false) }
        verifyPromoteFailure(
            AnnouncementPlaybackService(),
            AnnouncementPlaybackService.lifecycleGuard,
            91301
        ) { startAsForegroundSafely() }
        verifyPromoteFailure(
            CustomerPickupLocationService(),
            CustomerPickupLocationService.lifecycleGuard,
            41720
        ) { foreground() }
        verifyPromoteFailure(
            DriverSnapshotService(),
            DriverSnapshotService.lifecycleGuard,
            41721
        ) { foreground() }
        verifyPromoteFailure(
            TestOrderOverlayService(),
            TestOrderOverlayService.lifecycleGuard,
            97_001
        ) { promoteForegroundService("evt-1", forceForStartPromise = true) }
    }

    @Test
    fun primaryPromotionSuccessDoesNotInvokeContractHelper() {
        var satisfyCount = 0
        ForegroundStartContract.satisfyObserverForTest = { _, _, _ ->
            satisfyCount += 1
            true
        }
        val service = AppRunningService()
        val guard = AppRunningService.lifecycleGuard
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true))

        val decision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 1,
            promote = {
                ForegroundStartContract.promoteOrSatisfy(
                    service = service,
                    notificationId = 1,
                    channelId = "running_channel",
                    smallIconRes = android.R.drawable.ic_dialog_info,
                    canPromotePrimary = { true },
                    buildNotification = { android.app.Notification() },
                    promotePrimary = { /* primary startForeground succeeded */ }
                )
            },
            isStillEligible = { true }
        )

        assertEquals(CommandDecision.PROCEED, decision)
        assertEquals(0, satisfyCount)
    }

    @Test
    fun onTimeoutMarksLifecycleGuardStoppingForEveryCallMeService() {
        fun <S : android.app.Service> verifyTimeout(
            service: S,
            guard: com.taxi.core.services.ForegroundServiceLifecycleGuard<S>,
            callOneArg: (S) -> Unit,
            callTwoArg: (S) -> Unit
        ) {
            guard.resetForTest()
            guard.onServiceCreated(service, promotedInOnCreate = true)
            assertFalse(guard.isStopping())
            runCatching { callOneArg(service) }
            assertTrue("${service::class.simpleName}.onTimeout(startId) must mark stopping", guard.isStopping())

            guard.resetForTest()
            guard.onServiceCreated(service, promotedInOnCreate = true)
            assertFalse(guard.isStopping())
            runCatching { callTwoArg(service) }
            assertTrue("${service::class.simpleName}.onTimeout(startId, fgsType) must mark stopping", guard.isStopping())
        }

        verifyTimeout(DriverPresenceLocationService(), DriverPresenceLocationService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(AppRunningService(), AppRunningService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(FloatingWidgetService(), FloatingWidgetService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(IncomingOrderOverlayService(), IncomingOrderOverlayService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(AnnouncementPlaybackService(), AnnouncementPlaybackService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(CustomerPickupLocationService(), CustomerPickupLocationService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(DriverSnapshotService(), DriverSnapshotService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
        verifyTimeout(TestOrderOverlayService(), TestOrderOverlayService.lifecycleGuard, { it.onTimeout(1) }, { it.onTimeout(1, 0) })
    }
}
