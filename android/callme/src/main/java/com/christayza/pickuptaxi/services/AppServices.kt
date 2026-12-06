package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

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
import android.os.SystemClock
import com.christayza.pickuptaxi.utils.MeterGpsRules
import com.christayza.pickuptaxi.utils.MeterGpsHealth
import com.christayza.pickuptaxi.viewmodels.meter.MeterRuntime
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.christayza.pickuptaxi.MainActivity
import com.christayza.pickuptaxi.R
import com.taxi.core.core.security.protectOnLockScreen
import com.taxi.core.models.SharedTrackingData
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.DriverAvailability
import com.christayza.pickuptaxi.utils.LocationTracker
import com.christayza.pickuptaxi.utils.RouteSegmentPolicy
import com.christayza.pickuptaxi.utils.TripRouteStore
import com.christayza.pickuptaxi.utils.calculateDistance
import com.google.android.gms.location.*
import com.google.android.gms.maps.model.LatLng
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.*

class AppRunningService : Service() {
    companion object {
        @Volatile
        var isCurrentlyForeground: Boolean = false

        internal val lifecycleGuard = com.taxi.core.services.ForegroundServiceLifecycleGuard<AppRunningService>()

        fun requestStart(context: android.content.Context) {
            val appCtx = context.applicationContext
            val hasLocation = com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(appCtx)
            val isStopping = lifecycleGuard.isStopping()
            val eligible = SessionEventGate.isActive() &&
                com.taxi.core.services.ForegroundServicePolicy.canStartLocationFgs(
                    sdkInt = Build.VERSION.SDK_INT,
                    isAppForeground = com.christayza.pickuptaxi.utils.AppSyncCoordinator.isForeground.value,
                    isTargetAlreadyRunning = isCurrentlyForeground && !isStopping,
                    isOtherLocationFgsRunning = (DriverPresenceLocationService.isCurrentlyRunning &&
                        !DriverPresenceLocationService.lifecycleGuard.isStopping()) ||
                        (com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService.isCurrentlyRunning &&
                            !com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService.lifecycleGuard.isStopping()),
                    hasLocationPermission = hasLocation
                )
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = false) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) {
                return
            }
            val serviceIntent = Intent(appCtx, AppRunningService::class.java)
                .putExtra("CALLMETAXI_FGS_START_PROMISE_V1", true)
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
                            val running = action.service
                            if (!SharedTrackingData.isTracking &&
                                !running.getSharedPreferences("MeterActiveTrip", MODE_PRIVATE).getBoolean("isTracking", false)
                            ) {
                                SharedTrackingData.isTracking = false
                                ActiveDriverPresenceManager.updateTracking(false)
                                FloatingWidgetService.stop(running)
                                running.stopSelf(action.startId)
                            } else if (!SessionEventGate.isActive()) {
                                running.stopSelf(action.startId)
                            } else {
                                lifecycleGuard.cancelStoppingIfActive(running, action.startId)
                            }
                        }
                    }
                }
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }
    }

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var wakeLock: PowerManager.WakeLock? = null
    private var isServiceRunning = false
    private var locationRegistered = false
    private var locationRequestPending = false
    private var locationRequestGeneration = 0
    private var locationRequestStartedAt = 0L
    private var locationRetryJob: Job? = null
    private var durableTripStartedAt = 0L
    // Reuse one monitor; no per-fix storage or server writes.
    private val gpsHealth = MeterGpsHealth()
    private var gpsHealthState = MeterGpsHealth.ACQUIRING
    private var lastGpsHealthLogAt = 0L

    // Dynamic Location State
    private var isMoving = true
    private var lastLocationForMovement: Location? = null
    private var lastMovementCheckTime = 0L

    // Separate durable-route continuity anchor. UI LocationTracker and Meter FIFO
    // remain independent; this state exists only to keep impossible GPS jumps out
    // of the authoritative local route.
    private var lastDurableRouteLocation: Location? = null
    private var lastDurableRouteAcceptedAtMs: Long = 0L

    // Live Location
    private var lastParseWriteTime = 0L
    private var lastParseWriteLoc: Location? = null

    // Database query tracking
    private var activeLocationObjectId: String? = null

    // Appwrite Write Locks
    private var isSavingToParse = false
    private var isFetchingObjectId = false

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

    override fun onCreate() {
        super.onCreate()
        MeterRuntime.serviceAlive = true
        val promoted = if (com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(this)) {
            startForegroundServiceSafely()
        } else {
            false
        }
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CallMeTaxi::ServiceWakeLock")

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                if (!SessionEventGate.isActive()) return
                val meter = MeterRuntime.get(applicationContext, startServiceOnRestore = false)
                for (location in locationResult.locations.sortedWith(compareBy<Location> { it.elapsedRealtimeNanos.takeIf { n -> n > 0L } ?: Long.MAX_VALUE }.thenBy { it.time })) {
                    LocationTracker.updateLocation(location)

                    // Only the active-trip foreground service feeds the Meter FIFO.
                    // UI/idle presence updates may still use LocationTracker.currentLocation,
                    // but they can no longer contaminate or conflate Meter event history.
                    // After Finish is tapped, neither the Meter FIFO nor the durable
                    // route may advance until settlement fails and capture is resumed.
                    if (
                        SharedTrackingData.isTracking &&
                        !LocationTracker.isTripCapturePaused()
                    ) {
                        val nowNanos = SystemClock.elapsedRealtimeNanos()
                        val nowWall = System.currentTimeMillis()
                        // Time/position health is distinct from accuracy and never authorizes billing.
                        val fresh = MeterGpsRules.usable(location.latitude, location.longitude, true, 0f,
                            location.time, location.elapsedRealtimeNanos, nowWall, nowNanos)
                        val usable = MeterGpsRules.usable(location.latitude, location.longitude,
                            location.hasAccuracy(), location.accuracy, location.time,
                            location.elapsedRealtimeNanos, nowWall, nowNanos)
                        gpsHealth.onFix(SystemClock.elapsedRealtime(), fresh, usable)
                        // Synchronous Main-thread billing survives Activity destruction.
                        try {
                            meter.processLocationUpdate(location)
                            appendDurableRoutePointIfPlausible(location)
                        } catch (error: Exception) { Log.e("AppRunningService", "Meter fix could not be recorded; preserving confirmed route", error) }
                    }
                    checkMovementStatus(location)
                    publishLiveLocation(location)
                }
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Promote FIRST on every path before any session/tracking/stop early return.
        val action = intent?.action
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startForegroundServiceSafely() },
            isStillEligible = {
                SessionEventGate.isActive() &&
                    com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(this)
            }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            if (!SharedTrackingData.isTracking) ActiveDriverPresenceManager.updateTracking(false)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }

        if (action == "STOP_SERVICE" && !SharedTrackingData.isTracking &&
            !getSharedPreferences("MeterActiveTrip", MODE_PRIVATE).getBoolean("isTracking", false)) {
            lastDurableRouteLocation = null
            lastDurableRouteAcceptedAtMs = 0L
            SharedTrackingData.isTracking = false
            ActiveDriverPresenceManager.updateTracking(false)
            lifecycleGuard.markStopping(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Initialize the same meter before any GPS registration; service-only process recovery works.
        val meter = MeterRuntime.get(applicationContext, startServiceOnRestore = false)
        SharedTrackingData.isTracking = meter.isTracking.value
        SharedTrackingData.distance = meter.trackingDistance.value
        SharedTrackingData.fare = meter.trackingFare.value
        val tripStartedAt = meter.tripStartTime.value
        if (durableTripStartedAt != tripStartedAt) {
            durableTripStartedAt = tripStartedAt
            gpsHealth.reset(SystemClock.elapsedRealtime())
            gpsHealthState = MeterGpsHealth.ACQUIRING
            lastGpsHealthLogAt = 0L
            lastDurableRouteLocation = null
            lastDurableRouteAcceptedAtMs = 0L
        }

        // Never keep the expensive location foreground service alive while idle.
        if (!SharedTrackingData.isTracking) {
            lifecycleGuard.markStopping(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val superAdminSession = isSuperAdminSession()
        if (superAdminSession) {
            ActiveDriverPresenceManager.updateTracking(false)
            removeSuperAdminPresence()
        }

        if (!isServiceRunning) {
            isServiceRunning = true
            if (!superAdminSession) ActiveDriverPresenceManager.updateTracking(true)
            try { wakeLock?.acquire() } catch (error: Throwable) {
                Log.w("AppRunningService", "WakeLock unavailable", error)
            }

            fetchActiveLocationObjectId()
            runCatching { startLocationUpdates(isMoving = true) }
                .onFailure { Log.e("AppRunningService", "Location start failed", it) }
        }
        maintainGpsHealth()
        if (locationRetryJob?.isActive != true) {
            locationRetryJob = serviceScope.launch(Dispatchers.Main) {
                while (isServiceRunning && SessionEventGate.isActive()) {
                    delay(15_000L)
                    maintainGpsHealth()
                }
            }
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
                meterNotification()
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

    private fun isDeviceLocationEnabled(): Boolean = runCatching {
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.isLocationEnabled
        else manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(false)

    private fun meterNotification(): android.app.Notification {
        val openMeter = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val message = when (gpsHealthState) {
            MeterGpsHealth.PERMISSION_MISSING -> "မီတာအတွက် Precise location ခွင့်ပြုပါ။"
            MeterGpsHealth.LOCATION_DISABLED -> "ဖုန်း Location ပိတ်ထားပါသည်။ မီတာအတွက် ဖွင့်ပါ။"
            MeterGpsHealth.NO_FRESH_FIX -> "GPS အသစ်မရသေးပါ။ km မတိုးနိုင်သေးပါ။ ပြန်ချိတ်နေပါသည်။"
            MeterGpsHealth.LOW_ACCURACY -> "GPS တိကျမှု မလုံလောက်သေးပါ။ km တွက်ရန် စောင့်နေပါသည်။"
            MeterGpsHealth.ACQUIRING -> "GPS နေရာအတည်ပြုနေပါသည်။"
            MeterGpsHealth.IDLE -> "ခရီးစဉ် မီတာ ခေတ္တရပ်ထားပါသည်။"
            else -> "ခရီးစဉ် မီတာ မှတ်တမ်းတင်နေပါသည်။"
        }
        val builder = NotificationCompat.Builder(this, "running_channel")
            .setContentTitle("Call Me Taxi Active")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openMeter)
            .addAction(0, "Open Meter", openMeter)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .protectOnLockScreen(this, "running_channel", R.mipmap.ic_launcher)
        if (gpsHealthState == MeterGpsHealth.PERMISSION_MISSING || gpsHealthState == MeterGpsHealth.LOCATION_DISABLED) {
            val settings = if (gpsHealthState == MeterGpsHealth.PERMISSION_MISSING)
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$packageName"))
            else Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            val openSettings = PendingIntent.getActivity(this, 21, settings,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(0, "Location Settings", openSettings)
        }
        return builder.build()
    }

    private fun maintainGpsHealth() {
        if (!isServiceRunning || !SessionEventGate.isActive()) return
        val now = SystemClock.elapsedRealtime()
        val fine = ActivityCompat.checkSelfPermission(this,
            Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val enabled = isDeviceLocationEnabled()
        val active = SharedTrackingData.isTracking && !LocationTracker.isTripCapturePaused()
        if ((!fine || !enabled) && (locationRegistered || locationRequestPending)) {
            locationRequestGeneration += 1
            locationRequestPending = false
            locationRegistered = false
            runCatching { fusedLocationClient.removeLocationUpdates(locationCallback) }
        }
        if (locationRequestPending && now - locationRequestStartedAt >= 30_000L) {
            locationRequestGeneration += 1
            locationRequestPending = false
            locationRegistered = false
            Log.w("AppRunningService", "CALLMETAXI_KM_V2 gps_registration_timeout")
        }
        if (gpsHealth.shouldRetry(now, active, fine, enabled, locationRegistered, locationRequestPending)) {
            Log.i("AppRunningService", "CALLMETAXI_KM_V2 gps_health_retry")
            startLocationUpdates(isMoving)
        }
        val status = gpsHealth.status(now, active, fine, enabled)
        if (status != gpsHealthState) {
            gpsHealthState = status
            runCatching { getSystemService(NotificationManager::class.java).notify(1, meterNotification()) }
                .onFailure { Log.w("AppRunningService", "Meter health notification unavailable", it) }
        }
        if (active && (lastGpsHealthLogAt == 0L || now - lastGpsHealthLogAt >= 60_000L)) {
            lastGpsHealthLogAt = now
            Log.i("AppRunningService", "CALLMETAXI_KM_V2_HEALTH tripStart=$durableTripStartedAt status=$status " +
                "fine=$fine location=$enabled registered=$locationRegistered pending=$locationRequestPending " +
                "received=${gpsHealth.receivedFixCount} fresh=${gpsHealth.freshFixCount} " +
                "usable=${gpsHealth.usableFixCount} requests=${gpsHealth.requestCount} " +
                "freshAgeMs=${gpsHealth.freshAgeMillis(now)} usableAgeMs=${gpsHealth.usableAgeMillis(now)}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(isMoving: Boolean) {
        if (!isServiceRunning || !SessionEventGate.isActive() || !SharedTrackingData.isTracking ||
            LocationTracker.isTripCapturePaused() || locationRequestPending) return
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationRegistered = false
            Log.w("AppRunningService", "CALLMETAXI_KM_V2 precise_permission_missing")
            return
        }
        if (!isDeviceLocationEnabled()) {
            locationRegistered = false
            return
        }
        gpsHealth.onRequest(SystemClock.elapsedRealtime())
        val generation = ++locationRequestGeneration
        locationRequestPending = true
        locationRequestStartedAt = SystemClock.elapsedRealtime()
        locationRegistered = false
        val intervalMs = if (SharedTrackingData.isTracking) 2_000L else if (isMoving) 5_000L else 15_000L
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis(1_000L)
            .setMaxUpdateDelayMillis(0L)
            .setWaitForAccurateLocation(false)
            // Fresh stationary callbacks distinguish a parked car from lost GPS delivery.
            // Distance noise rejection remains exclusively in MeterGpsRules.
            .setMinUpdateDistanceMeters(0f)
            .build()
        fun currentRequest(): Boolean = isServiceRunning && generation == locationRequestGeneration
        fun failed(error: Exception) {
            if (currentRequest()) {
                locationRequestPending = false
                locationRegistered = false
                Log.w("AppRunningService", "CALLMETAXI_KM_V2 gps_registration_failed_retry_pending", error)
            }
        }
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback).addOnCompleteListener {
                if (currentRequest()) {
                    try {
                        fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
                            .addOnSuccessListener {
                                if (currentRequest()) {
                                    locationRequestPending = false
                                    locationRegistered = true
                                    Log.i("AppRunningService", "CALLMETAXI_KM_V2 gps_registered")
                                }
                            }.addOnFailureListener { failed(it) }
                    } catch (error: Exception) { failed(error) }
                }
            }
        } catch (error: Exception) { failed(error) }
    }

    private fun appendDurableRoutePointIfPlausible(location: Location) {
        if (!MeterGpsRules.usable(location.latitude, location.longitude, location.hasAccuracy(), location.accuracy,
                location.time, location.elapsedRealtimeNanos, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())) return
        val previous = lastDurableRouteLocation
        val decision = previous?.let {
            MeterGpsRules.segment(it.distanceTo(location).toDouble(), it.accuracy, location.accuracy,
                it.elapsedRealtimeNanos, location.elapsedRealtimeNanos, it.time, location.time)
        } ?: MeterGpsRules.COUNT
        if (decision == MeterGpsRules.IGNORE || decision == MeterGpsRules.NOISE) return
        TripRouteStore.append(this, LatLng(location.latitude, location.longitude),
            breakBefore = decision == MeterGpsRules.REBASE || previous == null || RouteSegmentPolicy.hasFixGap(previous.elapsedRealtimeNanos, location.elapsedRealtimeNanos, previous.time, location.time))
        lastDurableRouteLocation = Location(location)
        lastDurableRouteAcceptedAtMs = location.time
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
                startLocationUpdates(isMoving)
            }

            lastLocationForMovement = newLoc
            lastMovementCheckTime = now
        }
    }

    private fun fetchActiveLocationObjectId() {
        isFetchingObjectId = true
        serviceScope.launch {
            val prefs = getSharedPreferences("CallMeTaxiPrefs", MODE_PRIVATE)
            val phone = prefs.getString("LOGGED_IN_PHONE", "")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("USER_PHONE", "")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("phone", "") ?: ""
            val baseRole = prefs.getString("USER_ROLE", "Driver") ?: "Driver"
            val role = if (DriverAvailability.isOffline(this@AppRunningService)) "Offline" else baseRole

            if (phone.isEmpty()) {
                isFetchingObjectId = false
                return@launch
            }
            if (isSuperAdminRole(baseRole)) {
                removePresenceRows(phone)
                activeLocationObjectId = null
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
        if (ActiveDriverPresenceManager.hasAssignedCustomerRide()) return
        if (isFetchingObjectId) return

        val prefs = getSharedPreferences("CallMeTaxiPrefs", MODE_PRIVATE)
        val phone = prefs.getString("LOGGED_IN_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("USER_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("phone", "") ?: ""
        val baseRole = prefs.getString("USER_ROLE", "Driver") ?: "Driver"
        val role = if (DriverAvailability.isOffline(this)) "Offline" else baseRole

        if (phone.isEmpty() || isSuperAdminRole(baseRole)) return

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

                    val existingLocationId = activeLocationObjectId
                    if (existingLocationId != null) {
                        try {
                            AppwriteClient.databases.updateDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                                documentId = existingLocationId,
                                data = dataMap
                            )
                        } catch (e: Exception) {
                            val msg = e.message.orEmpty()
                            if (msg.contains("not found", ignoreCase = true) || msg.contains("404")) {
                                activeLocationObjectId = null
                            }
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

    private fun isSuperAdminSession(): Boolean {
        val role = getSharedPreferences("CallMeTaxiPrefs", MODE_PRIVATE)
            .getString("USER_ROLE", "")
            .orEmpty()
        return isSuperAdminRole(role)
    }

    private fun isSuperAdminRole(role: String): Boolean =
        role.replace(" ", "").replace("_", "").lowercase() == "superadmin"

    private fun removeSuperAdminPresence() {
        if (ActiveDriverPresenceManager.hasAssignedCustomerRide()) return
        val prefs = getSharedPreferences("CallMeTaxiPrefs", MODE_PRIVATE)
        val phone = prefs.getString("LOGGED_IN_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("USER_PHONE", "")?.takeIf { it.isNotEmpty() }
            ?: prefs.getString("phone", "").orEmpty()
        if (phone.isBlank()) return
        serviceScope.launch { removePresenceRows(phone) }
    }

    private suspend fun removePresenceRows(phone: String) {
        if (ActiveDriverPresenceManager.hasAssignedCustomerRide()) return
        runCatching {
            val rows = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(Query.equal("phone", phone), Query.limit(100))
            )
            rows.documents.forEach { row ->
                runCatching {
                    AppwriteClient.databases.deleteDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                        documentId = row.id
                    )
                }
            }
        }.onFailure { error ->
            Log.w("AppRunningService", "Could not clear excluded SuperAdmin presence", error)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (lifecycleGuard.onServiceDestroyed(this)) {
            isCurrentlyForeground = false
        }
        isServiceRunning = false
        MeterRuntime.serviceAlive = false
        if (!SharedTrackingData.isTracking) {
            ActiveDriverPresenceManager.updateTracking(false)
        }
        locationRequestGeneration += 1
        locationRegistered = false
        locationRequestPending = false
        locationRetryJob?.cancel()
        serviceScope.cancel()
        if (::fusedLocationClient.isInitialized && ::locationCallback.isInitialized) {
            runCatching { fusedLocationClient.removeLocationUpdates(locationCallback) }
        }
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) {}
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
