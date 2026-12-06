package com.chris.mingalarpar.utils

import android.content.Context
import android.util.Log
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RegistrationAlert(
    val requestId: String,
    val name: String,
    val phone: String,
    val requestedAt: Long,
    val count: Int = 1
)

object RegistrationAlertCoordinator {
    private const val PREFS = "MingalarParTaxiRegistrationAlerts"
    private const val KEY_SEEN = "seen_pending_request_versions"
    private const val MAX_SEEN = 256
    private const val SAFETY_SYNC_MS = 1_800_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val enabled = MutableStateFlow(false)
    private val connectionMutex = Mutex()
    private val subscriptionLock = Any()
    private val seenLock = Any()

    private val _alerts = MutableSharedFlow<RegistrationAlert>(
        extraBufferCapacity = 32
    )
    val alerts: SharedFlow<RegistrationAlert> = _alerts.asSharedFlow()
    private val _refreshes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 16
    )
    val refreshes: SharedFlow<Unit> = _refreshes.asSharedFlow()

    @Volatile
    private var initialized = false
    private lateinit var appContext: Context
    private var subscription: AppRealtimeHub.Subscription? = null
    private var lifecycleJob: Job? = null
    private var reconnectJob: Job? = null
    private var safetyJob: Job? = null
    @Volatile
    private var baselineSeeded = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            initialized = true
            startWorkers()
        }
    }

    fun setSuperAdminActive(active: Boolean) {
        if (!initialized && !active) return
        enabled.value = active
    }

    fun handlePush(data: Map<String, String>) {
        if (!initialized || !enabled.value ||
            !AppSyncCoordinator.isForeground.value
        ) return

        val requestedAt = data["requestedAt"]?.toLongOrNull()
            ?: System.currentTimeMillis()
        val requestId = data["requestId"].orEmpty()
            .ifBlank { "push-${data["phone"].orEmpty()}" }
        val alert = RegistrationAlert(
            requestId = requestId,
            name = data["name"].orEmpty().ifBlank { "User အသစ်" },
            phone = data["phone"].orEmpty(),
            requestedAt = requestedAt
        )

        if (markIfNew(alert)) {
            _alerts.tryEmit(alert)
        }
        _refreshes.tryEmit(Unit)
    }

    private fun startWorkers() {
        lifecycleJob = scope.launch {
            combine(
                enabled,
                AppSyncCoordinator.isForeground
            ) { isEnabled, isForeground ->
                isEnabled to isForeground
            }
                .distinctUntilChanged()
                .collectLatest { (isEnabled, isForeground) ->
                    if (!isEnabled || !isForeground) {
                        baselineSeeded = false
                        closeRealtime()
                    } else {
                        connectAndSync(forceRealtime = subscription == null)
                    }
                }
        }

        reconnectJob = scope.launch {
            AppSyncCoordinator.refreshVersion
                .drop(1)
                .collectLatest {
                    if (
                        enabled.value &&
                        AppSyncCoordinator.isForeground.value &&
                        AppSyncCoordinator.lastRequest.value
                            .reconnectRealtime
                    ) {
                        connectAndSync(forceRealtime = subscription == null)
                    }
                }
        }

        safetyJob = scope.launch {
            while (isActive) {
                delay(SAFETY_SYNC_MS)
                if (
                    enabled.value &&
                    AppSyncCoordinator.isForeground.value
                ) {
                    syncSnapshot()
                }
            }
        }
    }

    private suspend fun connectAndSync(forceRealtime: Boolean) {
        connectionMutex.withLock {
            var retryDelay = 1_500L
            repeat(3) { attempt ->
                if (
                    !enabled.value ||
                    !AppSyncCoordinator.isForeground.value
                ) return

                // Attach first, then take one bounded snapshot. Realtime covers changes
                // occurring during the snapshot, so a second 500-row read is unnecessary.
                val attached = attachRealtime(
                    force = forceRealtime || attempt > 0
                )
                val synced = syncSnapshot()
                if (attached && synced) return

                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(6_000L)
            }
        }
    }

    private fun attachRealtime(force: Boolean): Boolean {
        if (!enabled.value || !AppSyncCoordinator.isForeground.value) {
            return false
        }

        synchronized(subscriptionLock) {
            // Reconnect/full-refresh requests must not recreate a healthy listener.
            if (subscription != null) return true

            return try {
                val channel =
                    "databases.${AppwriteClient.DATABASE_ID}." +
                        "collections.${AppwriteClient.COL_REGISTRATIONS}." +
                        "documents"

                subscription = AppRealtimeHub.subscribe(channel) {
                    event ->
                    @Suppress("UNCHECKED_CAST")
                    val data = event.payload as? Map<String, Any>
                        ?: return@subscribe
                    val requestId = data["\$id"] as? String
                        ?: return@subscribe
                    val changed = event.events.any {
                        it.contains(".create") || it.contains(".update")
                    }
                    if (changed) {
                        processPending(requestId, data)
                    }
                }
                true
            } catch (e: Exception) {
                Log.e("RegistrationAlert", "Realtime attach failed", e)
                false
            }
        }
    }

    private suspend fun syncSnapshot(): Boolean {
        if (!enabled.value || !AppSyncCoordinator.isForeground.value) {
            return false
        }

        return try {
            val documents = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_REGISTRATIONS,
                queries = listOf(
                    Query.equal("status", "pending"),
                    Query.limit(100)
                )
            ).documents

            val pendingAlerts = documents
                .mapNotNull { document ->
                    toAlert(document.id, document.data)
                }
                .sortedByDescending { it.requestedAt }
            val fresh = if (!baselineSeeded) {
                // Existing pending rows are not "new" merely because the app
                // was opened/resumed. Seed dedupe state without delayed audio.
                pendingAlerts.forEach { markIfNew(it) }
                baselineSeeded = true
                emptyList()
            } else {
                pendingAlerts.filter { markIfNew(it) }
            }

            when (fresh.size) {
                0 -> Unit
                1 -> _alerts.emit(fresh.first())
                else -> {
                    val latest = fresh.first()
                    _alerts.emit(latest.copy(count = fresh.size))
                }
            }
            _refreshes.tryEmit(Unit)
            true
        } catch (e: Exception) {
            Log.e("RegistrationAlert", "Pending snapshot failed", e)
            false
        }
    }

    private fun processPending(
        requestId: String,
        data: Map<String, Any>
    ) {
        val alert = toAlert(requestId, data) ?: return
        val isNew = markIfNew(alert)
        if (baselineSeeded && isNew) {
            _alerts.tryEmit(alert)
        }
        _refreshes.tryEmit(Unit)
    }

    private fun toAlert(
        requestId: String,
        data: Map<String, Any>
    ): RegistrationAlert? {
        val status = data["status"] as? String ?: return null
        if (!status.equals("pending", ignoreCase = true)) return null

        return RegistrationAlert(
            requestId = requestId,
            name = (data["name"] as? String).orEmpty()
                .ifBlank { "User အသစ်" },
            phone = (data["phone"] as? String).orEmpty(),
            requestedAt = (data["requestedAt"] as? Number)
                ?.toLong() ?: 0L
        )
    }

    private fun markIfNew(alert: RegistrationAlert): Boolean {
        if (!initialized) return false
        val key = "${alert.requestedAt}:${alert.requestId}"

        synchronized(seenLock) {
            val prefs = appContext.getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
            )
            val seen = prefs.getStringSet(KEY_SEEN, emptySet())
                .orEmpty()
                .toMutableSet()
            if (!seen.add(key)) return false

            val bounded = if (seen.size > MAX_SEEN) {
                seen.sorted().takeLast(MAX_SEEN).toMutableSet()
            } else {
                seen
            }
            prefs.edit().putStringSet(KEY_SEEN, bounded).apply()
            return true
        }
    }

    private fun closeRealtime() {
        synchronized(subscriptionLock) {
            closeRealtimeLocked()
        }
    }

    private fun closeRealtimeLocked() {
        try {
            subscription?.close()
        } catch (_: Exception) {
        }
        subscription = null
    }
}
