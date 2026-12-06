package com.christayza.pickuptaxi.repository

import android.util.Log
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Query
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DashboardMetrics(
    val totalDrivers: Int = 0,
    val onlineDrivers: Int = 0,
    val todayTrips: Int = 0,
    val completedTrips: Int = 0,
    val cancelledTrips: Int = 0,
    val frozenTrips: Int = 0,
    val revenue: Int = 0,
    val taxiFare: Int = 0,
    val commission: Int = 0,
    val domeFee: Int = 0,
    val pendingOrders: Int = 0,
    val hourlyTrips: List<Pair<String, Int>> = emptyList(),
    val hourlyRevenue: List<Pair<String, Int>> = emptyList(),
    val topDrivers: List<Triple<String, Int, Int>> = emptyList(),
    val topCustomers: List<Triple<String, Int, Int>> = emptyList(),
    val lastUpdatedTime: String = ""
)

class DashboardMetricsRepository {
    private val zone = TimeZone.getTimeZone("Asia/Yangon")
    private val refreshMutex = Mutex()
    private val todayTrips = linkedMapOf<String, Map<String, Any>>()
    private val todayOrders = linkedMapOf<String, Map<String, Any>>()
    private var cachedDayStart = 0L
    private var cachedDayEnd = 0L
    private var cachedPendingOrders = 0

    @Volatile
    private var eligibleCache = EligibilityCache()

    @Volatile
    private var lastSnapshot: DashboardMetrics? = null

    @Volatile
    private var lastSnapshotLoadedAt: Long = 0L

