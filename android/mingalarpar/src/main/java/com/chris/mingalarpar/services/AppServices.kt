package com.chris.mingalarpar.services

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chris.mingalarpar.MainActivity
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import com.taxi.core.models.SharedTrackingData
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.DriverAvailability
import com.chris.mingalarpar.utils.GpsTripPolicy
import com.chris.mingalarpar.utils.LocationTracker
import com.chris.mingalarpar.utils.calculateDistance
import com.google.android.gms.location.*
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.*

class AppRunningService : Service() {
    internal interface WakeLockHandle {
        val isHeld: Boolean
        fun setReferenceCounted(value: Boolean)
        fun acquire(timeoutMs: Long)
        fun release()
    }

    internal class ServiceWakeLockController(
        private val timeoutMs: Long = WAKELOCK_TIMEOUT_MS
    ) {
        private val lock = Any()
        private var handle: WakeLockHandle? = null
        private var released = false

        fun attach(wakeLock: WakeLockHandle?) = synchronized(lock) {
            released = false
            handle = wakeLock?.apply {
                runCatching { setReferenceCounted(false) }
            }
        }

        fun renew(): Boolean = synchronized(lock) {
            if (released) return false
            val target = handle ?: return false
            runCatching {
                target.acquire(timeoutMs)
                true
            }.getOrDefault(false)
        }

        fun release() = synchronized(lock) {
            released = true
            val target = handle
            handle = null
            if (target != null) {
                runCatching {
                    if (target.isHeld) target.release()
                }
            }
        }
    }

