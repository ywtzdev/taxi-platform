package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.view.animation.LinearInterpolator
import com.christayza.pickuptaxi.ui.components.notifications.TestOrderFloatingItem
import com.christayza.pickuptaxi.ui.components.notifications.TestOrderFloatingStore
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.taxi.core.utils.DriverAvailability
import kotlinx.coroutines.flow.collect
import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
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
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate
import com.christayza.pickuptaxi.core.orders.FakeOrderAcceptWindow
import com.taxi.core.core.security.protectOnLockScreen
import com.christayza.pickuptaxi.utils.AppAudioRegistry
import com.christayza.pickuptaxi.utils.AppNotificationCenter
import com.taxi.core.utils.NotificationChannels
import com.christayza.pickuptaxi.utils.GlobalChatListener
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 *
 * The transport discriminator remains internal and fail-closed. Recipient-facing
 * popup, Android notification channel, notification actions and audio playback use
 * the normal incoming-order presentation contract. Button actions never call the
 * real order repository, V39 accept, RideOrder, TripRecord, Dispatch or finance.
 */
class TestOrderOverlayService : Service() {
    private val scope = kotlinx.coroutines.CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard
    )
    private val audioScope = kotlinx.coroutines.CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard
    )
    private lateinit var windowManager: WindowManager
    private val overlayGuard = com.taxi.core.services.OverlayWindowManagerGuard()
    private lateinit var audioController: IncomingOrderAudioController
    private val states = ConcurrentHashMap<String, EventState>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val gateJobs = ConcurrentHashMap<String, Job>()
    private val popupViews = ConcurrentHashMap<String, View>()
    private val popupCards = ConcurrentHashMap<String, View>()
    private val acceptButtons = ConcurrentHashMap<String, Button>()
    private val declineButtons = ConcurrentHashMap<String, Button>()
    private val openButtons = ConcurrentHashMap<String, Button>()
    private val popupAnimations = ConcurrentHashMap<String, AnimatorSet>()
    private val playingIds = mutableSetOf<String>()
    private val hiddenPopups = mutableSetOf<String>()
    private var shuttingDown = false
    private var serviceIsForeground = false
    private val offlineListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        scope.launch { if (DriverAvailability.isOffline(applicationContext)) shutdownPresentation() }
    }

    private data class EventState(
        val eventId: String,
        val displayId: String,
        val creatorUserId: String,
        var creatorName: String,
        val creatorPhone: String,
        var acceptedUserId: String,
        var acceptedName: String,
        var acceptedPhone: String,
        var locationLink: String,
        var latitude: Double?,
        var longitude: Double?,
        val audioUrl: String,
        var notificationBody: String,
        val acceptAt: Long,
        val expiresAt: Long,
        val acceptWindow: FakeOrderAcceptWindow,
        var acceptedReceived: Boolean = false,
        var localReady: Boolean = false,
        var completed: Boolean = false,
        var presented: Boolean = false,
        var declined: Boolean = false,
        // CALLMETAXI_FAKE_LOCAL_AUDIO_COMPLETION_GATE_V1_2
        var audioCompleted: Boolean = false,
        // CALLMETAXI_FAKE_ORDER_REALISM_V2
        val pickupAddress: String = "",
        val noTaker: Boolean = false,
        val alertExpiresAt: Long = 0L,
        var accepting: Boolean = false,
        var lostRace: Boolean = false,
        var retryLabelUntilElapsed: Long = 0L
    )

    private val serviceEpoch = SessionEventGate.snapshot()?.epoch

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        NotificationChannels.ensure(this)
        audioController = IncomingOrderAudioController(
            context = applicationContext,
            scope = audioScope,
            onAudioFinished = ::onOrderAudioFinished,
            onIdle = ::stopWhenIdle,
            onPlaybackChanged = ::onPlaybackChanged
        )
        activeService = this
        val promotedInCreate = promoteForegroundService("", forceForStartPromise = true)
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promotedInCreate)
        getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(offlineListener)
        scope.launch {
            SessionEventGate.sessionEpoch.collect {
                if (!SessionEventGate.isCurrent(serviceEpoch)) shutdownPresentation()
            }
        }
        scope.launch {
            AppSyncCoordinator.isForeground.collect { foreground ->
                if (!shuttingDown) {
                    if (foreground) {
                        demoteForegroundService()
                        popupViews.keys.toList().forEach(::removePopup)
                    } else {
                        if (states.isNotEmpty()) promoteForegroundService()
                        states.values.filter { it.presented && !it.completed &&
                            !hiddenPopups.contains(it.eventId) }.forEach(::showNormalOrderPopup)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // PendingIntent/background paths may use startForegroundService().
        // Always promote FIRST on every path before any session/offline/stop early return.
        val eventId = intent?.getStringExtra("eventId").orEmpty()
        val requiresForeground = intent?.getBooleanExtra(EXTRA_REQUIRE_FOREGROUND, false) == true
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { promoteForegroundService(eventId, forceForStartPromise = true) },
            isStillEligible = {
                SessionEventGate.owns(intent) &&
                    SessionEventGate.isCurrent(serviceEpoch) &&
                    !shuttingDown &&
                    !DriverAvailability.isOffline(applicationContext)
            }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            shutdownPresentation(stopStartId = startId)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        val payload = intent?.extras?.keySet()
            ?.associateWith { key -> intent.extras?.get(key)?.toString().orEmpty() }
            .orEmpty()
        if (!requiresForeground && AppSyncCoordinator.isForeground.value && !lifecycleGuard.hasPendingStart()) {
            demoteForegroundService()
        }

        when (intent?.action.orEmpty()) {
            ACTION_NEW -> handleNew(payload)
            ACTION_ACCEPTED -> handleAccepted(payload)
            ACTION_LOCAL_ACCEPT -> handleLocalAccept(eventId)
            ACTION_LOCAL_DECLINE -> handleLocalDecline(eventId)
        }
        if (states.isEmpty() && jobs.values.none { it.isActive } && !audioController.hasWork()) {
            stopWhenIdle()
        }
        return START_NOT_STICKY
    }

    private fun handleNew(data: Map<String, String>) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val event = eventFrom(data) ?: return
        if (isCompleted(event.eventId)) return
        if (event.expiresAt > 0L && event.expiresAt <= System.currentTimeMillis()) return

        jobs.remove("accepted-wait:${event.eventId}")?.cancel()
        val existing = states[event.eventId]
        // Duplicate FCM NEW must not replay sound, reset timing or revive dismissed UI.
        if (existing?.presented == true) return
        val state = if (existing != null) {
            event.acceptedReceived = existing.acceptedReceived
            event.acceptedUserId = existing.acceptedUserId.ifBlank { event.acceptedUserId }
            event.acceptedName = existing.acceptedName.ifBlank { event.acceptedName }
            event.acceptedPhone = existing.acceptedPhone.ifBlank { event.acceptedPhone }
            event.creatorName = existing.creatorName.ifBlank { event.creatorName }
            event.locationLink = existing.locationLink.ifBlank { event.locationLink }
            event.latitude = existing.latitude ?: event.latitude
            event.longitude = existing.longitude ?: event.longitude
            event.notificationBody = existing.notificationBody.ifBlank { event.notificationBody }
            states[event.eventId] = event
            event
        } else {
            states[event.eventId] = event
            event
        }

        state.presented = true
        val now = System.currentTimeMillis()
        TestOrderFloatingStore.offer(serviceEpoch, TestOrderFloatingItem(
            eventId = state.eventId, displayId = state.displayId,
            creatorUserId = state.creatorUserId, creatorName = state.creatorName,
            locationLink = state.locationLink, audioUrl = state.audioUrl, receivedAt = now,
            pickupAddress = state.pickupAddress,
            expiresAt = state.expiresAt.takeIf { it > now } ?: (now + 5 * 60_000L)
        ))
        scheduleExpiry(state)
        // Fake accept countdown is deferred until recorded audio completes.
        // Android channel audio is silent; app-owned sound obeys a LIVE mute/session gate.
        SessionEventGate.runIfCurrent(serviceEpoch) {
            if (!DriverAvailability.isOffline(applicationContext)) {
                if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
                        com.christayza.pickuptaxi.utils.NotificationSoundManager.playOrder(applicationContext)
                    }) {
                    com.christayza.pickuptaxi.utils.NotificationSoundManager.playOrder(applicationContext)
                }
            }
        }
        // Real orders only show the high-priority Android incoming notification
        // while the app is backgrounded; foreground uses in-app presentation.
        showIncomingOrderNotification(state)
        showNormalOrderPopup(state)
        startButtonGate(state.eventId)
        if (!audioController.isKnown(state.eventId) && jobs[state.eventId]?.isActive != true) {
            audioController.enqueue(state.eventId, state.audioUrl)
        }
        scheduleAudioFailureFallback(state)
        if (state.acceptedReceived) scheduleAcceptedPresentation(state)
    }

    private fun handleAccepted(data: Map<String, String>) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val incoming = eventFrom(data) ?: return
        if (isCompleted(incoming.eventId)) return

        val state = states[incoming.eventId]
        if (state == null) {
            incoming.acceptedReceived = true
            incoming.localReady = false
            states[incoming.eventId] = incoming
            jobs["accepted-wait:${incoming.eventId}"] = scope.launch {
                delay(30_000L)
                val pending = states[incoming.eventId]
                if (pending != null && pending.acceptedReceived && !pending.localReady) {
                    states.remove(incoming.eventId)
                }
                jobs.remove("accepted-wait:${incoming.eventId}")
                stopWhenIdle()
            }
            return
        }

        state.acceptedUserId = incoming.acceptedUserId.ifBlank { state.acceptedUserId }
        state.acceptedName = incoming.acceptedName.ifBlank { state.acceptedName }
        state.acceptedPhone = incoming.acceptedPhone.ifBlank { state.acceptedPhone }
        state.locationLink = incoming.locationLink.ifBlank { state.locationLink }
        state.latitude = incoming.latitude ?: state.latitude
        state.longitude = incoming.longitude ?: state.longitude
        state.acceptedReceived = true
        scheduleAcceptedPresentation(state)
    }

    // An early server event is buffered until this phone finishes audio, the full
    // countdown and the server-selected 1–3 second open-button interval.
    private fun scheduleAcceptedPresentation(state: EventState) {
        scheduleFakePostAudioFinalize(state)
    }

    private fun onOrderAudioFinished(eventId: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val state = states[eventId] ?: return
        if (state.audioCompleted || state.completed || state.declined) return
        jobs.remove("audio-fallback:$eventId")?.cancel()
        state.audioCompleted = true
        state.acceptWindow.audioFinished(SystemClock.elapsedRealtime())
        TestOrderFloatingStore.unlockAt(serviceEpoch, eventId, state.acceptWindow.unlockElapsedMs!!)
        scheduleFakePostAudioFinalize(state)
        state.localReady = true
        if (state.acceptedReceived) {
            scheduleAcceptedPresentation(state)
        } else if (jobs[eventId]?.isActive != true) {
            // Recovery only: missing ACCEPTED may clean stale isolated presentation,
            // but audio completion never delays a valid accepted-state update.
            jobs[eventId] = scope.launch {
                try {
                    // An untaken order ends when its alert window ends, exactly like a real one.
                    val hardStop = if (state.noTaker && state.alertExpiresAt > 0L) state.alertExpiresAt
                    else maxOf(
                        System.currentTimeMillis() + 30_000L,
                        state.acceptAt + 30_000L
                    )
                    while (!state.acceptedReceived && System.currentTimeMillis() < hardStop) {
                        delay(100L)
                    }
                    if (state.acceptedReceived) scheduleAcceptedPresentation(state)
                    else expireEvent(eventId)
                } finally {
                    jobs.remove(eventId)
                    stopWhenIdle()
                }
            }
        }
    }

    // The monotonic deadline is set once; duplicate pushes/audio callbacks and
    // reopening the app cannot re-roll the random delay or restart the countdown.
    private fun scheduleFakePostAudioFinalize(state: EventState) {
        if (shuttingDown || !SessionEventGate.isCurrent(serviceEpoch)) return
        if (state.completed || state.declined || !state.audioCompleted) return
        val key = "fake-post-audio-finalize:${state.eventId}"
        if (jobs[key]?.isActive == true) return
        jobs[key] = scope.launch {
            delay(state.acceptWindow.remainingPresentationMs(SystemClock.elapsedRealtime()))
            jobs.remove(key)
            states[state.eventId]?.let(::completeEvent)
        }
    }

    private fun completeEvent(state: EventState) {
        if (state.completed || state.declined || !state.audioCompleted) return
        // NEW already carries the server-authorized presentation-only winner. Keep
        // the existing local fallback: ACCEPTED fanout intentionally excludes that
        // user ID, and a dropped second FCM must not leave a fake card stuck open.
        // This only completes local presentation; it never accepts a real order.
        val serverOutcomeKnown = state.acceptedReceived ||
            (state.presented && state.acceptedUserId.isNotBlank())
        // A tap that "lost the race" shows the winner now, as a real lost accept would.
        val lostRaceNow = state.lostRace && serverOutcomeKnown
        if (!lostRaceNow &&
            !state.acceptWindow.canPresentAccepted(SystemClock.elapsedRealtime(), serverOutcomeKnown)) return
        state.acceptedReceived = true
        jobs.remove("fake-post-audio-finalize:${state.eventId}")?.cancel()

        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        if (state.completed || isCompleted(state.eventId)) return
        val locationLink = state.locationLink.takeIf(::validGoogleMapsLink) ?: return
        val latitude = state.latitude
        val longitude = state.longitude
        val coordinatesPresent =
            latitude != null &&
                longitude != null &&
                validCoordinates(latitude, longitude)

        state.completed = true
        rememberCompleted(state.eventId)
        states.remove(state.eventId)
        removePopup(state.eventId)
        cancelIncomingNotification(state.eventId)
        // Audio, countdown and the server-selected open-button interval are complete.
        jobs.remove("audio-fallback:${state.eventId}")?.cancel()
        jobs.remove("expiry:${state.eventId}")?.cancel()
        hiddenPopups.remove(state.eventId)
        if (!isAcceptedAccount(state.acceptedPhone)) {
            TestOrderFloatingStore.complete(serviceEpoch, state.eventId,
                state.acceptedUserId, System.currentTimeMillis())
            jobs["card:${state.eventId}"] = scope.launch {
                delay(3_000L)
                TestOrderFloatingStore.remove(serviceEpoch, state.eventId)
                jobs.remove("card:${state.eventId}")
                stopWhenIdle()
            }
            SessionEventGate.runIfCurrent(serviceEpoch) {
                if (!DriverAvailability.isOffline(applicationContext)) {
                    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
                            com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(applicationContext)
                        }) {
                        com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(applicationContext)
                    }
                }
            }
            val centerTitle =
                "Order ID ${state.displayId} ကို user ID ${state.acceptedUserId} က လက်ခံလိုက်ပါပြီ"
            val notificationBody =
                "OrderID${state.displayId} ကို userID ${state.acceptedUserId} မှ ကောက်ယူသွားပါပြီ။"
            val payload = mutableMapOf(
                "eventId" to state.eventId,
                "\$id" to state.eventId,
                "customId" to state.eventId,
                "action" to "TEST_ORDER_ACCEPTED_V1",
                "testDisclosure" to "TEST",
                "displayId" to state.displayId,
                "acceptedUserId" to state.acceptedUserId,
                "acceptedName" to state.acceptedName,
                "acceptedPhone" to state.acceptedPhone,
                "creatorPhone" to state.creatorPhone,
                "locationLink" to locationLink,
                "timestamp" to System.currentTimeMillis().toString(),
                "title" to centerTitle,
                "body" to notificationBody
            )
            if (coordinatesPresent) {
                payload["latitude"] = latitude.toString()
                payload["longitude"] = longitude.toString()
            }
            AppNotificationCenter.recordPersistentTestOrderAccepted(
                context = applicationContext,
                payload = payload
            )
            GlobalChatListener.showNormalOrderBanner(notificationBody, playSound = false)
            showAcceptedSystemNotification(state, notificationBody)
        } else {
            TestOrderFloatingStore.remove(serviceEpoch, state.eventId)
        }
    }

    private fun showNormalOrderPopup(state: EventState) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        if (shuttingDown || AppSyncCoordinator.isForeground.value ||
            hiddenPopups.contains(state.eventId) || !canDrawOverlays()) return
        removePopup(state.eventId)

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
            setOnClickListener { closePopup(state.eventId) }
        })
        card.addView(header)
        card.addView(text("Order id - ${state.displayId}", 15f, Color.DKGRAY, true).withTop(dp(5)))
        card.addView(text("Creator id - ${state.creatorUserId.ifBlank { "-" }}", 15f, Color.DKGRAY, true).withTop(dp(3)))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }.withTop(dp(8))
        val initialGate = fakeButtonStatus(state)
        val accept = Button(this).apply {
            text = initialGate.buttonText()
            isEnabled = initialGate.ready
            setTextColor(Color.WHITE)
            textSize = 16f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(black)
            setOnClickListener { handleLocalAccept(state.eventId) }
        }
        val decline = Button(this).apply {
            isEnabled = initialGate.ready
            text = "ငြင်းမည်"
            setTextColor(Color.WHITE)
            textSize = 15f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(198, 40, 40))
            setOnClickListener { handleLocalDecline(state.eventId) }
        }
        val open = Button(this).apply {
            isEnabled = initialGate.ready
            text = "App ဖွင့်မည်"
            setTextColor(black)
            textSize = 14f
            isAllCaps = false
            backgroundTintList = android.content.res.ColorStateList.valueOf(milk)
            setOnClickListener { openApp() }
        }
        actions.addView(accept, LinearLayout.LayoutParams(0, dp(50), 1.1f).apply { marginEnd = dp(6) })
        actions.addView(decline, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(6) })
        actions.addView(open, LinearLayout.LayoutParams(0, dp(50), 1f))
        card.addView(
            actions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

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

        val stackKey = "test:${state.eventId}"
        val density = resources.displayMetrics.density
        val measuredHeightPx = OrderOverlayStackCoordinator.measureHeightPx(
            container,
            resources.displayMetrics.widthPixels,
            dp(OrderOverlayStackCoordinator.FALLBACK_CARD_HEIGHT_DP)
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = OrderOverlayStackCoordinator.nextTopPx(density, excludeKey = stackKey)
        }

        runCatching {
            windowManager.addView(container, params)
            overlayGuard.markAdded(container)
            popupViews[state.eventId] = container
            popupCards[state.eventId] = card
            acceptButtons[state.eventId] = accept
            declineButtons[state.eventId] = decline
            openButtons[state.eventId] = open
            OrderOverlayStackCoordinator.register(
                key = stackKey,
                view = container,
                params = params,
                windowManager = windowManager,
                density = density,
                measuredHeightPx = measuredHeightPx
            )
            // Scale-in inside the card's own padded slot so entrance never overlaps the card above.
            card.alpha = 0f
            card.scaleX = 0.94f
            card.scaleY = 0.94f
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .withEndAction { updatePopupAnimation(state.eventId) }
                .start()
            startButtonGate(state.eventId)
        }
    }

    private fun startButtonGate(eventId: String) {
        gateJobs.remove(eventId)?.cancel()
        gateJobs[eventId] = scope.launch {
            while (isActive && states.containsKey(eventId) && popupViews.containsKey(eventId)) {
                val accept = acceptButtons[eventId]
                val gateState = states[eventId] ?: break
                if (gateState.accepting) { delay(250L); continue }
                val status = fakeButtonStatus(gateState)
                accept?.isEnabled = status.ready
                accept?.text = if (status.ready && SystemClock.elapsedRealtime() < gateState.retryLabelUntilElapsed)
                    "ပြန်စမ်းမည်" else status.buttonText()
                declineButtons[eventId]?.isEnabled = status.ready
                openButtons[eventId]?.isEnabled = status.ready
                delay(250L)
            }
        }
    }

    private fun fakeButtonStatus(state: EventState): OrderAcceptGate.Status {
        val remaining = state.acceptWindow.remainingCountdownMs(SystemClock.elapsedRealtime())
        return OrderAcceptGate.Status(remaining == 0L, !state.audioCompleted, remaining)
    }

    /** Recovery only: normal audio completion remains authoritative. */
    private fun scheduleAudioFailureFallback(state: EventState) {
        val key = "audio-fallback:${state.eventId}"
        jobs.remove(key)?.cancel()
        jobs[key] = scope.launch {
            // Untaken orders have no accept moment; allow the longest intro + recording instead.
            val deadline = if (state.noTaker) System.currentTimeMillis() + 45_000L
            else maxOf(
                System.currentTimeMillis() + 15_000L,
                state.acceptAt + 5_000L
            )
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
            val pending = states[state.eventId]
            if (pending != null && !pending.localReady) {
                audioController.cancel(state.eventId)
                onOrderAudioFinished(state.eventId)
            }
            jobs.remove(key)
            stopWhenIdle()
        }
    }

    // CALLMETAXI_FAKE_ORDER_REALISM_V2_ACCEPT_TAP
    // A tap looks exactly like a real accept that lost the race: "လက်ခံနေသည်…", then the popup
    // closes and the normal "taken by" notice follows. With no winner (untaken order) it looks like
    // a failed attempt that offers a retry. Presentation only: no request, RideOrder, Dispatch or finance.
    private fun handleLocalAccept(eventId: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val state = states[eventId] ?: return
        if (shuttingDown || state.completed || state.declined || state.accepting) return
        if (!fakeButtonStatus(state).ready) return
        state.accepting = true
        TestOrderFloatingStore.accepting(serviceEpoch, eventId, true)
        acceptButtons[eventId]?.apply { isEnabled = false; text = "လက်ခံနေသည်…" }
        val key = "tap:$eventId"
        jobs.remove(key)?.cancel()
        jobs[key] = scope.launch {
            delay(kotlin.random.Random.nextLong(700L, 1_500L))
            jobs.remove(key)
            val current = states[eventId] ?: return@launch
            if (current.completed || current.declined) return@launch
            if (current.noTaker) {
                current.accepting = false
                current.retryLabelUntilElapsed = SystemClock.elapsedRealtime() + 2_000L
                TestOrderFloatingStore.accepting(serviceEpoch, eventId, false)
                acceptButtons[eventId]?.apply { isEnabled = true; text = "ပြန်စမ်းမည်" }
            } else {
                current.lostRace = true
                completeEvent(current)
                if (!current.completed) {
                    // Outcome not presentable yet (e.g. link missing): never leave a stuck spinner.
                    current.accepting = false
                    TestOrderFloatingStore.accepting(serviceEpoch, eventId, false)
                }
            }
        }
    }

    private fun handleLocalDecline(eventId: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        val state = states[eventId] ?: return
        if (shuttingDown || DriverAvailability.isOffline(applicationContext)) return
        if (state.declined) return
        state.declined = true
        hiddenPopups.add(eventId)
        TestOrderFloatingStore.dismiss(serviceEpoch, eventId)
        state.localReady = true
        removePopup(eventId)
        cancelIncomingNotification(eventId)
        audioController.cancel(eventId)
        if (state.acceptedReceived) completeEvent(state)
    }

    private fun closePopup(eventId: String) {
        hiddenPopups.add(eventId)
        removePopup(eventId)
    }

    private fun removePopup(eventId: String) {
        gateJobs.remove(eventId)?.cancel()
        acceptButtons.remove(eventId)
        declineButtons.remove(eventId)
        openButtons.remove(eventId)
        popupAnimations.remove(eventId)?.cancel()
        popupCards.remove(eventId)?.animate()?.cancel()
        OrderOverlayStackCoordinator.unregister("test:$eventId", relayoutNow = false)
        popupViews.remove(eventId)?.let { view ->
            overlayGuard.removeViewSafely(windowManager, view)
        }
        OrderOverlayStackCoordinator.relayout()
    }

    private fun showIncomingOrderNotification(state: EventState) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        if (AppSyncCoordinator.isForeground.value) return
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) return

        val body = state.notificationBody.ifBlank {
            "${state.displayId} • တက်မည့်နေရာ မဖော်ပြထားပါ → ဆင်းမည့်နေရာ မဖော်ပြထားပါ • 0 Ks"
        }
        val builder = NotificationCompat.Builder(this, NotificationChannels.ORDER)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Call Me Taxi Order အသစ်")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .protectOnLockScreen(this, NotificationChannels.ORDER, R.mipmap.ic_launcher)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, "လက်ခံမည်", localActionPendingIntent(state.eventId, ACTION_LOCAL_ACCEPT))
            .addAction(0, "ငြင်းမည်", localActionPendingIntent(state.eventId, ACTION_LOCAL_DECLINE))
            .addAction(0, "App ဖွင့်မည်", openAppPendingIntent())
        if (state.expiresAt > System.currentTimeMillis()) {
            builder.setTimeoutAfter(state.expiresAt - System.currentTimeMillis())
        }
        runCatching {
            NotificationManagerCompat.from(this)
                .notify(notificationId(state.eventId, 1), builder.setSilent(true).build())
        }
    }

    private fun showAcceptedSystemNotification(state: EventState, body: String) {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        if (AppSyncCoordinator.isForeground.value) return
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) return

        runCatching {
            NotificationManagerCompat.from(this).notify(
                notificationId(state.eventId, 2),
                NotificationCompat.Builder(this, NotificationChannels.ORDER)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Order ကောက်ယူပြီးပါပြီ")
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_EVENT)
                    .protectOnLockScreen(this, NotificationChannels.ORDER, R.mipmap.ic_launcher)
                    .setAutoCancel(true)
                    .setContentIntent(openAppPendingIntent())
                    .setSilent(true)
                    .build()
            )
        }
    }

    internal fun promoteForegroundService(
        eventId: String = "",
        forceForStartPromise: Boolean = false
    ): Boolean {
        if (serviceIsForeground) return true
        if (shuttingDown && !forceForStartPromise) return false
        return com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = FOREGROUND_ID,
            channelId = NotificationChannels.OVERLAY_SERVICE,
            smallIconRes = R.mipmap.ic_launcher,
            buildNotification = { foregroundNotification(eventId) },
            promotePrimary = { notification ->
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
                ServiceCompat.startForeground(this, FOREGROUND_ID, notification, type)
                serviceIsForeground = true
            },
            onFailureLog = { message, error ->
                if (error != null) android.util.Log.e("TestOrderOverlay", message, error)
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

    private fun demoteForegroundService() {
        if (!serviceIsForeground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        serviceIsForeground = false
    }

    private fun foregroundNotification(eventId: String): Notification {
        val builder = NotificationCompat.Builder(this, NotificationChannels.OVERLAY_SERVICE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Call Me Taxi Order အသစ်")
            .setContentText("Order popup ${states.size.coerceAtLeast(1)} ခု active")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .protectOnLockScreen(
                this,
                NotificationChannels.OVERLAY_SERVICE,
                R.mipmap.ic_launcher
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
        if (eventId.isNotBlank()) {
            builder
                .addAction(0, "လက်ခံမည်", localActionPendingIntent(eventId, ACTION_LOCAL_ACCEPT))
                .addAction(0, "ငြင်းမည်", localActionPendingIntent(eventId, ACTION_LOCAL_DECLINE))
        }
        return builder.setSilent(true).build()
    }

    private fun localActionPendingIntent(eventId: String, action: String): PendingIntent {
        val intent = Intent(this, TestOrderOverlayService::class.java).apply {
            SessionEventGate.stamp(this)
            this.action = action
            putExtra("eventId", eventId)
            putExtra(EXTRA_REQUIRE_FOREGROUND, true)
        }
        val requestCode = "$action:$eventId".hashCode()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun openAppPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            97_101,
            Intent(this, MainActivity::class.java).apply {
            SessionEventGate.stamp(this)
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun openApp() {
        if (!SessionEventGate.isCurrent(serviceEpoch)) return
        runCatching { openAppPendingIntent().send() }
    }

    private fun cancelIncomingNotification(eventId: String) {
        NotificationManagerCompat.from(this).cancel(notificationId(eventId, 1))
    }

    private fun eventFrom(data: Map<String, String>): EventState? {
        if (data["testDisclosure"] != "TEST") return null
        val action = data["action"].orEmpty()
        val eventId = data["eventId"].orEmpty()
        val displayId = data["displayId"].orEmpty()
        val acceptedUserId = data["acceptedUserId"].orEmpty()
        val locationLink = data["locationLink"].orEmpty()
        val latitude = data["latitude"]?.toDoubleOrNull()
        val longitude = data["longitude"]?.toDoubleOrNull()
        if (!eventId.startsWith("test-order-")) return null
        if (!displayId.matches(Regex("""App-M\d{3}"""))) return null
        val noTaker = data["acceptMode"] == "NONE"
        // An untaken order (creator chose "nobody takes it") carries no winner at all.
        val untakenNew = noTaker && action == "TEST_ORDER_NEW_V1" && acceptedUserId.isEmpty()
        if (!untakenNew && !acceptedUserId.matches(Regex("""\d{4}"""))) return null
        if (action == "TEST_ORDER_NEW_V1" && !data["audioUrl"].orEmpty().startsWith("https://")) {
            return null
        }
        if (action == "TEST_ORDER_ACCEPTED_V1") {
            if (!validGoogleMapsLink(locationLink)) return null
            val oneCoordinateOnly = (latitude == null) != (longitude == null)
            if (oneCoordinateOnly) return null
            if (latitude != null && longitude != null && !validCoordinates(latitude, longitude)) {
                return null
            }
        }
        return EventState(
            eventId = eventId,
            displayId = displayId,
            creatorUserId = data["creatorUserId"].orEmpty(),
            creatorName = data["creatorName"].orEmpty(),
            creatorPhone = data["creatorPhone"].orEmpty(),
            acceptedUserId = acceptedUserId,
            acceptedName = data["acceptedName"].orEmpty(),
            acceptedPhone = data["acceptedPhone"].orEmpty(),
            locationLink = locationLink,
            latitude = latitude?.takeIf { value -> value in -90.0..90.0 },
            longitude = longitude?.takeIf { value -> value in -180.0..180.0 },
            audioUrl = data["audioUrl"].orEmpty(),
            notificationBody = data["body"].orEmpty(),
            acceptAt = data["acceptAt"]?.toLongOrNull() ?: 0L,
            expiresAt = data["expiresAt"]?.toLongOrNull() ?: 0L,
            acceptWindow = FakeOrderAcceptWindow(data["postUnlockDelayMs"]?.toLongOrNull()),
            acceptedReceived = action == "TEST_ORDER_ACCEPTED_V1",
            pickupAddress = data["pickupAddress"].orEmpty()
                .replace(Regex("""[\u0000-\u001f\u007f]"""), " ").trim().take(120),
            noTaker = noTaker,
            alertExpiresAt = data["alertExpiresAt"]?.toLongOrNull() ?: 0L
        )
    }

    private fun validCoordinates(latitude: Double, longitude: Double): Boolean =
        latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            (latitude != 0.0 || longitude != 0.0)

    private fun validGoogleMapsLink(value: String): Boolean {
        val uri = runCatching { Uri.parse(value.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host.orEmpty().lowercase().trimEnd('.')
        val path = uri.path.orEmpty()
        return host == "maps.app.goo.gl" ||
            (host == "goo.gl" && path.startsWith("/maps")) ||
            host == "maps.google.com" ||
            ((host == "google.com" || host.endsWith(".google.com")) &&
                path.startsWith("/maps")) ||
            (Regex("""(?:^|\.)google\.[a-z]{2,3}(?:\.[a-z]{2})?$""").matches(host) &&
                path.startsWith("/maps"))
    }

    private fun isAcceptedAccount(acceptedPhone: String): Boolean {
        val normalized = acceptedPhone.trim()
        if (normalized.isBlank()) return false
        val prefs = getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { key -> prefs.getString(key, "").orEmpty().trim() }
            .any { it.isNotBlank() && it == normalized }
    }

    private fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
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

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun completedPrefs() =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isCompleted(eventId: String): Boolean =
        completedPrefs().getLong("done:$eventId", 0L) > 0L

    private fun rememberCompleted(eventId: String) {
        val now = System.currentTimeMillis()
        val editor = completedPrefs().edit().putLong("done:$eventId", now)
        completedPrefs().all.forEach { (key, value) ->
            val timestamp = value as? Long ?: return@forEach
            if (key.startsWith("done:") && now - timestamp > COMPLETED_TTL_MS) {
                editor.remove(key)
            }
        }
        editor.apply()
    }

    // All mutations run on the service main scope.
    private fun onPlaybackChanged(eventId: String, playing: Boolean) {
        if (shuttingDown || !SessionEventGate.isCurrent(serviceEpoch)) return
        if (playing) playingIds.add(eventId) else playingIds.remove(eventId)
        TestOrderFloatingStore.playing(serviceEpoch, eventId, playing)
        updatePopupAnimation(eventId)
    }

    private fun updatePopupAnimation(eventId: String) {
        popupAnimations.remove(eventId)?.cancel()
        val container = popupViews[eventId]
        val view = popupCards[eventId] ?: container ?: return
        if (container != null && !overlayGuard.canUpdate(container)) return
        view.scaleX = 1f
        view.scaleY = 1f
        if (!playingIds.contains(eventId) || shuttingDown) return
        fun pulse(property: String) = ObjectAnimator.ofFloat(view, property, 1f, 1.05f).apply {
            duration = 400L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
        }
        popupAnimations[eventId] = AnimatorSet().apply {
            playTogether(pulse("scaleX"), pulse("scaleY"))
            start()
        }
    }

    private fun scheduleExpiry(state: EventState) {
        val key = "expiry:${state.eventId}"
        jobs.remove(key)?.cancel()
        jobs[key] = scope.launch {
            val now = System.currentTimeMillis()
            val expiry = state.expiresAt.takeIf { it > now } ?: (now + 5 * 60_000L)
            delay((expiry - now).coerceAtLeast(0L))
            expireEvent(state.eventId)
            jobs.remove(key)
            stopWhenIdle()
        }
    }

    private fun expireEvent(eventId: String) {
        states.remove(eventId)
        hiddenPopups.remove(eventId)
        playingIds.remove(eventId)
        TestOrderFloatingStore.remove(serviceEpoch, eventId)
        removePopup(eventId)
        cancelIncomingNotification(eventId)
        // Remove state BEFORE cancel: audio completion may arrive synchronously.
        audioController.cancel(eventId)
    }

    private fun shutdownPresentation(stopStartId: Int? = null) {
        if (shuttingDown) return
        shuttingDown = true
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        states.keys.toList().forEach { id ->
            cancelIncomingNotification(id)
        }
        states.clear()
        popupViews.keys.toList().forEach(::removePopup)
        gateJobs.values.forEach { it.cancel() }
        gateJobs.clear()
        playingIds.clear()
        hiddenPopups.clear()
        TestOrderFloatingStore.clear(serviceEpoch)
        audioController.close()
        demoteForegroundService()
        val targetStartId = stopStartId ?: lifecycleGuard.latestStartId()
        lifecycleGuard.markStopping(this)
        if (targetStartId > 0) stopSelf(targetStartId) else stopSelf()
    }

    private fun stopWhenIdle() {
        scope.launch {
            delay(750L)
            if (
                jobs.values.none { it.isActive } &&
                gateJobs.values.none { it.isActive } &&
                states.isEmpty() &&
                !audioController.hasWork()
            ) {
                if (lifecycleGuard.hasPendingStart()) return@launch
                val targetStartId = lifecycleGuard.latestStartId()
                lifecycleGuard.markStopping(this@TestOrderOverlayService)
                demoteForegroundService()
                if (targetStartId > 0) stopSelf(targetStartId) else stopSelf()
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        shutdownPresentation()
        AppAudioRegistry.stopShortAudio()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        lifecycleGuard.onServiceDestroyed(this)
        shutdownPresentation()
        overlayGuard.clearTracking()
        getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(offlineListener)
        if (activeService === this) activeService = null
        audioScope.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile private var activeService: TestOrderOverlayService? = null
        internal val lifecycleGuard = com.taxi.core.services.ForegroundServiceLifecycleGuard<TestOrderOverlayService>()

        fun stopSafely(context: Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching { action.service.shutdownPresentation(stopStartId = action.startId) }
                        }
                    }
                }
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }

        /** In-app presentation actions never start/revive a stopped service or a stale session. */
        fun acceptPresented(context: Context, eventId: String, epoch: String) {
            dispatchPresented(context, eventId, epoch, true)
        }
        fun declinePresented(context: Context, eventId: String, epoch: String) {
            dispatchPresented(context, eventId, epoch, false)
        }
        private fun dispatchPresented(context: Context, eventId: String, epoch: String, accept: Boolean) {
            if (!SessionEventGate.isCurrent(epoch) || DriverAvailability.isOffline(context)) return
            val service = activeService ?: return
            if (service.serviceEpoch != epoch || service.shuttingDown) return
            service.scope.launch {
                if (SessionEventGate.isCurrent(epoch) && !service.shuttingDown) {
                    if (accept) service.handleLocalAccept(eventId) else service.handleLocalDecline(eventId)
                }
            }
        }
        private const val ACTION_NEW =
            "com.christayza.pickuptaxi.action.TEST_ORDER_NEW_V1"
        private const val ACTION_ACCEPTED =
            "com.christayza.pickuptaxi.action.TEST_ORDER_ACCEPTED_V1"
        private const val ACTION_LOCAL_ACCEPT =
            "com.christayza.pickuptaxi.action.TEST_ORDER_LOCAL_ACCEPT_V1"
        private const val ACTION_LOCAL_DECLINE =
            "com.christayza.pickuptaxi.action.TEST_ORDER_LOCAL_DECLINE_V1"
        private const val EXTRA_REQUIRE_FOREGROUND =
            "TEST_ORDER_REQUIRE_FOREGROUND"
        private const val FOREGROUND_ID = 97_001
        private const val PREFS = "callmetaxi_test_order_overlay_v1"
        private const val COMPLETED_TTL_MS = 7L * 24L * 60L * 60L * 1_000L

        /**
         * Consume every internal TEST_ORDER_* payload before it can reach the real
         * order pipeline. Malformed internal payloads are consumed and dropped.
         */
        fun handlePush(context: Context, data: Map<String, String>): Boolean {
            val action = data["action"].orEmpty()
            if (!action.startsWith("TEST_ORDER_")) return false
            if (!SessionEventGate.acceptsPush(data, 0L)) return true
            if (DriverAvailability.isOffline(context)) return true
            if (data["testDisclosure"] != "TEST") return true

            val serviceAction = when (action) {
                "TEST_ORDER_NEW_V1" -> ACTION_NEW
                "TEST_ORDER_ACCEPTED_V1" -> ACTION_ACCEPTED
                else -> return true
            }
            val requiresForeground = !AppSyncCoordinator.isForeground.value
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, TestOrderOverlayService::class.java).apply {
                SessionEventGate.stamp(this)
                this.action = serviceAction
                putExtra(EXTRA_REQUIRE_FOREGROUND, requiresForeground)
                data.forEach { (key, value) -> putExtra(key, value) }
            }
            SessionEventGate.stamp(intent)
            if (requiresForeground) {
                if (lifecycleGuard.beginStart(eligible = true, allowWhenAlreadyRunning = true) ==
                    com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
                ) {
                    runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                        .onFailure { lifecycleGuard.onStartLaunchFailed() }
                }
            } else {
                runCatching { appCtx.startService(intent) }
                    .recoverCatching {
                        intent.putExtra(EXTRA_REQUIRE_FOREGROUND, true)
                        if (lifecycleGuard.beginStart(eligible = true, allowWhenAlreadyRunning = true) ==
                            com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
                        ) {
                            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                                .onFailure { lifecycleGuard.onStartLaunchFailed() }
                        }
                    }
            }
            return true
        }

        private fun notificationId(eventId: String, salt: Int): Int =
            97_100 + ((eventId.hashCode() * 31 + salt) and 0x0FFF)
    }
}
