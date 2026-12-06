package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import com.christayza.pickuptaxi.utils.SessionEventGate

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.util.Log
import com.taxi.core.core.logging.AppLog
import com.taxi.core.core.notifications.PushDeliveryPolicy
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.MainActivity
import com.christayza.pickuptaxi.R
import com.taxi.core.core.security.protectOnLockScreen
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppNotificationCenter
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.taxi.core.utils.NotificationChannels
import com.taxi.core.utils.DriverAvailability
import com.christayza.pickuptaxi.utils.RegistrationAlertCoordinator
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FcmService : FirebaseMessagingService() {

    private fun canonicalCallMeTitle(raw: String): String {
        var title = raw.trim()
        listOf(
            "Mingalar Par Taxi Group" to "Call Me Taxi",
            "Mingalarpar Taxi Group" to "Call Me Taxi",
            "Mingalar Par Taxi" to "Call Me Taxi",
            "Mingalarpar Taxi" to "Call Me Taxi",
            "Mingalar Par" to "Call Me Taxi",
            "Mingalarpar" to "Call Me Taxi",
            "CallMeTaxi" to "Call Me Taxi",
            "CallMe Taxi" to "Call Me Taxi"
        ).forEach { (old, new) -> title = title.replace(old, new, ignoreCase = true) }
        return title
    }

    companion object {
        private const val LOW_BALANCE_CHANNEL_ID = "support_low_balance_balance2000_v1"
        private const val LOW_BALANCE_CHANNEL_NAME = "Low balance alerts"
        private const val DEDICATED_AUDIO_CHANNEL_ID = "callme_dedicated_audio_silent_v1"
        private const val DEDICATED_AUDIO_CHANNEL_NAME = "Call Me Taxi dedicated audio"
        internal const val PIPELINE_LOG_TAG = "FcmOrderPipeline"

        internal fun executeIncomingPush(
            data: Map<String, String>,
            sentTime: Long,
            initGate: () -> Unit,
            restoreTimeoutMs: Long = com.taxi.core.notifications.FcmPushPipeline.RESTORE_TIMEOUT_MS,
            budgetMs: Long = com.taxi.core.notifications.FcmPushPipeline.FCM_BUDGET_MS,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
            restoreSession: suspend () -> Boolean = {
                com.christayza.pickuptaxi.core.backend.BackendSessionRestorer.restoreForBackground()
            },
            onDeliver: (String) -> Unit
        ): com.taxi.core.notifications.FcmPushPipeline.Result {
            var deliveryEpoch: String? = null
            return com.taxi.core.notifications.FcmPushPipeline.execute(
                restoreTimeoutMs = restoreTimeoutMs,
                budgetMs = budgetMs,
                clockMs = clockMs,
                initSessionGate = initGate,
                isSessionActive = { SessionEventGate.isActive() },
                restoreForBackground = restoreSession,
                acceptsPush = { SessionEventGate.acceptsPush(data, sentTime) },
                currentEpoch = { SessionEventGate.snapshot()?.epoch.also { deliveryEpoch = it } },
                runIfCurrent = SessionEventGate::runIfCurrent,
                dispatch = { deliveryEpoch?.let(onDeliver) },
                onTimings = { timing ->
                    runCatching {
                        if (Log.isLoggable(PIPELINE_LOG_TAG, Log.DEBUG)) {
                            val action = data["action"].orEmpty().ifBlank { "NONE" }
                            Log.w(
                                PIPELINE_LOG_TAG,
                                "app=callme action=$action initMs=${timing.initMs} restoreMs=${timing.restoreMs} " +
                                    "restore=${timing.restoreOutcome} acceptsMs=${timing.acceptsMs} accepted=${timing.accepted} " +
                                    "dispatchMs=${timing.dispatchMs} dispatched=${timing.dispatched} " +
                                    "totalMs=${timing.totalMs} withinBudget=${timing.withinBudget}"
                            )
                        }
                    }
                }
            )
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
            .edit()
            .putString("LAST_FCM_TOKEN", token)
            .apply()
        com.taxi.core.core.concurrency.AppCoroutineScopes.io.launch(Dispatchers.IO) {
            SessionEventGate.init(applicationContext)
            if (!SessionEventGate.isActive()) {
                kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                    com.christayza.pickuptaxi.core.backend.BackendSessionRestorer.restoreForBackground()
                }
            }
            com.christayza.pickuptaxi.utils.FcmTokenSync.syncKnownToken(applicationContext, token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        com.taxi.core.core.concurrency.CrashGuard.run("FcmService") {
            // Firebase may start a fresh process without any Activity/ViewModel. Cached role/phone
            // alone must not open a private feed; init -> restoreForBackground (<=5s) -> strict
            // acceptsPush -> deliver (notification/sound + overlay FGS) stays inside FCM's ~10s budget.
            executeIncomingPush(
                data = message.data,
                sentTime = message.sentTime,
                initGate = { SessionEventGate.init(applicationContext) },
                onDeliver = { deliverMessage(message) }
            )
        }
    }

    private fun deliverMessage(message: RemoteMessage) {
        
        // Consume every TEST_ORDER_* payload before the real order/chat pipeline.
        if (com.christayza.pickuptaxi.services.TestOrderOverlayService
                .handlePush(applicationContext, message.data)) {
            return
        }
val data = message.data
        if (data.isEmpty() && message.notification == null) return
        val action = data["action"].orEmpty()
        if (action == "DRIVER_LOCATION_SNAPSHOT_V1") {
            com.christayza.pickuptaxi.feature.ridelocation.DriverSnapshotService.start(
                applicationContext, data["orderId"].orEmpty(), data["requestedAt"]?.toLongOrNull() ?: 0L)
            return
        }
        if (action == "ANNOUNCEMENT") {
            com.christayza.pickuptaxi.feature.announcement.runtime.AnnouncementRuntime.handlePush(applicationContext, data)
            return
        }
        if (action == "APP_UPDATE_AVAILABLE") {
            com.christayza.pickuptaxi.utils.appupdate.AppUpdateRuntime
                .get(applicationContext)
                .checkForUpdates(isManual = true)
        }

        if (action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20") {
            com.christayza.pickuptaxi.utils.ScheduledReminderAudio.playOnce(
                applicationContext,
                action,
                data["orderId"].orEmpty()
            )
        }

        val orderId = data["orderId"].orEmpty()

        // Silent availability close (e.g. pending order cancelled/frozen for bystander offered drivers).
        if (action == "ORDER_UNAVAILABLE") {
            if (orderId.isNotBlank()) IncomingOrderOverlayService.dismiss(applicationContext, orderId, stopAudio = true)
            AppSyncCoordinator.markPendingSync(orderId.ifBlank { null })
            if (AppSyncCoordinator.isForeground.value && orderId.isNotBlank()) {
                AppSyncCoordinator.requestOrderRefresh(orderId, "FCM_AVAILABILITY")
            }
            return
        }

        if (orderId.isNotBlank() && action == "ORDER_CANCELLED") {
            com.christayza.pickuptaxi.utils.ScheduledReminderAudio.cancelOrder(
                applicationContext,
                orderId
            )
        }

        val alertRevisionPush = data["orderAlertRevision"]?.toIntOrNull() ?: 0
        if ((action == "SYNC_ORDER" || (action == "NEW_ORDER" && alertRevisionPush >= 2)) &&
            data["dispatchRevision"] == "1" && orderId.isNotBlank()) {
            SmartDispatchOfferStore.record(
                applicationContext,
                orderId,
                data["dispatchType"].orEmpty().ifBlank { "GLOBAL" },
                data["offerAcceptNotBefore"]?.toLongOrNull() ?: com.christayza.pickuptaxi.utils.ServerClock.now(),
                isVip = data["offerVip"] == "1",
                wave = data["dispatchWave"].orEmpty().ifBlank { if (alertRevisionPush >= 2) "GLOBAL" else "" },
                offerExpiresAt = data["offerExpiresAt"]?.toLongOrNull() ?: 0L
            )
        }
        // Sequential TTL is derived from the server offer clock, never receipt time.
        if (action == "SYNC_ORDER" && data["dispatchRevision"] == "1" &&
            SmartDispatchOfferStore.isSequentialWave(data["dispatchWave"].orEmpty()) &&
            (!SmartDispatchOfferStore.isOffered(applicationContext, orderId) ||
                SmartDispatchOfferStore.wave(applicationContext, orderId) != data["dispatchWave"].orEmpty().uppercase())) {
            if (!SmartDispatchOfferStore.isOffered(applicationContext, orderId))
                IncomingOrderOverlayService.dismiss(applicationContext, orderId)
            return
        }
        AppLog.d("FcmService", "Push received: action=$action")
        val isNewOrderPush = PushDeliveryPolicy.isNewOrder(action)

        val callMeCustomerMode = getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
            .getBoolean("CALLME_CUSTOMER_MODE", false)
        if (isNewOrderPush && callMeCustomerMode) {
            runCatching { com.christayza.pickuptaxi.services.IncomingOrderOverlayService.dismissAll(this) }
            return
        }

        if (callMeCustomerMode) {
            val customerLifecycleAction = action.trim().uppercase() in setOf(
                "ORDER_ACCEPTED", "ORDER_FROZEN", "ORDER_CANCELLED", "ORDER_CANCELED",
                "DRIVER_ARRIVED", "ORDER_STARTED", "TRIP_STARTED", "TRIP_COMPLETED"
            )
            if (customerLifecycleAction) {
                val customerPhone = getSharedPreferences(
                    "CallMeTaxiPrefs",
                    android.content.Context.MODE_PRIVATE
                ).getString("LOGGED_IN_PHONE", "").orEmpty()
                val ownerPhone = message.data["ownerPhone"].orEmpty()
                val creatorPhone = message.data["creatorPhone"].orEmpty()
                val ownOrder = listOf(ownerPhone, creatorPhone)
                    .any { it.isNotBlank() && it == customerPhone }
                if (!ownOrder) return
            }
        }
        val orderAlertExpiresAt = data["orderAlertExpiresAt"]?.toLongOrNull() ?: 0L
        if (isNewOrderPush && orderAlertExpiresAt > 0L && orderAlertExpiresAt <= com.christayza.pickuptaxi.utils.ServerClock.now()) {
            if (orderId.isNotBlank()) IncomingOrderOverlayService.dismiss(applicationContext, orderId)
            return
        }
        val chatCategory = data["chatCategory"].orEmpty()
        // Completed reads never replay as unread notifications.
        if (action in setOf("CHAT_MESSAGE", "WALLET_EVENT") &&
            com.christayza.pickuptaxi.feature.chat.ChatPushReadGate.suppress(data)) {
            AppSyncCoordinator.markPendingSync(null)
            return
        }

        // Accepted/cancelled/frozen pushes are authoritative availability signals.
        // Close a background overlay immediately instead of waiting for its DB safety
        // poll. The poll remains as a recovery path for a genuinely missed push.
        if (orderId.isNotBlank() && action in setOf("ORDER_ACCEPTED", "ORDER_CANCELLED", "ORDER_FROZEN")) {
            // Availability/UI truth closes immediately. Only an accepted/taken order
            // keeps an already-started recorded announcement playing to completion.
            IncomingOrderOverlayService.dismiss(
                applicationContext,
                orderId,
                stopAudio = action != "ORDER_ACCEPTED"
            )
        }
        val ownerPhone = SessionEventGate.snapshot()?.phone.orEmpty()
        val driverOffline = if (ownerPhone.isNotBlank()) {
            DriverAvailability.isOfflineFor(this, ownerPhone)
        } else {
            DriverAvailability.isOffline(this)
        }
        if (!PushDeliveryPolicy.shouldDeliver(driverOffline, action, chatCategory)) {
            if (isNewOrderPush) IncomingOrderOverlayService.dismiss(applicationContext, orderId)
            AppLog.d("FcmService", "Push suppressed by Offline mode: action=$action")
            return
        }

        // A retry of the same durable offer updates visibility above, but must
        // not enqueue the same background intro/notification again.
        if (action == "SYNC_ORDER" && data["dispatchRevision"] == "1" && orderId.isNotBlank() &&
            !callMeConsumeSmartOfferPush(applicationContext, data)) return

        val notificationTitle = canonicalCallMeTitle(data["title"] ?: message.notification?.title ?: "Call Me Taxi အသိပေးချက်")
        val notificationBody = data["body"] ?: message.notification?.body ?: "အသိပေးချက်အသစ် ရောက်ရှိပါသည်။"
        // Low-balance background audio is owned by its dedicated Android notification
        // channel so it remains audible with the app backgrounded/screen-off. Other
        // custom chat lifecycle sounds keep the existing app-owned playback path.
        val isLowBalanceSupportAlert = isLowBalanceSupportAlert(data, notificationBody)
        val hasUserSelectedBackgroundSound =
            !AppSyncCoordinator.isForeground.value &&
                com.christayza.pickuptaxi.utils.NotificationSoundManager.hasSelectedForPush(
                    context = applicationContext,
                    action = action,
                    chatMessageType = data["chatMessageType"].orEmpty(),
                    chatCategory = data["chatCategory"].orEmpty(),
                    body = notificationBody,
                    isLowBalance = isLowBalanceSupportAlert,
                    isNewOrder = PushDeliveryPolicy.isNewOrder(action)
                )
        val customerRideLifecycleSound = callMeCustomerMode && data["chatMessageType"].orEmpty().trim().lowercase() in setOf("trip_departed", "trip_completed")
        if (callMeCustomerMode && data["chatMessageType"].orEmpty().trim().lowercase() in setOf("trip_departed", "trip_completed") && data["chatCategory"] == "private_messages") {
            // Read the exact authorized order state, so old Driver 50m events
            // cannot cause a Customer 100m departure sound. Shared persisted
            // playback owns both background push and foreground state updates.
            val targetOrderId = data["orderId"].orEmpty().ifBlank { data["chatChannelId"].orEmpty() }
            val owner = SessionEventGate.snapshot()
            if (targetOrderId.isNotBlank() && owner != null) CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
                try {
                    val state = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        "CUSTOMER_DRIVER_TRACKING", org.json.JSONObject().put("orderId", targetOrderId).put("includeRoute", false).put("includeDriverInfo", false),
                        expectedSessionEpoch = owner.epoch)
                    val stage = state.optString("rideStage")
                    val event = stage.takeIf { it == "departed" || it == "completed" }
                    if (state.optString("orderId") == targetOrderId && event != null) withContext(Dispatchers.Main) {
                        SessionEventGate.runIfCurrent(owner.epoch) {
                            val accountId = getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE).getString("LOGGED_IN_USER_ID", "").orEmpty()
                            if (com.christayza.pickuptaxi.navigation.CustomerLifecycleEventPolicy.canPlayTrackedEvent(
                                    applicationContext, accountId, targetOrderId, event, owner.epoch)) {
                                com.christayza.pickuptaxi.navigation.CustomerLifecycleEventPolicy.playOnce(applicationContext, accountId, targetOrderId, event, owner.epoch)
                            }
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { Log.w("FcmService", "Customer ride sound deferred until authorized order refresh") }
            }
        }
        val lifecycleSoundAllowed = !customerRideLifecycleSound && lifecycleCustomAudioAllowed(data)
        if (!AppSyncCoordinator.isForeground.value &&
            (action == "CHAT_MESSAGE" || action == "WALLET_EVENT") &&
            !isLowBalanceSupportAlert &&
            !hasUserSelectedBackgroundSound &&
            lifecycleSoundAllowed
        ) {
            com.christayza.pickuptaxi.utils.SystemNotificationAudio.playForChat(
                context = applicationContext,
                type = data["chatMessageType"].orEmpty(),
                text = notificationBody
            )
        }
        AppNotificationCenter.recordPush(
            context = applicationContext,
            data = data,
            title = notificationTitle,
            body = notificationBody
        )
        AppSyncCoordinator.markPendingSync(orderId.ifBlank { null })

        // Approval must remain visible/audible even while the applicant is
        // waiting inside the app's pending screen.
        if (action == "REGISTRATION_APPROVED") {
            showBackgroundNotification(message)
            AppSyncCoordinator.requestFullRefresh("FCM_REGISTRATION_APPROVED", reconnectRealtime = false)
            return
        }

        // Scheduled reminders must remain visible even while the app is foreground.
        // ScheduledReminderAudio.playOnce() was already called above; its local dedupe
        // prevents the notification helper from replaying kyotin twice.
        if (AppSyncCoordinator.isForeground.value &&
            (action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20")
        ) {
            showBackgroundNotification(message)
            if (orderId.isNotBlank()) AppSyncCoordinator.requestOrderRefresh(orderId, "FCM_${action}")
            return
        }

        val foregroundChatMessageType = data["chatMessageType"].orEmpty().trim().lowercase()
        if (AppSyncCoordinator.isForeground.value &&
            action == "CHAT_MESSAGE" &&
            foregroundChatMessageType in setOf("chat_bell", "admin_connect_request")
        ) {
            showBackgroundNotification(message)
            val reason = if (foregroundChatMessageType == "admin_connect_request") {
                "FCM_ADMIN_CONNECT_REQUEST_FOREGROUND"
            } else {
                "FCM_CHAT_BELL_FOREGROUND"
            }
            AppSyncCoordinator.requestFullRefresh(reason, reconnectRealtime = false)
            return
        }

        // Support Chat must still create a real Android notification while the app
        // itself is foreground (including while the Support screen is open).
        // showBackgroundNotification() keeps exact sound routing:
        //   low balance -> dedicated balance2000 channel
        //   all other Support messages -> normal notification channel.
        if (AppSyncCoordinator.isForeground.value &&
            action == "CHAT_MESSAGE" &&
            chatCategory == "support_chats"
        ) {
            showBackgroundNotification(message)
            AppSyncCoordinator.requestFullRefresh(
                "FCM_CHAT_MESSAGE_SUPPORT_FOREGROUND",
                reconnectRealtime = false
            )
            return
        }

        // A screen-locked activity may keep a stale foreground flag on some devices.
        if (AppSyncCoordinator.isForeground.value && (!isNewOrderPush || orderUiVisibleForAudio())) {
            when {
                action == "CUSTOMER_ACCOUNT_CREATED" -> com.taxi.core.utils.CustomerRegistrationAlertCoordinator.handlePush(data)
                action == "REGISTRATION_PENDING" -> RegistrationAlertCoordinator.handlePush(data)
                action.startsWith("ORDER_") || action == "SYNC_ORDER" || orderId.isNotBlank() -> {
                    AppSyncCoordinator.requestOrderRefresh(
                        orderId.ifBlank { null },
                        "FCM_${action.ifBlank { "ORDER" }}"
                    )
                }
                else -> AppSyncCoordinator.requestFullRefresh(
                    "FCM_${action.ifBlank { "EVENT" }}",
                    reconnectRealtime = false
                )
            }
            return
        }

        val notifyStartNs = System.nanoTime()
        val notificationId = showBackgroundNotification(message)
        val notifyMs = ((System.nanoTime() - notifyStartNs) / 1_000_000L).coerceAtLeast(0L)
        if (isNewOrderPush && orderId.isNotBlank()) {
            val overlayStartNs = System.nanoTime()
            IncomingOrderOverlayService.start(
                applicationContext,
                orderId,
                notificationId ?: 0,
                data
            )
            val overlayMs = ((System.nanoTime() - overlayStartNs) / 1_000_000L).coerceAtLeast(0L)
            runCatching {
                if (Log.isLoggable(PIPELINE_LOG_TAG, Log.DEBUG)) {
                    Log.w(
                        PIPELINE_LOG_TAG,
                        "app=callme orderDispatch orderId=$orderId notifyPosted=${notificationId != null} " +
                            "notifyMs=$notifyMs overlayStartMs=$overlayMs"
                    )
                }
            }
        }
    }

    private fun orderUiVisibleForAudio(): Boolean {
        val power = getSystemService(android.os.PowerManager::class.java)
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        return com.christayza.pickuptaxi.utils.OrderBackgroundPresentation.visibleForAudio(
            AppSyncCoordinator.isForeground.value, power?.isInteractive == true,
            keyguard?.isKeyguardLocked != false)
    }

    override fun onDeletedMessages() {
        super.onDeletedMessages()
        AppSyncCoordinator.markPendingSync(null)
    }

    private fun showBackgroundNotification(message: RemoteMessage): Int? {
        if (!SessionEventGate.acceptsPush(message.data, message.sentTime)) return null
        val epoch = SessionEventGate.snapshot()?.epoch ?: return null
        NotificationChannels.ensure(this)
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return null

        val data = message.data
        val action = data["action"].orEmpty()
        if (action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20") {
            com.christayza.pickuptaxi.utils.ScheduledReminderAudio.playOnce(
                applicationContext,
                action,
                data["orderId"].orEmpty()
            )
        }

        val eventId = data["eventId"].orEmpty()
        val orderId = data["orderId"].orEmpty()
        val requestId = data["requestId"].orEmpty()
        val chatCategory = data["chatCategory"].orEmpty()
        val chatChannelId = data["chatChannelId"].orEmpty()
        val title = canonicalCallMeTitle(data["title"] ?: message.notification?.title ?: "Call Me Taxi အသိပေးချက်")
        val body = data["body"] ?: message.notification?.body ?: "အသိပေးချက်အသစ် ရောက်ရှိပါသည်။"
        val lowBalanceSupportAlert = isLowBalanceSupportAlert(data, body)
        val dedicatedLifecycleNotification =
            com.christayza.pickuptaxi.utils.SystemNotificationAudio.isDedicatedLifecycleType(
                data["chatMessageType"].orEmpty()
            )
        val scheduledDedicatedNotification =
            action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20"
        val channel = when {
            lowBalanceSupportAlert -> ensureLowBalanceNotificationChannel()
            dedicatedLifecycleNotification || scheduledDedicatedNotification ->
                ensureDedicatedAudioNotificationChannel()
            else -> NotificationChannels.channelFor(action, data["channelId"])
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            SessionEventGate.stamp(this)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("FCM_ACTION", action)
            putExtra("OPEN_ORDER_ID", orderId)
            putExtra("OPEN_REGISTRATION_ID", requestId)
            putExtra("OPEN_CHAT_CATEGORY", chatCategory)
            putExtra("OPEN_CHAT_CHANNEL_ID", chatChannelId)
        }
        val notificationId = eventId.ifBlank {
            orderId.ifBlank { requestId.ifBlank { "$action:$body" } }
        }.hashCode().takeIf { it != 0 } ?: 1907
        val openPending = PendingIntent.getActivity(
            this,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val category = when (action) {
            "CHAT_MESSAGE" -> NotificationCompat.CATEGORY_MESSAGE
            "APP_UPDATE_AVAILABLE" -> NotificationCompat.CATEGORY_STATUS
            else -> NotificationCompat.CATEGORY_EVENT
        }
        val userSoundCategory =
            com.christayza.pickuptaxi.utils.NotificationSoundManager.categoryForPush(
                action = action,
                chatMessageType = data["chatMessageType"].orEmpty(),
                chatCategory = data["chatCategory"].orEmpty(),
                body = body,
                isLowBalance = lowBalanceSupportAlert,
                isNewOrder = PushDeliveryPolicy.isNewOrder(action)
            )
        val userSoundSelected =
            com.christayza.pickuptaxi.utils.NotificationSoundManager.hasSelected(this, userSoundCategory)
        val effectiveChannel =
            com.christayza.pickuptaxi.utils.NotificationSoundManager.ensureSelectedBackgroundChannel(
                context = this,
                category = userSoundCategory,
                fallbackChannelId = channel
            )
        val builder = NotificationCompat.Builder(this, effectiveChannel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(category)
            .protectOnLockScreen(this, effectiveChannel, R.mipmap.ic_launcher)
            .setAutoCancel(true)
            .setContentIntent(openPending)

        val lifecycleSoundSuppressed =
            (action == "CHAT_MESSAGE" || action == "WALLET_EVENT") &&
                !lifecycleCustomAudioAllowed(data)
        val hasManualCustomSound =
            dedicatedLifecycleNotification || scheduledDedicatedNotification ||
                (!userSoundSelected && lifecycleSoundSuppressed) ||
                (!userSoundSelected &&
                    (action == "CHAT_MESSAGE" || action == "WALLET_EVENT") &&
                    !lowBalanceSupportAlert &&
                    com.christayza.pickuptaxi.utils.SystemNotificationAudio.hasCustomChatSound(
                        type = data["chatMessageType"].orEmpty(),
                        text = body
                    ))
        val announcementHoldingAudio =
            com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.isAnnouncementActive()
        if (hasManualCustomSound || announcementHoldingAudio) builder.setSilent(true)
        if (announcementHoldingAudio && !hasManualCustomSound) {
            com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
                when {
                    lowBalanceSupportAlert -> com.christayza.pickuptaxi.utils.AppAudioRegistry.playRawOnly(applicationContext, R.raw.balance2000)
                    PushDeliveryPolicy.isNewOrder(action) -> com.christayza.pickuptaxi.utils.NotificationSoundManager.playOrder(applicationContext)
                    action == "CHAT_MESSAGE" && data["chatCategory"].orEmpty() == "admin_group_chat" -> com.christayza.pickuptaxi.utils.NotificationSoundManager.playAdminMessage(applicationContext)
                    action == "CHAT_MESSAGE" -> com.christayza.pickuptaxi.utils.NotificationSoundManager.playMessage(applicationContext)
                    action == "WALLET_EVENT" -> com.christayza.pickuptaxi.utils.NotificationSoundManager.playFinance(applicationContext, body)
                    else -> com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(applicationContext)
                }
            }
        }
        if (lowBalanceSupportAlert && Build.VERSION.SDK_INT < Build.VERSION_CODES.O && !announcementHoldingAudio) {
            builder.setSound(lowBalanceSoundUri())
        }

        val isNewOrderPush = PushDeliveryPolicy.isNewOrder(action)
        if (isNewOrderPush) {
            val expiresAt = data["orderAlertExpiresAt"]?.toLongOrNull() ?: 0L
            if (expiresAt > 0L) builder.setTimeoutAfter((expiresAt - com.christayza.pickuptaxi.utils.ServerClock.now()).coerceAtLeast(1L))
        }
        if (isNewOrderPush && orderId.isNotBlank()) {
            val acceptPending = PendingIntent.getBroadcast(
                this,
                ("accept:$orderId").hashCode(),
                Intent(this, OrderActionReceiver::class.java).apply {
            SessionEventGate.stamp(this)
                    this.action = OrderActionReceiver.ACTION_ACCEPT
                    putExtra(OrderActionReceiver.EXTRA_ORDER_ID, orderId)
                    putExtra(OrderActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val declinePending = PendingIntent.getBroadcast(
                this,
                ("decline:$orderId").hashCode(),
                Intent(this, OrderActionReceiver::class.java).apply {
            SessionEventGate.stamp(this)
                    this.action = OrderActionReceiver.ACTION_DECLINE
                    putExtra(OrderActionReceiver.EXTRA_ORDER_ID, orderId)
                    putExtra(OrderActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setOngoing(true)
                .addAction(0, "လက်ခံမည်", acceptPending)
                .addAction(0, "ငြင်းမည်", declinePending)
                .addAction(0, "App ဖွင့်မည်", openPending)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val selectedUri =
                com.christayza.pickuptaxi.utils.NotificationSoundManager.selectedSoundUriForPush(
                    this,
                    userSoundCategory
                )
            when {
                lowBalanceSupportAlert && !announcementHoldingAudio -> builder.setSound(lowBalanceSoundUri())
                selectedUri != null -> {
                    builder.setSound(selectedUri)
                    builder.setDefaults(Notification.DEFAULT_VIBRATE or Notification.DEFAULT_LIGHTS)
                }
                hasManualCustomSound -> builder.setSilent(true)
                else -> builder.setDefaults(Notification.DEFAULT_ALL)
            }
        }
        if (OrderAutoAudioPolicy.isSilent(this)) builder.setSilent(true)
        if (!SessionEventGate.runIfCurrent(epoch) {
            NotificationManagerCompat.from(this).notify(notificationId, builder.build())
        }) return null
        return notificationId
    }

    private fun lifecycleCustomAudioAllowed(data: Map<String, String>): Boolean {
        val type = data["chatMessageType"].orEmpty().trim().lowercase()
        if (type != "customer_contacting" && type != "trip_completed") return true

        val prefs = getSharedPreferences(
            "CallMeTaxiPrefs",
            android.content.Context.MODE_PRIVATE
        )
        val currentPhone =
            prefs.getString("LOGGED_IN_PHONE", "").orEmpty().ifBlank {
                prefs.getString("USER_PHONE", "").orEmpty()
            }.ifBlank {
                prefs.getString("phone", "").orEmpty()
            }

        return com.christayza.pickuptaxi.utils.SystemNotificationAudio.shouldPlayLifecycleAudio(
            type = type,
            currentPhone = currentPhone,
            creatorPhone = data["privateCreatorPhone"].orEmpty(),
            driverPhone = data["privateDriverPhone"].orEmpty()
        )
    }

    private fun isLowBalanceSupportAlert(data: Map<String, String>, body: String): Boolean {
        if (data["chatMessageType"].orEmpty().trim().equals("low_balance_2000", ignoreCase = true)) {
            return true
        }
        if (!data["chatCategory"].orEmpty().trim().equals("support_chats", ignoreCase = true)) {
            return false
        }
        val text = body.lowercase()
        val mentionsBalance = text.contains("ငွေလက်ကျန်") || text.contains("wallet balance")
        val mentionsThreshold = text.contains("၂၀၀၀") || text.contains("2000")
        val mentionsLow = text.contains("အောက်") || text.contains("နှင့်အောက်") ||
            text.contains("နည်းနေ") || text.contains("low")
        return mentionsBalance && mentionsThreshold && mentionsLow
    }

    private fun lowBalanceSoundUri(): Uri =
        Uri.parse("android.resource://$packageName/${R.raw.balance2000}")

    private fun ensureLowBalanceNotificationChannel(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return LOW_BALANCE_CHANNEL_ID
        val manager = getSystemService(NotificationManager::class.java)
        val sound = lowBalanceSoundUri()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channel = NotificationChannel(
            LOW_BALANCE_CHANNEL_ID,
            LOW_BALANCE_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Individual low-balance Support Chat warnings"
            enableVibration(true)
            setSound(sound, audioAttributes)
        }
        manager.createNotificationChannel(channel)
        return LOW_BALANCE_CHANNEL_ID
    }

    private fun ensureDedicatedAudioNotificationChannel(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return DEDICATED_AUDIO_CHANNEL_ID
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(DEDICATED_AUDIO_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                DEDICATED_AUDIO_CHANNEL_ID,
                DEDICATED_AUDIO_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Silent notification transport; Call Me Taxi plays the dedicated bundled audio itself"
                setSound(null, null)
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
        return DEDICATED_AUDIO_CHANNEL_ID
    }

}

private val callMeSmartOfferPushLock = Any()
private fun callMeConsumeSmartOfferPush(context: android.content.Context, data: Map<String, String>): Boolean {
    val epoch = com.christayza.pickuptaxi.utils.SessionEventGate.snapshot()?.epoch ?: return false
    val marker = listOf(epoch, data["orderId"].orEmpty(), data["dispatchWave"].orEmpty(),
        data["offerAcceptNotBefore"].orEmpty(), data["offerExpiresAt"].orEmpty(), data["orderAlertRevision"].orEmpty()).joinToString("|")
    val key = java.security.MessageDigest.getInstance("SHA-256").digest(marker.toByteArray())
        .joinToString("") { "%02x".format(it) }
    synchronized(callMeSmartOfferPushLock) {
        val prefs = context.getSharedPreferences("callme_smart_offer_push_v2", android.content.Context.MODE_PRIVATE)
        val now = com.christayza.pickuptaxi.utils.ServerClock.now()
        val seen = prefs.getLong(key, 0L)
        if (seen > 0L && now - seen in 0L..600_000L) return false
        val editor = prefs.edit()
        if (prefs.all.size > 512) prefs.all.forEach { (stored, value) ->
            if (value !is Long || now - value > 600_000L) editor.remove(stored)
        }
        editor.putLong(key, now).apply()
        return true
    }
}