    companion object {
        internal const val WAKELOCK_TIMEOUT_MS = 10L * 60_000L

        @Volatile
        var isCurrentlyForeground: Boolean = false

        internal val lifecycleGuard =
            com.taxi.core.services.ForegroundServiceLifecycleGuard<AppRunningService>()

        fun requestStart(context: android.content.Context) {
            val appCtx = context.applicationContext
            val hasLocation = com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(appCtx)
            val isStopping = lifecycleGuard.isStopping()
            val eligible = com.chris.mingalarpar.utils.SessionEventGate.isActive() &&
                com.chris.mingalarpar.core.services.ForegroundServicePolicy.canStartLocationFgs(
                    sdkInt = Build.VERSION.SDK_INT,
                    isAppForeground = com.chris.mingalarpar.utils.AppSyncCoordinator.isForeground.value,
                    isTargetAlreadyRunning = isCurrentlyForeground && !isStopping,
                    isOtherLocationFgsRunning = DriverPresenceLocationService.isCurrentlyRunning &&
                        !DriverPresenceLocationService.lifecycleGuard.isStopping(),
                    hasLocationPermission = hasLocation
                )
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = false) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) {
                return
            }
            val serviceIntent = Intent(appCtx, AppRunningService::class.java)
                .putExtra("MINGALARPAR_FGS_START_PROMISE", true)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appCtx.startForegroundService(serviceIntent)
                else appCtx.startService(serviceIntent)
            }.onFailure { error ->
                lifecycleGuard.onStartLaunchFailed()
                Log.w("AppRunningService", "Could not start meter foreground service: ${error.message}")
            }
        }

        fun requestStop(context: android.content.Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    android.os.Handler(Looper.getMainLooper()).post {
                        if (!lifecycleGuard.shouldExecuteStop(action.service, action.startId)) return@post
                        runCatching {
                            SharedTrackingData.isTracking = false
                            ActiveDriverPresenceManager.updateTracking(false)
                            FloatingWidgetService.stop(action.service)
                            action.service.stopSelf(action.startId)
                        }
                    }
                }
                // Never call stopService() or startService(STOP_SERVICE) while pending or inactive.
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }
    }

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private val wakeLockController = ServiceWakeLockController(WAKELOCK_TIMEOUT_MS)
    @Volatile private var isServiceRunning = false

    // Dynamic Location State
    private var isMoving = true
    private var lastLocationForMovement: Location? = null
    private var lastMovementCheckTime = 0L

    // Live Location
    private var lastParseWriteTime = 0L
    private var lastParseWriteLoc: Location? = null

    // Database query tracking
    @Volatile private var activeLocationObjectId: String? = null

    // Appwrite Write Locks
    @Volatile private var isSavingToParse = false
    @Volatile private var isFetchingObjectId = false

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

    // GPS tracking request ownership / recovery state.
    @Volatile private var locationRequestPending = false
    @Volatile private var locationRegistered = false
    @Volatile private var locationRequestStartedAtElapsedMs = 0L
    @Volatile private var lastLocationCallbackElapsedMs = 0L
    private var locationRequestGeneration = 0L
    private var locationWatchdogJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        com.chris.mingalarpar.viewmodels.meter.MeterRuntime.serviceAlive = true
        // Fulfill startForegroundService() immediately in onCreate() so rapid stop/reclaim
        // races on Android 8–16 never throw ForegroundServiceDidNotStartInTimeException.
        val promoted = if (com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(this)) {
            startForegroundServiceSafely()
        } else {
            false
        }
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
        val rawWakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MingalarParTaxi::ServiceWakeLock")
            ?.apply { setReferenceCounted(false) }
        wakeLockController.attach(
            rawWakeLock?.let { lock ->
                object : WakeLockHandle {
                    override val isHeld: Boolean get() = lock.isHeld
                    override fun setReferenceCounted(value: Boolean) = lock.setReferenceCounted(value)
                    override fun acquire(timeoutMs: Long) = lock.acquire(timeoutMs)
                    override fun release() = lock.release()
                }
            }
        )

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                if (!com.chris.mingalarpar.utils.SessionEventGate.isActive()) return
                val meter = com.chris.mingalarpar.viewmodels.meter.MeterRuntime.get(applicationContext, startServiceOnRestore = false)
                lastLocationCallbackElapsedMs = SystemClock.elapsedRealtime()
                locationRegistered = true
                locationRequestPending = false

                // Consume every batched fix in monotonic order. UI location remains conflated,
                // but the meter FIFO receives exactly one ordered copy from this service.
                val ordered = locationResult.locations.sortedWith(
                    compareBy<Location> {
                        it.elapsedRealtimeNanos.takeIf { value -> value > 0L } ?: Long.MAX_VALUE
                    }.thenBy { it.time }
                )
                for (location in ordered) {
                    LocationTracker.updateLocation(location)
                    if (SharedTrackingData.isTracking && !LocationTracker.isTripCapturePaused() &&
                        GpsTripPolicy.usableDeliveredFix(
                            location.latitude,
                            location.longitude,
                            location.hasAccuracy(),
                            if (location.hasAccuracy()) location.accuracy else Float.POSITIVE_INFINITY,
                            location.time,
                            System.currentTimeMillis()
                        )
                    ) {
                        try { meter.processLocationUpdate(location) }
                        catch (error: Exception) { Log.e("AppRunningService", "Meter fix could not be recorded; preserving last confirmed state", error) }
                    }
                    checkMovementStatus(location)
                    publishLiveLocation(location)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always promote FIRST on every path before action/session/tracking early returns.
        val action = intent?.action
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startForegroundServiceSafely() },
            isStillEligible = {
                action != "STOP_SERVICE" &&
                    com.chris.mingalarpar.utils.SessionEventGate.isActive() &&
                    com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(this)
            }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            if (action == "STOP_SERVICE" || lifecycleGuard.isStopRequested()) {
                SharedTrackingData.isTracking = false
                ActiveDriverPresenceManager.updateTracking(false)
                FloatingWidgetService.stop(this)
            } else if (!SharedTrackingData.isTracking) {
                ActiveDriverPresenceManager.updateTracking(false)
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        val meter = com.chris.mingalarpar.viewmodels.meter.MeterRuntime.get(applicationContext, startServiceOnRestore = false)
        SharedTrackingData.isTracking = meter.isTracking.value
        SharedTrackingData.distance = meter.trackingDistance.value
        SharedTrackingData.fare = meter.trackingFare.value

        // Never keep the expensive location foreground service alive while idle.
        if (!SharedTrackingData.isTracking) {
            ActiveDriverPresenceManager.updateTracking(false)
            lifecycleGuard.markStopping(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!isServiceRunning) {
            isServiceRunning = true
            ActiveDriverPresenceManager.updateTracking(true)
            if (!wakeLockController.renew()) {
                Log.w("AppRunningService", "WakeLock unavailable")
            }

            fetchActiveLocationObjectId()
            runCatching { startLocationUpdates(isMoving = true, forceReplace = true) }
                .onFailure { Log.e("AppRunningService", "Location start failed", it) }
            startLocationWatchdog()
        }
        return START_STICKY
    }

    internal fun startForegroundServiceSafely(): Boolean {
        val channelId = "running_channel"
        return com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = 1,
            channelId = channelId,
            smallIconRes = R.mipmap.ic_launcher,
            channelName = "Taxi Meter Background",
            canPromotePrimary = {
                val hasFine = ActivityCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val hasCoarse = ActivityCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasFine && !hasCoarse) {
                    Log.w("AppRunningService", "Location permission missing on API 34+; cannot promote location foreground service")
                    false
                } else {
                    true
                }
            },
            buildNotification = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        channelId,
                        "Taxi Meter Background",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply { description = "Driver Location Tracking" }
                    getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
                }

                val notificationIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
                    notificationIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val stopIntent = Intent(this, AppRunningService::class.java).apply {
                    action = "STOP_SERVICE"
                }
                val stopPendingIntent = PendingIntent.getService(
                    this, 1, stopIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                NotificationCompat.Builder(this, channelId)
                    .setContentTitle("Mingalar Par Taxi Active")
                    .setContentText("Location နှင့် Meter မှတ်တမ်းတင်နေပါသည်")
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentIntent(pendingIntent)
                    .addAction(0, "Turn Off", stopPendingIntent)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setCategory(NotificationCompat.CATEGORY_SERVICE)
                    .setOngoing(true)
                    .protectOnLockScreen(this, channelId, R.mipmap.ic_launcher)
                    .build()
            },
            promotePrimary = { notification ->
                val hasFine = ActivityCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    0
                }
                ServiceCompat.startForeground(this, 1, notification, foregroundType)
                isCurrentlyForeground = true

                if (!hasFine) {
                    Log.w("AppRunningService", "Fine location permission is missing; meter service stays crash-safe without GPS updates")
                }
            },
            onFailureLog = { message, error ->
                if (error != null) Log.e("AppRunningService", message, error)
            }
        )
    }

    // shortService fallback only lives until stopSelf(); stop at once if the system times it out.
    override fun onTimeout(startId: Int) {
        lifecycleGuard.markStopping(this)
        stopSelf(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        lifecycleGuard.markStopping(this)
        stopSelf(startId)
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(isMoving: Boolean, forceReplace: Boolean = false) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationRegistered = false
            locationRequestPending = false
            Log.w("AppRunningService", "MINGALARPAR_GPS_V3 precise_permission_missing")
            return
        }
        if (locationRequestPending && !forceReplace) return

        val generation = ++locationRequestGeneration
        locationRequestPending = true
        locationRegistered = false
        locationRequestStartedAtElapsedMs = SystemClock.elapsedRealtime()
        val intervalMs = if (SharedTrackingData.isTracking || isMoving) 2_000L else 8_000L
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis(1_000L)
            .setMaxUpdateDelayMillis(0L)
            .setMinUpdateDistanceMeters(1f)
            .setWaitForAccurateLocation(false)
            .build()

        fun currentRequest(): Boolean = isServiceRunning && generation == locationRequestGeneration
        fun failed(error: Throwable) {
            if (currentRequest()) {
                locationRequestPending = false
                locationRegistered = false
                Log.w("AppRunningService", "MINGALARPAR_GPS_V3 gps_registration_failed_retry_pending", error)
            }
        }

        runCatching { fusedLocationClient.removeLocationUpdates(locationCallback) }
            .onFailure { Log.w("AppRunningService", "MINGALARPAR_GPS_V3 remove_before_register_failed", it) }

        try {
            fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
                .addOnSuccessListener {
                    if (currentRequest()) {
                        locationRequestPending = false
                        locationRegistered = true
                        if (lastLocationCallbackElapsedMs == 0L) {
                            lastLocationCallbackElapsedMs = SystemClock.elapsedRealtime()
                        }
                        Log.i("AppRunningService", "MINGALARPAR_GPS_V3 gps_registered interval=$intervalMs")
                    }
                }
                .addOnFailureListener(::failed)
        } catch (error: Throwable) {
            failed(error)
        }
    }

    private fun startLocationWatchdog() {
        locationWatchdogJob?.cancel()
        locationWatchdogJob = serviceScope.launch {
            while (isActive && isServiceRunning) {
                delay(10_000L)
                if (!SharedTrackingData.isTracking) continue
                wakeLockController.renew()
                val now = SystemClock.elapsedRealtime()
                if (locationRequestPending && now - locationRequestStartedAtElapsedMs >= 20_000L) {
                    locationRequestGeneration += 1
                    locationRequestPending = false
                    locationRegistered = false
                    Log.w("AppRunningService", "MINGALARPAR_GPS_V3 gps_registration_timeout")
                }
                val callbackGap = if (lastLocationCallbackElapsedMs > 0L) now - lastLocationCallbackElapsedMs else 0L
                if (locationRegistered && callbackGap >= 30_000L) {
                    locationRegistered = false
                    Log.w("AppRunningService", "MINGALARPAR_GPS_V3 callback_gap_restart ms=$callbackGap")
                }
                if (!locationRegistered && !locationRequestPending) {
                    withContext(Dispatchers.Main) { startLocationUpdates(isMoving, forceReplace = true) }
                }
            }
        }
    }

    private fun checkMovementStatus(newLoc: Location) {
        val now = System.currentTimeMillis()
        if (lastLocationForMovement == null) {
            lastLocationForMovement = newLoc
            lastMovementCheckTime = now
            return
        }

        if (now - lastMovementCheckTime >= 30000) {
            val dist = calculateDistance(
                lastLocationForMovement!!.latitude, lastLocationForMovement!!.longitude,
                newLoc.latitude, newLoc.longitude
            ) * 1000.0

            val wasMoving = isMoving
            isMoving = dist > 30.0

            if (wasMoving != isMoving) {
                startLocationUpdates(isMoving, forceReplace = true)
            }

            lastLocationForMovement = newLoc
            lastMovementCheckTime = now
        }
    }

    private fun fetchActiveLocationObjectId() {
        isFetchingObjectId = true
        serviceScope.launch {
            val prefs = getSharedPreferences("MingalarParTaxiPrefs", MODE_PRIVATE)
            val phone = prefs.getString("LOGGED_IN_PHONE", "")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("USER_PHONE", "")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("phone", "") ?: ""
            val baseRole = prefs.getString("USER_ROLE", "Driver") ?: "Driver"
            val role = if (DriverAvailability.isOffline(this@AppRunningService)) {
                "Offline"
            } else {
                operationalRole(baseRole)
            }

            if (phone.isEmpty()) {
                isFetchingObjectId = false
                return@launch
            }
            try {
                val query = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                    queries = listOf(Query.equal("phone", phone))
                )

                if (query.documents.isNotEmpty()) {
                    activeLocationObjectId = query.documents.first().id
                    query.documents.drop(1).forEach { duplicate ->
                        runCatching {
                            AppwriteClient.databases.deleteDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = duplicate.id
                            )
                        }
                    }
                } else {
                    val doc = AppwriteClient.databases.createDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                        documentId = ID.unique(),
                        data = mapOf(
                            "phone" to phone,
                            "role" to role,
                            "lat" to 0.0,
                            "lng" to 0.0,
                            "bearing" to 0.0,
                            "isTracking" to SharedTrackingData.isTracking,
                            "lastUpdated" to System.currentTimeMillis()
                        )
                    )
                    activeLocationObjectId = doc.id
                }
            } catch (e: Exception) {
                Log.e("AppRunningService", "Error fetching objectId: ${e.message}")
            } finally {
                isFetchingObjectId = false
            }
        }
    }

    private fun publishLiveLocation(loc: Location) {
        if (isFetchingObjectId) return

        val prefs = getSharedPreferences("MingalarParTaxiPrefs", MODE_PRIVATE)
        val phone = prefs.getString("LOGGED_IN_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("USER_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("phone", "") ?: ""
        val baseRole = prefs.getString("USER_ROLE", "Driver") ?: "Driver"
        val role = if (DriverAvailability.isOffline(this)) "Offline" else operationalRole(baseRole)

        if (phone.isEmpty()) return

        val now = System.currentTimeMillis()
        val timeSinceLastWrite = now - lastParseWriteTime
        var shouldWrite = false

        if (lastParseWriteLoc == null) {
            shouldWrite = true
        } else {
            val dist = calculateDistance(
                lastParseWriteLoc!!.latitude, lastParseWriteLoc!!.longitude,
                loc.latitude, loc.longitude
            ) * 1000.0

            val isTracking = SharedTrackingData.isTracking

            if (isTracking) {
                if (dist > 25.0 && timeSinceLastWrite > 15000) shouldWrite = true
                else if (timeSinceLastWrite > 120000) shouldWrite = true
            } else {
                if (dist > 30.0 && timeSinceLastWrite > 20000) shouldWrite = true
                else if (timeSinceLastWrite > 120000) shouldWrite = true
            }
        }

        if (shouldWrite && !isSavingToParse) {
            isSavingToParse = true
            serviceScope.launch {
                try {
                    val isTrackingStatus = SharedTrackingData.isTracking
                    val dataMap = mapOf(
                        "phone" to phone,
                        "role" to role,
                        "lat" to loc.latitude,
                        "lng" to loc.longitude,
                        "bearing" to (if (loc.hasBearing()) loc.bearing.toDouble() else 0.0),
                        "lastUpdated" to now,
                        "isTracking" to isTrackingStatus
                    )

                    val currentObjectId = activeLocationObjectId
                    if (currentObjectId != null) {
                        try {
                            AppwriteClient.databases.updateDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = currentObjectId,
                                data = dataMap
                            )
                        } catch (e: Exception) {
                            if (e.message?.contains("Document not found") == true) activeLocationObjectId = null
                        }
                    } else {
                        val newDoc = AppwriteClient.databases.createDocument(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                            documentId = ID.unique(),
                            data = dataMap
                        )
                        activeLocationObjectId = newDoc.id
                    }
                } catch (e: Exception) {
                    Log.e("AppRunningService", "Appwrite Save Error: ${e.message}")
                } finally {
                    isSavingToParse = false
                }
            }

            lastParseWriteTime = now
            lastParseWriteLoc = loc
        }
    }

    /** Legacy SuperAdmin sessions publish and operate exactly as Admin. */
    private fun operationalRole(role: String): String {
        val normalized = role.replace(" ", "").replace("_", "").replace("-", "")
        return if (
            normalized.equals("superadmin", ignoreCase = true) ||
            normalized.equals("superadministrator", ignoreCase = true)
        ) "Admin" else role
    }

    override fun onDestroy() {
        super.onDestroy()
        if (lifecycleGuard.onServiceDestroyed(this)) {
            isCurrentlyForeground = false
        }
        com.chris.mingalarpar.viewmodels.meter.MeterRuntime.serviceAlive = false
        isServiceRunning = false
        if (!SharedTrackingData.isTracking) {
            ActiveDriverPresenceManager.updateTracking(false)
        }
        locationRequestGeneration += 1
        locationRequestPending = false
        locationRegistered = false
        locationWatchdogJob?.cancel()
        serviceScope.cancel()
        if (::fusedLocationClient.isInitialized && ::locationCallback.isInitialized) {
            runCatching { fusedLocationClient.removeLocationUpdates(locationCallback) }
        }
        wakeLockController.release()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
