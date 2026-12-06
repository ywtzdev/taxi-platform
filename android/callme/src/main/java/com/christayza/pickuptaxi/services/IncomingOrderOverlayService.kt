package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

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
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.MainActivity
import com.christayza.pickuptaxi.R
import com.taxi.core.core.logging.AppLog
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.taxi.core.core.security.protectOnLockScreen
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.taxi.core.utils.NotificationChannels
import com.taxi.core.utils.DriverAvailability
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class IncomingOrderOverlayService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val loadJobs = linkedMapOf<String, Job>()
    private val serviceEpoch = SessionEventGate.snapshot()?.epoch
    private val statusJobs = linkedMapOf<String, Job>()
    private val acceptGateJobs = linkedMapOf<String, Job>()
    private val expiryJobs = linkedMapOf<String, Job>()
    private val overlays = linkedMapOf<String, OverlayEntry>()
    private val activeDetails = linkedMapOf<String, OrderDetails>()
    private val notificationIds = mutableMapOf<String, Int>()
    private val userClosedOrders = mutableSetOf<String>()
    private val overlayGuard = com.taxi.core.services.OverlayWindowManagerGuard()
    private var windowManager: WindowManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var orderSubscription: AppRealtimeHub.Subscription? = null
    private lateinit var audioController: IncomingOrderAudioController

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeService = this
        NotificationChannels.ensure(this)
        windowManager = getSystemService(WindowManager::class.java)
        val promoted = startAsForeground("", enforceSession = false)
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
        audioController = IncomingOrderAudioController(
            context = applicationContext,
            scope = serviceScope,
            onAudioFinished = ::onOrderAudioFinished,
            onIdle = ::stopIfIdle
        )
        subscribeToOrderChanges()
        serviceScope.launch(Dispatchers.Main) {
            AppSyncCoordinator.isForeground.collect { foreground ->
                if (!SessionEventGate.isCurrent(serviceEpoch)) return@collect
                if (foreground && isAppVisiblyForeground()) {
                    hideOverlaysForForeground()
                } else if (!foreground && Settings.canDrawOverlays(this@IncomingOrderOverlayService)) {
                    activeDetails.values
                        .filter { !userClosedOrders.contains(it.id) && !overlays.containsKey(it.id) }
                        .forEach { showOverlay(it) }
                }
            }
        }
    }

    private fun isAppVisiblyForeground(): Boolean {
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        return com.christayza.pickuptaxi.utils.OrderBackgroundPresentation.visibleForAudio(
            AppSyncCoordinator.isForeground.value,
            power?.isInteractive == true,
            keyguard?.isKeyguardLocked != false
        )
    }

    private fun hideOverlaysForForeground() {
        if (overlays.isEmpty()) return
        val ids = overlays.keys.toList()
        ids.forEach { id ->
            acceptGateJobs.remove(id)?.cancel()
            val entry = overlays.remove(id) ?: return@forEach
            OrderOverlayStackCoordinator.unregister("real:$id", relayoutNow = false)
            overlayGuard.removeViewSafely(windowManager, entry.view)
        }
        OrderOverlayStackCoordinator.relayout()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val orderId = intent?.getStringExtra(EXTRA_ORDER_ID).orEmpty()
        val notificationId = intent?.getIntExtra(EXTRA_NOTIFICATION_ID, 0) ?: 0
        val dismissedBeforeStart = synchronized(pendingDismissLock) {
            if (orderId.isNotBlank()) pendingDismissedOrders.remove(orderId) else null
        }
        // Always promote FIRST on every path before any session/offline/dismiss/stop early return.
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startAsForeground(orderId, enforceSession = false) },
            isStillEligible = {
                intent?.action == ACTION_DISMISS_ORDER ||
                    intent?.action == ACTION_DISMISS_ALL ||
                    (SessionEventGate.owns(intent) && SessionEventGate.isCurrent(serviceEpoch))
            }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            removeAllOrders(stopStartId = startId)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        if (dismissedBeforeStart != null) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DISMISS_ORDER) {
            if (orderId.isNotBlank()) {
                removeOrder(
                    orderId,
                    stopAudio = intent.getBooleanExtra(EXTRA_STOP_AUDIO, true)
                )
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DISMISS_ALL) {
            removeAllOrders()
            return START_NOT_STICKY
        }
        val ownerPhone = SessionEventGate.snapshot()?.phone.orEmpty()
        val driverOffline = if (ownerPhone.isNotBlank()) {
            DriverAvailability.isOfflineFor(this, ownerPhone)
        } else {
            DriverAvailability.isOffline(this)
        }
        if (driverOffline) {
            removeAllOrders()
            return START_NOT_STICKY
        }
        if (orderId.isBlank()) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        if (isKnownOrder(orderId)) return START_NOT_STICKY
        if (notificationId != 0) notificationIds[orderId] = notificationId

        acquireProcessingWakeLock()

        val pushedDetails = orderDetailsFromIntent(intent, orderId)
        val loadJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            // The push Function already owns the complete RideOrder event. Carry the
            // small popup/audio URL snapshot in FCM so every background driver does
            // not immediately perform another database read for the same order.
            // Older Function deployments remain compatible through the DB fallback.
            val details = pushedDetails ?: runCatching { loadOrder(orderId) }.getOrNull()
            if (details != null && details.alertRevision >= 2 &&
                SmartDispatchOfferStore.isSequential(applicationContext, orderId)) {
                // Creator Repeat re-opens a previously declined/expired sequential offer in GLOBAL wave.
                runCatching { SmartDispatchOfferStore.refreshFromBackend(applicationContext, listOf(orderId)) }
            }
            withContext(Dispatchers.Main) {
                if (!SessionEventGate.isCurrent(serviceEpoch)) return@withContext
                loadJobs.remove(orderId)
                if (
                    details == null ||
                    details.status !in ACTIVE_STATUSES ||
                    details.frozen ||
                    SmartDispatchOfferStore.alertExpiresAt(applicationContext, details.id, details.alertExpiresAt) <= com.christayza.pickuptaxi.utils.ServerClock.now() ||
                    (SmartDispatchOfferStore.isSequential(applicationContext, orderId) &&
                        !SmartDispatchOfferStore.isOffered(applicationContext, orderId))
                ) {
                    removeOrder(orderId, stopAudio = true)
                } else {
                    OrderAcceptGate.register(
                        applicationContext,
                        details.id,
                        details.audioBase64.isNotBlank() || com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(details.displayId, details.customerPortalOrder)
                    )
                    // Blank recorded audio is a zero-length audio phase, not an infinite lock.
                    if (details.audioBase64.isBlank() && !com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(details.displayId, details.customerPortalOrder)) {
                        OrderAcceptGate.markAudioCompleted(applicationContext, details.id)
                    }
                    activeDetails[details.id] = details
                    if (Settings.canDrawOverlays(this@IncomingOrderOverlayService) && !isAppVisiblyForeground()) {
                        showOverlay(details)
                    }
                    audioController.enqueue(details.id, details.audioBase64,
                        com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(details.displayId, details.customerPortalOrder))
                    startAvailabilityWatch(details.id)
                    startAlertExpiry(details.id, details.alertExpiresAt)
                    if (!overlays.containsKey(details.id) && details.audioBase64.isBlank()) {
                        serviceScope.launch {
                            delay(20_000L)
                            withContext(Dispatchers.Main) { removeOrder(details.id, stopAudio = true) }
                        }
                    }
                }
            }
        }
        loadJobs[orderId] = loadJob
        loadJob.start()
        return START_NOT_STICKY
    }

    private fun isKnownOrder(orderId: String): Boolean =
        overlays.containsKey(orderId) ||
            activeDetails.containsKey(orderId) ||
            loadJobs.containsKey(orderId) ||
            statusJobs.containsKey(orderId) ||
            audioController.isKnown(orderId)

    private fun subscribeToOrderChanges() {
        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_ORDERS}.documents"
        runCatching {
            orderSubscription?.close()
            orderSubscription = AppRealtimeHub.subscribe(channel) { event ->
                @Suppress("UNCHECKED_CAST")
                val payload = event.payload as? Map<String, Any> ?: return@subscribe
                val orderId = payload["\$id"]?.toString().orEmpty()
                if (orderId.isBlank()) return@subscribe
                val deleted = event.events.any { it.contains(".delete") }
                val status = payload["status"]?.toString().orEmpty().lowercase().ifBlank { "pending" }
                val frozen = payload["iceOrder"] as? Boolean ?: false
                val unavailable = deleted || status !in ACTIVE_STATUSES || frozen
                if (unavailable) {
                    val acceptedOrTaken = !deleted && !frozen && status in setOf("accepted", "assigned")
                    Handler(Looper.getMainLooper()).post {
                        if (isKnownOrder(orderId)) {
                            removeOrder(orderId, stopAudio = !acceptedOrTaken)
                        }
                    }
                }
            }
        }.onFailure {
            android.util.Log.w(TAG, "Realtime order-close listener unavailable; polling remains active", it)
        }
    }

    private fun isAvailablePayload(payload: Map<String, Any>): Boolean {
        val status = payload["status"]?.toString().orEmpty().lowercase().ifBlank { "pending" }
        val frozen = payload["iceOrder"] as? Boolean ?: false
        return status in ACTIVE_STATUSES && !frozen
    }

    private fun startAlertExpiry(orderId: String, expiresAt: Long) {
        expiryJobs.remove(orderId)?.cancel()
        val job = serviceScope.launch {
            while (isActive) {
                val deadline = SmartDispatchOfferStore.alertExpiresAt(applicationContext, orderId, expiresAt)
                val remaining = deadline - com.christayza.pickuptaxi.utils.ServerClock.now()
                if (remaining > 0L) delay(remaining)
                // A GLOBAL fallback may replace this exclusive wave while its timer waits.
                val currentDeadline = SmartDispatchOfferStore.alertExpiresAt(applicationContext, orderId, expiresAt)
                if (currentDeadline > com.christayza.pickuptaxi.utils.ServerClock.now()) continue
                withContext(Dispatchers.Main) { removeOrder(orderId, stopAudio = true) }
                break
            }
        }
        expiryJobs[orderId] = job
        job.invokeOnCompletion {
            Handler(Looper.getMainLooper()).post { if (expiryJobs[orderId] === job) expiryJobs.remove(orderId) }
        }
    }

    private fun startAvailabilityWatch(orderId: String) {
        if (statusJobs.containsKey(orderId)) return
        val job = serviceScope.launch {
            while (isActive) {
                delay(ORDER_STATUS_POLL_MS)
                val available = runCatching { loadOrderAvailability(orderId) }.getOrNull()
                if (available == false) {
                    withContext(Dispatchers.Main) { removeOrder(orderId, stopAudio = true) }
                    break
                }
            }
        }
        statusJobs[orderId] = job
        job.invokeOnCompletion {
            Handler(Looper.getMainLooper()).post {
                if (statusJobs[orderId] === job) statusJobs.remove(orderId)
            }
        }
    }

    private suspend fun loadOrderAvailability(orderId: String): Boolean = try {
        val document = AppwriteClient.databases.getDocument(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_ORDERS,
            documentId = orderId
        )
        isAvailablePayload(document.data) && (!SmartDispatchOfferStore.isSequential(applicationContext, orderId) ||
            (SmartDispatchOfferStore.isOffered(applicationContext, orderId) &&
                com.christayza.pickuptaxi.utils.SequentialOfferVisibility.matches(
                    SmartDispatchOfferStore.wave(applicationContext, orderId),
                    SmartDispatchOfferStore.acceptNotBefore(applicationContext, orderId),
                    document.data["dispatchWave"]?.toString().orEmpty(),
                    (document.data["dispatchStartedAt"] as? Number)?.toLong() ?: 0L)))
    } catch (error: Exception) {
        val message = error.message.orEmpty().lowercase()
        if (message.contains("404") || message.contains("not found")) false else throw error
    }

    internal fun startAsForeground(orderId: String, enforceSession: Boolean = true): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = NOTIFICATION_ID,
            channelId = NotificationChannels.OVERLAY_SERVICE,
            smallIconRes = R.mipmap.ic_launcher,
            canPromotePrimary = { !enforceSession || SessionEventGate.isCurrent(serviceEpoch) },
            buildNotification = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    SessionEventGate.stamp(this)
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("OPEN_ORDER_ID", orderId)
                }
                val openPending = PendingIntent.getActivity(
                    this,
                    orderId.hashCode(),
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val acceptPending = PendingIntent.getBroadcast(
                    this,
                    ("overlay:$orderId").hashCode(),
                    Intent(this, OrderActionReceiver::class.java).apply {
                        SessionEventGate.stamp(this)
                        action = OrderActionReceiver.ACTION_ACCEPT
                        putExtra(OrderActionReceiver.EXTRA_ORDER_ID, orderId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val declinePending = PendingIntent.getBroadcast(
                    this,
                    ("overlay-decline:$orderId").hashCode(),
                    Intent(this, OrderActionReceiver::class.java).apply {
                        SessionEventGate.stamp(this)
                        action = OrderActionReceiver.ACTION_DECLINE
                        putExtra(OrderActionReceiver.EXTRA_ORDER_ID, orderId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                NotificationCompat.Builder(this, NotificationChannels.OVERLAY_SERVICE)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Call Me Taxi Order အသစ်")
                    .setContentText("Order popup ${overlays.size + loadJobs.size + 1} ခု active")
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setCategory(NotificationCompat.CATEGORY_EVENT)
                    .protectOnLockScreen(this, NotificationChannels.OVERLAY_SERVICE, R.mipmap.ic_launcher)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openPending)
                    .addAction(0, "လက်ခံမည်", acceptPending)
                    .addAction(0, "ငြင်းမည်", declinePending)
                    .build()
            },
            promotePrimary = { notification ->
                // Declare the actual audio workload.
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else 0
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            },
            onFailureLog = { message, error ->
                if (error != null) android.util.Log.e(TAG, message, error)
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

    private fun orderDetailsFromIntent(intent: Intent?, orderId: String): OrderDetails? {
        if (intent?.getStringExtra(EXTRA_ORDER_SNAPSHOT) != "1") return null
        val displayId = intent.getStringExtra(EXTRA_DISPLAY_ORDER_ID).orEmpty().trim()
        if (displayId.isBlank()) return null
        return OrderDetails(
            id = orderId,
            displayId = displayId,
            creatorId = intent.getStringExtra(EXTRA_CREATOR_ID).orEmpty().trim().ifBlank { "-" },
            customerName = intent.getStringExtra("ORDER_CUSTOMER_NAME").orEmpty(),
            isDongOrder = intent.getStringExtra(EXTRA_IS_DONG) == "1",
            dongPrice = intent.getStringExtra(EXTRA_DONG_PRICE)?.toIntOrNull() ?: 0,
            customerPortalOrder = intent.getStringExtra("ORDER_CUSTOMER_PORTAL") == "1",
            adminCommission = intent.getStringExtra("ORDER_ADMIN_COMMISSION")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            audioBase64 = intent.getStringExtra(EXTRA_AUDIO_URL).orEmpty(),
            status = intent.getStringExtra(EXTRA_ORDER_STATUS).orEmpty().lowercase().ifBlank { "pending" },
            frozen = intent.getStringExtra(EXTRA_ORDER_FROZEN) == "1",
            alertExpiresAt = intent.getStringExtra(EXTRA_ALERT_EXPIRES_AT)?.toLongOrNull()
                ?: (com.christayza.pickuptaxi.utils.ServerClock.now() + 120_000L),
            alertRevision = intent.getStringExtra(EXTRA_ALERT_REVISION)?.toIntOrNull() ?: 1
        )
    }

    private suspend fun loadOrder(orderId: String): OrderDetails {
        val document = AppwriteClient.databases.getDocument(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_ORDERS,
            documentId = orderId
        )
        val data = document.data
        if ((data["dispatchRevision"] as? Number)?.toInt() == 1 &&
            data["dispatchType"]?.toString().equals("DISTANCE", ignoreCase = true)) {
            // DB alertExpiresAt is the original order clock; recover this driver's
            // current private offer before applying the scoped renewed deadline.
            SmartDispatchOfferStore.refreshFromBackend(applicationContext, listOf(orderId))
            check(SmartDispatchOfferStore.isOffered(applicationContext, orderId)) { "Order offer expired" }
        }
        val creatorPhone = data["createdBy"]?.toString().orEmpty()
        val creatorId = data["creatorId"]?.toString().orEmpty().ifBlank {
            resolveCreatorUserId(creatorPhone)
        }.ifBlank { "-" }
        val isDongOrder = data["isDongOrder"] as? Boolean ?: false
        return OrderDetails(
            id = orderId,
            displayId = OrderDisplayId.forAppOrderData(
                visibleOrderId = data["visibleOrderId"]?.toString().orEmpty(),
                isDongOrder = isDongOrder,
                orderDisplayIdV2 = data["orderDisplayIdV2"]?.toString().orEmpty(),
                documentId = orderId
            ),
            creatorId = creatorId,
            customerName = data["customerName"]?.toString().orEmpty(),
            isDongOrder = isDongOrder,
            dongPrice = (data["dongPrice"] as? Number)?.toInt() ?: 0,
            customerPortalOrder = data["customerPortalOrder"] == true,
            adminCommission = (data["adminOrderCommission"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            audioBase64 = data["audioBase64"]?.toString().orEmpty(),
            status = data["status"]?.toString().orEmpty().lowercase().ifBlank { "pending" },
            frozen = data["iceOrder"] as? Boolean ?: false,
            alertExpiresAt = (document.data["alertExpiresAt"] as? Number)?.toLong()
                ?.takeIf { it > 0L }
                ?: (((document.data["timestamp"] as? Number)?.toLong() ?: com.christayza.pickuptaxi.utils.ServerClock.now()) + 120_000L),
            alertRevision = (document.data["alertRevision"] as? Number)?.toInt() ?: 1
        )
    }

    private suspend fun resolveCreatorUserId(creatorPhone: String): String {
        if (creatorPhone.isBlank()) return ""
        return runCatching {
            val result = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(io.appwrite.Query.equal("phone", creatorPhone), io.appwrite.Query.limit(1))
            )
            val user = result.documents.firstOrNull() ?: return@runCatching ""
            user.data["userId"]?.toString().orEmpty().ifBlank { user.id }
        }.getOrDefault("")
    }

    private fun showOverlay(details: OrderDetails) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        if (isAppVisiblyForeground()) return
        if (overlays.containsKey(details.id)) return
        val black = Color.rgb(10, 10, 10)
        val milk = Color.rgb(244, 240, 231)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.rgb(255, 252, 245))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), black)
            }
            elevation = dp(14).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            text("CALL ME TAXI", 16f, black, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.DKGRAY)
            setPadding(dp(10), 0, 0, 0)
            contentDescription = "Popup ပိတ်မည်"
            setOnClickListener { closePopup(details.id) }
        })
        card.addView(header)
        card.addView(text("Order id - ${details.displayId}", 15f, Color.DKGRAY, true).withTop(dp(5)))
        card.addView(text(if (details.customerPortalOrder) "Customer - ${details.customerName.ifBlank { "Customer" }}" else "Creator id - ${details.creatorId}", 15f, Color.DKGRAY, true).withTop(dp(3)))
        if (details.isDongOrder) {
            card.addView(
                text(
                    "ဒုံးဈေး - ${NumberFormat.getNumberInstance(Locale.US).format(details.dongPrice.toLong())} Ks",
                    16f,
                    black,
                    true
                ).withTop(dp(4))
            )
        }

        val errorNotice = TextView(this).apply {
            visibility = android.view.View.GONE
            setTextColor(Color.rgb(198, 40, 40))
            setBackgroundColor(Color.rgb(255, 235, 238))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }.withTop(dp(8))
        card.addView(errorNotice, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }.withTop(dp(8))
        val initialGate = OrderAcceptGate.currentOutsidePopupStatus(applicationContext, details.id)
        val accept = Button(this).apply {
            text = initialGate.buttonText()
            isEnabled = initialGate.ready
            tag = false
            setTextColor(Color.WHITE)
            textSize = 16f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(black)
            setOnClickListener { acceptOrder(details.id, this, errorNotice) }
        }
        val decline = Button(this).apply {
            isEnabled = initialGate.ready
            text = "ငြင်းမည်"
            setTextColor(Color.WHITE)
            textSize = 15f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(198, 40, 40))
            setOnClickListener { declineOrder(details.id, this) }
        }
        val open = Button(this).apply {
            isEnabled = initialGate.ready
            text = "App ဖွင့်မည်"
            setTextColor(black)
            textSize = 14f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(milk)
            setOnClickListener { openApp(details.id) }
        }
        actions.addView(accept, LinearLayout.LayoutParams(0, dp(50), 1.1f).apply { marginEnd = dp(6) })
        actions.addView(decline, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(6) })
        actions.addView(open, LinearLayout.LayoutParams(0, dp(50), 1f))
        card.addView(actions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val container = android.widget.FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(
                card,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val stackKey = "real:${details.id}"
        val density = resources.displayMetrics.density
        val measuredHeightPx = OrderOverlayStackCoordinator.measureHeightPx(
            container,
            resources.displayMetrics.widthPixels,
            dp(OrderOverlayStackCoordinator.FALLBACK_CARD_HEIGHT_DP)
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = OrderOverlayStackCoordinator.nextTopPx(density, excludeKey = stackKey)
        }
        // Whole card does not own touch; child buttons own taps.
        val manager = windowManager
        val added = runCatching {
            val wm = manager ?: error("WindowManager unavailable")
            wm.addView(container, params)
        }.onFailure {
            AppLog.e(TAG, "Overlay addView failed", it)
        }.isSuccess
        if (!added) {
            stopIfIdle()
            return
        }
        overlayGuard.markAdded(container)
        overlays[details.id] = OverlayEntry(container, params)
        if (manager != null) {
            OrderOverlayStackCoordinator.register(
                key = stackKey,
                view = container,
                params = params,
                windowManager = manager,
                density = density,
                measuredHeightPx = measuredHeightPx
            )
        }
        acceptGateJobs.remove(details.id)?.cancel()
        acceptGateJobs[details.id] = serviceScope.launch(Dispatchers.Main) {
            while (isActive && overlays.containsKey(details.id)) {
                if (SmartDispatchOfferStore.isSequential(applicationContext, details.id) &&
                    !SmartDispatchOfferStore.isOffered(applicationContext, details.id)) {
                    removeOrder(details.id, stopAudio = true)
                    break
                }
                val accepting = accept.tag as? Boolean ?: false
                if (!accepting) {
                    val status = OrderAcceptGate.currentOutsidePopupStatus(applicationContext, details.id)
                    accept.isEnabled = status.ready
                    decline.isEnabled = status.ready
                    open.isEnabled = status.ready
                    accept.text = status.buttonText()
                }
                delay(250L)
            }
        }
    }

    private fun acceptOrder(orderId: String, button: Button, errorNotice: TextView) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val gate = OrderAcceptGate.currentOutsidePopupStatus(applicationContext, orderId)
        if (!gate.ready) {
            button.isEnabled = false
            button.text = gate.buttonText()
            return
        }
        errorNotice.visibility = android.view.View.GONE
        button.tag = true
        button.isEnabled = false
        button.text = "လက်ခံနေသည်…"
        serviceScope.launch {
            val result = BackgroundOrderAcceptor.accept(applicationContext, orderId)
            AppSyncCoordinator.markPendingSync(orderId)
            AppSyncCoordinator.requestOrderRefresh(orderId, "OVERLAY_ACCEPT_V12")
            withContext(Dispatchers.Main) {
                if (!SessionEventGate.isCurrent(serviceEpoch)) return@withContext
                if (result.isSuccess) {
                    removeOrder(orderId, stopAudio = true)
                } else {
                    val message = result.exceptionOrNull()?.message.orEmpty()
                    if (isUnavailableMessage(message)) {
                        removeOrder(orderId, stopAudio = true)
                    } else {
                        val displayMessage = message.ifBlank { "Order လက်ခံ၍မရပါ။ ထပ်စမ်းပါ။" }
                        button.tag = false
                        val currentGate = OrderAcceptGate.currentOutsidePopupStatus(applicationContext, orderId)
                        button.isEnabled = currentGate.ready
                        button.text = currentGate.buttonText()
                        errorNotice.text = displayMessage
                        errorNotice.visibility = android.view.View.VISIBLE
                        android.widget.Toast.makeText(
                            applicationContext,
                            displayMessage,
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun isUnavailableMessage(message: String): Boolean {
        val value = message.lowercase()
        return value.contains("not available") ||
            value.contains("already accepted") ||
            value.contains("another driver") ||
            value.contains("frozen") ||
            value.contains("ယူသွား") ||
            value.contains("ဖျက်သိမ်း") ||
            value.contains("ရပ်ဆိုင်း")
    }

    private fun declineOrder(orderId: String, button: Button) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        button.isEnabled = false
        button.text = "ဖယ်ရှားနေသည်…"
        serviceScope.launch {
            val result = BackgroundOrderDecliner.decline(applicationContext, orderId)
            AppSyncCoordinator.markPendingSync(orderId)
            AppSyncCoordinator.requestOrderRefresh(orderId, "OVERLAY_DECLINE_V12")
            withContext(Dispatchers.Main) {
                if (!SessionEventGate.isCurrent(serviceEpoch)) return@withContext
                if (result.isSuccess) {
                    removeOrder(orderId, stopAudio = true)
                } else {
                    button.isEnabled = true
                    button.text = result.exceptionOrNull()?.message ?: "ပြန်စမ်းမည်"
                }
            }
        }
    }

    private fun openApp(orderId: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            SessionEventGate.stamp(this)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("OPEN_ORDER_ID", orderId)
        }
        val openPending = PendingIntent.getActivity(
            this,
            ("overlay-open:$orderId").hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { openPending.send() }
            .onFailure { AppLog.e(TAG, "Open app from overlay failed", it) }
    }

    private fun onOrderAudioFinished(orderId: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        OrderAcceptGate.markAudioCompleted(applicationContext, orderId)
        if (orderId in userClosedOrders) {
            userClosedOrders.remove(orderId)
            cancelOrderNotification(orderId)
        }
    }

    private fun removeOverlayOnly(orderId: String) {
        val entry = overlays.remove(orderId) ?: return
        OrderOverlayStackCoordinator.unregister("real:$orderId", relayoutNow = false)
        overlayGuard.removeViewSafely(windowManager, entry.view)
        restackOverlays()
        stopIfIdle()
    }

    private fun closePopup(orderId: String) {
        statusJobs.remove(orderId)?.cancel()
        activeDetails.remove(orderId)
        userClosedOrders.add(orderId)
        removeOverlayOnly(orderId)
        if (!audioController.isKnown(orderId)) {
            userClosedOrders.remove(orderId)
            cancelOrderNotification(orderId)
            stopIfIdle()
        }
    }

    private fun removeOrder(orderId: String, stopAudio: Boolean) {
        loadJobs.remove(orderId)?.cancel()
        statusJobs.remove(orderId)?.cancel()
        acceptGateJobs.remove(orderId)?.cancel()
        expiryJobs.remove(orderId)?.cancel()
        activeDetails.remove(orderId)
        removeOverlayOnly(orderId)
        if (stopAudio) audioController.cancel(orderId)
        userClosedOrders.remove(orderId)
        cancelOrderNotification(orderId)
        stopIfIdle()
    }

    private fun cancelOrderNotification(orderId: String) {
        notificationIds.remove(orderId)?.let { notificationId ->
            NotificationManagerCompat.from(this).cancel(notificationId)
        }
    }

    private fun removeAllOrders(stopStartId: Int? = null) {
        val ids = (overlays.keys + activeDetails.keys + loadJobs.keys + statusJobs.keys + expiryJobs.keys + notificationIds.keys +
            audioController.orderIds())
            .filter { it.isNotBlank() }
            .distinct()
        ids.forEach { removeOrder(it, stopAudio = true) }
        stopIfIdleInternal(stopStartId)
    }

    private fun restackOverlays() {
        OrderOverlayStackCoordinator.relayout()
    }

    private fun stopIfIdle() = stopIfIdleInternal(null)

    private fun stopIfIdleInternal(stopStartId: Int?) {
        if (
            overlays.isEmpty() &&
            loadJobs.isEmpty() &&
            statusJobs.isEmpty() &&
            !audioController.hasWork()
        ) {
            if (lifecycleGuard.hasPendingStart()) return
            val targetStartId = stopStartId ?: lifecycleGuard.latestStartId()
            lifecycleGuard.markStopping(this)
            if (targetStartId > 0) {
                stopSelf(targetStartId)
            } else {
                stopSelf()
            }
        }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun <T : View> T.withTop(top: Int): T = apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = top }
    }

    private inner class DragTouchListener(
        private val params: WindowManager.LayoutParams
    ) : View.OnTouchListener {
        private var initialY = 0
        private var touchY = 0f

        override fun onTouch(view: View, event: MotionEvent): Boolean = when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                initialY = params.y
                touchY = event.rawY
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.rawY - touchY) < dp(12)) {
                    false
                } else {
                    params.y = (initialY + event.rawY - touchY).toInt().coerceAtLeast(0)
                    overlayGuard.updateLayoutIfAttached(windowManager, view, params)
                    true
                }
            }
            else -> false
        }
    }

    private fun acquireProcessingWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java)
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:incoming-order-audio"
        ).apply { acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        com.christayza.pickuptaxi.utils.AppAudioRegistry.stopShortAudio()
        dismissAll(applicationContext)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { orderSubscription?.close() }
        orderSubscription = null
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        statusJobs.values.forEach { it.cancel() }
        statusJobs.clear()
        acceptGateJobs.values.forEach { it.cancel() }
        acceptGateJobs.clear()
        expiryJobs.values.forEach { it.cancel() }
        expiryJobs.clear()
        audioController.close()
        serviceScope.cancel()
        overlays.entries.forEach { (id, entry) ->
            OrderOverlayStackCoordinator.unregister("real:$id", relayoutNow = false)
            overlayGuard.removeViewSafely(windowManager, entry.view)
        }
        overlays.clear()
        overlayGuard.clearTracking()
        activeDetails.clear()
        OrderOverlayStackCoordinator.relayout()
        notificationIds.clear()
        userClosedOrders.clear()
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        wakeLock = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        lifecycleGuard.onServiceDestroyed(this)
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class OverlayEntry(
        val view: View,
        val params: WindowManager.LayoutParams
    )

    private data class OrderDetails(
        val id: String,
        val displayId: String,
        val creatorId: String,
        val customerName: String = "",
        val isDongOrder: Boolean,
        val dongPrice: Int,
        val customerPortalOrder: Boolean,
        val adminCommission: Int,
        val audioBase64: String,
        val status: String,
        val frozen: Boolean,
        val alertExpiresAt: Long,
        val alertRevision: Int = 1
    )

    companion object {
        const val EXTRA_ORDER_ID = "ORDER_ID"
        private const val EXTRA_NOTIFICATION_ID = "NOTIFICATION_ID"
        private const val EXTRA_ORDER_SNAPSHOT = "ORDER_SNAPSHOT"
        private const val EXTRA_DISPLAY_ORDER_ID = "DISPLAY_ORDER_ID"
        private const val EXTRA_CREATOR_ID = "CREATOR_ID"
        private const val EXTRA_IS_DONG = "IS_DONG"
        private const val EXTRA_DONG_PRICE = "DONG_PRICE"
        private const val EXTRA_AUDIO_URL = "AUDIO_URL"
        private const val EXTRA_ORDER_STATUS = "ORDER_STATUS"
        private const val EXTRA_ORDER_FROZEN = "ORDER_FROZEN"
        private const val EXTRA_ALERT_EXPIRES_AT = "ALERT_EXPIRES_AT"
        private const val EXTRA_ALERT_REVISION = "ALERT_REVISION"
        private const val EXTRA_FGS_START_PROMISE = "CALLMETAXI_FGS_START_PROMISE_V1"
        private const val EXTRA_STOP_AUDIO = "STOP_AUDIO"
        private const val ACTION_DISMISS_ORDER = "com.christayza.pickuptaxi.DISMISS_ORDER_OVERLAY"
        private const val ACTION_DISMISS_ALL = "com.christayza.pickuptaxi.DISMISS_ALL_ORDER_OVERLAYS"
        private const val NOTIFICATION_ID = 9102
        private const val WAKE_LOCK_TIMEOUT_MS = 300_000L
        private const val ORDER_STATUS_POLL_MS = 30_000L
        private const val TAG = "OrderOverlayV12"
        private val ACTIVE_STATUSES = setOf("pending", "available", "active", "new")
        @Volatile private var activeService: IncomingOrderOverlayService? = null
        internal val lifecycleGuard = com.taxi.core.services.ForegroundServiceLifecycleGuard<IncomingOrderOverlayService>()
        private val pendingDismissLock = Any()
        private val pendingDismissedOrders = mutableMapOf<String, Boolean>()

        fun start(
            context: android.content.Context,
            orderId: String,
            notificationId: Int = 0,
            orderSnapshot: Map<String, String> = emptyMap()
        ) {
            val ownerPhone = SessionEventGate.snapshot()?.phone.orEmpty()
            val driverOffline = if (ownerPhone.isNotBlank()) {
                DriverAvailability.isOfflineFor(context, ownerPhone)
            } else {
                DriverAvailability.isOffline(context)
            }
            val eligible = SessionEventGate.isActive() && orderId.isNotBlank() && !driverOffline
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = true) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) return
            synchronized(pendingDismissLock) { pendingDismissedOrders.remove(orderId) }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, IncomingOrderOverlayService::class.java)
                .putExtra(EXTRA_ORDER_ID, orderId)
                .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                .putExtra(EXTRA_FGS_START_PROMISE, true)
            if (orderSnapshot["orderSnapshot"] == "1") {
                intent.putExtra(EXTRA_ORDER_SNAPSHOT, "1")
                    .putExtra(EXTRA_DISPLAY_ORDER_ID, orderSnapshot["displayOrderId"].orEmpty())
                    .putExtra(EXTRA_CREATOR_ID, orderSnapshot["orderCreatorId"].orEmpty())
                    .putExtra(EXTRA_IS_DONG, orderSnapshot["orderIsDong"].orEmpty())
                    .putExtra(EXTRA_DONG_PRICE, orderSnapshot["orderDongPrice"].orEmpty())
                    .putExtra("ORDER_CUSTOMER_PORTAL", orderSnapshot["orderCustomerPortal"].orEmpty())
                    .putExtra("ORDER_CUSTOMER_NAME", orderSnapshot["orderCustomerName"].orEmpty())
                    .putExtra("ORDER_ADMIN_COMMISSION", orderSnapshot["orderAdminCommission"].orEmpty())
                    .putExtra(EXTRA_AUDIO_URL, orderSnapshot["orderAudioUrl"].orEmpty())
                    .putExtra(EXTRA_ORDER_STATUS, orderSnapshot["orderStatus"].orEmpty())
                    .putExtra(EXTRA_ORDER_FROZEN, orderSnapshot["orderCancelled"].orEmpty())
                    .putExtra(EXTRA_ALERT_EXPIRES_AT, orderSnapshot["orderAlertExpiresAt"].orEmpty())
                    .putExtra(EXTRA_ALERT_REVISION, orderSnapshot["orderAlertRevision"].orEmpty())
            }
            SessionEventGate.stamp(intent)
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                .onFailure { lifecycleGuard.onStartLaunchFailed() }
        }

        fun dismissAll(context: android.content.Context) {
            synchronized(pendingDismissLock) { pendingDismissedOrders.clear() }
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    Handler(Looper.getMainLooper()).post {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching { action.service.removeAllOrders(stopStartId = action.startId) }
                        }
                    }
                }
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }

        fun dismiss(
            context: android.content.Context,
            orderId: String,
            stopAudio: Boolean = true
        ) {
            if (orderId.isBlank()) return
            val running = lifecycleGuard.currentService()
            if (running != null) {
                Handler(Looper.getMainLooper()).post {
                    runCatching { running.removeOrder(orderId, stopAudio = stopAudio) }
                }
                return
            }
            if (lifecycleGuard.hasPendingStart()) {
                synchronized(pendingDismissLock) { pendingDismissedOrders[orderId] = stopAudio }
            }
        }
    }
}
