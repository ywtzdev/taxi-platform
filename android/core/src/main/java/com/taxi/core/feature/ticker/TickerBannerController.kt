package com.taxi.core.feature.ticker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared public ticker state machine used by both apps.
 *
 * Deliberately independent of SessionEventGate and AppSyncCoordinator.publish:
 * - Restores `TICKER_BANNER_CACHE_V1` synchronously on start (including cached Off).
 * - Refreshes via public `TICKER_BANNER_GET` on start, every foreground entry,
 *   un-gated `networkAvailableVersion` increments, and every 60 s while in foreground.
 * - Stops polling immediately on background.
 * - Enforces monotonic version ordering across HTTP polls, saves, and realtime payloads.
 * - Preserves cached state on errors and never surfaces error UI to end users.
 */
class TickerBannerController(
    private val scope: CoroutineScope,
    private val readCache: () -> String?,
    private val writeCache: (String) -> Unit,
    private val fetchRemote: suspend () -> TickerBannerState,
    private val isForegroundFlow: StateFlow<Boolean>,
    private val networkAvailableVersionFlow: StateFlow<Long>,
    private val pollIntervalMs: Long = TickerBannerPolicy.POLL_INTERVAL_MS
) {
    private val stateLock = Any()
    private val started = AtomicBoolean(false)
    private val jobsLock = Any()

    private val _state = MutableStateFlow(TickerBannerState())
    val state: StateFlow<TickerBannerState> = _state.asStateFlow()

    private var foregroundObserverJob: Job? = null
    private var networkObserverJob: Job? = null
    private var pollJob: Job? = null
    private var initialRefreshJob: Job? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        hydrateFromCache()

        synchronized(jobsLock) {
            initialRefreshJob = scope.launch { refreshNow() }
            foregroundObserverJob = scope.launch {
                var initialized = false
                isForegroundFlow.collect { foreground ->
                    if (foreground) {
                        startForegroundPollingLocked()
                        if (initialized) {
                            launch { refreshNow() }
                        }
                    } else {
                        stopForegroundPollingLocked()
                    }
                    initialized = true
                }
            }
            networkObserverJob = scope.launch {
                var lastSeen = networkAvailableVersionFlow.value
                networkAvailableVersionFlow.collect { version ->
                    if (version > lastSeen) {
                        lastSeen = version
                        launch { refreshNow() }
                    }
                }
            }
        }
    }

    fun hydrateFromCache(): TickerBannerState {
        val cached = runCatching { TickerBannerPolicy.fromCacheJson(readCache()) }.getOrNull()
        if (cached != null) {
            synchronized(stateLock) {
                if (TickerBannerPolicy.shouldApplyIncoming(_state.value, cached)) {
                    _state.value = cached
                }
            }
        }
        return _state.value
    }

    suspend fun refreshNow(): TickerBannerState {
        return try {
            val fetched = fetchRemote()
            applyServerState(fetched)
            _state.value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Keep cached state intact; never show an error UI on passive banner fetch failure.
            _state.value
        }
    }

    suspend fun refreshOrThrow(): TickerBannerState {
        val fetched = fetchRemote()
        applyServerState(fetched)
        return _state.value
    }

    fun applyServerState(incoming: TickerBannerState): Boolean {
        return synchronized(stateLock) {
            if (!TickerBannerPolicy.shouldApplyIncoming(_state.value, incoming)) {
                false
            } else {
                // Persist before publishing _state so cache stays monotonic with stateLock and
                // any observer that sees the updated state version is guaranteed cache write ran.
                runCatching { writeCache(TickerBannerPolicy.toCacheJson(incoming)) }
                _state.value = incoming
                true
            }
        }
    }

    fun onRealtimePayload(payload: Any?): Boolean {
        val parsed = TickerBannerPolicy.parseRealtimePayload(payload) ?: return false
        return applyServerState(parsed)
    }

    fun replaceStateForDebug(overrideState: TickerBannerState, persistToCache: Boolean = false) {
        synchronized(stateLock) {
            if (persistToCache) {
                runCatching { writeCache(TickerBannerPolicy.toCacheJson(overrideState)) }
            }
            _state.value = overrideState
        }
    }

    fun isPollingActive(): Boolean = synchronized(jobsLock) { pollJob?.isActive == true }

    fun stop() {
        synchronized(jobsLock) {
            initialRefreshJob?.cancel()
            foregroundObserverJob?.cancel()
            networkObserverJob?.cancel()
            pollJob?.cancel()
            initialRefreshJob = null
            foregroundObserverJob = null
            networkObserverJob = null
            pollJob = null
        }
        started.set(false)
    }

    private fun startForegroundPollingLocked() {
        synchronized(jobsLock) {
            if (pollJob?.isActive == true) return
            pollJob = scope.launch {
                while (isActive) {
                    delay(pollIntervalMs)
                    if (!isForegroundFlow.value) break
                    refreshNow()
                }
            }
        }
    }

    private fun stopForegroundPollingLocked() {
        synchronized(jobsLock) {
            pollJob?.cancel()
            pollJob = null
        }
    }
}
