package com.chris.mingalarpar.core.backend

import com.chris.mingalarpar.TaxiApp
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/** One authenticated socket per app process. No SDK static sockets/cookies/reflection. */
class BackendRealtime {
    data class Event(val payload: Any?, val events: List<String>)
    class Subscription(private val onClose: () -> Unit) {
        private val closed = AtomicBoolean()
        fun close() { if (closed.compareAndSet(false, true)) onClose() }
    }
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val listeners = linkedMapOf<Long, Pair<String, (Event) -> Unit>>()
    private var next = 0L
    private var revision = 0L
    private var failures = 0
    private var needsRecoveryRefresh = false
    private var socket: WebSocket? = null
    private var pending: Job? = null
    private var inbound: OrderedRealtimeInbox? = null
    fun subscribe(channel: String, callback: (Event) -> Unit): Subscription {
        val id = synchronized(lock) {
            val hadChannel = listeners.values.any { it.first == channel }
            val nextId = ++next
            listeners[nextId] = channel to callback
            if (!hadChannel || (socket == null && pending == null)) {
                reconnectLocked(75, isChannelUpdate = true)
            }
            nextId
        }
        return Subscription {
            synchronized(lock) {
                val removed = listeners.remove(id)
                if (removed != null) {
                    val stillSubscribed = listeners.values.any { it.first == removed.first }
                    if (listeners.isEmpty() || !stillSubscribed) {
                        reconnectLocked(75, isChannelUpdate = true)
                    }
                }
            }
        }
    }
    fun credentialsChanged() = synchronized(lock) {
        failures = 0
        if (listeners.isNotEmpty()) needsRecoveryRefresh = true
        reconnectLocked(75, isChannelUpdate = false)
    }
    private fun reconnectLocked(wait: Long, isChannelUpdate: Boolean = false) {
        revision++
        pending?.cancel(); socket?.cancel(); socket = null
        inbound?.close(); inbound = null
        if (listeners.isEmpty() || !isChannelUpdate) {
            TaxiApp.setSocketStatus(false)
        }
        if (listeners.isEmpty()) return
        val expected = revision
        pending = scope.launch { delay(wait); open(expected) }
    }
    private fun open(expected: Long) {
        // Never acquire the session lock while holding the realtime lock (install uses the reverse order).
        val captured = BackendTransport.capture()
        val awaitingLogin = V39BackendSession.isConfigured() && captured.token.isBlank()
        if (awaitingLogin) {
            val shouldWarmUp = synchronized(lock) {
                if (expected != revision || listeners.isEmpty()) return
                TaxiApp.setSocketStatus(false)
                needsRecoveryRefresh = true
                failures++
                val backoff = minOf(30_000L, 3_000L shl minOf(failures - 1, 3))
                reconnectLocked(backoff, isChannelUpdate = false)
                true
            }
            if (shouldWarmUp) {
                scope.launch { V39BackendSession.warmUp() }
            }
            return
        }
        synchronized(lock) {
            if (expected != revision || listeners.isEmpty()) return
            val base = AppwriteClient.ENDPOINT.toHttpUrl()
            val url = base.newBuilder().addPathSegment("realtime")
                .addQueryParameter("project", AppwriteClient.PROJECT_ID).apply {
                    listeners.values.map { it.first }.distinct().forEach { addQueryParameter("channels[]", it) }
                }.build()
            val request = Request.Builder().url(url).apply {
                BackendTransport.headers(url.toString()).forEach { (key, value) -> header(key, value) }
            }.build()
            val inbox = OrderedRealtimeInbox(scope) { text ->
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return@OrderedRealtimeInbox
                if (message.optString("type") == "connected") {
                    val shouldRequestRecovery = synchronized(lock) {
                        if (expected != revision) return@OrderedRealtimeInbox
                        val recover = needsRecoveryRefresh
                        needsRecoveryRefresh = false
                        failures = 0; TaxiApp.setSocketStatus(true)
                        recover
                    }
                    if (shouldRequestRecovery) {
                        AppSyncCoordinator.requestFullRefresh("VPS_REALTIME_CONNECTED", reconnectRealtime = false)
                    }
                    return@OrderedRealtimeInbox
                }
                if (message.optString("type") != "event") return@OrderedRealtimeInbox
                val data = message.optJSONObject("data") ?: return@OrderedRealtimeInbox
                val channels = data.optJSONArray("channels")?.strings().orEmpty()
                val callbacks = synchronized(lock) {
                    if (expected != revision) return@OrderedRealtimeInbox
                    listeners.values.filter { it.first in channels }.map { it.second }
                }
                val event = Event(jsonValue(data.opt("payload")), data.optJSONArray("events")?.strings().orEmpty())
                callbacks.forEach { callback -> runCatching {
                    if (synchronized(lock) { expected == revision }) callback(event)
                } }
            }
            inbound = inbox
            socket = BackendTransport.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    synchronized(lock) {
                        if (expected != revision) { webSocket.cancel(); return }
                    }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.length > 8 * 1024 * 1024) { webSocket.close(1009, "payload too large"); return }
                    if (!inbox.offer(text)) webSocket.close(1013, "realtime backlog; resync required")
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(expected)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(expected)
            }, captured)
        }
    }
    private fun lost(expected: Long) {
        synchronized(lock) {
            if (expected != revision) return
            TaxiApp.setSocketStatus(false)
            needsRecoveryRefresh = true
            failures++
            reconnectLocked(minOf(30000L, 1000L shl minOf(failures, 5)), isChannelUpdate = false)
        }
        if (V39BackendSession.isConfigured()) scope.launch { V39BackendSession.warmUp() }
    }
    private fun JSONArray.strings() = (0 until length()).map { optString(it) }
    private fun jsonValue(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> value.keys().asSequence().associateWith { jsonValue(value.opt(it)) }
        is JSONArray -> (0 until value.length()).map { jsonValue(value.opt(it)) }
        else -> value
    }
}
