package com.chris.mingalarpar.utils

import android.util.Log
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.chris.mingalarpar.core.backend.BackendRealtime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch

/**
 * App-wide realtime subscription multiplexer.
 *
 * - Foreground + active session: one upstream subscription per unique channel.
 * - Background or logged-out: all upstream subscriptions are detached while
 *   logical listener registrations remain intact so fresh login / foreground
 *   resume immediately re-attaches without leaving activity-scoped repositories
 *   (like OrderRepository / TripRepository) stranded on dead subscriptions.
 */
object AppRealtimeHub {
    private const val TAG = "AppRealtimeHub"
    private const val REFRESH_RECONNECT_THROTTLE_MS = 5_000L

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
        var upstream: BackendRealtime.Subscription? = null,
        var upstreamEpoch: String? = null
    )

    private val lock = Any()
    private val nextToken = AtomicLong(0L)
    private val channels = LinkedHashMap<String, ChannelState>()
    private val lifecycleStarted = AtomicBoolean(false)
    private val lastRefreshReconnectAtMs = AtomicLong(0L)
    private var logoutBlockedEpoch: String? = null

    fun subscribe(channel: String, listener: (Event) -> Unit): Subscription {
        require(channel.isNotBlank()) { "Realtime channel must not be blank" }
        ensureLifecycleObserver()

        val token = nextToken.incrementAndGet()
        synchronized(lock) {
            val state = channels.getOrPut(channel) { ChannelState() }
            state.listeners[token] = listener
            val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
            if (physicalAllowedLocked(epoch)) {
                attachUpstreamLocked(channel, state, epoch)
            }
        }
        return Subscription(channel, token)
    }

    /**
     * Detach physical upstreams for the outgoing session WITHOUT wiping logical listeners.
     * Activity-scoped repositories keep their subscriptions across logout -> fresh login
     * and automatically re-attach as soon as a new SessionEventGate epoch activates.
     */
    fun closeForLogout() {
        val subscriptions = synchronized(lock) {
            logoutBlockedEpoch = SessionEventGate.snapshot()?.epoch
            detachAllUpstreamsLocked()
        }
        subscriptions.forEach { subscription -> runCatching { subscription.close() } }
    }

    fun reconnectAll() {
        val toClose = synchronized(lock) { detachAllUpstreamsLocked() }
        toClose.forEach { subscription -> runCatching { subscription.close() } }
        reconcileUpstreams()
    }

    fun ensureAuthenticatedConnection() {
        val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
        if (epoch.isBlank()) return
        reconcileUpstreams()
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

    private fun ensureLifecycleObserver() {
        if (!lifecycleStarted.compareAndSet(false, true)) return

        AppCoroutineScopes.application.launch {
            SessionEventGate.sessionEpoch.collect { epoch ->
                synchronized(lock) {
                    if (epoch.isNotBlank() && logoutBlockedEpoch != null && logoutBlockedEpoch != epoch) {
                        logoutBlockedEpoch = null
                    }
                }
                reconcileUpstreams()
            }
        }
        AppCoroutineScopes.application.launch {
            AppSyncCoordinator.isForeground.collect {
                reconcileUpstreams()
            }
        }
        AppCoroutineScopes.application.launch {
            AppSyncCoordinator.refreshVersion.collect { version ->
                if (version <= 0L) return@collect
                val request = AppSyncCoordinator.lastRequest.value
                if (request.reconnectRealtime &&
                    AppSyncCoordinator.isForeground.value &&
                    SessionEventGate.isActive()
                ) {
                    val now = System.currentTimeMillis()
                    val previous = lastRefreshReconnectAtMs.get()
                    if (now - previous >= REFRESH_RECONNECT_THROTTLE_MS &&
                        lastRefreshReconnectAtMs.compareAndSet(previous, now)
                    ) {
                        reconnectAll()
                    }
                }
            }
        }
    }

    private fun physicalAllowedLocked(epoch: String): Boolean =
        epoch.isNotBlank() &&
            AppSyncCoordinator.isForeground.value &&
            SessionEventGate.isCurrent(epoch) &&
            logoutBlockedEpoch != epoch

    private fun reconcileUpstreams() {
        val toClose = synchronized(lock) {
            val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
            val allowed = physicalAllowedLocked(epoch)
            val closed = ArrayList<BackendRealtime.Subscription>()
            channels.forEach { (_, state) ->
                if (state.upstream != null && (!allowed || state.upstreamEpoch != epoch || state.listeners.isEmpty())) {
                    state.upstream?.let(closed::add)
                    state.upstream = null
                    state.upstreamEpoch = null
                }
            }
            if (allowed) {
                channels.forEach { (channel, state) ->
                    if (state.listeners.isNotEmpty() && state.upstream == null) {
                        attachUpstreamLocked(channel, state, epoch)
                    }
                }
            }
            closed
        }
        toClose.forEach { subscription ->
            runCatching { subscription.close() }
                .onFailure { Log.w(TAG, "Realtime upstream close failed", it) }
        }
    }

    private fun detachAllUpstreamsLocked(): List<BackendRealtime.Subscription> =
        channels.values.mapNotNull { state ->
            state.upstream?.also {
                state.upstream = null
                state.upstreamEpoch = null
            }
        }

    private fun attachUpstreamLocked(channel: String, state: ChannelState, epoch: String) {
        if (state.upstream != null || state.listeners.isEmpty()) return
        if (!physicalAllowedLocked(epoch)) return

        try {
            state.upstream = AppwriteClient.realtime.subscribe(channel) { event ->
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
            state.upstreamEpoch = epoch
            Log.d(
                TAG,
                "Attached upstream channel=$channel logical=${state.listeners.size} " +
                    "channels=${channels.size}"
            )
        } catch (e: Exception) {
            state.upstream = null
            state.upstreamEpoch = null
            Log.e(TAG, "Unable to attach upstream channel=$channel", e)
        }
    }

    private fun removeListener(channel: String, token: Long) {
        var upstreamToClose: BackendRealtime.Subscription? = null
        synchronized(lock) {
            val state = channels[channel] ?: return
            state.listeners.remove(token)
            if (state.listeners.isEmpty()) {
                upstreamToClose = state.upstream
                state.upstream = null
                state.upstreamEpoch = null
                channels.remove(channel)
            }
        }
        upstreamToClose?.let { subscription ->
            runCatching { subscription.close() }
                .onFailure { Log.w(TAG, "Realtime channel close failed for $channel", it) }
        }
    }
}
