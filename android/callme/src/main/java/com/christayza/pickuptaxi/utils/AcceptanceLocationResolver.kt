package com.christayza.pickuptaxi.utils

import android.location.Location
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import com.taxi.core.utils.LocationAge

object AcceptanceLocationResolver {
    private const val MAX_AGE_MS = 120_000L
    private const val MAX_FUTURE_SKEW_MS = 30_000L
    private const val MAX_LOCAL_ACCURACY_METERS = 500f

    /** elapsedNanos > 0: a fix from this phone's GPS, its true age is known (see LocationAge). */
    data class Fix(val lat: Double, val lng: Double, val fixAt: Long, val accuracy: Float, val bearing: Float, val elapsedNanos: Long = 0L) {
        fun ageMsNow(): Long? = if (elapsedNanos > 0L) (android.os.SystemClock.elapsedRealtimeNanos() - elapsedNanos) / 1_000_000L else null
    }

    suspend fun resolve(driverPhone: String, location: Location? = LocationTracker.currentLocation.value): Pair<Double, Double>? =
        resolveSnapshot(driverPhone, location)?.let { it.lat to it.lng }

    suspend fun resolveSnapshot(driverPhone: String, location: Location? = LocationTracker.currentLocation.value): Fix? {
        val epoch = SessionEventGate.sessionEpoch.value
        if (!SessionEventGate.isCurrent(epoch)) return null
        toFix(location)?.let {
            android.util.Log.i("CallmeAccept", "GPS_CACHE_READY")
            return it
        }
        val fix = firstUsableAcceptanceFix(30_000L, listOf(
            { withTimeoutOrNull(3_000L) { loadFreshPresence(driverPhone) }?.also {
                android.util.Log.i("CallmeAccept", "GPS_PRESENCE_READY")
            } },
            { toFix(ActiveDriverPresenceManager.requestAcceptanceLocation())?.also {
                android.util.Log.i("CallmeAccept", "GPS_DEVICE_READY")
            } }
        ))
        return fix?.takeIf { SessionEventGate.isCurrent(epoch) }
    }

    private fun toFix(location: Location?): Fix? {
        location ?: return null
        val age = LocationAge.ageMs(location)
        if (age < -MAX_FUTURE_SKEW_MS || age > MAX_AGE_MS || (location.hasAccuracy() && location.accuracy > MAX_LOCAL_ACCURACY_METERS)) return null
        val coordinates = valid(location.latitude, location.longitude) ?: return null
        return Fix(coordinates.first, coordinates.second, LocationAge.fixTimeMs(location),
            if (location.hasAccuracy()) location.accuracy else MAX_LOCAL_ACCURACY_METERS,
            if (location.hasBearing()) location.bearing else 0f,
            location.elapsedRealtimeNanos)
    }

    private suspend fun loadFreshPresence(driverPhone: String): Fix? {
        if (driverPhone.isBlank()) return null
        return try {
            val result = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID, collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(Query.equal("phone", driverPhone), Query.limit(100))
            )
            result.documents.mapNotNull { row ->
                if (row.data["phone"] != driverPhone) return@mapNotNull null
                val updatedAt = (row.data["lastUpdated"] as? Number)?.toLong() ?: 0L
                if (!fresh(updatedAt)) return@mapNotNull null
                val coordinate = valid((row.data["lat"] as? Number)?.toDouble(), (row.data["lng"] as? Number)?.toDouble()) ?: return@mapNotNull null
                Fix(coordinate.first, coordinate.second, updatedAt, MAX_LOCAL_ACCURACY_METERS, (row.data["bearing"] as? Number)?.toFloat() ?: 0f)
            }.maxByOrNull { it.fixAt }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun fresh(timestampMs: Long): Boolean {
        if (timestampMs <= 0L) return false
        val now = System.currentTimeMillis()
        if (timestampMs > now + MAX_FUTURE_SKEW_MS) return false
        return now - timestampMs <= MAX_AGE_MS
    }

    private fun valid(latitude: Double?, longitude: Double?): Pair<Double, Double>? {
        if (latitude == null || longitude == null) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        if (latitude == 0.0 && longitude == 0.0) return null
        return latitude to longitude
    }
}
