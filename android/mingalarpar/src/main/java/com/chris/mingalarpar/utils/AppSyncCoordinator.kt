package com.chris.mingalarpar.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.chris.mingalarpar.feature.chat.ChatSyncGate
import com.taxi.core.sync.AppSyncRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 *
 * One app-wide lifecycle/sync coordinator.
 * - Foreground: repositories keep realtime subscriptions and bounded safety refreshes.
 * - Background: realtime is closed; FCM marks a pending sync and shows a notification.
 * - Resume/network/manual refresh: reconnect once and reload a server snapshot.
 */
object AppSyncCoordinator {
    private const val PREFS = "MingalarParTaxiSync"
    private const val KEY_PENDING = "pending_sync"
    private const val KEY_PENDING_ORDER = "pending_order_id"

    private val counter = AtomicLong(0L)
    private val lastNetworkRefreshAt = AtomicLong(0L)
    private val lastFullRefreshAt = AtomicLong(0L)
    private val _isForeground = MutableStateFlow(false)
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    private val _lastRequest = MutableStateFlow(
        AppSyncRequest(
            reason = "INIT",
            refreshOrders = false,
            refreshChat = false,
            refreshTrips = false,
            refreshSettings = false,
            reconnectRealtime = false
        )
    )
    val lastRequest: StateFlow<AppSyncRequest> = _lastRequest.asStateFlow()

    private val _refreshVersion = MutableStateFlow(0L)
    val refreshVersion: StateFlow<Long> = _refreshVersion.asStateFlow()

    // Un-gated connectivity signal so closed-gate session restore wakes immediately on network return.
    private val networkAvailableCounter = AtomicLong(0L)
    private val _networkAvailableVersion = MutableStateFlow(0L)
    val networkAvailableVersion: StateFlow<Long> = _networkAvailableVersion.asStateFlow()

    // Preserve chat intent at publication time.
    // A conflated lastRequest may otherwise hide chat FCM behind an order refresh.
    // Full revisions remain visible to every feed even after a later delta.
    private val chatRefreshLock = Any()
    private val _chatRefresh = MutableStateFlow(ChatSyncGate.Signal())
    val chatRefresh: StateFlow<ChatSyncGate.Signal> = _chatRefresh.asStateFlow()

    @Volatile private var initialized = false
    private lateinit var appContext: Context

    private val sessionLock = Any()
    @Volatile private var activeSessionIdentity = ""

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            try {
                connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    @Volatile private var lastValidatedNetwork: Network? = null

                    override fun onAvailable(network: Network) {
                        notifyNetworkAvailable()
                        if (!_isForeground.value) return
                        val now = System.currentTimeMillis()
                        val previous = lastNetworkRefreshAt.get()
                        if (now - previous >= 15_000L && lastNetworkRefreshAt.compareAndSet(previous, now)) {
                            requestFullRefresh("NETWORK_AVAILABLE", reconnectRealtime = true)
                        }
                    }

                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (validated && lastValidatedNetwork != network) {
                            lastValidatedNetwork = network
                            notifyNetworkAvailable()
                        }
                    }

