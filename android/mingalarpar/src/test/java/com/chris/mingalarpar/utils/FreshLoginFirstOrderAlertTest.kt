package com.chris.mingalarpar.utils

import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.components.orders.OrderAlertPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class FreshLoginFirstOrderAlertTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }


    @Test
    fun pendingOrderCreatedBeforeAppStartStaysFreshWhileServerAlertWindowIsOpen() {
        val now = 1_795_320_900_000L
        val appStartTime = now - 5_000L
        // Order created 20s before login (e.g., waited in STAFF/G1 or phone clock led server).
        val order = RideOrder(
            id = "ord-first-fresh-login",
            status = "pending",
            timestamp = appStartTime - 20_000L,
            alertExpiresAt = now + 95_000L,
            dispatchRevision = 1,
            dispatchType = "GLOBAL"
        )
        assertTrue(OrderAlertPolicy.isOpen(order, now))
        assertTrue(IncomingOrderAlertFreshness.isPendingAlertFresh(OrderAlertPolicy.isOpen(order, now)))
    }

    @Test
    fun expiredPendingOrderIsNotFresh() {
        val now = 1_795_320_900_000L
        val order = RideOrder(
            id = "ord-expired",
            status = "pending",
            timestamp = now - 180_000L,
            alertExpiresAt = now - 1_000L,
            dispatchRevision = 1,
            dispatchType = "GLOBAL"
        )
        assertFalse(OrderAlertPolicy.isOpen(order, now))
        assertFalse(IncomingOrderAlertFreshness.isPendingAlertFresh(OrderAlertPolicy.isOpen(order, now)))
    }

    @Test
    fun acceptedOrFrozenHistoricalOrderDoesNotFlashToastAfterFreshLogin() {
        val sessionStart = 1_795_320_900_000L
        assertFalse(IncomingOrderAlertFreshness.isTransientStatusFresh(sessionStart - 10_000L, sessionStart))
        assertTrue(IncomingOrderAlertFreshness.isTransientStatusFresh(sessionStart + 5_000L, sessionStart))
    }

    @Test
    fun pushSessionWindowToleratesSmallPhoneClockLeadButRejectsOldQueuedPushes() {
        val startedAt = 1_795_320_900_000L
        // Phone clock 8s ahead of Firebase clock right after fresh login -> allowed.
        assertTrue(SessionEventGate.isPushWithinSessionWindow(sentAt = startedAt - 8_000L, startedAt = startedAt))
        // Exactly at tolerance boundary -> allowed.
        assertTrue(
            SessionEventGate.isPushWithinSessionWindow(
                sentAt = startedAt - SessionEventGate.PUSH_CLOCK_SKEW_TOLERANCE_MS,
                startedAt = startedAt
            )
        )
        // Queued 60s before login -> rejected.
        assertFalse(SessionEventGate.isPushWithinSessionWindow(sentAt = startedAt - 60_000L, startedAt = startedAt))
        // Live push after login -> allowed.
        assertTrue(SessionEventGate.isPushWithinSessionWindow(sentAt = startedAt + 5_000L, startedAt = startedAt))
    }

    @Test
    fun lockedScreenFallsBackToBackgroundOverlayEvenWhenForegroundFlagStale() {
        assertTrue(OrderBackgroundPresentation.visibleForAudio(foreground = true, interactive = true, keyguardLocked = false))
        assertFalse(OrderBackgroundPresentation.visibleForAudio(foreground = true, interactive = true, keyguardLocked = true))
        assertFalse(OrderBackgroundPresentation.visibleForAudio(foreground = true, interactive = false, keyguardLocked = false))
        assertFalse(OrderBackgroundPresentation.visibleForAudio(foreground = false, interactive = true, keyguardLocked = false))
    }

    @Test
    fun realtimeHubPreservesLogicalSubscribersAcrossCloseForLogout() {
        val before = AppRealtimeHub.activeLogicalSubscriberCount()
        val sub = AppRealtimeHub.subscribe("databases.test.collections.RideOrder.documents") {}
        try {
            assertEquals(before + 1, AppRealtimeHub.activeLogicalSubscriberCount())
            AppRealtimeHub.closeForLogout()
            // Logout must detach physical upstreams without wiping logical subscribers so
            // activity-scoped repositories (OrderRepository) re-attach on fresh login.
            assertEquals(before + 1, AppRealtimeHub.activeLogicalSubscriberCount())
        } finally {
            sub.close()
        }
        assertEquals(before, AppRealtimeHub.activeLogicalSubscriberCount())
    }
}
