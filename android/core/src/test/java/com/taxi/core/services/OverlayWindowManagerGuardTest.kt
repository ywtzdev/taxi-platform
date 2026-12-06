package com.taxi.core.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayWindowManagerGuardTest {

    private class FakeView(
        var attached: Boolean = true,
        val isCompose: Boolean = false
    )

    private class RecordingPlatform(
        var mainThread: Boolean = true
    ) : OverlayWindowManagerGuard.Platform {
        val events = mutableListOf<String>()
        val mainQueue = ArrayDeque<() -> Unit>()

        override fun isMainThread(): Boolean = mainThread

        override fun postToMain(action: () -> Unit) {
            events += "postToMain"
            mainQueue.addLast(action)
        }

        override fun isAttachedToWindow(view: Any): Boolean = (view as FakeView).attached

        override fun cancelAnimation(view: Any) {
            events += "cancelAnimation"
        }

        override fun disposeIfComposeView(view: Any) {
            if ((view as FakeView).isCompose) {
                events += "disposeComposition"
            }
        }

        override fun removeFromWindowManager(windowManager: Any, view: Any) {
            val v = view as FakeView
            v.attached = false
            events += "removeView"
        }

        override fun updateLayoutInWindowManager(windowManager: Any, view: Any, params: Any) {
            val v = view as FakeView
            assertTrue("updateViewLayout must only be called when attached", v.attached)
            events += "updateViewLayout"
        }

        fun drainMainQueue() {
            val previous = mainThread
            mainThread = true
            try {
                while (mainQueue.isNotEmpty()) {
                    mainQueue.removeFirst().invoke()
                }
            } finally {
                mainThread = previous
            }
        }
    }

    @Test
    fun removalIsIdempotentDisposesComposeBeforeDetachAndBlocksSubsequentUpdates() {
        val platform = RecordingPlatform(mainThread = true)
        val guard = OverlayWindowManagerGuard(platform)
        val wm = Any()
        val params = Any()
        val view = FakeView(attached = true, isCompose = true)

        guard.markAdded(view)
        assertTrue(guard.canUpdate(view))
        assertTrue(guard.updateLayoutIfAttached(wm, view, params))
        assertEquals(listOf("updateViewLayout"), platform.events)

        platform.events.clear()
        assertTrue(guard.removeViewSafely(wm, view))
        assertEquals(listOf("cancelAnimation", "disposeComposition", "removeView"), platform.events)
        assertTrue(guard.isRemoved(view))
        assertFalse(guard.canUpdate(view))

        // Second removal is a no-op; updates after removal are strictly rejected.
        platform.events.clear()
        assertFalse(guard.removeViewSafely(wm, view))
        assertFalse(guard.updateLayoutIfAttached(wm, view, params))
        assertTrue(platform.events.isEmpty())
    }

    @Test
    fun removalStillRemovesAViewAddedThisFrameButNotYetAttached() {
        val platform = RecordingPlatform(mainThread = true)
        val guard = OverlayWindowManagerGuard(platform)
        val wm = Any()
        val view = FakeView(attached = false, isCompose = true)

        guard.markAdded(view)
        assertFalse(guard.canUpdate(view))
        assertFalse(guard.updateLayoutIfAttached(wm, view, Any()))
        assertTrue(guard.removeViewSafely(wm, view))
        // Skipping removeView here would leave the overlay window on screen once it attaches.
        assertEquals(listOf("cancelAnimation", "disposeComposition", "removeView"), platform.events)
    }

    @Test
    fun offMainThreadRemovalPostsToMainAndBlocksStaleQueuedUpdates() {
        val platform = RecordingPlatform(mainThread = false)
        val guard = OverlayWindowManagerGuard(platform)
        val wm = Any()
        val params = Any()
        val view = FakeView(attached = true, isCompose = false)

        guard.markAdded(view)
        // Queue a layout update from background, then remove before the main queue drains.
        assertTrue(guard.updateLayoutIfAttached(wm, view, params))
        assertTrue(guard.removeViewSafely(wm, view))
        assertFalse("Duplicate off-main removal must be idempotent", guard.removeViewSafely(wm, view))
        assertEquals(listOf("postToMain", "postToMain"), platform.events)

        platform.events.clear()
        platform.drainMainQueue()
        // The earlier queued update sees isRemoved(view) == true and skips updateViewLayout.
        assertEquals(listOf("cancelAnimation", "removeView"), platform.events)
        assertFalse(view.attached)
    }
}
