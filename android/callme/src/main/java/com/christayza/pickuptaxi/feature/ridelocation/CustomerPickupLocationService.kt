package com.christayza.pickuptaxi.feature.ridelocation

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.google.android.gms.location.*
import kotlinx.coroutines.*
import org.json.JSONObject

class CustomerPickupLocationService: Service() {
    companion object {
        private const val CHANNEL="callme_customer_pickup_location_v1"
        private const val ID=41720
        private const val PREFS="callme_customer_pickup_sharing_v1"
        @Volatile var isCurrentlyRunning = false
        internal val lifecycleGuard = com.taxi.core.services.ForegroundServiceLifecycleGuard<CustomerPickupLocationService>()
        private fun hasLocationPermission(context: Context)=com.taxi.core.services.ForegroundServicePolicy.hasLocationPermission(context)
        fun start(context: Context,orderId: String) {
            val appCtx = context.applicationContext
            val epoch=SessionEventGate.snapshot()?.epoch?:return
            val hasLocation = hasLocationPermission(appCtx)
            if(!hasLocation)return
            if(appCtx.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(orderId,"")==epoch)return
            val eligible = com.taxi.core.services.ForegroundServicePolicy.canStartLocationFgs(
                sdkInt = Build.VERSION.SDK_INT,
                isAppForeground = com.christayza.pickuptaxi.utils.AppSyncCoordinator.isForeground.value,
                isTargetAlreadyRunning = false,
                isOtherLocationFgsRunning = isCurrentlyRunning ||
                    com.christayza.pickuptaxi.services.AppRunningService.isCurrentlyForeground ||
                    com.christayza.pickuptaxi.services.DriverPresenceLocationService.isCurrentlyRunning,
                hasLocationPermission = hasLocation
            )
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = true) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) return
            val intent=SessionEventGate.stamp(Intent(appCtx,CustomerPickupLocationService::class.java).putExtra("orderId",orderId))
            runCatching {ContextCompat.startForegroundService(appCtx,intent)}.onFailure {
                lifecycleGuard.onStartLaunchFailed()
                android.util.Log.w("PickupSharing","Location service could not start")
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
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private var job: Job?=null
    private var fused: FusedLocationProviderClient?=null
    private var callback: LocationCallback?=null
    private var latest: Location?=null
    private var orderId=""
    private var epoch=""
    override fun onCreate() {
        super.onCreate()
        val promoted = if (permission()) foreground() else false
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        val isStopAction = intent?.action == "STOP"
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { foreground() },
            isStillEligible = { isStopAction || (SessionEventGate.owns(intent) && permission()) }
        )
        if (isStopAction) {
            getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString(orderId,epoch).apply()
            job?.cancel();job=scope.launch {
                if(SessionEventGate.isCurrent(epoch)&&orderId.isNotBlank())runCatching {V39BusinessApi.call("CUSTOMER_LIVE_LOCATION_CLEAR",JSONObject().put("orderId",orderId),expectedSessionEpoch=epoch)}
                stopSelfLatest(startId)
            }
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        val next=intent?.getStringExtra("orderId").orEmpty()
        val currentEpoch=SessionEventGate.snapshot()?.epoch.orEmpty()
        if(next==orderId&&currentEpoch==epoch&&job?.isActive==true)return START_NOT_STICKY
        if(next.isBlank()||!permission()) {stopSelfLatest(startId);return START_NOT_STICKY}
        job?.cancel();callback?.let{fused?.removeLocationUpdates(it)}
        orderId=next;epoch=currentEpoch;latest=null
        fused=LocationServices.getFusedLocationProviderClient(this)
        val cb=object: LocationCallback(){override fun onLocationResult(result: LocationResult){result.lastLocation?.let{latest=Location(it)}}}
        callback=cb
        try {
            fused?.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY,5000L).setMinUpdateIntervalMillis(3000L).setMaxUpdateDelayMillis(5000L).build(),cb,Looper.getMainLooper())?.addOnFailureListener { android.util.Log.w("PickupSharing", "gps_request_failed=" + it.javaClass.simpleName); stopSelfLatest() }
        }catch(_:SecurityException){stopSelfLatest(startId);return START_NOT_STICKY}
        job=scope.launch {
            var sent: Location?=null;var attempted=-15000L
            while(isActive&&SessionEventGate.isCurrent(epoch)) {
                if(!permission()){stopSelfLatest();break}
                val fix=latest?.takeIf {it.hasAccuracy()&&it.accuracy<=80f&&SystemClock.elapsedRealtimeNanos()-it.elapsedRealtimeNanos in 0L..10_000_000_000L}
                val clock=SystemClock.elapsedRealtime()
                if(clock-attempted>=15000L || (fix!=null&&(sent==null||sent!!.distanceTo(fix)>=2f)&&clock-attempted>=5000L)) {
                    attempted=clock
                    try {
                        val payload=JSONObject().put("orderId",orderId)
                        if(fix!=null)payload.put("lat",fix.latitude).put("lng",fix.longitude).put("accuracy",fix.accuracy.toDouble()).put("fixAt",fix.time)
                        val response=V39BusinessApi.call("CUSTOMER_LIVE_LOCATION_PUBLISH",payload,expectedSessionEpoch=epoch)
                        android.util.Log.i("PickupSharing", "publish_state=" + response.optString("state").takeIf { it in setOf("SHARING","WAITING","NO_GPS","CLOSED","STOPPED") }.orEmpty())
                        if(response.optString("state") in setOf("CLOSED","STOPPED")){stopSelfLatest();break}
                        if(response.optString("state")=="SHARING"&&fix!=null)sent=Location(fix)
                    }catch(cancel: CancellationException){throw cancel}
                    catch(error: com.taxi.core.backend.V39BackendException){
                        val safeCode=error.code.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{1,80}")) } ?: "BACKEND_ERROR"
                        android.util.Log.w("PickupSharing", "publish_error="+safeCode)
                        if(error.code.startsWith("SESSION_")||error.code in setOf("LOCATION_PARTICIPANT_REQUIRED","LOCATION_CUSTOMER_REQUIRED","LOCATION_OWNER_CHANGED")){stopSelfLatest();break}
                    }catch(_:Exception){/* Next genuine fix retries. */}
                }
                delay(5000L)
            }
            if(!SessionEventGate.isCurrent(epoch))stopSelfLatest()
        }
        return START_NOT_STICKY
    }
    private fun stopSelfLatest(startId: Int = lifecycleGuard.latestStartId()) {
        if (lifecycleGuard.hasPendingStart()) return
        lifecycleGuard.markStopping(this)
        if (startId > 0) stopSelf(startId) else stopSelf()
    }
    private fun permission()=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED||ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
    internal fun foreground(): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = ID,
            channelId = CHANNEL,
            smallIconRes = android.R.drawable.ic_menu_mylocation,
            channelName = "Customer pickup sharing",
            canPromotePrimary = {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || permission()
            },
            buildNotification = {
                if (Build.VERSION.SDK_INT >= 26) {
                    getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                        NotificationChannel(CHANNEL, "Customer pickup sharing", NotificationManager.IMPORTANCE_LOW)
                    )
                }
                val open = PendingIntent.getActivity(
                    this,
                    ID + 1,
                    Intent(this, com.christayza.pickuptaxi.MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val stop = PendingIntent.getService(
                    this,
                    ID,
                    Intent(this, CustomerPickupLocationService::class.java).setAction("STOP"),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle("Call Me Taxi")
                    .setContentText("သွားကြိုမည့် Driver အတွက် တည်နေရာမျှဝေနေသည်")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(open)
                    .addAction(0, "မျှဝေခြင်းရပ်မည်", stop)
                    .build()
            },
            promotePrimary = { notification ->
                ServiceCompat.startForeground(
                    this,
                    ID,
                    notification,
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
                )
                isCurrentlyRunning = true
            },
            onFailureLog = { message, error ->
                if (error != null) android.util.Log.e("PickupSharing", message, error)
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
    override fun onDestroy(){if (lifecycleGuard.onServiceDestroyed(this)) { isCurrentlyRunning = false }; job?.cancel();callback?.let{fused?.removeLocationUpdates(it)};scope.cancel();runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) };super.onDestroy()}
}
