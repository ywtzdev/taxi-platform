package com.christayza.pickuptaxi.repository

import android.content.Context
import com.taxi.core.models.TripRecord
import com.christayza.pickuptaxi.feature.trips.domain.TripSettlementGateway
import com.taxi.core.models.RoutePoint
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import com.taxi.core.utils.FareEngine
import com.taxi.core.utils.TripAuditCodec
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class TripSettlementProof(
    val startFare: Int,
    val ratePerKm: Int,
    val distanceSteps100m: Int,
    val waitingSeconds: Int,
    val waitingRatePerMinute: Int,
    val extraLines: List<FareEngine.ExtraLine>
)

class TripRepository : TripSettlementGateway {

    override suspend fun settleTrip(
        context: Context,
        trip: TripRecord,
        proof: TripSettlementProof
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
            require(deviceId.isNotEmpty()) { "Device session is unavailable" }

            val routePath = JSONArray().apply {
                trip.routePath.take(2_000).forEach { point ->
                    put(JSONObject().put("lat", point.lat).put("lng", point.lng))
                }
            }
            val extraLines = JSONArray().apply {
                proof.extraLines.forEach { line ->
                    put(
                        JSONObject()
                            .put("name", line.name)
                            .put("count", line.count)
                            .put("unitRate", line.unitRate)
                            .put("amount", line.amount)
                    )
                }
            }
            val tripJson = JSONObject().apply {
                put("id", trip.id)
                put("driverPhone", trip.driverPhone)
                put("driverName", trip.driverName)
                put("driverId", trip.driverId)
                put("carNo", trip.carNo)
                put("startPoint", trip.startPoint)
                put("endPoint", trip.endPoint)
                put("startLat", trip.startLat)
                put("startLng", trip.startLng)
                put("endLat", trip.endLat)
                put("endLng", trip.endLng)
                put("distance", trip.distance)
                put("cost", trip.cost)
                put("date", trip.date)
                put("timestamp", trip.timestamp)
                put("startTime", trip.startTime)
                put("endTime", trip.endTime)
                put("waitingFare", trip.waitingFare)
                put("distanceFare", trip.distanceFare)
                put("isManualTrip", trip.isManualTrip)
                put("isDongOrder", trip.isDongOrder)
                put("dongPrice", trip.dongPrice)
                put("visibleOrderId", trip.visibleOrderId)
                put("orderDisplayIdV2", trip.orderDisplayIdV2)
                put("orderIdSchemeVersion", trip.orderIdSchemeVersion)
                put("demandFare", trip.demandFare)
                put("locations", trip.locations)
                put("minusStops", trip.minusStops)
                put("minusDemandFare", trip.minusDemandFare)
                put("totalExtraChargesFare", trip.totalExtraChargesFare)
                put("serviceFee", trip.serviceFee)
                put("customServiceFee", trip.customServiceFee)
                put("appCommission", trip.appCommission)
                put("isAdminOrder", trip.isAdminOrder)
                put("adminOrderCommission", trip.adminOrderCommission)
                put("domeFee", trip.domeFee)
                put("routePath", routePath)
                put("extraChargesMap", JSONObject(trip.extraChargesMap))
                put("extraChargesRemovedMap", JSONObject(trip.extraChargesRemovedMap))
                put("startFare", proof.startFare)
                put("ratePerKm", proof.ratePerKm)
                put("distanceSteps100m", proof.distanceSteps100m)
                put("waitingSeconds", proof.waitingSeconds)
                put("waitingRatePerMinute", proof.waitingRatePerMinute)
                put("extraLines", extraLines)
            }
            // The server verifies the trip driver is this session's user.
            val sessionToken = runCatching {
                com.christayza.pickuptaxi.core.backend.V39BackendSession.requireToken()
            }.getOrNull().orEmpty()
            val body = JSONObject()
                .put("action", "SETTLE_TRIP")
                .put("deviceId", deviceId)
                .put("trip", tripJson)
                .apply { if (sessionToken.isNotBlank()) put("sessionToken", sessionToken) }
                .toString()
            var lastFailure: Throwable? = null
            repeat(3) { attempt ->
                val execution = runCatching {
                    AppwriteClient.functions.createExecution(
                        functionId = TRIP_SETTLEMENT_FUNCTION_ID,
                        body = body,
                        async = false
                    )
                }.getOrElse { error ->
                    lastFailure = error
                    if (attempt < 2) {
                        delay(700L * (attempt + 1))
                        return@repeat
                    }
                    throw error
                }
                // Appwrite may report a completed HTTP-2xx execution while responseBody is
                // unavailable/empty to this client. Never accept transport success alone.
                // Recover only from the canonical committed TripRecord and validate the
                // trip identity, driver and fare before returning settlement success.
                val responseBody = execution.responseBody.trim()
                val response = runCatching {
                    if (responseBody.isBlank()) null else JSONObject(responseBody)
                }.getOrNull()
                val message = response?.optString("message").orEmpty()
                val transportSucceeded = execution.responseStatusCode in 200L..299L
                val responseSucceeded = transportSucceeded && response?.optBoolean("ok") == true

                if (transportSucceeded) {
                    val directFareAuditJson = if (responseSucceeded) {
                        response?.optString("fareAuditJson").orEmpty()
                    } else {
                        ""
                    }

                    val provenFareAuditJson = directFareAuditJson.ifBlank {
                        recoverCommittedSettlementFareAudit(trip).orEmpty()
                    }

                    if (provenFareAuditJson.isNotBlank()) {
                        AppSyncCoordinator.requestFullRefresh(
                            reason = if (directFareAuditJson.isNotBlank()) {
                                "TRIP_FINANCE_FAST_ATOMIC_SETTLED_V24"
                            } else {
                                "TRIP_FINANCE_HTTP200_DB_PROOF_RECOVERED_V1"
                            },
                            reconnectRealtime = false
                        )
                        return@runCatching provenFareAuditJson
                    }
                }

                val failureText = message.ifBlank {
                    execution.errors.ifBlank {
                        if (transportSucceeded) {
                            "Settlement response missing and committed TripRecord proof was not found"
                        } else {
                            "Trip settlement failed"
                        }
                    }
                }
                lastFailure = IllegalStateException(failureText)
                val retryable = execution.responseStatusCode >= 500L ||
                    failureText.contains("network", ignoreCase = true) ||
                    failureText.contains("timeout", ignoreCase = true) ||
                    failureText.contains("status completed", ignoreCase = true)
                if (attempt < 2 && retryable) {
                    delay(700L * (attempt + 1))
                    return@repeat
                }
                throw lastFailure!!
            }
            throw lastFailure ?: IllegalStateException("Trip settlement failed")
        }
    }

    private suspend fun recoverCommittedSettlementFareAudit(trip: TripRecord): String? {
        repeat(4) { probe ->
            val committed = runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_TRIPS,
                    queries = listOf(
                        Query.equal("customId", trip.id),
                        Query.limit(2)
                    )
                )
            }.getOrNull()
                ?.documents
                ?.firstOrNull { document ->
                    val data = document.data
                    val customId = data["customId"] as? String
                    val driverId = data["driverId"] as? String
                    val cost = (data["cost"] as? Number)?.toInt()
                    customId == trip.id &&
                        driverId == trip.driverId &&
                        cost == trip.cost
                }

            if (committed != null) {
                val storedAudit = TripAuditCodec
                    .decode(committed.data["extraChargesMap"] as? String)
                    .fareAuditJson
                if (storedAudit.isNotBlank()) return storedAudit
            }

            if (probe < 3) delay(250L * (probe + 1))
        }
        return null
    }

    private companion object {
        const val TRIP_SETTLEMENT_FUNCTION_ID = "callmetaxi-trip-settlement-v1"
    }

    fun getTripsFlow(): Flow<List<TripRecord>> = callbackFlow {
        val currentTrips = ConcurrentHashMap<String, TripRecord>()
        val syncMutex = Mutex()
        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_TRIPS}.documents"
        var lastFullSnapshotAt = 0L
        var deltaCursor: String? = null

        val summaryFields = listOf(
            "customId", "driverPhone", "driverName", "driverId", "carNo",
            "startPoint", "endPoint", "startLat", "startLng", "endLat", "endLng",
            "distance", "cost", "date", "timestamp", "startTime", "endTime",
            "waitingFare", "distanceFare", "isManualTrip", "isDongOrder", "dongPrice",
            "visibleOrderId", "orderDisplayIdV2", "orderIdSchemeVersion",
            "demandFare", "locations", "minusStops", "minusDemandFare",
            "totalExtraChargesFare", "serviceFee", "customServiceFee", "appCommission",
            "isAdminOrder", "adminOrderCommission", "domeFee"
        )

        fun mapTrip(data: Map<String, Any>, documentId: String): TripRecord {
            val routeList = mutableListOf<RoutePoint>()
            try {
                val rArrayStr = data["routePath"] as? String
                if (!rArrayStr.isNullOrEmpty()) {
                    val rArray = JSONArray(rArrayStr)
                    for (i in 0 until rArray.length()) {
                        val pt = rArray.getJSONObject(i)
                        routeList.add(RoutePoint(pt.getDouble("lat"), pt.getDouble("lng")))
                    }
                }
            } catch (_: Exception) {}

            val extraPayload = TripAuditCodec.decode(data["extraChargesMap"] as? String)

            val rmMap = mutableMapOf<String, Int>()
            try {
                val rmObjStr = data["extraChargesRemovedMap"] as? String
                if (!rmObjStr.isNullOrEmpty()) {
                    val rmObj = JSONObject(rmObjStr)
                    val keys = rmObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        rmMap[key] = rmObj.getInt(key)
                    }
                }
            } catch (_: Exception) {}

            return TripRecord(
                id = (data["customId"] as? String ?: documentId).also { customId ->
                    TripDetailLoader.rememberDocumentId(customId, documentId)
                },
                driverPhone = data["driverPhone"] as? String ?: "",
                driverName = data["driverName"] as? String ?: "",
                driverId = data["driverId"] as? String ?: "",
                carNo = data["carNo"] as? String ?: "",
                startPoint = data["startPoint"] as? String ?: "",
                endPoint = data["endPoint"] as? String ?: "",
                startLat = (data["startLat"] as? Number)?.toDouble() ?: 0.0,
                startLng = (data["startLng"] as? Number)?.toDouble() ?: 0.0,
                endLat = (data["endLat"] as? Number)?.toDouble() ?: 0.0,
                endLng = (data["endLng"] as? Number)?.toDouble() ?: 0.0,
                distance = (data["distance"] as? Number)?.toDouble() ?: 0.0,
                cost = (data["cost"] as? Number)?.toInt() ?: 0,
                date = data["date"] as? String ?: "",
                timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
                startTime = (data["startTime"] as? Number)?.toLong() ?: 0L,
                endTime = (data["endTime"] as? Number)?.toLong() ?: 0L,
                waitingFare = (data["waitingFare"] as? Number)?.toInt() ?: 0,
                distanceFare = (data["distanceFare"] as? Number)?.toInt() ?: 0,
                isManualTrip = data["isManualTrip"] as? Boolean ?: false,
                isDongOrder = data["isDongOrder"] as? Boolean ?: false,
                dongPrice = (data["dongPrice"] as? Number)?.toInt() ?: 0,
                visibleOrderId = data["visibleOrderId"] as? String ?: "",
                demandFare = (data["demandFare"] as? Number)?.toInt() ?: 0,
                locations = (data["locations"] as? Number)?.toInt() ?: 2,
                minusStops = (data["minusStops"] as? Number)?.toInt() ?: 0,
                minusDemandFare = (data["minusDemandFare"] as? Number)?.toInt() ?: 0,
                totalExtraChargesFare = (data["totalExtraChargesFare"] as? Number)?.toInt() ?: 0,
                serviceFee = (data["serviceFee"] as? Number)?.toInt() ?: 0,
                customServiceFee = (data["customServiceFee"] as? Number)?.toInt() ?: 0,
                appCommission = (data["appCommission"] as? Number)?.toInt() ?: 0,
                isAdminOrder = data["isAdminOrder"] as? Boolean ?: false,
                adminOrderCommission = (data["adminOrderCommission"] as? Number)?.toInt() ?: 0,
                domeFee = (data["domeFee"] as? Number)?.toInt() ?: 0,
                fareAuditJson = extraPayload.fareAuditJson,
                settlementVersion = extraPayload.settlementVersion,
                orderDisplayIdV2 = data["orderDisplayIdV2"] as? String ?: "",
                orderIdSchemeVersion = (data["orderIdSchemeVersion"] as? Number)?.toInt() ?: 0,
                routePath = routeList,
                extraChargesMap = extraPayload.extraCounts,
                extraChargesRemovedMap = rmMap
            )
        }

        fun trimAndEmit() {
            val ordered = currentTrips.entries
                .sortedByDescending { it.value.timestamp }
                .take(100)

            val keepIds = ordered.mapTo(HashSet()) { it.key }
            currentTrips.keys.removeAll { it !in keepIds }
            trySend(ordered.map { it.value }).isSuccess
        }

        suspend fun performFullSnapshot(): Boolean {
            return try {
                val results = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_TRIPS,
                    queries = listOf(
                        Query.select(summaryFields),
                        Query.orderDesc("timestamp"),
                        Query.limit(100)
                    )
                )

                currentTrips.clear()
                results.documents.forEach { doc ->
                    currentTrips[doc.id] = mapTrip(doc.data, doc.id)
                }
                deltaCursor = results.documents.mapNotNull { it.updatedAt }.maxOrNull()
                lastFullSnapshotAt = System.currentTimeMillis()
                trimAndEmit()
                true
            } catch (e: Exception) {
                android.util.Log.e("TripRepository", "Full trip snapshot failed", e)
                false
            }
        }

        suspend fun syncFullSnapshot(force: Boolean = false): Boolean = syncMutex.withLock {
            if (!AppSyncCoordinator.isForeground.value) return@withLock false
            if (!force &&
                currentTrips.isNotEmpty() &&
                System.currentTimeMillis() - lastFullSnapshotAt < 3_600_000L
            ) return@withLock true

            performFullSnapshot()
        }

        suspend fun syncRecoveryDelta(): Boolean = syncMutex.withLock {
            if (!AppSyncCoordinator.isForeground.value) return@withLock false

            val cursor = deltaCursor
            if (cursor.isNullOrBlank() || currentTrips.isEmpty()) {
                return@withLock performFullSnapshot()
            }
            val recoveryCursor: String = requireNotNull(cursor)

            return@withLock try {
                val results = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_TRIPS,
                    queries = listOf(
                        Query.greaterThan("\$updatedAt", recoveryCursor),
                        Query.orderAsc("\$updatedAt"),
                        Query.limit(100),
                        Query.select(summaryFields)
                    )
                )

                if (results.documents.size >= 100) {
                    android.util.Log.i(
                        "TripRepository",
                        "Trip recovery delta reached cap; using bounded full snapshot"
                    )
                    return@withLock performFullSnapshot()
                }

                var newestCursor = recoveryCursor
                results.documents.forEach { doc ->
                    doc.updatedAt?.let { updatedAt ->
                        if (updatedAt > newestCursor) newestCursor = updatedAt
                    }
                    currentTrips[doc.id] = mapTrip(doc.data, doc.id)
                }

                deltaCursor = newestCursor
                if (results.documents.isNotEmpty()) trimAndEmit()
                true
            } catch (e: Exception) {
                android.util.Log.e("TripRepository", "Trip recovery delta failed", e)
                false
            }
        }

        val realtimeSubscription = AppRealtimeHub.subscribe(channel) { event ->
            @Suppress("UNCHECKED_CAST")
            val payload = event.payload as? Map<String, Any> ?: return@subscribe
            val documentId = payload["\$id"] as? String ?: return@subscribe

            when {
                event.events.any { it.contains(".delete") } -> {
                    if (currentTrips.remove(documentId) != null) trimAndEmit()
                }
                event.events.any { it.contains(".create") || it.contains(".update") } -> {
                    if (payload["timestamp"] !is Number) {
                        launch(Dispatchers.IO) { syncRecoveryDelta() }
                        return@subscribe
                    }
                    currentTrips[documentId] = mapTrip(payload, documentId)
                    trimAndEmit()
                }
            }
        }

        val lifecycleJob = launch(Dispatchers.IO) {
            var wasForeground = false
            combine(
                AppSyncCoordinator.isForeground,
                AppSyncCoordinator.refreshVersion
            ) { foreground, version -> foreground to version }
                .distinctUntilChanged()
                .collectLatest { (foreground, _) ->
                    val enteredForeground = foreground && !wasForeground
                    wasForeground = foreground

                    if (!foreground) return@collectLatest

                    val request = AppSyncCoordinator.lastRequest.value
                    if (enteredForeground || request.refreshTrips) {
                        val forceFull = currentTrips.isEmpty() ||
                            request.reason == "MANUAL_REFRESH" ||
                            request.reason == "AUTH_READY"

                        if (forceFull) syncFullSnapshot(force = true)
                        else syncRecoveryDelta()
                    }
                }
        }

        val safetyJob = launch(Dispatchers.IO) {
            while (isActive) {
                delay(900_000L)
                if (!AppSyncCoordinator.isForeground.value) continue

                if (System.currentTimeMillis() - lastFullSnapshotAt >= 3_600_000L) {
                    syncFullSnapshot(force = true)
                } else {
                    syncRecoveryDelta()
                }
            }
        }

        awaitClose {
            lifecycleJob.cancel()
            safetyJob.cancel()
            realtimeSubscription.close()
        }
    }.flowOn(Dispatchers.IO)
}