    fun observe(): Flow<DashboardMetrics> = callbackFlow {
        val refreshSignals = Channel<Unit>(Channel.CONFLATED)
        val businessDeltas = Channel<DashboardDelta>(Channel.BUFFERED)

        val worker = launch(Dispatchers.IO) {
            for (ignored in refreshSignals) {
                try {
                    val now = System.currentTimeMillis()
                    val cached = lastSnapshot
                    if (cached != null && now - lastSnapshotLoadedAt < MIN_SNAPSHOT_INTERVAL_MS) {
                        trySend(cached)
                        continue
                    }
                    val snapshot = refreshMutex.withLock { loadSnapshot() }
                    lastSnapshot = snapshot
                    lastSnapshotLoadedAt = System.currentTimeMillis()
                    trySend(snapshot)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    Log.e(TAG, "Dashboard snapshot failed", exception)
                }
            }
        }

        // Realtime already carries the full changed document. Apply that payload to the
        // local day cache and recompute metrics in memory instead of re-reading all of
        // today's Orders + Trips on every business event. This intentionally spends a
        // little more realtime bandwidth to remove the much more expensive DB fan-out.
        val deltaWorker = launch(Dispatchers.IO) {
            for (delta in businessDeltas) {
                try {
                    val snapshot = refreshMutex.withLock { applyRealtimeDelta(delta) }
                    if (snapshot != null) {
                        lastSnapshot = snapshot
                        trySend(snapshot)
                    } else {
                        refreshSignals.trySend(Unit)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    Log.w(TAG, "Dashboard realtime delta failed", exception)
                    refreshSignals.trySend(Unit)
                }
            }
        }

        // Realtime remains the primary source. This is only a missed-event safety net.
        val safetyRefresh = launch(Dispatchers.IO) {
            refreshSignals.trySend(Unit)
            while (isActive) {
                delay(SAFETY_REFRESH_MS)
                if (AppSyncCoordinator.isForeground.value) refreshSignals.trySend(Unit)
            }
        }

        // Online drivers already exist in the shared realtime presence StateFlow.
        // Reuse that payload instead of issuing a separate ActiveDriverLocation query
        // every two minutes from the dashboard.
        val onlineStateJob = launch(Dispatchers.IO) {
            ActiveDriverPresenceRepository.activeDrivers.collect { locations ->
                val previous = lastSnapshot ?: return@collect
                val eligibility = eligibleCache
                if (eligibility.phones.isEmpty()) return@collect
                val online = countOnlineDrivers(eligibility, locations)
                if (online != previous.onlineDrivers) {
                    val updated = previous.copy(
                        onlineDrivers = online,
                        lastUpdatedTime = formattedTime(System.currentTimeMillis())
                    )
                    lastSnapshot = updated
                    trySend(updated)
                }
            }
        }

        // Only business events change trip/order totals. The event payload itself is
        // the fast path; location events stay isolated in ActiveDriverPresenceRepository.
        val realtimeCollections = listOf(AppwriteClient.COL_TRIPS, AppwriteClient.COL_ORDERS)
        val realtimeLifecycle = launch(Dispatchers.IO) {
            AppSyncCoordinator.isForeground.collectLatest { foreground ->
                if (!foreground) return@collectLatest
                val subscriptions = mutableListOf<AppRealtimeHub.Subscription>()
                try {
                    realtimeCollections.forEach { collection ->
                        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.$collection.documents"
                        runCatching {
                            AppRealtimeHub.subscribe(channel) { event ->
                                @Suppress("UNCHECKED_CAST")
                                val payload = event.payload as? Map<String, Any> ?: return@subscribe
                                businessDeltas.trySend(
                                    DashboardDelta(
                                        collection = collection,
                                        payload = payload,
                                        deleted = event.events.any { it.contains(".delete") }
                                    )
                                )
                            }
                        }.onSuccess { subscription -> subscriptions.add(subscription) }
                            .onFailure { Log.w(TAG, "Dashboard realtime attach failed", it) }
                    }
                    awaitCancellation()
                } finally {
                    subscriptions.forEach { runCatching { it.close() } }
                }
            }
        }

        val coordinatorRefresh = launch(Dispatchers.IO) {
            var first = true
            AppSyncCoordinator.refreshVersion.collect {
                if (first) {
                    first = false
                } else if (AppSyncCoordinator.isForeground.value) {
                    refreshSignals.trySend(Unit)
                }
            }
        }

        awaitClose {
            refreshSignals.close()
            businessDeltas.close()
            safetyRefresh.cancel()
            onlineStateJob.cancel()
            coordinatorRefresh.cancel()
            realtimeLifecycle.cancel()
            deltaWorker.cancel()
            worker.cancel()
        }
    }.buffer(Channel.CONFLATED).distinctUntilChanged()

    private suspend fun loadSnapshot(): DashboardMetrics {
        val now = System.currentTimeMillis()
        val (start, end) = dayBounds(now)

        val trips = listAll(
            collectionId = AppwriteClient.COL_TRIPS,
            baseQueries = listOf(
                Query.greaterThan("timestamp", start - 1L),
                Query.lessThan("timestamp", end)
            ),
            fields = listOf(
                "timestamp", "cost", "driverName", "driverId", "appCommission",
                "serviceFee", "customServiceFee", "isAdminOrder",
                "adminOrderCommission", "domeFee", "extraChargesMap"
            )
        )
        val orders = listAll(
            collectionId = AppwriteClient.COL_ORDERS,
            baseQueries = listOf(
                Query.greaterThan("timestamp", start - 1L),
                Query.lessThan("timestamp", end)
            ),
            fields = listOf(
                "timestamp", "status", "iceOrder", "cost", "creatorName",
                "customerName", "createdBy"
            )
        )
        cachedPendingOrders = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_ORDERS,
            queries = listOf(Query.equal("status", "pending"), Query.limit(1))
        ).total.toInt()

        todayTrips.clear()
        trips.forEach { row -> text(row["\$id"]).takeIf { it.isNotBlank() }?.let { todayTrips[it] = row } }
        todayOrders.clear()
        orders.forEach { row -> text(row["\$id"]).takeIf { it.isNotBlank() }?.let { todayOrders[it] = row } }
        cachedDayStart = start
        cachedDayEnd = end

        val eligibility = loadEligibility(now)
        return buildSnapshot(
            now = now,
            trips = todayTrips.values.toList(),
            orders = todayOrders.values.toList(),
            eligibility = eligibility
        )
    }

