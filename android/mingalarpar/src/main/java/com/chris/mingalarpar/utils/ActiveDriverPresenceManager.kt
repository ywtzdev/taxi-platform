package com.chris.mingalarpar.utils

import com.taxi.core.core.domain.AccountRole
import com.chris.mingalarpar.services.DriverPresenceLocationService

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import com.chris.mingalarpar.core.backend.V39BusinessApi
import org.json.JSONObject
import com.taxi.core.utils.DriverAvailability
import com.taxi.core.utils.LocationAge
import com.taxi.core.utils.PlatformDriverLocation

/**
 * Publishes a lightweight logged-in presence independently from the taxi meter.
 * GPS is requested once on login and then only on meaningful movement while idle.
 */
object ActiveDriverPresenceManager {
    private const val TAG = "ActivePresence"
    private const val PREFS_NAME = "MingalarParTaxiPrefs"
    private const val LOCATION_CACHE_PREFS = "DriverLocationCache"
    private const val MAX_LOCATION_CACHE_AGE_MS = 24L * 60L * 60L * 1_000L
    private const val HEARTBEAT_MS = 60_000L
    private const val MIN_IDLE_MOVEMENT_METERS = 20f
    private const val STARTUP_LOCATION_INTERVAL_MS = 2_000L
    private const val STARTUP_LOCATION_TIMEOUT_MS = 12_000L
    private const val PREFERRED_STARTUP_ACCURACY_METERS = 250f
    private const val MAX_USABLE_ACCURACY_METERS = 3_000f
    private const val MAX_DISPATCH_FIX_AGE_MS = 120_000L
    private const val MAX_FUTURE_FIX_SKEW_MS = 30_000L
    private const val MAX_DISPATCH_ACCURACY_METERS = 500f

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val writeMutex = Mutex()
    private val startupLocationLock = Any()

    private var appContext: Context? = null
    private var fusedClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null
    private var startupLocationCallback: LocationCallback? = null
    private var startupTimeoutJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile private var phone: String = ""
    @Volatile private var baseRole: String = "Driver"
    @Volatile private var offline: Boolean = false
    @Volatile private var tracking: Boolean = false
    @Volatile private var appVisible: Boolean = false

    @Volatile private var assignedCustomerOrderId: String = ""
    @Volatile private var assignedCustomerPhone: String = ""
    private var assignedPublishJob: Job? = null

    fun hasAssignedCustomerRide(): Boolean = assignedCustomerOrderId.isNotBlank() && assignedCustomerPhone.isNotBlank()

    fun updateAssignedCustomerRide(orderId: String, driverPhone: String) {
        val next = orderId.trim()
        val nextPhone = if (next.isBlank()) "" else driverPhone.trim()
        if (next == assignedCustomerOrderId && nextPhone == assignedCustomerPhone) return
        assignedPublishJob?.cancel()
        assignedPublishJob = null
        assignedCustomerOrderId = next
        assignedCustomerPhone = nextPhone
        updateAvailabilityLocationService()
    }

    /** Publish the exact genuine acceptance snapshot through the same serialized
     * path as live service fixes. The timestamp is never refreshed artificially. */
    fun publishAcceptanceSnapshot(orderId: String, driverPhone: String, fix: AcceptanceLocationResolver.AcceptancePoint) {
        if (orderId != assignedCustomerOrderId || driverPhone != assignedCustomerPhone) return
        val snapshot = Location("callmetaxi-acceptance").apply {
            latitude = fix.latitude; longitude = fix.longitude; time = fix.capturedAtMs
            accuracy = fix.accuracyMeters.toFloat(); bearing = 0f
        }
        publishAssignedCustomerFix(snapshot)
    }

