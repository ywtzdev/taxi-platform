package com.chris.mingalarpar.services

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.MainActivity
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import com.taxi.core.models.SharedTrackingData
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.taxi.core.utils.NotificationChannels
import com.chris.mingalarpar.utils.SessionEventGate
import java.text.NumberFormat
import java.util.Locale

class FloatingWidgetService : Service() {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val overlayGuard = com.taxi.core.services.OverlayWindowManagerGuard()
    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var distanceView: TextView? = null
    private var fareView: TextView? = null
    private var overlayVisible = false

    private val updateTask = object : Runnable {
        override fun run() {
            val view = rootView
            if (!overlayVisible || view == null || !overlayGuard.canUpdate(view)) return
            distanceView?.text = "km - %.2f".format(Locale.US, SharedTrackingData.distance)
            fareView?.text = "ks - ${NumberFormat.getNumberInstance(Locale.US).format(SharedTrackingData.fare)}"
            handler.postDelayed(this, 750L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensure(this)
        windowManager = getSystemService(WindowManager::class.java)
        // Fulfill startForegroundService() immediately in onCreate() so rapid stop/reclaim
        // transitions on Android 8–16 never throw ForegroundServiceDidNotStartInTimeException.
        val promoted = startAsForeground()
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ACTION_ARM is a startForegroundService() call.
        // Always promote FIRST on every path before any session/stop early return.
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startAsForeground() },
            isStillEligible = { SessionEventGate.isActive() }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_SHOW -> showWidget()
            ACTION_HIDE -> hideWidget()
            ACTION_STOP -> {
                lifecycleGuard.markStopping(this)
                stopSelf(startId)
            }
            ACTION_ARM, null -> Unit
        }
        return START_NOT_STICKY
    }

    internal fun startAsForeground(): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = NOTIFICATION_ID,
            channelId = NotificationChannels.OVERLAY_SERVICE,
            smallIconRes = R.mipmap.ic_launcher,
            buildNotification = {
                val openIntent = PendingIntent.getActivity(
                    this,
                    9103,
                    Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                NotificationCompat.Builder(this, NotificationChannels.OVERLAY_SERVICE)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Mingalar Par Taxi ခရီးစဉ်")
                    .setContentText("အကွာအဝေးနှင့် ကျသင့်ငွေကို စောင့်ကြည့်နေသည်")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openIntent)
                    .protectOnLockScreen(this, NotificationChannels.OVERLAY_SERVICE, R.mipmap.ic_launcher)
                    .build()
            },
            promotePrimary = { notification ->
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else 0
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            },
            onFailureLog = { message, error ->
                if (error != null) android.util.Log.e("TripWidgetV10", message, error)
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

    private fun showWidget() {
        if (overlayVisible || !SharedTrackingData.isTracking || !Settings.canDrawOverlays(this)) return
        val black = Color.rgb(10, 10, 10)
        val milk = Color.rgb(244, 240, 231)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(9))
            background = GradientDrawable().apply {
                setColor(black)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(2), milk)
            }
            elevation = dp(12).toFloat()
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "MINGALAR PAR TAXI"
            textSize = 13f
            setTextColor(milk)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "×"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { hideWidget() }
        })
        root.addView(header)
        distanceView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(5), 0, 0)
        }
        fareView = TextView(this).apply {
            textSize = 18f
            setTextColor(milk)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(2), 0, 0)
        }
        root.addView(distanceView)
        root.addView(fareView)
        val params = WindowManager.LayoutParams(
            dp(176),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(120)
        }
        root.setOnClickListener { openApp() }
        root.setOnTouchListener(DragTouchListener(params))
        val added = runCatching {
            val manager = windowManager ?: error("WindowManager unavailable")
            manager.addView(root, params)
        }.onFailure {
            android.util.Log.e("TripWidgetV10", "Overlay addView failed", it)
        }.isSuccess
        if (!added) {
            rootView = null
            distanceView = null
            fareView = null
            overlayVisible = false
            lifecycleGuard.markStopping(this)
            val sid = lifecycleGuard.latestStartId()
            if (sid > 0) stopSelf(sid) else stopSelf()
            return
        }
        overlayGuard.markAdded(root)
        rootView = root
        overlayVisible = true
        handler.removeCallbacks(updateTask)
        handler.post(updateTask)
    }

    private fun hideWidget() {
        handler.removeCallbacks(updateTask)
        val view = rootView
        rootView = null
        distanceView = null
        fareView = null
        overlayVisible = false
        overlayGuard.removeViewSafely(windowManager, view)
    }

    private fun openApp() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        }
        hideWidget()
    }

    private inner class DragTouchListener(private val params: WindowManager.LayoutParams) : View.OnTouchListener {
        private var initialX = 0
        private var initialY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            return when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(8)) moved = true
                    params.x = (initialX - dx).toInt()
                    params.y = (initialY + dy).toInt().coerceAtLeast(0)
                    overlayGuard.updateLayoutIfAttached(windowManager, view, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) view.performClick()
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        lifecycleGuard.onServiceDestroyed(this)
        hideWidget()
        overlayGuard.clearTracking()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_ARM = "com.chris.mingalarpar.TRIP_WIDGET_ARM"
        const val ACTION_SHOW = "com.chris.mingalarpar.TRIP_WIDGET_SHOW"
        const val ACTION_HIDE = "com.chris.mingalarpar.TRIP_WIDGET_HIDE"
        const val ACTION_STOP = "com.chris.mingalarpar.TRIP_WIDGET_STOP"
        private const val NOTIFICATION_ID = 9103
        internal val lifecycleGuard =
            com.taxi.core.services.ForegroundServiceLifecycleGuard<FloatingWidgetService>()

        fun arm(context: android.content.Context) {
            val eligible = SessionEventGate.isActive() &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || AppSyncCoordinator.isForeground.value)
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = false) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) return
            val appCtx = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    appCtx,
                    Intent(appCtx, FloatingWidgetService::class.java).setAction(ACTION_ARM)
                )
            }.onFailure {
                lifecycleGuard.onStartLaunchFailed()
            }
        }

        fun show(context: android.content.Context) {
            if (!SessionEventGate.isActive() || !SharedTrackingData.isTracking) return
            lifecycleGuard.currentService()?.let { service ->
                Handler(Looper.getMainLooper()).post { service.showWidget() }
                return
            }
            if (!Settings.canDrawOverlays(context)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !AppSyncCoordinator.isForeground.value) return
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, FloatingWidgetService::class.java).setAction(ACTION_SHOW)
                )
            }
        }

        fun hide(context: android.content.Context) {
            lifecycleGuard.currentService()?.let { service ->
                Handler(Looper.getMainLooper()).post { service.hideWidget() }
                return
            }
        }

        fun stop(context: android.content.Context) {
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
}