                    override fun onLost(network: Network) {
                        if (lastValidatedNetwork == network) lastValidatedNetwork = null
                    }
                })
            } catch (e: Exception) {
                Log.w("AppSyncCoordinator", "Network callback unavailable: ${e.message}")
            }
            initialized = true
        }
    }

    internal fun notifyNetworkAvailable() {
        val next = networkAvailableCounter.incrementAndGet()
        _networkAvailableVersion.value = next
        runCatching {
            if (Log.isLoggable("SessionReconnect", Log.DEBUG)) {
                Log.w("SessionReconnect", "app=mingalarpar networkAvailable netVer=$next gateActive=${SessionEventGate.isActive()}")
            }
        }
    }

    @VisibleForTesting
    internal fun notifyNetworkAvailableForTest() {
        notifyNetworkAvailable()
    }

    fun setForeground(foreground: Boolean) {
        val changed = _isForeground.value != foreground
        if (foreground && changed) {
            // Publish before foreground=true so each repository wakes exactly once.
            consumePendingSync()
            requestFullRefresh("APP_FOREGROUND", reconnectRealtime = true)
        }
        _isForeground.value = foreground
    }

    @VisibleForTesting
    internal data class RealtimeAfterLoginHooks(
        val requireToken: suspend () -> String,
        val ensureAuthenticatedConnection: () -> Unit,
        val dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
    )

    @VisibleForTesting
    @Volatile
    internal var realtimeAfterLoginHooksForTest: RealtimeAfterLoginHooks? = null

    /**
     * Called only after the custom account identity has been loaded.
     * Returns true when this is a new login session and a refresh was emitted.
     */
    fun markSessionReady(identity: String): Boolean {
        if (!SessionEventGate.isActive()) return false
        val normalized = identity.trim()
        if (normalized.isEmpty()) return false

        FcmTokenRegistrar.sync(normalized)

        val changed = synchronized(sessionLock) {
            if (activeSessionIdentity == normalized) {
                false
            } else {
                activeSessionIdentity = normalized
                true
            }
        }
        if (changed) {
            runCatching { Log.i("AppSyncCoordinator", "Login identity ready; starting first server sync") }
            // Reopen realtime once the session token exists (the socket may have
            // opened a moment before it and stayed anonymous: no orders until the app was restarted).
            val expectedEpoch = SessionEventGate.snapshot()?.epoch
            val hooks = realtimeAfterLoginHooksForTest
            val dispatcher = hooks?.dispatcher ?: kotlinx.coroutines.Dispatchers.IO
            kotlinx.coroutines.CoroutineScope(dispatcher + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
                runCatching {
                    if (hooks != null) hooks.requireToken()
                    else com.chris.mingalarpar.core.backend.V39BackendSession.requireToken()
                }
                    .onSuccess { token ->
                        if (token.isNotBlank() && SessionEventGate.isCurrent(expectedEpoch)) {
                            if (hooks != null) hooks.ensureAuthenticatedConnection()
                            else AppRealtimeHub.ensureAuthenticatedConnection()
                        }
                    }
                    .onFailure {
                        runCatching {
                            Log.w("AppSyncCoordinator", "Session token not ready; realtime reconnect skipped", it)
                        }
                    }
            }
            requestFullRefresh("AUTH_READY", reconnectRealtime = true)
        }
        return changed
    }

    fun clearSessionIdentity() {
        synchronized(sessionLock) {
            activeSessionIdentity = ""
        }
    }

    fun requestFullRefresh(reason: String, reconnectRealtime: Boolean = true) {
        val now = System.currentTimeMillis()
        val force = reason == "MANUAL_REFRESH" || reason == "MANUAL_BUTTON" || reason == "AUTH_READY"
        val previous = lastFullRefreshAt.get()
        if (!force && now - previous < 2_500L) return
        lastFullRefreshAt.set(now)
        publish(
            AppSyncRequest(
                reason = reason,
                refreshOrders = true,
                refreshChat = true,
                refreshTrips = true,
                refreshSettings = true,
                reconnectRealtime = reconnectRealtime
            )
        )
    }

    fun requestOrderRefresh(orderId: String?, reason: String) {
        publish(
            AppSyncRequest(
                reason = reason,
                orderId = orderId,
                refreshOrders = true,
                refreshChat = false,
                refreshTrips = false,
                refreshSettings = false,
                reconnectRealtime = false
            )
        )
    }

    private fun publish(request: AppSyncRequest) {
        if (!SessionEventGate.isActive()) return
        synchronized(chatRefreshLock) {
            _chatRefresh.value = ChatSyncGate.advance(_chatRefresh.value, request.refreshChat, request.reason)
        }
        _lastRequest.value = request
        _refreshVersion.value = counter.incrementAndGet()
    }

    fun markPendingSync(orderId: String?) {
        if (!SessionEventGate.isActive()) return
        if (!initialized) return
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PENDING, true)
            .putString(KEY_PENDING_ORDER, orderId.orEmpty())
            .apply()
    }

    private fun consumePendingSync(): String? {
        if (!initialized) return null
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_PENDING, false)) return null
        val orderId = prefs.getString(KEY_PENDING_ORDER, null)
        prefs.edit().remove(KEY_PENDING).remove(KEY_PENDING_ORDER).apply()
        return orderId
    }
}
