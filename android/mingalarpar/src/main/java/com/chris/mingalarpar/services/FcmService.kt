package com.chris.mingalarpar.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.taxi.core.core.logging.AppLog
import com.taxi.core.core.notifications.PushDeliveryPolicy
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.MainActivity
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppNotificationCenter
import com.chris.mingalarpar.utils.AppwriteClient
import com.taxi.core.utils.NotificationChannels
import com.taxi.core.utils.DriverAvailability
import com.chris.mingalarpar.utils.RegistrationAlertCoordinator
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.chris.mingalarpar.utils.SessionEventGate

class FcmService : FirebaseMessagingService() {
    companion object {
        private const val LOW_BALANCE_CHANNEL_ID = "support_wallet_low_v31_silent"
        private const val LOW_BALANCE_CHANNEL_NAME = "Low balance alerts"
        internal const val PIPELINE_LOG_TAG = "FcmOrderPipeline"

        internal fun executeIncomingPush(
            data: Map<String, String>,
            sentTime: Long,
            initGate: () -> Unit,
            restoreTimeoutMs: Long = com.taxi.core.notifications.FcmPushPipeline.RESTORE_TIMEOUT_MS,
            budgetMs: Long = com.taxi.core.notifications.FcmPushPipeline.FCM_BUDGET_MS,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
            restoreSession: suspend () -> Boolean = {
                com.chris.mingalarpar.core.backend.BackendSessionRestorer.restoreForBackground()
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
                                "app=mingalarpar action=$action initMs=${timing.initMs} restoreMs=${timing.restoreMs} " +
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
        getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
            .edit()
            .putString("LAST_FCM_TOKEN", token)
            .apply()
        com.taxi.core.core.concurrency.AppCoroutineScopes.io.launch(Dispatchers.IO) {
            SessionEventGate.init(applicationContext)
            if (!SessionEventGate.isActive()) {
                kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                    com.chris.mingalarpar.core.backend.BackendSessionRestorer.restoreForBackground()
                }
            }
            com.chris.mingalarpar.utils.FcmTokenSync.syncKnownToken(applicationContext, token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        com.taxi.core.core.concurrency.CrashGuard.run("FcmService") {
            // Firebase may start a fresh process without any Activity/ViewModel. Cached role/phone
            // alone must not open a private feed; restore the encrypted proof against the server.
            // Budget: FCM gives onMessageReceived ~10 s. Session restore (5 s) + private-chat check (3 s) stay below it.
            executeIncomingPush(
                data = message.data,
                sentTime = message.sentTime,
                initGate = { SessionEventGate.init(applicationContext) },
                onDeliver = { deliveryEpoch -> deliverMessage(message, deliveryEpoch) }
            )
        }
    }

    private fun deliverMessage(message: RemoteMessage, deliveryEpoch: String) {
            val data = if (getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).getBoolean("CALLME_CUSTOMER_MODE", false)) message.data else routedTripSoundData(message.data)
            if (data.isEmpty() && message.notification == null) return
            val action = data["action"].orEmpty()
            if (action == "ANNOUNCEMENT") {
                if (SessionEventGate.acceptsPush(message.data, message.sentTime)) {
                    com.chris.mingalarpar.feature.announcement.runtime.AnnouncementRuntime.handlePush(applicationContext, message.data)
                }
                return
            }
            if (action == "APP_UPDATE_AVAILABLE") {
                com.chris.mingalarpar.utils.appupdate.AppUpdateRuntime
                    .get(applicationContext)
                    .checkForUpdates(isManual = true)
            }
            if (action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20") {
                SessionEventGate.runIfCurrent(deliveryEpoch) { com.chris.mingalarpar.utils.ScheduledReminderAudio.playOnce(
                    applicationContext,
                    action,
                    data["orderId"].orEmpty()
                ) }
            }

            val orderId = data["orderId"].orEmpty()
            // Availability is not a winner announcement.
            if (action == "ORDER_UNAVAILABLE" || action == "ORDER_ACCEPTED") {
                if (orderId.isNotBlank()) IncomingOrderOverlayService.dismiss(applicationContext, orderId)
                AppSyncCoordinator.markPendingSync(orderId.ifBlank { null })
                if (AppSyncCoordinator.isForeground.value && orderId.isNotBlank()) {
                    AppSyncCoordinator.requestOrderRefresh(orderId, "FCM_AVAILABILITY")
                }
                val savedRole = getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).getString("USER_ROLE", "").orEmpty()
                if (action == "ORDER_UNAVAILABLE" || !com.chris.mingalarpar.utils.TakenNoticePolicy.allowed(
                        savedRole, "", savedPhone(), data["creatorId"].orEmpty(), data["creatorPhone"].orEmpty())) return
            }
            val privateRecipient = data["chatRecipientPhone"].orEmpty()
            if (action == "CHAT_MESSAGE" && privateRecipient.isNotBlank() &&
                com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.stripTenant(privateRecipient) !=
                com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.stripTenant(savedPhone())
            ) return

            if (action == "CHAT_MESSAGE" && data["chatCategory"] == "private_messages") {
                val target = orderId.ifBlank { data["chatChannelId"].orEmpty() }
                val recipient = savedPhone()
                val epoch = SessionEventGate.snapshot()?.epoch
                val allowed = if (target.isBlank()) false else kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                        runCatching {
                            val prefs = getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
                            if (prefs.getBoolean("CALLME_CUSTOMER_MODE", false)) {
                                if (data["chatMessageType"] == "customer_contact_required_warning") false
                                else {
                                    val state = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                                        "CUSTOMER_DRIVER_TRACKING", org.json.JSONObject().put("orderId", target)
                                            .put("includeRoute", false).put("includeDriverInfo", false),
                                        expectedSessionEpoch = epoch)
                                    state.optString("orderId") == target &&
                                        !com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.cancelled(state.optString("status"))
                                }
                            } else {
                                val savedRole = prefs.getString("USER_ROLE", "").orEmpty()
                                val savedUserId = prefs.getString("LOGGED_IN_USER_ID", "").orEmpty()
                                val live = AppwriteClient.databases.getDocument(
                                    databaseId = AppwriteClient.DATABASE_ID,
                                    collectionId = AppwriteClient.COL_ORDERS,
                                    documentId = target).data
                                com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.allow(
                                    status = live["status"]?.toString().orEmpty(),
                                    frozen = live["iceOrder"] == true,
                                    type = data["chatMessageType"].orEmpty(),
                                    phone = recipient,
                                    driverPhone = live["acceptedBy"]?.toString().orEmpty(),
                                    creatorPhone = live["createdBy"]?.toString().orEmpty(),
                                    customerPhone = live["customerPhone"]?.toString().orEmpty(),
                                    transferCreatorPhone = live["transferCreatorPhone"]?.toString().orEmpty(),
                                    transferDriverPhone = live["transferDriverPhone"]?.toString().orEmpty(),
                                    role = savedRole,
                                    userId = savedUserId,
                                    creatorId = live["creatorId"]?.toString().orEmpty(),
                                    driverId = live["acceptedById"]?.toString().orEmpty()
                                )
                            }
                        }.getOrDefault(false)
                    } == true
                }
                if (!allowed || savedPhone() != recipient || (epoch != null && !SessionEventGate.isCurrent(epoch))) return
            }
            if (!SessionEventGate.isCurrent(deliveryEpoch)) return
            if (orderId.isNotBlank() && action == "ORDER_CANCELLED") {
                com.chris.mingalarpar.utils.PrivateChatSystemEventCoordinator.stopCustomerContactRequiredWarnings(orderId)
                com.chris.mingalarpar.utils.ScheduledReminderAudio.cancelOrder(
                    applicationContext,
                    orderId
                )
            }

            if (action == "SYNC_ORDER" && data["dispatchRevision"] == "1" && orderId.isNotBlank()) {
                SmartDispatchOfferStore.record(
                    applicationContext,
                    orderId,
                    data["dispatchType"].orEmpty(),
                    data["offerAcceptNotBefore"]?.toLongOrNull() ?: 0L,
                    wave = data["dispatchWave"].orEmpty(),
                    expiresAt = data["offerExpiresAt"]?.toLongOrNull() ?: 0L
                )
            }
            AppLog.d("FcmService", "Push received: action=$action")
            val isNewOrderPush = PushDeliveryPolicy.isNewOrder(action)
            val callMeCustomerMode = getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("CALLME_CUSTOMER_MODE", false)
            if (isNewOrderPush && callMeCustomerMode) {
                runCatching { com.chris.mingalarpar.services.IncomingOrderOverlayService.dismissAll(this) }
                return
            }

            if (callMeCustomerMode) {
                val customerLifecycleAction = action.trim().uppercase() in setOf(
                    "ORDER_ACCEPTED", "ORDER_FROZEN", "ORDER_CANCELLED", "ORDER_CANCELED",
                    "DRIVER_ARRIVED", "ORDER_STARTED", "TRIP_STARTED", "TRIP_COMPLETED"
                )
                if (customerLifecycleAction) {
                    val customerPhone = getSharedPreferences(
                        "MingalarParTaxiPrefs",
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
            if (isNewOrderPush && orderAlertExpiresAt > 0L && orderAlertExpiresAt <= com.chris.mingalarpar.utils.ServerClock.now()) {
                if (orderId.isNotBlank()) IncomingOrderOverlayService.dismiss(applicationContext, orderId)
                return
            }
            val chatCategory = data["chatCategory"].orEmpty()

            // Accepted/cancelled/frozen pushes are authoritative availability signals.
            // Close a background overlay immediately instead of waiting for its DB safety
            // poll. The poll remains as a recovery path for a genuinely missed push.
            if (orderId.isNotBlank() && action in setOf("ORDER_ACCEPTED", "ORDER_CANCELLED", "ORDER_FROZEN")) {
                IncomingOrderOverlayService.dismiss(applicationContext, orderId)
            }
            val offlineOwner = SessionEventGate.snapshot()?.let { snap ->
                snap.userId.ifBlank { snap.phone }
            }.orEmpty().ifBlank { savedPhone() }
            if (action != "SOS_ALERT" && !PushDeliveryPolicy.shouldDeliver(DriverAvailability.isOfflineFor(this, offlineOwner), action, chatCategory)) {
                if (isNewOrderPush) IncomingOrderOverlayService.dismiss(applicationContext, orderId)
                AppLog.d("FcmService", "Push suppressed by Offline mode: action=$action")
                return
            }

            val notificationTitle = data["title"] ?: message.notification?.title ?: "Mingalar Par Taxi အသိပေးချက်"
            val notificationBody = data["body"] ?: message.notification?.body ?: "အသိပေးချက်အသစ် ရောက်ရှိပါသည်။"
            // Low-balance background audio is owned by its dedicated Android notification
            // channel so it remains audible with the app backgrounded/screen-off. Other
            // custom chat lifecycle sounds keep the existing app-owned playback path.
            val isLowBalanceSupportAlert = isLowBalanceSupportAlert(data, notificationBody)
            if (!SessionEventGate.isCurrent(deliveryEpoch)) return
            if (isLowBalanceSupportAlert) {
                com.chris.mingalarpar.utils.LowWalletAlerts.chat(applicationContext,
                    data["chatMessageId"].orEmpty().ifBlank { data["eventId"].orEmpty() },
                    data["chatChannelId"].orEmpty(), notificationBody)
            }
            val customerRideLifecycleSound = callMeCustomerMode && data["chatMessageType"].orEmpty().trim().lowercase() in setOf("trip_departed", "trip_completed")
            if (callMeCustomerMode && data["chatMessageType"].orEmpty().trim().lowercase() in setOf("trip_departed", "trip_completed") && data["chatCategory"] == "private_messages") {
                // Read the exact authorized order state, so old Driver 50m events
                // cannot cause a Customer 100m departure sound. Shared persisted
                // playback owns both background push and foreground state updates.
                val targetOrderId = data["orderId"].orEmpty().ifBlank { data["chatChannelId"].orEmpty() }
                val owner = SessionEventGate.snapshot()
                if (targetOrderId.isNotBlank() && owner != null) CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
                    try {
                        val state = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                            "CUSTOMER_DRIVER_TRACKING", org.json.JSONObject().put("orderId", targetOrderId).put("includeRoute", false).put("includeDriverInfo", false),
                            expectedSessionEpoch = owner.epoch)
                        val stage = state.optString("rideStage")
                        val event = stage.takeIf { it == "departed" || it == "completed" }
                        if (state.optString("orderId") == targetOrderId && event != null) withContext(Dispatchers.Main) {
                            SessionEventGate.runIfCurrent(owner.epoch) {
                                val accountId = getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).getString("LOGGED_IN_USER_ID", "").orEmpty()
                                if (com.chris.mingalarpar.navigation.CustomerLifecycleEventPolicy.canPlayTrackedEvent(
                                        applicationContext, accountId, targetOrderId, event, owner.epoch)) {
                                    com.chris.mingalarpar.navigation.CustomerLifecycleEventPolicy.playOnce(applicationContext, accountId, targetOrderId, event, owner.epoch)
                                }
                            }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Log.w("FcmService", "Customer ride sound deferred until authorized order refresh") }
                }
            }
            val lifecycleEvent = action == "CHAT_MESSAGE" &&
                com.chris.mingalarpar.utils.SystemNotificationAudio.isLifecycle(data["chatMessageType"].orEmpty())
            if ((!AppSyncCoordinator.isForeground.value || lifecycleEvent) &&
                (action == "CHAT_MESSAGE" || action == "WALLET_EVENT") &&
                !isLowBalanceSupportAlert && !customerRideLifecycleSound
            ) {
                com.chris.mingalarpar.utils.SystemNotificationAudio.playForChat(
                    context = applicationContext,
                    type = data["chatMessageType"].orEmpty(),
                    text = notificationBody,
                    eventId = data["chatMessageId"].orEmpty(),
                    channelId = data["chatChannelId"].orEmpty()
                )
            }
            AppNotificationCenter.recordPush(
                context = applicationContext,
                data = data,
                title = notificationTitle,
                body = notificationBody
            )
            AppSyncCoordinator.markPendingSync(orderId.ifBlank { null })

            if (lifecycleEvent) {
                // The silent Android channel keeps the event visible even while recording.
                // Only the account-scoped sound outbox owns lifecycle playback.
                showBackgroundNotification(message)
                if (orderId.isNotBlank()) AppSyncCoordinator.requestOrderRefresh(orderId, "FCM_LIFECYCLE")
                return
            }

            // Approval must remain visible/audible even while the applicant is
            // waiting inside the app's pending screen.
            if (action == "REGISTRATION_APPROVED") {
                showBackgroundNotification(message)
                AppSyncCoordinator.requestFullRefresh("FCM_REGISTRATION_APPROVED", reconnectRealtime = false)
                return
            }
            if (action == "SOS_ALERT") {
                com.chris.mingalarpar.utils.SessionEventGate.init(applicationContext)
                if (com.chris.mingalarpar.utils.SessionEventGate.acceptsPush(data, message.sentTime)) {
                    com.chris.mingalarpar.utils.SosRedAlert.receive(
                        applicationContext,
                        "push:" + data["eventId"].orEmpty().ifBlank { message.messageId.orEmpty() }
                            .ifBlank { "${message.sentTime}:${data["body"].orEmpty().hashCode()}" },
                        data["body"].orEmpty().ifBlank { "🆘 SOS အသိပေးချက်" }
                    )
                }
                AppSyncCoordinator.requestFullRefresh("FCM_SOS_ALERT", reconnectRealtime = false)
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

            // Chat Bell & Admin Connect Request alerts must still create a real Android
            // notification while the app is foreground.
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
                    action == "REGISTRATION_PENDING" -> RegistrationAlertCoordinator.handlePush(data)
                    action == "CUSTOMER_ACCOUNT_CREATED" -> com.taxi.core.utils.CustomerRegistrationAlertCoordinator.handlePush(data)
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
                            "app=mingalarpar orderDispatch orderId=$orderId notifyPosted=${notificationId != null} " +
                                "notifyMs=$notifyMs overlayStartMs=$overlayMs"
                        )
                    }
                }
            }
    }

    private fun orderUiVisibleForAudio(): Boolean {
        val power = getSystemService(android.os.PowerManager::class.java)
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        return com.chris.mingalarpar.utils.OrderBackgroundPresentation.visibleForAudio(
            AppSyncCoordinator.isForeground.value,
            power?.isInteractive == true,
            keyguard?.isKeyguardLocked != false
        )
    }

    override fun onDeletedMessages() {
        super.onDeletedMessages()
        AppSyncCoordinator.markPendingSync(null)
    }

    private fun routedTripSoundData(original: Map<String, String>): Map<String, String> {
        if (original["action"] != "CHAT_MESSAGE" || original["chatCategory"] != "private_messages") return original
        com.chris.mingalarpar.utils.SessionEventGate.init(applicationContext)
        val owner = com.chris.mingalarpar.utils.SessionEventGate.snapshot()
        val type = original["chatMessageType"].orEmpty()
        val routed = com.chris.mingalarpar.utils.TripLifecycleAudioPolicy.forRecipient(
            type, owner?.userId.orEmpty(), owner?.phone.orEmpty(),
            original["acceptedId"].orEmpty(), original["acceptedPhone"].orEmpty())
        return if (type == routed) original else original + ("chatMessageType" to routed)
    }

    private fun showBackgroundNotification(message: RemoteMessage): Int? {
        if (!SessionEventGate.acceptsPush(message.data, message.sentTime)) return null
        NotificationChannels.ensure(this)
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return null

        val data = if (getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).getBoolean("CALLME_CUSTOMER_MODE", false)) message.data else routedTripSoundData(message.data)
        val action = data["action"].orEmpty()
        if (action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20") {
            com.chris.mingalarpar.utils.ScheduledReminderAudio.playOnce(
                applicationContext,
                action,
                data["orderId"].orEmpty()
            )
        }

        val eventId = data["eventId"].orEmpty()
        val orderId = data["orderId"].orEmpty()
        val requestId = data["requestId"].orEmpty()
        val title = data["title"] ?: message.notification?.title ?: "Mingalar Par Taxi အသိပေးချက်"
        val body = data["body"] ?: message.notification?.body ?: "အသိပေးချက်အသစ် ရောက်ရှိပါသည်။"
        val lowBalanceSupportAlert = isLowBalanceSupportAlert(data, body)
        val channel = when {
            lowBalanceSupportAlert -> ensureLowBalanceNotificationChannel()
            else -> NotificationChannels.channelFor(action, data["channelId"])
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            SessionEventGate.stamp(this)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("FCM_ACTION", action)
            putExtra("OPEN_ORDER_ID", orderId)
            putExtra("OPEN_REGISTRATION_ID", requestId)
            putExtra("OPEN_CHAT_CATEGORY", data["chatCategory"].orEmpty())
            putExtra("OPEN_CHAT_CHANNEL_ID", data["chatChannelId"].orEmpty().ifBlank { orderId })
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
        val builder = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(category)
            .protectOnLockScreen(this, channel, R.mipmap.ic_launcher)
            .setAutoCancel(true)
            .setContentIntent(openPending)

        val hasManualCustomSound =
            action == "SCHEDULED_ORDER_T30" || action == "SCHEDULED_ORDER_T20" ||
                ((action == "CHAT_MESSAGE" || action == "WALLET_EVENT") &&
                    !lowBalanceSupportAlert &&
                    com.chris.mingalarpar.utils.SystemNotificationAudio.hasCustomChatSound(
                        type = data["chatMessageType"].orEmpty(),
                        text = body
                    ))
        if (hasManualCustomSound || lowBalanceSupportAlert) builder.setSilent(true)
        if (lowBalanceSupportAlert && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            builder.setSound(null)
        }

        val isNewOrderPush = PushDeliveryPolicy.isNewOrder(action)
        if (isNewOrderPush) {
            val expiresAt = data["orderAlertExpiresAt"]?.toLongOrNull() ?: 0L
            if (expiresAt > 0L) builder.setTimeoutAfter((expiresAt - com.chris.mingalarpar.utils.ServerClock.now()).coerceAtLeast(1L))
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && !lowBalanceSupportAlert && !hasManualCustomSound) {
            builder.setDefaults(Notification.DEFAULT_ALL)
        }
        runCatching { NotificationManagerCompat.from(this).notify(notificationId, builder.build()) }
        return notificationId
    }

    private fun isLowBalanceSupportAlert(data: Map<String, String>, body: String): Boolean {
        if (data["chatMessageType"].orEmpty().trim().lowercase() in setOf("low_balance_3000", "low_balance_2000")) {
            return true
        }
        if (!data["chatCategory"].orEmpty().trim().equals("support_chats", ignoreCase = true)) {
            return false
        }
        val text = body.lowercase()
        val mentionsBalance = text.contains("ငွေလက်ကျန်") || text.contains("wallet balance")
        val mentionsThreshold = text.contains("၃၀၀၀") || text.contains("3000") ||
            text.contains("၂၀၀၀") || text.contains("2000")
        val mentionsLow = text.contains("အောက်") || text.contains("နှင့်အောက်") ||
            text.contains("နည်းနေ") || text.contains("low")
        return mentionsBalance && mentionsThreshold && mentionsLow
    }

    private fun ensureLowBalanceNotificationChannel(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return LOW_BALANCE_CHANNEL_ID
        val manager = getSystemService(NotificationManager::class.java) ?: return LOW_BALANCE_CHANNEL_ID
        val channel = NotificationChannel(
            LOW_BALANCE_CHANNEL_ID,
            LOW_BALANCE_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Individual low-balance Support Chat warnings"
            enableVibration(true)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
        return LOW_BALANCE_CHANNEL_ID
    }

    private fun savedPhone(): String {
        val prefs = getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { prefs.getString(it, "").orEmpty().trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }
}
