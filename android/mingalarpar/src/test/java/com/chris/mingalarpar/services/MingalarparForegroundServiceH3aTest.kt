package com.chris.mingalarpar.services

import android.content.SharedPreferences
import com.chris.mingalarpar.feature.announcement.service.AnnouncementPlaybackService
import com.chris.mingalarpar.utils.SessionEventGate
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
 * H3a (Mingalarpar): verifies every foreground service guard handles:
 *  1. start -> immediate stop (defers stop until promoted, never stopService)
 *  2. permission revoked between start and onStartCommand
 *  3. logout during start (promotes first, then stops self)
 *  4. Crash #3 Appwrite Client.kt:501 non-numeric / missing JSON error code normalization
 */
class MingalarparForegroundServiceH3aTest {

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
        assertTrue(SessionEventGate.activate("09123456789", "0420", gen, role = "Driver"))
        resetAllGuards()
    }

    @After
    fun tearDown() {
        resetAllGuards()
        SessionEventGate.resetForTest(null)
    }

    private fun resetAllGuards() {
        ForegroundStartContract.resetForTest()
        DriverPresenceLocationService.isCurrentlyRunning = false
        AppRunningService.isCurrentlyForeground = false
        DriverPresenceLocationService.lifecycleGuard.resetForTest()
        AppRunningService.lifecycleGuard.resetForTest()
        FloatingWidgetService.lifecycleGuard.resetForTest()
        IncomingOrderOverlayService.lifecycleGuard.resetForTest()
        AnnouncementPlaybackService.lifecycleGuard.resetForTest()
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
        val guard = AppRunningService.lifecycleGuard
        val dummyService = AppRunningService()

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

        var promotedAttempted = false
        val decision = guard.onStartCommandPromoteFirst(
            service = dummyService,
            startId = 2,
            promote = {
                promotedAttempted = true
                false
            },
            isStillEligible = { false }
        )

        assertTrue(promotedAttempted)
        assertEquals(CommandDecision.STOP_SELF, decision)
        assertFalse(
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
        val presenceGuard = DriverPresenceLocationService.lifecycleGuard
        val announcementGuard = AnnouncementPlaybackService.lifecycleGuard
        val presenceSvc = DriverPresenceLocationService()
        val announcementSvc = AnnouncementPlaybackService()

        assertEquals(StartDecision.LAUNCH_FGS, presenceGuard.beginStart(eligible = SessionEventGate.isActive()))
        assertEquals(
            StartDecision.LAUNCH_FGS,
            announcementGuard.beginStart(eligible = SessionEventGate.isActive(), allowWhenAlreadyRunning = true)
        )

        SessionEventGate.close()
        assertEquals(StopAction.DeferUntilPromoted, presenceGuard.requestStop())
        assertEquals(StopAction.DeferUntilPromoted, announcementGuard.requestStop())

        var presencePromoted = false
        val presenceDecision = presenceGuard.onStartCommandPromoteFirst(
            service = presenceSvc,
            startId = 1,
            promote = { presencePromoted = true; true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertTrue(presencePromoted)
        assertEquals(CommandDecision.STOP_SELF, presenceDecision)

        var announcementPromoted = false
        val announcementDecision = announcementGuard.onStartCommandPromoteFirst(
            service = announcementSvc,
            startId = 1,
            promote = { announcementPromoted = true; true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertTrue(announcementPromoted)
        assertEquals(CommandDecision.STOP_SELF, announcementDecision)
    }

    @Test
    fun appwriteClient501ErrorJsonWithoutNumericCodeIsNormalizedSafely() {
        val normalized = JSONObject(
            AppwriteSdkErrorNormalizer.normalizeErrorJson(
                statusCode = 503,
                rawBody = """{"ok":false,"code":"API_NOT_OPEN"}"""
            )
        )
        assertEquals(503, normalized.getInt("code"))
        assertEquals("API_NOT_OPEN", normalized.getString("type"))
    }

    @Test
    fun stopThenStartBeforeOnDestroyKeepsServicesRunningAndPromoted() {
        val guard = DriverPresenceLocationService.lifecycleGuard
        val service = DriverPresenceLocationService()

        // Start & promote with startId = 1.
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = true, allowWhenAlreadyRunning = false))
        guard.onServiceCreated(service, promotedInOnCreate = true)
        DriverPresenceLocationService.isCurrentlyRunning = true
        assertEquals(
            CommandDecision.PROCEED,
            guard.onStartCommandPromoteFirst(service, startId = 1, promote = { true }, isStillEligible = { SessionEventGate.isActive() })
        )

        // stop() returns StopSelf(service, startId = 1) and marks guard as stopping while isCurrentlyRunning is still true.
        assertEquals(StopAction.StopSelf(service, startId = 1), guard.requestStop())
        assertTrue(guard.isStopping())
        assertTrue(guard.shouldExecuteStop(service, startId = 1))

        // Before onDestroy() runs, start() re-evaluates policy with !isStopping and launches again.
        val eligibleWhileStopping = SessionEventGate.isActive() && ForegroundServicePolicy.canStartLocationFgs(
            sdkInt = 35,
            isAppForeground = true,
            isTargetAlreadyRunning = DriverPresenceLocationService.isCurrentlyRunning && !guard.isStopping(),
            isOtherLocationFgsRunning = false,
            hasLocationPermission = true
        )
        assertTrue(eligibleWhileStopping)
        assertEquals(StartDecision.LAUNCH_FGS, guard.beginStart(eligible = eligibleWhileStopping, allowWhenAlreadyRunning = false))
        assertFalse(guard.shouldExecuteStop(service, startId = 1))

        // Re-delivery with startId = 2 (superseding stopSelf(1)) promotes and keeps the service alive.
        val decision = guard.onStartCommandPromoteFirst(
            service = service,
            startId = 2,
            promote = { true },
            isStillEligible = { SessionEventGate.isActive() }
        )
        assertEquals(CommandDecision.PROCEED, decision)
        assertEquals(2, guard.latestStartId())
        assertTrue(guard.isPromoted())
        assertFalse(guard.isStopping())
    }

    @Test
    fun everyMingalarparServiceSatisfiesForegroundStartContractBeforeStopSelfOnPromoteFailure() {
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
    fun onTimeoutMarksLifecycleGuardStoppingForEveryMingalarparService() {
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
    }
}