    private suspend fun applyRealtimeDelta(delta: DashboardDelta): DashboardMetrics? {
        val now = System.currentTimeMillis()
        val (start, end) = dayBounds(now)
        if (cachedDayStart != start || cachedDayEnd != end) return null
        val documentId = text(delta.payload["\$id"])
        if (documentId.isBlank()) return null
        val target = when (delta.collection) {
            AppwriteClient.COL_TRIPS -> todayTrips
            AppwriteClient.COL_ORDERS -> todayOrders
            else -> return null
        }
        if (delta.collection == AppwriteClient.COL_ORDERS) {
            val previousPending = normalizedStatus(todayOrders[documentId]?.get("status")) == "pending"
            val nextPending = !delta.deleted && normalizedStatus(delta.payload["status"]) == "pending"
            if (previousPending != nextPending) {
                cachedPendingOrders = (cachedPendingOrders + if (nextPending) 1 else -1).coerceAtLeast(0)
            }
        }
        if (delta.deleted) {
            target.remove(documentId)
        } else {
            val timestamp = number(delta.payload["timestamp"]).toLong()
            if (timestamp in start until end) target[documentId] = delta.payload
            else target.remove(documentId)
        }
        val eligibility = loadEligibility(now)
        return buildSnapshot(
            now = now,
            trips = todayTrips.values.toList(),
            orders = todayOrders.values.toList(),
            eligibility = eligibility
        )
    }

