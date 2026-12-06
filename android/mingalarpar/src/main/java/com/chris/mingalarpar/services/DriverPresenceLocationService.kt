package com.chris.mingalarpar.services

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
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.MainActivity
import com.chris.mingalarpar.R
import com.chris.mingalarpar.core.services.ForegroundServicePolicy
import com.chris.mingalarpar.utils.ActiveDriverPresenceManager
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.SessionEventGate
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
    companion object {
        private const val TAG = "DispatchLocationSvc"
        private const val CHANNEL_ID = "dispatch_location_v1"
        private const val NOTIFICATION_ID = 4107
        private const val INTERVAL_MS = 45_000L
        private const val MIN_INTERVAL_MS = 30_000L

        @Volatile
        var isCurrentlyRunning: Boolean = false

        internal val lifecycleGuard =
            com.taxi.core.services.ForegroundServiceLifecycleGuard<DriverPresenceLocationService>()

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val hasLocation = com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(appCtx)
            val isStopping = lifecycleGuard.isStopping()
            val eligible = SessionEventGate.isActive() && ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = Build.VERSION.SDK_INT,
                isAppForeground = AppSyncCoordinator.isForeground.value,
                isTargetAlreadyRunning = isCurrentlyRunning && !isStopping,
                isOtherLocationFgsRunning = AppRunningService.isCurrentlyForeground &&
                    !AppRunningService.lifecycleGuard.isStopping(),
                hasLocationPermission = hasLocation
            )
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = false) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) {
                return
            }
            val intent = Intent(appCtx, DriverPresenceLocationService::class.java)
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                .onFailure { error ->
                    lifecycleGuard.onStartLaunchFailed()
                    Log.w(TAG, "Unable to start idle dispatch location service", error)
                }
        }

        fun stop(context: Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    Handler(Looper.getMainLooper()).post {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching { action.service.stopSelf(action.startId) }
                        }
                    }
                }
                // Never call stopService() while startForegroundService() is pending or unpromoted.
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }
    }

    private var fusedClient: FusedLocationProviderClient? = null
    private var callback: LocationCallback? = null

    override fun onCreate() {
        super.onCreate()
        fusedClient = runCatching { LocationServices.getFusedLocationProviderClient(this) }.getOrNull()
        // Fulfill startForegroundService() immediately in onCreate() so rapid stop/reclaim
        // transitions on Android 8–16 never throw ForegroundServiceDidNotStartInTimeException.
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
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        requestOneFreshFix()
        startLowRateUpdates()
        return START_NOT_STICKY
    }

    private fun buildNotification(): android.app.Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nearby order location",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps driver location fresh for nearby taxi orders"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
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
            .setContentTitle("Mingalar Par Taxi")
            .setContentText(
                if (ActiveDriverPresenceManager.hasAssignedCustomerRide()) {
                    "Customer ခရီးစဉ်အတွက် Live Location ပို့နေပါသည်"
                } else {
                    "အနီးအနား Order များအတွက် Location ပြင်ဆင်ထားပါသည်"
                }
            )
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .build()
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
            buildNotification = { buildNotification() },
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
        runCatching {
            fusedClient?.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancellation.token)
                ?.addOnSuccessListener { location ->
                    if (location != null) ActiveDriverPresenceManager.onAvailabilityLocation(location)
                    cancellation.cancel()
                }
                ?.addOnFailureListener { error ->
                    Log.w(TAG, "Initial availability fix failed", error)
                    cancellation.cancel()
                }
        }.onFailure { cancellation.cancel() }
    }

    @SuppressLint("MissingPermission")
    private fun startLowRateUpdates() {
        if (!hasLocationPermission() || callback != null) return
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let(ActiveDriverPresenceManager::onAvailabilityLocation)
            }
        }
        callback = cb
        val request = LocationRequest.Builder(
            Priority.PRIORITY_BALANCED_POWER_ACCURACY,
            INTERVAL_MS
        )
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MS)
            .setMinUpdateDistanceMeters(0f)
            .build()
        runCatching { fusedClient?.requestLocationUpdates(request, cb, Looper.getMainLooper()) }
            .onFailure {
                callback = null
                Log.e(TAG, "Availability location subscription failed", it)
                val sid = lifecycleGuard.latestStartId()
                lifecycleGuard.markStopping(this)
                if (sid > 0) stopSelf(sid) else stopSelf()
            }
    }

    override fun onDestroy() {
        if (lifecycleGuard.onServiceDestroyed(this)) {
            isCurrentlyRunning = false
        }
        callback?.let { runCatching { fusedClient?.removeLocationUpdates(it) } }
        callback = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasLocationPermission(): Boolean =
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
}
