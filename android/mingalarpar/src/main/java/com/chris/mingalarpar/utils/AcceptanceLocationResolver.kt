package com.chris.mingalarpar.utils

import android.location.Location
import io.appwrite.Query

/**
 * Immutable acceptance point: fresh ActiveDriverLocation first, fresh local GPS fallback.
 */
object AcceptanceLocationResolver {
    private const val MAX_AGE_MS = 120_000L
    private const val MAX_FUTURE_SKEW_MS = 30_000L
    private const val MAX_LOCAL_ACCURACY_METERS = 500f

    data class AcceptancePoint(
        val latitude: Double,
        val longitude: Double,
        val capturedAtMs: Long,
        val accuracyMeters: Double,
        val source: String
    ) {
        fun asPair(): Pair<Double, Double> = latitude to longitude
    }

    suspend fun resolveDetailed(
        driverPhone: String,
        location: Location? = LocationTracker.currentLocation.value
    ): AcceptancePoint? {
        loadFreshPresence(driverPhone)?.let { return it }
        return validFreshLocal(location)
    }

    // Keep a margin for the request to reach the backend's 120-second gate.
    suspend fun resolveForOrderAccept(driverPhone: String): AcceptancePoint? {
        fun usable(p: AcceptancePoint?): AcceptancePoint? = p?.takeIf {
            System.currentTimeMillis() - it.capturedAtMs in -MAX_FUTURE_SKEW_MS..90_000L
        }
        usable(validFreshLocal(LocationTracker.currentLocation.value))?.let { return it }
        usable(loadFreshPresence(driverPhone))?.let { return it }
        val requested = ActiveDriverPresenceManager.requestAcceptanceLocation()
        return usable(validFreshLocal(requested))
    }

    // Customer assignment requires a genuinely fresh fix; no timestamp renewal.
    suspend fun resolveCustomerDetailed(driverPhone: String): AcceptancePoint? {
        resolveDetailed(driverPhone)?.let { return it }
        val location = ActiveDriverPresenceManager.requestAcceptanceLocation()
        return validFreshLocal(location)
    }

    suspend fun resolve(
        driverPhone: String,
        location: Location? = LocationTracker.currentLocation.value
    ): Pair<Double, Double>? = resolveDetailed(driverPhone, location)?.asPair()

    fun authoritativePairFromResponse(
        response: org.json.JSONObject,
        fallback: AcceptancePoint
    ): Pair<Double, Double> {
        val lat = response.optDouble("acceptanceLat", Double.NaN)
        val lng = response.optDouble("acceptanceLng", Double.NaN)
        val at = response.optLong("acceptanceLocationAt", 0L)
        val accuracy = response.optDouble("acceptanceAccuracyMeters", Double.NaN)
        val server = validPoint(lat, lng, at, accuracy, System.currentTimeMillis())
        return server?.let { it.first to it.second } ?: fallback.asPair()
    }

    private suspend fun loadFreshPresence(driverPhone: String): AcceptancePoint? {
        if (driverPhone.isBlank()) return null
        return runCatching {
            val result = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(
                    Query.equal("phone", driverPhone),
                    Query.orderDesc("lastUpdated"),
                    Query.limit(10)
                )
            )
            val now = System.currentTimeMillis()
            result.documents.mapNotNull { row ->
                val updatedAt = (row.data["lastUpdated"] as? Number)?.toLong() ?: return@mapNotNull null
                val lat = (row.data["lat"] as? Number)?.toDouble() ?: return@mapNotNull null
                val lng = (row.data["lng"] as? Number)?.toDouble() ?: return@mapNotNull null
                val point = validPoint(lat, lng, updatedAt, MAX_LOCAL_ACCURACY_METERS.toDouble(), now)
                    ?: return@mapNotNull null
                AcceptancePoint(point.first, point.second, updatedAt, MAX_LOCAL_ACCURACY_METERS.toDouble(), "PRESENCE")
            }.maxByOrNull { it.capturedAtMs }
        }.getOrNull()
    }

    private fun validFreshLocal(location: Location?): AcceptancePoint? {
        location ?: return null
        if (!location.hasAccuracy()) return null
        if (location.accuracy > MAX_LOCAL_ACCURACY_METERS) return null
        val now = System.currentTimeMillis()
        val point = validPoint(
            location.latitude,
            location.longitude,
            location.time,
            location.accuracy.toDouble(),
            now
        ) ?: return null
        return AcceptancePoint(point.first, point.second, location.time, location.accuracy.toDouble(), "LOCAL")
    }

    private fun validPoint(
        latitude: Double,
        longitude: Double,
        capturedAtMs: Long,
        accuracyMeters: Double,
        nowMs: Long
    ): Pair<Double, Double>? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        if (latitude == 0.0 && longitude == 0.0) return null
        if (capturedAtMs <= 0L || capturedAtMs > nowMs + MAX_FUTURE_SKEW_MS) return null
        if (nowMs - capturedAtMs > MAX_AGE_MS) return null
        if (!accuracyMeters.isFinite() || accuracyMeters < 0.0 || accuracyMeters > MAX_LOCAL_ACCURACY_METERS) return null
        return latitude to longitude
    }
}