    private suspend fun buildSnapshot(
        now: Long,
        trips: List<Map<String, Any>>,
        orders: List<Map<String, Any>>,
        eligibility: EligibilityCache
    ): DashboardMetrics {
        val pending = cachedPendingOrders
        val onlineDrivers = countOnlineDrivers(eligibility, ActiveDriverPresenceRepository.activeDrivers.value)

        var taxiFare = 0L
        var commission = 0L
        var domeFee = 0L
        val hourlyTrips = IntArray(24)
        val hourlyRevenue = LongArray(24)
        val driverGroups = linkedMapOf<String, Pair<Int, Long>>()

        trips.forEach { trip ->
            val cost = number(trip["cost"]).toLong().coerceAtLeast(0L)
            val isAdminOrder = trip["isAdminOrder"] as? Boolean ?: false
            val customerOrder = runCatching {
                org.json.JSONObject(text(trip["extraChargesMap"]).ifBlank { "{}" })
                    .optJSONObject("__callmetaxiFareAuditV13")?.optBoolean("customerPortalOrder") == true
            }.getOrDefault(false)
            val creatorFee = if (isAdminOrder || customerOrder) {
                number(trip["adminOrderCommission"]).toLong()
            } else {
                number(trip["serviceFee"]).toLong()
            } + number(trip["customServiceFee"]).toLong()
            val appCommission = number(trip["appCommission"]).toLong()
            val tripDomeFee = number(trip["domeFee"]).toLong()
            taxiFare += (cost - creatorFee).coerceAtLeast(0L)
            commission += creatorFee.coerceAtLeast(0L) + appCommission.coerceAtLeast(0L)
            domeFee += tripDomeFee.coerceAtLeast(0L)

            val timestamp = number(trip["timestamp"]).toLong()
            val hour = Calendar.getInstance(zone).apply { timeInMillis = timestamp }
                .get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            hourlyTrips[hour] += 1
            hourlyRevenue[hour] += cost

            val driver = text(trip["driverName"]).ifBlank {
                text(trip["driverId"]).ifBlank { "Unknown Driver" }
            }
            val previous = driverGroups[driver] ?: (0 to 0L)
            driverGroups[driver] = previous.first + 1 to previous.second + cost
        }

        val customerGroups = linkedMapOf<String, Pair<Int, Long>>()
        orders.filter { normalizedStatus(it["status"]) == "completed" }.forEach { order ->
            val customer = text(order["creatorName"])
                .ifBlank { text(order["customerName"]) }
                .ifBlank { text(order["createdBy"]) }
                .ifBlank { "Unknown Customer" }
            val cost = number(order["cost"]).toLong().coerceAtLeast(0L)
            val previous = customerGroups[customer] ?: (0 to 0L)
            customerGroups[customer] = previous.first + 1 to previous.second + cost
        }

        val cancelled = orders.count { normalizedStatus(it["status"]) == "cancelled" }
        val frozen = orders.count { order ->
            order["iceOrder"] == true || normalizedStatus(order["status"]) == "frozen"
        }
        val totalRevenue = trips.sumOf { number(it["cost"]).toLong().coerceAtLeast(0L) }

        return DashboardMetrics(
            totalDrivers = eligibility.phones.size,
            onlineDrivers = onlineDrivers,
            todayTrips = trips.size,
            completedTrips = trips.size,
            cancelledTrips = cancelled,
            frozenTrips = frozen,
            revenue = totalRevenue.safeInt(),
            taxiFare = taxiFare.safeInt(),
            commission = commission.safeInt(),
            domeFee = domeFee.safeInt(),
            pendingOrders = pending,
            hourlyTrips = hourlyTrips.mapIndexed { hour, count -> hourLabel(hour) to count },
            hourlyRevenue = hourlyRevenue.mapIndexed { hour, amount -> hourLabel(hour) to amount.safeInt() },
            topDrivers = driverGroups.entries
                .sortedWith(compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.first }
                    .thenByDescending { it.value.second })
                .take(5)
                .map { Triple(it.key, it.value.first, it.value.second.safeInt()) },
            topCustomers = customerGroups.entries
                .sortedWith(compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.first }
                    .thenByDescending { it.value.second })
                .take(5)
                .map { Triple(it.key, it.value.first, it.value.second.safeInt()) },
            lastUpdatedTime = formattedTime(now)
        )
    }

    private fun countOnlineDrivers(
        eligibility: EligibilityCache,
        locations: Map<String, com.taxi.core.models.ActiveDriverLocation>
    ): Int = locations.values.count { location ->
        location.phone in eligibility.phones &&
            normalizedRole(location.role) != "superadmin" &&
            validCoordinate(location.lat, location.lng)
    }

    private fun dayBounds(now: Long): Pair<Long, Long> {
        val startCalendar = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = startCalendar.timeInMillis
        val end = (startCalendar.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
        return start to end
    }

    private suspend fun loadEligibility(now: Long): EligibilityCache {
        val cached = eligibleCache
        if (cached.phones.isNotEmpty() && now - cached.loadedAt < ELIGIBILITY_CACHE_MS) return cached

        val users = listAll(
            collectionId = AppwriteClient.COL_USERS,
            fields = listOf("phone", "role")
        )
        val profiles = listAll(
            collectionId = AppwriteClient.COL_DRIVERS,
            fields = listOf("phone", "name", "carNo")
        )
        val roleByPhone = users.associate { document ->
            text(document["phone"]) to normalizedRole(document["role"])
        }
        val phones = profiles.mapNotNull { profile ->
            val phone = text(profile["phone"])
            val name = text(profile["name"])
            val carNo = text(profile["carNo"])
            val role = roleByPhone[phone].orEmpty()
            val validProfile = phone.isNotBlank() && name.isNotBlank() &&
                carNo.isNotBlank() && carNo != "-" && name != "Unknown Driver"
            if (validProfile && role != "superadmin") phone else null
        }.toSet()
        return EligibilityCache(phones, now).also { eligibleCache = it }
    }

    private suspend fun listAll(
        collectionId: String,
        baseQueries: List<String> = emptyList(),
        fields: List<String>
    ): List<Map<String, Any>> {
        val result = mutableListOf<Map<String, Any>>()
        var offset = 0
        while (true) {
            val response = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = collectionId,
                queries = baseQueries + listOf(
                    Query.select(fields),
                    Query.limit(PAGE_SIZE),
                    Query.offset(offset)
                )
            )
            result += response.documents.map { document ->
                document.data + ("\$id" to document.id)
            }
            if (response.documents.size < PAGE_SIZE) break
            offset += response.documents.size
        }
        return result
    }

    private data class DashboardDelta(
        val collection: String,
        val payload: Map<String, Any>,
        val deleted: Boolean
    )

    private data class EligibilityCache(
        val phones: Set<String> = emptySet(),
        val loadedAt: Long = 0L
    )

    private fun normalizedRole(value: Any?): String = text(value).replace(" ", "").lowercase()
    private fun normalizedStatus(value: Any?): String = text(value).lowercase()
    private fun text(value: Any?): String = value?.toString()?.trim().orEmpty()
    private fun number(value: Any?): Number = value as? Number ?: 0
    private fun hourLabel(hour: Int): String = "%02d:00".format(hour)
    private fun formattedTime(time: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
        timeZone = zone
    }.format(Date(time))
    private fun validCoordinate(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)
    private fun Long.safeInt(): Int = coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    private companion object {
        const val TAG = "DashboardMetricsV10"
        const val PAGE_SIZE = 100
        const val SAFETY_REFRESH_MS = 1_800_000L
        const val ELIGIBILITY_CACHE_MS = 21_600_000L
        const val ONLINE_WINDOW_MS = 300_000L
        const val MIN_SNAPSHOT_INTERVAL_MS = 30_000L
    }
}
