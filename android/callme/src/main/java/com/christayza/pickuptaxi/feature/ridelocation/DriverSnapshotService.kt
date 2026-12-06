package com.christayza.pickuptaxi.feature.ridelocation

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.compose.runtime.*
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.coroutines.resume

/** A bounded genuine GPS request; never reads lastLocation or acceptance coordinates. */
class DriverSnapshotService: Service() {
    companion object {
        private const val CHANNEL="callme_driver_snapshot_v1"
        private const val ID=41721
        private val fallbackScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate +
                com.taxi.core.core.concurrency.AppCoroutineScopes.guard
        )
        private val fallbackJobs = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        internal val lifecycleGuard = com.taxi.core.services.ForegroundServiceLifecycleGuard<DriverSnapshotService>()

        private fun hasLocationPermission(context: Context): Boolean =
            com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(context)

        fun start(context: Context,orderId: String,requestedAt: Long) {
            val appCtx = context.applicationContext
            if(orderId.isBlank()||System.currentTimeMillis()-requestedAt !in 0L..15000L)return
            val hasLocation = hasLocationPermission(appCtx)
            if(!SessionEventGate.isActive()||!hasLocation)return
            val canStartLocationFgs = com.taxi.core.services.ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = Build.VERSION.SDK_INT,
                isAppForeground = com.christayza.pickuptaxi.utils.AppSyncCoordinator.isForeground.value,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = com.christayza.pickuptaxi.services.DriverPresenceLocationService.isCurrentlyRunning ||
                    com.christayza.pickuptaxi.services.AppRunningService.isCurrentlyForeground ||
                    CustomerPickupLocationService.isCurrentlyRunning,
                hasLocationPermission = hasLocation
            )
            if (!canStartLocationFgs) {
                captureInPlace(appCtx, orderId, requestedAt)
                return
            }
            if (lifecycleGuard.beginStart(eligible = true, allowWhenAlreadyRunning = true) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) {
                captureInPlace(appCtx, orderId, requestedAt)
                return
            }
            val intent=SessionEventGate.stamp(Intent(appCtx,DriverSnapshotService::class.java).putExtra("orderId",orderId).putExtra("requestedAt",requestedAt))
            runCatching {ContextCompat.startForegroundService(appCtx,intent)}
                .onFailure {
                    lifecycleGuard.onStartLaunchFailed()
                    android.util.Log.w("DriverSnapshot","Fresh GPS foreground start unavailable; trying in-place capture")
                    captureInPlace(appCtx, orderId, requestedAt)
                }
        }

        fun stopSafely(context: Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    Handler(Looper.getMainLooper()).post {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching { action.service.stopSelf(action.startId) }
                        }
                    }
                }
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }

        private fun captureInPlace(context: Context, orderId: String, requestedAt: Long) {
            val epoch = SessionEventGate.snapshot()?.epoch ?: return
            val key = "$orderId:$requestedAt"
            if (!fallbackJobs.add(key)) return
            fallbackScope.launch {
                try {
                    fetchAndPublishFix(context, epoch, orderId, requestedAt)
                } finally {
                    fallbackJobs.remove(key)
                }
            }
        }

        private suspend fun fetchAndPublishFix(context: Context, epoch: String, orderId: String, requestedAt: Long) {
            try {
                if (!hasLocationPermission(context)) return
                val fix = withTimeoutOrNull(10000L) {
                    suspendCancellableCoroutine<android.location.Location?> { continuation ->
                        val token = CancellationTokenSource(); continuation.invokeOnCancellation { token.cancel() }
                        val request = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY).setMaxUpdateAgeMillis(0L).setDurationMillis(10000L).build()
                        try {
                            LocationServices.getFusedLocationProviderClient(context).getCurrentLocation(request, token.token)
                                .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                                .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
                                .addOnCanceledListener { if (continuation.isActive) continuation.resume(null) }
                        } catch (_: SecurityException) { if (continuation.isActive) continuation.resume(null) }
                    }
                }
                if (fix != null && SessionEventGate.isCurrent(epoch) && fix.time >= requestedAt && fix.hasAccuracy() && fix.accuracy <= 80f && SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos in 0L..10_000_000_000L) {
                    V39BusinessApi.call("DRIVER_LOCATION_SNAPSHOT_PUBLISH", JSONObject().put("orderId", orderId).put("requestedAt", requestedAt).put("lat", fix.latitude).put("lng", fix.longitude).put("fixAt", fix.time).put("accuracy", fix.accuracy.toDouble()), expectedSessionEpoch = epoch)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                /* The Creator gets an honest unavailable response. */
            }
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val jobs=mutableSetOf<String>()
    override fun onCreate() {
        super.onCreate()
        val promoted = if (hasLocationPermission(this)) foreground() else false
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { foreground() },
            isStillEligible = { SessionEventGate.owns(intent) && hasLocationPermission(this) }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        val epoch=SessionEventGate.snapshot()?.epoch?:run{lifecycleGuard.markStopping(this); stopSelf(startId);return START_NOT_STICKY}
        val orderId=intent?.getStringExtra("orderId").orEmpty();val requestedAt=intent?.getLongExtra("requestedAt",0L)?:0L
        val key="$orderId:$requestedAt"
        if(orderId.isBlank()||System.currentTimeMillis()-requestedAt !in 0L..15000L){lifecycleGuard.markStopping(this); stopSelf(startId);return START_NOT_STICKY}
        if(!jobs.add(key))return START_NOT_STICKY
        scope.launch {
            try {
                fetchAndPublishFix(this@DriverSnapshotService, epoch, orderId, requestedAt)
            } finally{
                jobs.remove(key)
                if(jobs.isEmpty() && !lifecycleGuard.hasPendingStart()) {
                    val targetId = lifecycleGuard.latestStartId().takeIf { it > 0 } ?: startId
                    lifecycleGuard.markStopping(this@DriverSnapshotService)
                    stopSelf(targetId)
                }
            }
        }
        return START_NOT_STICKY
    }
    internal fun foreground(): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = ID,
            channelId = CHANNEL,
            smallIconRes = android.R.drawable.ic_menu_mylocation,
            channelName = "Requested driver location",
            canPromotePrimary = {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || hasLocationPermission(this)
            },
            buildNotification = {
                if (Build.VERSION.SDK_INT >= 26) {
                    getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                        NotificationChannel(CHANNEL, "Requested driver location", NotificationManager.IMPORTANCE_LOW)
                    )
                }
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle("Call Me Taxi")
                    .setContentText("Order Creator အတွက် GPS အသစ် ရယူနေသည်")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .build()
            },
            promotePrimary = { notification ->
                ServiceCompat.startForeground(
                    this,
                    ID,
                    notification,
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
                )
            },
            onFailureLog = { message, error ->
                if (error != null) android.util.Log.e("DriverSnapshot", message, error)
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
    override fun onDestroy(){lifecycleGuard.onServiceDestroyed(this); scope.cancel();runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) };super.onDestroy()}
}

@Composable
fun DriverLocationCapabilityEffect(){
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val visible=com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    LaunchedEffect(epoch,visible){
        if(!visible||epoch.isBlank())return@LaunchedEffect
        try{V39BusinessApi.call("DRIVER_LOCATION_CAPABILITY_REGISTER",expectedSessionEpoch=epoch)}
        catch(cancel: CancellationException){throw cancel}catch(_:Exception){/* Retries next foreground entry, not a background poll. */}
    }
}
