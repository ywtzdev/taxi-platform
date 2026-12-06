package com.christayza.pickuptaxi.utils

import android.util.Log
import io.appwrite.models.RealtimeSubscription
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * App-wide realtime subscription multiplexer.
 *
 *
 * Logical listener bookkeeping stays synchronized and fast. Physical Appwrite
 * subscribe/close operations are owned by one IO actor so SDK subscription
 * collections are never opened/closed concurrently and no socket operation runs
 * while the app registry monitor is held.
 */
object AppRealtimeHub {
    private const val TAG = "AppRealtimeHub"
    private const val AUTO_RECONNECT_THROTTLE_MS = 5_000L
    private val RETRY_DELAYS_MS = longArrayOf(3_000L, 6_000L, 12_000L, 20_000L)

    data class Event(
        val payload: Any?,
        val events: List<String>
    )

    class Subscription internal constructor(
        private val channel: String,
        private val token: Long
    ) {
        private val closed = AtomicBoolean(false)

        fun close() {
            if (closed.compareAndSet(false, true)) {
                removeListener(channel, token)
            }
        }
    }

    private data class ChannelState(
        val listeners: LinkedHashMap<Long, (Event) -> Unit> = LinkedHashMap(),
        var upstream: RealtimeSubscription? = null,
        var upstreamEpoch: String? = null
    )

    private val lock = Any()
    private val nextToken = AtomicLong(0L)
    private val channels = LinkedHashMap<String, ChannelState>()
    private val retiredUpstreams = ArrayList<RealtimeSubscription>()
    private val lifecycleStarted = AtomicBoolean(false)
    private val upstreamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val reconcileSignal = Channel<Unit>(Channel.CONFLATED)
    private var logoutBlockedEpoch: String? = null
    @Volatile private var authenticatedEpoch: String? = null
    private val lastAutoReconnectAt = AtomicLong(0L)
    private var retryJob: Job? = null
    private var retryAttempt: Int = 0

    init {
        upstreamScope.launch {
            for (ignored in reconcileSignal) {
                reconcilePhysicalUpstreams()
            }
        }
    }

    fun subscribe(channel: String, listener: (Event) -> Unit): Subscription {
        require(channel.isNotBlank()) { "Realtime channel must not be blank" }
        ensureLifecycleObserver()

        val token = nextToken.incrementAndGet()
        synchronized(lock) {
            val state = channels.getOrPut(channel) { ChannelState() }
            state.listeners[token] = listener
        }
        requestReconcile()
        return Subscription(channel, token)
    }

    fun activeLogicalSubscriberCount(): Int = synchronized(lock) {
        channels.values.sumOf { it.listeners.size }
    }

    fun activeChannelCount(): Int = synchronized(lock) {
        channels.count { it.value.listeners.isNotEmpty() }
    }

    fun activeUpstreamSubscriptionCount(): Int = synchronized(lock) {
        channels.count { it.value.upstream != null }
    }

    fun hasActiveUpstream(channel: String): Boolean = synchronized(lock) {
        channels[channel]?.upstream != null
    }

    private fun ensureLifecycleObserver() {
        if (!lifecycleStarted.compareAndSet(false, true)) return

        upstreamScope.launch {
            SessionEventGate.sessionEpoch.collect { epoch ->
                synchronized(lock) {
                    if (epoch.isNotBlank() && logoutBlockedEpoch != null && logoutBlockedEpoch != epoch) {
                        logoutBlockedEpoch = null
                    }
                    if (epoch.isBlank()) {
                        cancelRetryLocked()
                    }
                }
                requestReconcile()
            }
        }
        upstreamScope.launch {
            AppSyncCoordinator.isForeground.collect { foreground ->
                if (!foreground) {
                    synchronized(lock) { cancelRetryLocked() }
                }
                requestReconcile()
            }
        }
        upstreamScope.launch {
            AppSyncCoordinator.refreshVersion.collect { version ->
                if (version <= 0L) return@collect
                val request = AppSyncCoordinator.lastRequest.value
                if (
                    request.reconnectRealtime &&
                    AppSyncCoordinator.isForeground.value &&
                    SessionEventGate.isActive()
                ) {
                    val now = System.currentTimeMillis()
                    val previous = lastAutoReconnectAt.get()
                    if (
                        now - previous >= AUTO_RECONNECT_THROTTLE_MS &&
                        lastAutoReconnectAt.compareAndSet(previous, now)
                    ) {
                        Log.d(TAG, "Auto-reconnecting realtime for reason=${request.reason}")
                        reconnectAll()
                    }
                }
            }
        }
    }

    fun closeForLogout() {
        synchronized(lock) {
            logoutBlockedEpoch = SessionEventGate.snapshot()?.epoch
            authenticatedEpoch = null
            cancelRetryLocked()
            retireAllUpstreamsLocked()
        }
        requestReconcile()
    }

    /**
     * Close every physical subscription and open it again. The server identifies a
     * realtime socket by the session token sent when the socket opens. At login the socket could open a moment
     * before the session token existed, so it stayed anonymous and no order arrived until the app was restarted.
     * Called once the login session is ready.
     */
    fun reconnectAll() {
        synchronized(lock) {
            authenticatedEpoch = null
            cancelRetryLocked()
            retireAllUpstreamsLocked()
        }
        requestReconcile()
    }

    /**
     * Ensures every active logical channel has an authenticated physical upstream for the
     * current session epoch without thrashing a socket that was already opened authenticated.
     */
    fun ensureAuthenticatedConnection() {
        val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
        if (epoch.isBlank()) return
        val needsReset = synchronized(lock) {
            authenticatedEpoch != epoch && channels.values.any { it.upstream != null }
        }
        if (needsReset) {
            reconnectAll()
        } else {
            requestReconcile()
        }
    }

