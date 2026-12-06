package com.chris.mingalarpar.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MingalarparAppRunningWakeLockTest {

    /**
     * Accurately mirrors Android PowerManager.WakeLock reference-counting behavior:
     * reference-counted by default (count increments on every acquire, decrements by 1 on release);
     * when setReferenceCounted(false), repeated acquires keep count at 1 and a single release clears it.
     */
    private class FakeAndroidWakeLock : AppRunningService.WakeLockHandle {
        var referenceCounted: Boolean = true
            private set
        var refCount: Int = 0
            private set
        val recordedTimeouts = mutableListOf<Long>()
        var releaseCalls: Int = 0
            private set

        override val isHeld: Boolean
            get() = refCount > 0

        override fun setReferenceCounted(value: Boolean) {
            referenceCounted = value
        }

        override fun acquire(timeoutMs: Long) {
            recordedTimeouts += timeoutMs
            refCount = if (referenceCounted) refCount + 1 else 1
        }

        override fun release() {
            releaseCalls += 1
            if (referenceCounted) {
                if (refCount > 0) refCount -= 1
            } else {
                refCount = 0
            }
        }
    }

    @Test
    fun nonReferenceCountedWakeLockRenewedManyTimesReleasesCleanlyOnDestroy() {
        val fakeLock = FakeAndroidWakeLock()
        val controller = AppRunningService.ServiceWakeLockController()

        controller.attach(fakeLock)
        assertFalse("WakeLock must be configured non-reference-counted immediately", fakeLock.referenceCounted)

        // Initial acquire + 60 watchdog renewals (10 minutes of 10 s renewals).
        assertTrue(controller.renew())
        repeat(60) {
            assertTrue(controller.renew())
            assertTrue(fakeLock.isHeld)
            assertEquals(1, fakeLock.refCount)
        }
        assertEquals(61, fakeLock.recordedTimeouts.size)
        assertTrue(fakeLock.recordedTimeouts.all { it == AppRunningService.WAKELOCK_TIMEOUT_MS })

        // Single release in onDestroy must leave nothing held.
        controller.release()
        assertFalse("WakeLock must not remain held after release", fakeLock.isHeld)
        assertEquals(0, fakeLock.refCount)
        assertEquals(1, fakeLock.releaseCalls)

        // Redundant release is a safe no-op.
        controller.release()
        assertEquals(1, fakeLock.releaseCalls)
    }

    @Test
    fun lateWatchdogRenewalAfterDestroyReleaseCannotReAcquireWakeLock() {
        val fakeLock = FakeAndroidWakeLock()
        val controller = AppRunningService.ServiceWakeLockController()

        controller.attach(fakeLock)
        assertTrue(controller.renew())
        controller.release()
        assertFalse(fakeLock.isHeld)

        // Simulates an in-flight IO watchdog coroutine firing renew() right after onDestroy().
        assertFalse(controller.renew())
        assertFalse("WakeLock must never be re-acquired after release", fakeLock.isHeld)
        assertEquals(0, fakeLock.refCount)
    }
}
