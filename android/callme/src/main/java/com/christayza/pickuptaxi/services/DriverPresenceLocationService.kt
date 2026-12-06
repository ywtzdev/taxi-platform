package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.MainActivity
import com.christayza.pickuptaxi.R
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.taxi.core.services.ForegroundServiceLifecycleGuard
import com.taxi.core.services.ForegroundServicePolicy
import com.taxi.core.utils.PlatformDriverLocation
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 *
 * Low-rate location continuity for a logged-in, online, idle driver.
 * Active trips continue to use AppRunningService; this service never meters,
 * never records route points, and never mutates trip state.
 */
class DriverPresenceLocationService : Service() {
    internal data class LocationModeConfig(
        val assignedRide: Boolean,
        val priority: Int,
        val intervalMs: Long,
        val minIntervalMs: Long,
        val platformMinIntervalMs: Long,
        val notificationText: String
    )

    companion object {
        private const val TAG = "DispatchLocationSvc"
        private const val CHANNEL_ID = "dispatch_location_v1"
        private const val NOTIFICATION_ID = 4107
        // Keep well inside the 120s dispatch freshness window while reducing
        // stationary GPS/ActiveDriverLocation writes versus the old 45s cadence.
        internal const val INTERVAL_MS = 75_000L
        internal const val MIN_INTERVAL_MS = 60_000L
        internal const val RIDE_INTERVAL_MS = 5_000L
        internal const val RIDE_MIN_INTERVAL_MS = 3_000L
        internal const val IDLE_NOTIFICATION_TEXT = "အနီးအနား Order များအတွက် Location ပြင်ဆင်ထားပါသည်"
        internal const val RIDE_NOTIFICATION_TEXT = "Customer ခရီးစဉ်အတွက် Live Location ပို့နေပါသည်"

        @Volatile
        var isCurrentlyRunning: Boolean = false

        internal val lifecycleGuard = ForegroundServiceLifecycleGuard<DriverPresenceLocationService>()

        @Volatile internal var permissionCheckForTest: ((Context) -> Boolean)? = null
        @Volatile internal var mainPosterForTest: ((() -> Unit) -> Unit)? = null
        @Volatile internal var fgsLauncherForTest: ((Context, Intent) -> Unit)? = null
        @Volatile internal var stopSelfInvokerForTest: ((DriverPresenceLocationService, Int) -> Unit)? = null
        @Volatile internal var notificationUpdaterForTest: ((LocationModeConfig) -> Unit)? = null
        @Volatile internal var locationSubscriberForTest: ((LocationModeConfig) -> Unit)? = null
        @Volatile internal var sdkIntForTest: Int? = null

        internal fun resetTestHooks() {
            permissionCheckForTest = null
            mainPosterForTest = null
            fgsLauncherForTest = null
            stopSelfInvokerForTest = null
            notificationUpdaterForTest = null
            locationSubscriberForTest = null
            sdkIntForTest = null
        }

        internal fun resolveModeConfig(assignedRide: Boolean): LocationModeConfig =
            if (assignedRide) {
                LocationModeConfig(
                    assignedRide = true,
                    priority = Priority.PRIORITY_HIGH_ACCURACY,
                    intervalMs = RIDE_INTERVAL_MS,
                    minIntervalMs = RIDE_MIN_INTERVAL_MS,
                    platformMinIntervalMs = RIDE_MIN_INTERVAL_MS,
                    notificationText = RIDE_NOTIFICATION_TEXT
                )
            } else {
                LocationModeConfig(
                    assignedRide = false,
                    priority = Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                    intervalMs = INTERVAL_MS,
                    minIntervalMs = MIN_INTERVAL_MS,
                    platformMinIntervalMs = MIN_INTERVAL_MS,
                    notificationText = IDLE_NOTIFICATION_TEXT
                )
            }

        private fun postToMain(block: () -> Unit) {
            val testPoster = mainPosterForTest
            if (testPoster != null) {
                testPoster(block)
            } else {
                Handler(Looper.getMainLooper()).post(block)
            }
        }

        fun start(context: Context) {
            val appCtx = context.applicationContext ?: context
            val hasLocation = permissionCheckForTest?.invoke(appCtx)
                ?: ForegroundServicePolicy.hasLocationPermission(appCtx)
            if (!SessionEventGate.isActive() || !hasLocation) return
            // When already running and promoted (not stopping), refresh cadence & notification
            // on the main thread in-place instead of issuing a second startForegroundService().
            lifecycleGuard.activePromotedService()?.let { running ->
                postToMain { runCatching { running.refreshMode() } }
                return
            }
            val isStopping = lifecycleGuard.isStopping()
            val eligible = ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = sdkIntForTest ?: Build.VERSION.SDK_INT,
                isAppForeground = AppSyncCoordinator.isForeground.value,
                isTargetAlreadyRunning = isCurrentlyRunning && !isStopping,
                isOtherLocationFgsRunning = (AppRunningService.isCurrentlyForeground && !AppRunningService.lifecycleGuard.isStopping()) ||
                    (com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService.isCurrentlyRunning &&
                        !com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService.lifecycleGuard.isStopping()),
                hasLocationPermission = hasLocation
            )
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = false) !=
                ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) {
                return
            }
            val intent = Intent(appCtx, DriverPresenceLocationService::class.java)
            runCatching {
                val testLauncher = fgsLauncherForTest
                if (testLauncher != null) testLauncher(appCtx, intent)
                else ContextCompat.startForegroundService(appCtx, intent)
            }
                .onFailure {
                    lifecycleGuard.onStartLaunchFailed()
                    Log.w(TAG, "Unable to start idle dispatch location service", it)
                }
        }

        fun stop(context: Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    postToMain {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching {
                                val testStop = stopSelfInvokerForTest
                                if (testStop != null) testStop(action.service, action.startId)
                                else action.service.stopSelf(action.startId)
                            }
                        }
                    }
                }
                // Never call stopService() while startForegroundService() is pending or unpromoted;
                // onStartCommand() will promote first, re-check eligibility, and stopSelf(startId).
                ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }
    }

    private var fusedClient: FusedLocationProviderClient? = null
    private var callback: LocationCallback? = null
    private var stopPlatform: (() -> Unit)? = null
    @Volatile
    internal var activeModeConfig: LocationModeConfig? = null
        private set

    override fun onCreate() {
        super.onCreate()
        fusedClient = runCatching { LocationServices.getFusedLocationProviderClient(this) }.getOrNull()
        val promoted = if (hasLocationPermission()) startForegroundSafely() else false
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always promote FIRST on every path before checking stopRequested/session/permission.
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startForegroundSafely() },
            isStillEligible = { SessionEventGate.isActive() && hasLocationPermission() }
        )
        if (decision == ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        requestOneFreshFix()
        startLowRateUpdates()
        return START_NOT_STICKY
    }

    internal fun refreshMode() {
        if (!SessionEventGate.isActive() || !hasLocationPermission() ||
            lifecycleGuard.isStopping() || lifecycleGuard.currentService() !== this
        ) {
            return
        }
        val config = resolveModeConfig(ActiveDriverPresenceManager.hasAssignedCustomerRide())
        updateNotificationForMode(config)
        startLowRateUpdates(config)
    }

    private fun buildNotification(config: LocationModeConfig): android.app.Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nearby order location",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps driver location fresh for nearby taxi orders"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Call Me Taxi")
            .setContentText(config.notificationText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotificationForMode(config: LocationModeConfig) {
        val testUpdater = notificationUpdaterForTest
        if (testUpdater != null) {
            testUpdater(config)
            return
        }
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(config))
        }.onFailure { error ->
            Log.w(TAG, "Unable to refresh dispatch location notification", error)
        }
    }

    internal fun startForegroundSafely(): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = NOTIFICATION_ID,
            channelId = CHANNEL_ID,
            smallIconRes = R.mipmap.ic_launcher,
            channelName = "Nearby order location",
            canPromotePrimary = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasLocationPermission()) {
                    Log.w(TAG, "Location permission missing on API 34+; cannot promote availability foreground service")
                    false
                } else {
                    true
                }
            },
            buildNotification = {
                buildNotification(resolveModeConfig(ActiveDriverPresenceManager.hasAssignedCustomerRide()))
            },
            promotePrimary = { notification ->
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
                isCurrentlyRunning = true
            },
            onFailureLog = { message, error ->
                if (error != null) Log.e(TAG, message, error)
            }
        )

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
    private fun requestOneFreshFix() {
        if (!hasLocationPermission()) return
        val cancellation = CancellationTokenSource()
        android.os.Handler(Looper.getMainLooper()).postDelayed({ cancellation.cancel() }, 12_000L)
        runCatching { fusedClient?.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancellation.token)
            ?.addOnSuccessListener { location ->
                if (location != null) ActiveDriverPresenceManager.onAvailabilityLocation(location)
                cancellation.cancel()
            }
            ?.addOnFailureListener { error ->
                Log.w(TAG, "Initial availability fix failed", error)
                cancellation.cancel()
            } }.onFailure { cancellation.cancel() }
    }

    @SuppressLint("MissingPermission")
    internal fun startLowRateUpdates(
        config: LocationModeConfig = resolveModeConfig(ActiveDriverPresenceManager.hasAssignedCustomerRide())
    ) {
        if (!hasLocationPermission()) return
        activeModeConfig = config
        val testSubscriber = locationSubscriberForTest
        if (testSubscriber != null) {
            testSubscriber(config)
            return
        }
        callback?.let { runCatching { fusedClient?.removeLocationUpdates(it) } }
        callback = null
        stopPlatform?.invoke()
        stopPlatform = PlatformDriverLocation.subscribe(
            this,
            config.platformMinIntervalMs,
            ActiveDriverPresenceManager::onAvailabilityLocation
        )
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let(ActiveDriverPresenceManager::onAvailabilityLocation)
            }
        }
        callback = cb
        val request = LocationRequest.Builder(
            config.priority,
            config.intervalMs
        )
            .setMinUpdateIntervalMillis(config.minIntervalMs)
            .setMinUpdateDistanceMeters(0f)
            .build()
        runCatching { fusedClient?.requestLocationUpdates(request, cb, Looper.getMainLooper()) }
            .onFailure {
                callback = null
                Log.e(TAG, "Availability location subscription failed", it)
            }
    }

    override fun onDestroy() {
        if (lifecycleGuard.onServiceDestroyed(this)) {
            isCurrentlyRunning = false
        }
        stopPlatform?.invoke()
        stopPlatform = null
        callback?.let { runCatching { fusedClient?.removeLocationUpdates(it) } }
        callback = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasLocationPermission(): Boolean =
        permissionCheckForTest?.invoke(this)
            ?: (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
}