    private fun cancelRetryLocked() {
        retryJob?.cancel()
        retryJob = null
        retryAttempt = 0
    }

    private fun scheduleReconcileRetry() {
        synchronized(lock) {
            if (retryJob?.isActive == true) return
            val delayMs = RETRY_DELAYS_MS[retryAttempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
            retryAttempt = (retryAttempt + 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)
            Log.w(TAG, "Scheduling realtime attach retry in ${delayMs}ms (attempt=$retryAttempt)")
            retryJob = upstreamScope.launch {
                delay(delayMs)
                synchronized(lock) { retryJob = null }
                val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
                if (physicalAllowed(epoch)) {
                    requestReconcile()
                } else {
                    synchronized(lock) { retryAttempt = 0 }
                }
            }
        }
    }

    private fun retireAllUpstreamsLocked() {
        channels.values.forEach { state ->
            state.upstream?.let(retiredUpstreams::add)
            state.upstream = null
            state.upstreamEpoch = null
        }
    }

    private fun requestReconcile() {
        reconcileSignal.trySend(Unit)
    }

    private fun physicalAllowed(epoch: String): Boolean {
        if (epoch.isBlank()) return false
        if (!AppSyncCoordinator.isForeground.value || !SessionEventGate.isCurrent(epoch)) return false
        return synchronized(lock) { logoutBlockedEpoch != epoch }
    }

    private suspend fun reconcilePhysicalUpstreams() {
        val failedChannels = HashSet<String>()
        while (true) {
            val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
            val allowed = physicalAllowed(epoch)

            val toClose = synchronized(lock) {
                channels.values.forEach { state ->
                    if (
                        state.upstream != null &&
                        (!allowed || state.upstreamEpoch != epoch || state.listeners.isEmpty())
                    ) {
                        state.upstream?.let(retiredUpstreams::add)
                        state.upstream = null
                        state.upstreamEpoch = null
                    }
                }
                retiredUpstreams.toList().also { retiredUpstreams.clear() }
            }
            toClose.forEach(::closePhysicalSafely)

            if (!allowed) {
                synchronized(lock) { cancelRetryLocked() }
                return
            }

            val candidate = synchronized(lock) {
                channels.entries.firstOrNull {
                    it.key !in failedChannels &&
                        it.value.listeners.isNotEmpty() &&
                        it.value.upstream == null
                }?.let { it.key to it.value }
            }
            if (candidate == null) {
                if (failedChannels.isNotEmpty()) {
                    scheduleReconcileRetry()
                } else {
                    synchronized(lock) { cancelRetryLocked() }
                }
                return
            }

            if (authenticatedEpoch != epoch) {
                val token = runCatching {
                    com.christayza.pickuptaxi.core.backend.V39BackendSession.requireToken()
                }.getOrNull().orEmpty()
                if (token.isBlank()) {
                    // Retry with bounded backoff instead of leaving channels permanently dead.
                    scheduleReconcileRetry()
                    return
                }
                authenticatedEpoch = epoch
            }

            val channel = candidate.first
            val state = candidate.second
            val subscription = openPhysicalSafely(channel, epoch)
            if (subscription == null) {
                failedChannels.add(channel)
                continue
            }

            val keep = synchronized(lock) {
                val live = channels[channel]
                if (
                    live === state &&
                    live.listeners.isNotEmpty() &&
                    live.upstream == null &&
                    physicalAllowedLocked(epoch)
                ) {
                    live.upstream = subscription
                    live.upstreamEpoch = epoch
                    true
                } else {
                    false
                }
            }

            if (!keep) {
                closePhysicalSafely(subscription)
            } else {
                val counts = synchronized(lock) {
                    state.listeners.size to channels.size
                }
                Log.d(
                    TAG,
                    "Attached upstream channel=$channel logical=${counts.first} channels=${counts.second}"
                )
            }
        }
    }

    private fun physicalAllowedLocked(epoch: String): Boolean =
        epoch.isNotBlank() &&
            AppSyncCoordinator.isForeground.value &&
            SessionEventGate.isCurrent(epoch) &&
            logoutBlockedEpoch != epoch

    private fun openPhysicalSafely(channel: String, epoch: String): RealtimeSubscription? = try {
        AppwriteClient.realtime.subscribe(channel) { event ->
            if (!SessionEventGate.isCurrent(epoch)) return@subscribe
            val signal = Event(
                payload = event.payload,
                events = event.events.toList()
            )
            val callbacks = synchronized(lock) {
                channels[channel]?.listeners?.values?.toList().orEmpty()
            }
            callbacks.forEach { callback ->
                runCatching { SessionEventGate.runIfCurrent(epoch) { callback(signal) } }
                    .onFailure { Log.e(TAG, "Realtime listener failed for $channel", it) }
            }
        }
    } catch (error: Exception) {
        Log.e(TAG, "Unable to attach upstream channel=$channel", error)
        null
    }

    private fun closePhysicalSafely(subscription: RealtimeSubscription) {
        runCatching { subscription.close() }
            .onFailure { Log.w(TAG, "Realtime upstream close failed", it) }
    }

    private fun removeListener(channel: String, token: Long) {
        synchronized(lock) {
            val state = channels[channel] ?: return
            state.listeners.remove(token)
            if (state.listeners.isEmpty()) {
                state.upstream?.let(retiredUpstreams::add)
                state.upstream = null
                state.upstreamEpoch = null
                channels.remove(channel)
            }
        }
        requestReconcile()
    }
}
