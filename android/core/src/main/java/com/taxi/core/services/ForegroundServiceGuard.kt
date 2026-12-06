package com.taxi.core.services

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Shared foreground-service eligibility and lifecycle rules across Android 8–16 (API 26–36).
 *
 * Prevents:
 * - ForegroundServiceDidNotStartInTimeException caused by startForegroundService() + stopService()
 *   races or early returns in onStartCommand() before startForeground().
 * - RemoteServiceException when a second startForegroundService() does not receive a matching
 *   startForeground() call.
 * - SecurityException / ForegroundServiceStartNotAllowedException when starting a location FGS
 *   without location permission or from background on API 31+.
 */
object ForegroundServicePolicy {
    fun hasLocationPermission(context: Context): Boolean {
        val appCtx = context.applicationContext
        return ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Android 12 (API 31) and newer forbid starting a new location foreground service from
     * background unless an eligible location foreground service is already active.
     * Location permission is also required before starting any location FGS.
     */
    fun canStartLocationFgs(
        sdkInt: Int,
        isAppForeground: Boolean,
        isTargetAlreadyRunning: Boolean,
        isOtherLocationFgsRunning: Boolean,
        hasLocationPermission: Boolean = true
    ): Boolean {
        if (!hasLocationPermission) return false
        if (isTargetAlreadyRunning) return false
        if (sdkInt >= Build.VERSION_CODES.S) {
            return isAppForeground || isOtherLocationFgsRunning
        }
        return true
    }

    /**
     * Never call Context.stopService() while a startForegroundService() launch is still pending.
     * Doing so can destroy the service before startForeground(), violating Android's FGS contract.
     */
    fun shouldCallStopService(
        hasActiveInstance: Boolean,
        isStartPending: Boolean
    ): Boolean = !isStartPending && hasActiveInstance
}

/**
 * Thread-safe per-service state machine enforcing the Android FGS contract:
 *  - [beginStart] tracks in-flight startForegroundService() promises before launch.
 *  - [requestStop] never calls stopService() while a start promise is pending; instead it marks
 *    stop-after-promote so [onStartCommandPromoteFirst] promotes first, re-checks eligibility,
 *    and calls stopSelf(startId) cleanly.
 *  - [onStartCommandPromoteFirst] ALWAYS promotes FIRST before any early return or stopSelf().
 */
class ForegroundServiceLifecycleGuard<S : Any>(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pendingTimeoutMs: Long = DEFAULT_PENDING_TIMEOUT_MS
) {
    enum class StartDecision {
        DENIED,
        ALREADY_RUNNING,
        LAUNCH_FGS
    }

    enum class CommandDecision {
        PROCEED,
        WAIT_FOR_NEXT_START,
        STOP_SELF
    }

    sealed class StopAction<out S : Any> {
        data object DeferUntilPromoted : StopAction<Nothing>()
        data class StopSelf<S : Any>(val service: S, val startId: Int) : StopAction<S>()
        data object NoOp : StopAction<Nothing>()
    }

    private val lock = Any()
    private var activeService: S? = null
    private var inFlightStartPromises: Int = 0
    private var lastPendingStartAtMs: Long = 0L
    private var stopRequested: Boolean = false
    private var stopping: Boolean = false
    private var launchedWhileStopping: Boolean = false
    private var promoted: Boolean = false
    private var latestStartId: Int = 0

    private fun reapStalePendingLocked() {
        if (inFlightStartPromises > 0 && activeService == null &&
            clockMs() - lastPendingStartAtMs > pendingTimeoutMs
        ) {
            inFlightStartPromises = 0
            launchedWhileStopping = false
        }
    }

    fun beginStart(
        eligible: Boolean,
        allowWhenAlreadyRunning: Boolean = false
    ): StartDecision = synchronized(lock) {
        reapStalePendingLocked()
        if (!eligible) return StartDecision.DENIED
        stopRequested = false
        if (!allowWhenAlreadyRunning && (inFlightStartPromises > 0 || (activeService != null && !stopping))) {
            return StartDecision.ALREADY_RUNNING
        }
        if (stopping) {
            launchedWhileStopping = true
            stopping = false
        }
        inFlightStartPromises += 1
        lastPendingStartAtMs = clockMs()
        StartDecision.LAUNCH_FGS
    }

    fun onStartLaunchFailed() = synchronized(lock) {
        if (inFlightStartPromises > 0) inFlightStartPromises -= 1
        if (inFlightStartPromises == 0 && launchedWhileStopping) {
            stopping = true
            launchedWhileStopping = false
        }
    }

    fun onServiceCreated(service: S, promotedInOnCreate: Boolean = false) = synchronized(lock) {
        activeService = service
        if (promotedInOnCreate) promoted = true
    }

    /**
     * Always invokes [promote] FIRST (before checking [stopRequested] or [isStillEligible]),
     * guaranteeing every startForegroundService() delivery calls startForeground() on every path.
     * Re-checks [isStillEligible] AFTER promotion and directs the caller to stopSelf(startId)
     * whenever promotion failed, stop was requested, or eligibility lapsed (e.g. logout or
     * revoked permission between start() and onStartCommand()).
     */
    fun onStartCommandPromoteFirst(
        service: S,
        startId: Int,
        promote: () -> Boolean,
        isStillEligible: () -> Boolean
    ): CommandDecision {
        val promotedNow = runCatching { promote() }.getOrDefault(false)
        val shouldStopAfterPromote: Boolean
        val effectivePromoted: Boolean
        synchronized(lock) {
            activeService = service
            latestStartId = startId
            if (promotedNow) promoted = true
            effectivePromoted = promotedNow || promoted
            if (inFlightStartPromises > 0) inFlightStartPromises -= 1
            launchedWhileStopping = false
            shouldStopAfterPromote = stopRequested
            if (!effectivePromoted) {
                stopping = true
            }
        }
        if (!effectivePromoted) {
            return CommandDecision.STOP_SELF
        }
        val eligibleNow = runCatching { isStillEligible() }.getOrDefault(false)
        synchronized(lock) {
            val moreStartsInFlight = inFlightStartPromises > 0
            val stopNow = shouldStopAfterPromote || stopRequested || !eligibleNow
            if (stopNow) {
                if (moreStartsInFlight) {
                    return CommandDecision.WAIT_FOR_NEXT_START
                }
                stopping = true
                return CommandDecision.STOP_SELF
            }
            stopping = false
            return CommandDecision.PROCEED
        }
    }

    /**
     * Never authorizes Context.stopService() while a startForegroundService() launch is in flight
     * or while the service has not been promoted yet.
     * Marks the guard as stopping when returning [StopAction.StopSelf] so a start() arriving before
     * onDestroy() can launch and keep/recreate the service with stopSelf(latestStartId).
     */
    fun requestStop(): StopAction<S> = synchronized(lock) {
        reapStalePendingLocked()
        stopRequested = true
        val running = activeService
        if (inFlightStartPromises > 0) {
            return StopAction.DeferUntilPromoted
        }
        if (running != null) {
            return if (promoted && latestStartId > 0) {
                stopping = true
                StopAction.StopSelf(running, latestStartId)
            } else {
                StopAction.DeferUntilPromoted
            }
        }
        StopAction.NoOp
    }

    /**
     * Checked on the main thread right before calling service.stopSelf(startId) from a posted
     * [StopAction.StopSelf]: skips the stop if a newer start superseded it before execution.
     */
    fun shouldExecuteStop(service: S, startId: Int): Boolean = synchronized(lock) {
        activeService === service &&
            stopping &&
            stopRequested &&
            inFlightStartPromises == 0 &&
            latestStartId == startId
    }

    /**
     * Marks the active service as stopping when it initiates stopSelf(startId) internally
     * (e.g. idle completion or ACTION_STOP), allowing a start() before onDestroy() to launch.
     */
    fun markStopping(service: S? = null) = synchronized(lock) {
        if (service == null || activeService === service) {
            stopping = true
        }
    }

    /**
     * Restores active state if a conditional stopSelf() chose not to stop (e.g. active meter
     * tracking or stopSelfResult(startId) == false).
     */
    fun cancelStoppingIfActive(service: S, startId: Int) = synchronized(lock) {
        if (activeService === service && latestStartId == startId && inFlightStartPromises == 0) {
            stopping = false
            stopRequested = false
        }
    }

    fun onServiceDestroyed(service: S): Boolean = synchronized(lock) {
        if (activeService === service) {
            activeService = null
            promoted = false
            stopping = false
            launchedWhileStopping = false
            latestStartId = 0
            // Preserve inFlightStartPromises if beginStart() already launched during stop->start
            // before this old instance's onDestroy() ran.
            true
        } else {
            false
        }
    }

    fun currentService(): S? = synchronized(lock) { activeService }
    fun activePromotedService(): S? = synchronized(lock) {
        if (activeService != null && promoted && !stopping && !stopRequested && inFlightStartPromises == 0) {
            activeService
        } else {
            null
        }
    }
    fun latestStartId(): Int = synchronized(lock) { latestStartId }
    fun isStopping(): Boolean = synchronized(lock) { stopping }
    fun isRunningOrPending(): Boolean = synchronized(lock) {
        reapStalePendingLocked()
        (activeService != null && !stopping) || inFlightStartPromises > 0
    }
    fun hasPendingStart(): Boolean = synchronized(lock) {
        reapStalePendingLocked()
        inFlightStartPromises > 0
    }
    fun isPromoted(): Boolean = synchronized(lock) { promoted }
    fun isStopRequested(): Boolean = synchronized(lock) { stopRequested }

    fun resetForTest() = synchronized(lock) {
        activeService = null
        inFlightStartPromises = 0
        lastPendingStartAtMs = 0L
        stopRequested = false
        stopping = false
        launchedWhileStopping = false
        promoted = false
        latestStartId = 0
    }

    companion object {
        const val DEFAULT_PENDING_TIMEOUT_MS: Long = 15_000L
    }
}
