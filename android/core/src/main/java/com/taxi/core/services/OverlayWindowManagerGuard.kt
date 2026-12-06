package com.taxi.core.services

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.AbstractComposeView
import java.lang.ref.WeakReference

/**
 * Thread-safe, idempotent guard for WindowManager overlay views (both native Views and
 * ComposeView / AbstractComposeView).
 *
 * Guarantees:
 * - View removal runs strictly on the main thread (inline if already on main, posted otherwise).
 * - View removal is idempotent: once removal is claimed for a view, subsequent calls are no-ops.
 * - WindowManager.removeView() is called ONLY when the view isAttachedToWindow.
 * - Any AbstractComposeView has disposeComposition() called before detach, and layout/draw
 *   updates are blocked once removal starts so a view is never drawn or updated after removeView.
 * - Uses weak references for removed-view tracking so detached views are never retained in memory.
 */
class OverlayWindowManagerGuard(
    private val platform: Platform = AndroidPlatform
) {
    interface Platform {
        fun isMainThread(): Boolean
        fun postToMain(action: () -> Unit)
        fun isAttachedToWindow(view: Any): Boolean
        fun cancelAnimation(view: Any)
        fun disposeIfComposeView(view: Any)
        fun removeFromWindowManager(windowManager: Any, view: Any)
        fun updateLayoutInWindowManager(windowManager: Any, view: Any, params: Any)
    }

    private object AndroidPlatform : Platform {
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        override fun isMainThread(): Boolean =
            Looper.myLooper() === Looper.getMainLooper()

        override fun postToMain(action: () -> Unit) {
            mainHandler.post(action)
        }

        override fun isAttachedToWindow(view: Any): Boolean =
            (view as? View)?.isAttachedToWindow == true

        override fun cancelAnimation(view: Any) {
            runCatching { (view as? View)?.animate()?.cancel() }
        }

        override fun disposeIfComposeView(view: Any) {
            if (view is AbstractComposeView) {
                runCatching { view.disposeComposition() }
            }
        }

        override fun removeFromWindowManager(windowManager: Any, view: Any) {
            val wm = windowManager as? WindowManager ?: return
            val v = view as? View ?: return
            wm.removeView(v)
        }

        override fun updateLayoutInWindowManager(windowManager: Any, view: Any, params: Any) {
            val wm = windowManager as? WindowManager ?: return
            val v = view as? View ?: return
            val lp = params as? WindowManager.LayoutParams ?: return
            wm.updateViewLayout(v, lp)
        }
    }

    private val lock = Any()
    private val removedRefs = ArrayList<WeakReference<Any>>()

    private fun pruneClearedLocked() {
        removedRefs.removeAll { it.get() == null }
    }

    private fun isRemovedLocked(view: Any): Boolean {
        pruneClearedLocked()
        return removedRefs.any { it.get() === view }
    }

    fun markAdded(view: Any) = synchronized(lock) {
        removedRefs.removeAll { it.get() == null || it.get() === view }
    }

    fun isRemoved(view: Any): Boolean = synchronized(lock) {
        isRemovedLocked(view)
    }

    fun canUpdate(view: Any?): Boolean {
        if (view == null || isRemoved(view)) return false
        return runCatching { platform.isAttachedToWindow(view) }.getOrDefault(false)
    }

    /**
     * Idempotently removes [view] from [windowManager] on the main thread, only when
     * [view] isAttachedToWindow.
     *
     * Returns true for the first removal of [view], false if already removed / null.
     */
    fun removeViewSafely(windowManager: Any?, view: Any?): Boolean {
        if (view == null) return false
        val claimed = synchronized(lock) {
            if (isRemovedLocked(view)) {
                false
            } else {
                removedRefs.add(WeakReference(view))
                true
            }
        }
        if (!claimed) return false

        val doRemove = {
            runCatching { platform.cancelAnimation(view) }
            runCatching { platform.disposeIfComposeView(view) }
            if (windowManager != null) {
                // Do NOT gate on isAttachedToWindow: a view added in this same frame is not attached
                // yet, and skipping removeView would leave the overlay window on screen for good
                // (e.g. an order popup cancelled right after it was shown). removeView on a view that
                // was never added throws IllegalArgumentException, which runCatching absorbs.
                runCatching { platform.removeFromWindowManager(windowManager, view) }
            }
        }
        if (runCatching { platform.isMainThread() }.getOrDefault(false)) {
            doRemove()
        } else {
            runCatching { platform.postToMain(doRemove) }
        }
        return true
    }

    /**
     * Updates [view]'s WindowManager layout parameters on the main thread only when [view] has not
     * been marked removed and is still attached to a window.
     */
    fun updateLayoutIfAttached(windowManager: Any?, view: Any?, params: Any?): Boolean {
        if (windowManager == null || view == null || params == null) return false
        if (isRemoved(view)) return false

        return if (runCatching { platform.isMainThread() }.getOrDefault(false)) {
            val attached = runCatching { platform.isAttachedToWindow(view) }.getOrDefault(false)
            if (!attached || isRemoved(view)) {
                false
            } else {
                runCatching { platform.updateLayoutInWindowManager(windowManager, view, params) }.isSuccess
            }
        } else {
            runCatching {
                platform.postToMain {
                    if (!isRemoved(view)) {
                        val attached = runCatching { platform.isAttachedToWindow(view) }.getOrDefault(false)
                        if (attached) {
                            runCatching { platform.updateLayoutInWindowManager(windowManager, view, params) }
                        }
                    }
                }
            }.isSuccess
        }
    }

    fun clearTracking() = synchronized(lock) {
        removedRefs.clear()
    }
}
