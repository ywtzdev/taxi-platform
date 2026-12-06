package com.christayza.pickuptaxi.repository

import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.models.ActiveDriverLocation
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import io.appwrite.Query
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Realtime-first tracking-map source.
 * One initial snapshot is followed by realtime deltas. A 15-minute bounded safety snapshot repairs
 * rare missed events without turning the tracking map into a polling workload.
 */
object ActiveDriverPresenceRepository {
    // <15m normal; 15-30m gray at last-known location; >=30m removed.
    private const val STALE_AFTER_MS = 1_800_000L
    private const val SAFETY_SNAPSHOT_MS = 900_000L
    private const val LOCAL_STALE_SWEEP_MS = 30_000L
    internal const val REALTIME_COALESCE_MS = 350L

    val activeDrivers: StateFlow<Map<String, ActiveDriverLocation>> = callbackFlow {
        val current = ConcurrentHashMap<String, ActiveDriverLocation>()
        var subscription: AppRealtimeHub.Subscription? = null
        val emitLock = Any()
        val lastEmitAtMs = AtomicLong(0L)
        var pendingFlushJob: Job? = null

        fun emitSnapshotNow() {
            synchronized(emitLock) {
                pendingFlushJob?.cancel()
                pendingFlushJob = null
                lastEmitAtMs.set(System.currentTimeMillis())
            }
            trySend(current.toMap())
        }

        fun scheduleCoalescedEmit() {
            val now = System.currentTimeMillis()
            val waitMs: Long
            synchronized(emitLock) {
                val elapsed = now - lastEmitAtMs.get()
                if (elapsed >= REALTIME_COALESCE_MS) {
                    pendingFlushJob?.cancel()
                    pendingFlushJob = null
                    lastEmitAtMs.set(now)
                    waitMs = 0L
                } else {
                    if (pendingFlushJob?.isActive == true) return
                    waitMs = (REALTIME_COALESCE_MS - elapsed).coerceAtLeast(1L)
                    pendingFlushJob = launch {
                        delay(waitMs)
                        emitSnapshotNow()
                    }
                    return
                }
            }
            if (waitMs == 0L) trySend(current.toMap())
        }

        fun applyPayload(payload: Map<String, Any>, deleted: Boolean = false) {
            val phone = payload["phone"]?.toString().orEmpty().trim()
            if (phone.isBlank()) return
            if (deleted) {
                if (current.remove(phone) != null) scheduleCoalescedEmit()
                return
            }
            val parsed = parse(payload) ?: run {
                if (current.remove(phone) != null) scheduleCoalescedEmit()
                return
            }
            val previous = current.put(phone, parsed)
            if (previous != parsed) scheduleCoalescedEmit()
        }

        suspend fun refreshSnapshot() {
            val now = System.currentTimeMillis()
            val result = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(
                    Query.greaterThan("lastUpdated", now - STALE_AFTER_MS),
                    Query.notEqual("phone", "0999999999"),
                    Query.select(listOf("phone", "lat", "lng", "bearing", "lastUpdated", "isTracking", "role")),
                    Query.limit(1000)
                )
            )
            val replacement = result.documents.mapNotNull { document ->
                parse(document.data)?.let { driver -> driver.phone to driver }
            }.toMap()
            current.clear()
            current.putAll(replacement)
            emitSnapshotNow()
        }

        val snapshotJob = launch {
            while (isActive) {
                // Realtime is detached in background, so never spend a safety DB read
                // while the app is not visible. Foreground collectors get the initial
                // snapshot immediately and the 15-minute repair snapshot thereafter.
                if (AppSyncCoordinator.isForeground.value) {
                    runCatching { refreshSnapshot() }
                }
                delay(SAFETY_SNAPSHOT_MS)
            }
        }

        val staleSweepJob = launch {
            while (isActive) {
                delay(LOCAL_STALE_SWEEP_MS)
                val cutoff = System.currentTimeMillis() - STALE_AFTER_MS
                val changed = current.entries.removeIf { it.value.lastUpdated < cutoff }
                if (changed) emitSnapshotNow()
            }
        }

        runCatching {
            val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_ACTIVE_DRIVERS}.documents"
            subscription = AppRealtimeHub.subscribe(channel) { event ->
                @Suppress("UNCHECKED_CAST")
                val payload = event.payload as? Map<String, Any> ?: return@subscribe
                applyPayload(payload, deleted = event.events.any { it.contains(".delete") })
            }
        }

        awaitClose {
            synchronized(emitLock) {
                pendingFlushJob?.cancel()
                pendingFlushJob = null
            }
            snapshotJob.cancel()
            staleSweepJob.cancel()
            runCatching { subscription?.close() }
        }
    }.stateIn(
        scope = AppCoroutineScopes.io,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L),
        initialValue = emptyMap()
    )

    internal fun isFleetVisibleRole(role: String): Boolean = role.trim().lowercase().replace(" ", "") != "superadmin"

    private fun parse(data: Map<String, Any>): ActiveDriverLocation? {
        if (!isFleetVisibleRole(data["role"]?.toString().orEmpty())) return null
        val phone = data["phone"]?.toString().orEmpty().trim()
        val lat = (data["lat"] as? Number)?.toDouble() ?: return null
        val lng = (data["lng"] as? Number)?.toDouble() ?: return null
        val updated = (data["lastUpdated"] as? Number)?.toLong() ?: 0L
        if (phone.isBlank() || phone == "0999999999") return null
        if (updated < System.currentTimeMillis() - STALE_AFTER_MS) return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
        return ActiveDriverLocation(
            phone = phone,
            lat = lat,
            lng = lng,
            bearing = (data["bearing"] as? Number)?.toFloat() ?: 0f,
            lastUpdated = updated,
            isTracking = data["isTracking"] as? Boolean ?: false,
            role = data["role"] as? String ?: "Driver"
        )
    }
}