    private fun publishAssignedCustomerFix(location: Location) {
        if (!hasAssignedCustomerRide() || !isFreshDispatchFix(location) || !validLocation(location)) return
        if (assignedCustomerPhone != phone || assignedPublishJob?.isActive == true) return
        val orderId = assignedCustomerOrderId
        val snapshotPhone = assignedCustomerPhone
        val expectedEpoch = SessionEventGate.sessionEpoch.value
        val copy = Location(location)
        if (expectedEpoch.isBlank()) return
        LocationTracker.updateLocation(copy)
        assignedPublishJob = scope.launch {
            try {
                if (orderId != assignedCustomerOrderId || snapshotPhone != phone ||
                    !SessionEventGate.isCurrent(expectedEpoch) || !isFreshDispatchFix(copy)) return@launch
                V39BusinessApi.call(
                    action = "CUSTOMER_RIDE_GPS",
                    payload = JSONObject().put("orderId", orderId).put("lat", copy.latitude).put("lng", copy.longitude)
                        .put("bearing", if (copy.hasBearing()) copy.bearing.toDouble() else 0.0)
                        .put("accuracy", if (copy.hasAccuracy()) copy.accuracy.toDouble() else 500.0)
                        .put("fixAt", copy.time).put("fixAgeMs", LocationAge.ageMs(copy).coerceAtLeast(0L)),
                    expectedSessionEpoch = expectedEpoch
                )
                android.util.Log.i("CallmeAccept", "GPS_PUBLISH_OK")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Only a bounded public code; never a response body or identity.
                val code = (failure as? com.taxi.core.backend.V39BackendException)?.code
                    ?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) } ?: "GPS_PUBLISH_FAILED"
                android.util.Log.i("CallmeAccept", "GPS_PUBLISH_ERROR_$code")
                Log.w("CustomerRideGPS", "Live fix publication: $code; next real fix will retry")
            }
        }
    }

    /** Acquire an acceptance fix even for staff excluded from the fleet feed.
     * This reads GPS only: it does not publish idle presence or start metering. */
    @SuppressLint("MissingPermission")
    suspend fun requestAcceptanceLocation(): Location? {
        if (appContext == null || fusedClient == null) init(AppwriteClient.appContext)
        val context = appContext ?: return null
        val client = fusedClient
        val epoch = SessionEventGate.sessionEpoch.value
        if (epoch.isBlank()) return null
        android.util.Log.i("CallmeAccept", "GPS_REQUEST permission=" + hasLocationPermission(context))
        if (!hasLocationPermission(context)) throw IllegalStateException("Location permission ကို ဖွင့်ပေးပါ။")
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
        if (manager != null && !androidx.core.location.LocationManagerCompat.isLocationEnabled(manager)) {
            android.util.Log.i("CallmeAccept", "GPS_DISABLED")
            throw IllegalStateException("ဖုန်းရဲ့ Location / GPS ကို ဖွင့်ပေးပါ။")
        }
        // A null/failed Google fix must not terminate the native GPS acquisition.
        return withContext(Dispatchers.Main.immediate) {
            val cancellation = CancellationTokenSource()
            var stopPlatform: (() -> Unit)? = null
            var delivered = false
            try {
                withTimeoutOrNull(30_000L) {
                    suspendCancellableCoroutine<Location?> { continuation ->
                        continuation.invokeOnCancellation { cancellation.cancel() }
                        fun deliver(location: Location?, source: String) {
                            if (!continuation.isActive || !SessionEventGate.isCurrent(epoch)) return
                            val usable = location?.takeIf { validLocation(it) && isFreshDispatchFix(it) } ?: return
                            val copy = Location(usable)
                            delivered = true
                            android.util.Log.i("CallmeAccept", "GPS_FIX source=$source")
                            LocationTracker.updateLocation(copy)
                            continuation.resume(copy)
                        }
                        stopPlatform = PlatformDriverLocation.subscribe(context, 1_000L) { deliver(it, "NATIVE") }
                        try {
                            client?.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancellation.token)
                                ?.addOnSuccessListener { location -> deliver(location, "GOOGLE") }
                                ?.addOnFailureListener { /* Native providers continue until timeout. */ }
                        } catch (_: Exception) { /* Native providers continue until timeout. */ }
                    }
                }
            } finally {
                cancellation.cancel()
                stopPlatform?.invoke()
                android.util.Log.i("CallmeAccept", "GPS_FINISHED delivered=$delivered")
            }
        }
    }

    private var activeDocumentId: String? = null
    private var lastKnownLocation: Location? = null
    private var lastPublishedLocation: Location? = null
    private var lastPublishedRole: String = ""
    private var lastPublishedTracking: Boolean? = null

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        fusedClient = runCatching { LocationServices.getFusedLocationProviderClient(context.applicationContext) }.getOrNull()
        restoreCachedLocation(context.applicationContext)
        startHeartbeat()
    }

    fun setAppVisible(visible: Boolean) {
        appVisible = visible
        if (visible && isPresenceEligible()) {
            // Foreground/login path: acquire one precise fix immediately.
            refreshLocation()
        } else {
            stopStartupLocationUpdates()
        }
        // Low-rate idle location continuity belongs to a foreground service so
        // Distance Dispatch remains fresh when the UI goes to background.
        stopIdleLocationUpdates()
        if (visible) updateAvailabilityLocationService()
    }

    fun updateSession(
        newPhone: String,
        role: String,
        isOffline: Boolean,
        isTracking: Boolean
    ) {
        val normalizedPhone = newPhone.trim()
        val normalizedRole = role.ifBlank { "Driver" }
        val previousPhone = phone
        val wasEligible = isPresenceEligible(previousPhone, baseRole)
        val willBeEligible = isPresenceEligible(normalizedPhone, normalizedRole)
        val identityChanged = previousPhone != normalizedPhone
        val eligibilityChanged = wasEligible != willBeEligible
        val statusChanged = baseRole != normalizedRole || offline != isOffline || tracking != isTracking

        phone = normalizedPhone
        baseRole = normalizedRole
        offline = isOffline
        tracking = isTracking

        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean(DriverAvailability.OFFLINE_KEY, isOffline)
            ?.apply()

        if (identityChanged || eligibilityChanged) {
            activeDocumentId = null
            lastPublishedLocation = null
            lastPublishedRole = ""
            lastPublishedTracking = null
            if (previousPhone.isNotBlank()) removePresenceFor(previousPhone)
        }

        if (!willBeEligible) {
            stopStartupLocationUpdates()
            stopIdleLocationUpdates()
            updateAvailabilityLocationService()
            if (normalizedPhone.isNotBlank()) removePresenceFor(normalizedPhone)
            return
        }

        val trackerLocation = LocationTracker.currentLocation.value
        if (trackerLocation != null) lastKnownLocation = trackerLocation

        if (statusChanged || identityChanged) {
            lastKnownLocation?.let { publish(it, force = true) }
        }
        // Login/session hydration always requests a fresh high-accuracy fix.
        refreshLocation()
        stopIdleLocationUpdates()
        updateAvailabilityLocationService()
    }

    fun updateTracking(isTracking: Boolean) {
        if (!isPresenceEligible()) return
        if (tracking == isTracking) return
        tracking = isTracking
        if (isTracking) stopStartupLocationUpdates()
        lastKnownLocation?.takeIf { isFreshDispatchFix(it) }?.let { publish(it, force = true) }
        stopIdleLocationUpdates()
        updateAvailabilityLocationService()
    }

    fun removeForAppClose() {
        val activePhone = phone
        stopStartupLocationUpdates()
        stopIdleLocationUpdates()
        stopAvailabilityLocationService()
        activeDocumentId = null
        lastPublishedLocation = null
        if (activePhone.isNotBlank() && !tracking) removePresenceFor(activePhone)
    }

    fun clearSession() {
        assignedCustomerOrderId = ""
        assignedCustomerPhone = ""
        assignedPublishJob?.cancel()
        assignedPublishJob = null
        val oldPhone = phone
        phone = ""
        activeDocumentId = null
        lastKnownLocation = null
        lastPublishedLocation = null
        lastPublishedRole = ""
        lastPublishedTracking = null
        stopStartupLocationUpdates()
        stopIdleLocationUpdates()
        stopAvailabilityLocationService()
        if (oldPhone.isNotBlank()) removePresenceFor(oldPhone)
    }

    @SuppressLint("MissingPermission")
    fun refreshLocation() {
        val context = appContext ?: return
        if (!isPresenceEligible() || !hasLocationPermission(context)) return
        val client = fusedClient ?: return

        runCatching {
            // Show a cached non-zero location immediately, even when Android reports
            // a temporarily wide indoor accuracy radius. A fresher fix replaces it.
            client.lastLocation.addOnSuccessListener { location ->
                // Never turn an old cached fix into a fresh server timestamp.
                if (location != null && validLocation(location) && isFreshDispatchFix(location)) {
                    handleLocation(location, force = lastPublishedLocation == null)
                }
            }

            // A cold device often has no balanced-power fix. Request one precise fix
            // and keep a short bounded callback as a fallback; never wait forever.
            val cancellation = CancellationTokenSource()
            scope.launch {
                delay(STARTUP_LOCATION_TIMEOUT_MS)
                cancellation.cancel()
            }
            client.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                cancellation.token
            ).addOnSuccessListener { location ->
                if (location != null && validLocation(location) && isFreshDispatchFix(location)) {
                    handleLocation(location, force = lastPublishedLocation == null)
                    if (!location.hasAccuracy() || location.accuracy <= PREFERRED_STARTUP_ACCURACY_METERS) {
                        stopStartupLocationUpdates()
                    }
                }
            }.addOnFailureListener { exception ->
                Log.w(TAG, "One-shot current location unavailable", exception)
            }
            startStartupLocationUpdates()
        }.onFailure { exception ->
            Log.w(TAG, "Location refresh request failed", exception)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startStartupLocationUpdates() {
        val context = appContext ?: return
        if (!appVisible || !isPresenceEligible() || !hasLocationPermission(context)) return
        // Avoid a redundant 12s high-accuracy startup loop when an active location service already runs.
        if (DriverPresenceLocationService.isCurrentlyRunning || tracking) return

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val location = result.lastLocation ?: return
                if (!validLocation(location) || !isFreshDispatchFix(location)) return
                handleLocation(location, force = lastPublishedLocation == null)
                if (!location.hasAccuracy() || location.accuracy <= PREFERRED_STARTUP_ACCURACY_METERS) {
                    stopStartupLocationUpdates()
                }
            }
        }
        synchronized(startupLocationLock) {
            if (startupLocationCallback != null) return
            startupLocationCallback = callback
        }
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            STARTUP_LOCATION_INTERVAL_MS
        )
            .setMinUpdateIntervalMillis(1_000L)
            .setMinUpdateDistanceMeters(0f)
            .build()

        runCatching {
            fusedClient?.requestLocationUpdates(request, callback, Looper.getMainLooper())
            val timeoutJob = scope.launch {
                delay(STARTUP_LOCATION_TIMEOUT_MS)
                stopStartupLocationUpdates()
            }
            synchronized(startupLocationLock) {
                if (startupLocationCallback === callback) {
                    startupTimeoutJob?.cancel()
                    startupTimeoutJob = timeoutJob
                } else {
                    timeoutJob.cancel()
                }
            }
        }.onFailure { exception ->
            synchronized(startupLocationLock) {
                if (startupLocationCallback === callback) {
                    startupLocationCallback = null
                }
            }
            Log.e(TAG, "Startup location subscription failed", exception)
        }
    }

    private fun stopStartupLocationUpdates() {
        val (timeoutJob, callback) = synchronized(startupLocationLock) {
            val job = startupTimeoutJob
            startupTimeoutJob = null
            val cb = startupLocationCallback
            startupLocationCallback = null
            job to cb
        }
        timeoutJob?.cancel()
        if (callback != null) {
            runCatching { fusedClient?.removeLocationUpdates(callback) }
        }
    }

    private fun stopIdleLocationUpdates() {
        val callback = locationCallback ?: return
        locationCallback = null
        runCatching { fusedClient?.removeLocationUpdates(callback) }
    }

    private fun handleLocation(location: Location, force: Boolean) {
        if (!validLocation(location) || !isFreshDispatchFix(location)) return
        lastKnownLocation = location
        cacheLocation(location)
        LocationTracker.updateLocation(location)
        val previous = lastPublishedLocation
        val moved = previous == null || previous.distanceTo(location) >= MIN_IDLE_MOVEMENT_METERS
        val bearingChanged = previous != null && location.hasBearing() &&
            abs(previous.bearing - location.bearing) >= 15f
        if (force || moved || bearingChanged) publish(location, force = force)
    }

    // Keep the last valid fix locally so Driver Mode can render immediately after
    // a process restart. A fresh high-accuracy request still replaces this value.
    private fun restoreCachedLocation(context: Context) {
        val prefs = context.getSharedPreferences(LOCATION_CACHE_PREFS, Context.MODE_PRIVATE)
        val savedAt = prefs.getLong("savedAt", 0L)
        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > MAX_LOCATION_CACHE_AGE_MS) return
        val lat = java.lang.Double.longBitsToDouble(prefs.getLong("latBits", 0L))
        val lng = java.lang.Double.longBitsToDouble(prefs.getLong("lngBits", 0L))
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return

        val cached = Location("callmetaxi-cache").apply {
            latitude = lat
            longitude = lng
            accuracy = prefs.getFloat("accuracy", 1_000f).coerceAtLeast(1f)
            bearing = prefs.getFloat("bearing", 0f)
            time = prefs.getLong("locationTime", savedAt).takeIf { it > 0L } ?: savedAt
        }
        lastKnownLocation = cached
        LocationTracker.updateLocation(cached)
    }

    private fun cacheLocation(location: Location) {
        val context = appContext ?: return
        if (!validLocation(location)) return
        context.getSharedPreferences(LOCATION_CACHE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong("latBits", java.lang.Double.doubleToRawLongBits(location.latitude))
            .putLong("lngBits", java.lang.Double.doubleToRawLongBits(location.longitude))
            .putFloat("accuracy", if (location.hasAccuracy()) location.accuracy else 1_000f)
            .putFloat("bearing", if (location.hasBearing()) location.bearing else 0f)
            .putLong("locationTime", location.time.takeIf { it > 0L } ?: System.currentTimeMillis())
            .putLong("savedAt", System.currentTimeMillis())
            .apply()
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (appVisible && isPresenceEligible() && !offline && !tracking) {
                    // Heartbeat means "obtain a real fix", never "re-stamp cached GPS".
                    refreshLocation()
                }
            }
        }
    }

    private fun publish(location: Location, force: Boolean) {
        val snapshotPhone = phone
        if (!isPresenceEligible(snapshotPhone, baseRole) || !validLocation(location)) return
        val role = publishedRole()
        val stateChanged = role != lastPublishedRole || tracking != lastPublishedTracking
        val previous = lastPublishedLocation
        if (!force && !stateChanged && previous != null && previous.distanceTo(location) < MIN_IDLE_MOVEMENT_METERS) return

        val locationCopy = Location(location)
        scope.launch {
            writeMutex.withLock {
                if (snapshotPhone != phone || !isPresenceEligible()) return@withLock
                try {
                    val data = mapOf(
                        "phone" to snapshotPhone,
                        "role" to role,
                        "lat" to locationCopy.latitude,
                        "lng" to locationCopy.longitude,
                        "bearing" to (if (locationCopy.hasBearing()) locationCopy.bearing.toDouble() else 0.0),
                        // Smart Distance freshness is based on the actual Fused/GPS fix time.
                        "lastUpdated" to dispatchFixTimeMs(locationCopy),
                        "isTracking" to tracking
                    )
                    val documentId = resolveDocumentId(snapshotPhone)
                    if (documentId == null) {
                        val created = AppwriteClient.databases.createDocument(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                            documentId = ID.unique(),
                            data = data
                        )
                        activeDocumentId = created.id
                    } else {
                        try {
                            AppwriteClient.databases.updateDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = documentId,
                                data = data
                            )
                        } catch (exception: Exception) {
                            val notFound = (exception as? io.appwrite.exceptions.AppwriteException)?.code == 404 ||
                                exception.message?.contains("not found", ignoreCase = true) == true ||
                                exception.message?.contains("404") == true
                            if (!notFound) throw exception
                            activeDocumentId = null
                            val created = AppwriteClient.databases.createDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = ID.unique(),
                                data = data
                            )
                            activeDocumentId = created.id
                        }
                    }
                    lastPublishedLocation = locationCopy
                    lastPublishedRole = role
                    lastPublishedTracking = tracking
                } catch (exception: Exception) {
                    Log.e(TAG, "Presence publish failed", exception)
                }
            }
        }
    }

    private suspend fun resolveDocumentId(targetPhone: String): String? {
        activeDocumentId?.let { return it }
        val result = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
            queries = listOf(Query.equal("phone", targetPhone), Query.limit(10))
        )
        val first = result.documents.firstOrNull() ?: return null
        activeDocumentId = first.id
        // Historical versions could create duplicate rows. Keep one canonical row.
        result.documents.drop(1).forEach { duplicate ->
            runCatching {
                AppwriteClient.databases.deleteDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                    documentId = duplicate.id
                )
            }
        }
        return first.id
    }

    private fun removePresenceFor(targetPhone: String) {
        scope.launch {
            writeMutex.withLock {
                try {
                    val result = AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                        queries = listOf(Query.equal("phone", targetPhone), Query.limit(10))
                    )
                    result.documents.forEach { document ->
                        runCatching {
                            AppwriteClient.databases.deleteDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = document.id
                            )
                        }
                    }
                } catch (exception: Exception) {
                    Log.e(TAG, "Presence removal failed", exception)
                }
            }
        }
    }

    /**
     * Called only by the low-rate foreground availability service. This is a
     * real FusedLocation fix, not a database heartbeat.
     */
    fun onAvailabilityLocation(location: Location) {
        if (hasAssignedCustomerRide()) { publishAssignedCustomerFix(location); return }
        if (!isAvailabilityLocationEligible()) return
        handleLocation(location, force = true)
    }

    private fun updateAvailabilityLocationService() {
        val context = appContext ?: return
        if (SessionEventGate.isActive() && isAvailabilityLocationEligible() && hasLocationPermission(context)) {
            DriverPresenceLocationService.start(context)
        } else {
            DriverPresenceLocationService.stop(context)
        }
    }

    private fun stopAvailabilityLocationService() {
        appContext?.let { DriverPresenceLocationService.stop(it) }
    }

    private fun isAvailabilityLocationEligible(): Boolean =
        hasAssignedCustomerRide() || (isPresenceEligible() && !offline && !tracking)

    private fun dispatchFixTimeMs(location: Location): Long = LocationAge.fixTimeMs(location)

    private fun isFreshDispatchFix(location: Location): Boolean {
        if (location.time <= 0L && location.elapsedRealtimeNanos <= 0L) return false
        if (location.hasAccuracy() && location.accuracy > MAX_DISPATCH_ACCURACY_METERS) return false
        val age = LocationAge.ageMs(location)
        return age >= -MAX_FUTURE_FIX_SKEW_MS && age <= MAX_DISPATCH_FIX_AGE_MS
    }

    private fun publishedRole(): String = if (offline) {
        "Offline"
    } else {
        AccountRole.fromWire(baseRole).wireValue.ifBlank { baseRole.ifBlank { "Driver" } }
    }

    private fun isPresenceEligible(
        candidatePhone: String = phone,
        candidateRole: String = baseRole
    ): Boolean = candidatePhone.isNotBlank() && !candidateRole.equals("Customer", true)

    private fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun validLocation(location: Location): Boolean =
        location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0 &&
            !(location.latitude == 0.0 && location.longitude == 0.0) &&
            (!location.hasAccuracy() || location.accuracy <= MAX_USABLE_ACCURACY_METERS)
}
