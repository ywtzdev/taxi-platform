package com.christayza.pickuptaxi.navigation

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import com.christayza.pickuptaxi.R
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.location.LocationManager
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import com.taxi.core.feature.chat.ChatReadState
import com.taxi.core.feature.chat.ChatReadPolicy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.models.APP_VERSION
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppNotificationCenter
import com.christayza.pickuptaxi.utils.checkGpsEnabled
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.christayza.pickuptaxi.viewmodels.ChatViewModel
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import io.appwrite.Query
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

fun playMessageSound(context: Context) {
    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            com.christayza.pickuptaxi.utils.NotificationSoundManager.playMessage(context)
        }) {
        com.christayza.pickuptaxi.utils.NotificationSoundManager.playMessage(context)
    }
}

fun playMoneySound(context: Context, text: String = "") {
    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            com.christayza.pickuptaxi.utils.NotificationSoundManager.playFinance(context, text)
        }) {
        com.christayza.pickuptaxi.utils.NotificationSoundManager.playFinance(context, text)
    }
}

fun playAdminSound(context: Context) {
    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            com.christayza.pickuptaxi.utils.NotificationSoundManager.playAdminMessage(context)
        }) {
        com.christayza.pickuptaxi.utils.NotificationSoundManager.playAdminMessage(context)
    }
}

fun playSystemSound(context: Context) {
    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(context)
        }) {
        com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(context)
    }
}

fun vibrateChatBell(context: Context) {
    runCatching {
        val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        } ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = longArrayOf(0L, 140L, 90L, 160L)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            vibrator.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }
}

@Composable
fun AppNavigatorSideEffects(
    context: Context,
    prefs: SharedPreferences,
    navController: androidx.navigation.NavHostController,
    currentRoute: String,
    navBackStackEntry: androidx.navigation.NavBackStackEntry? = null,
    fastResume: Boolean = false,
    restoredFromSystem: Boolean = false,
    initialDestination: String = "LOGIN",
    authViewModel: AuthViewModel,
    chatViewModel: ChatViewModel,
    meterViewModel: MeterViewModel,
    currentPhone: String,
    isOfflineMode: Boolean,
    rawUserAccount: UserAccount?,
    allOrders: List<RideOrder>,
    allAdminMessages: List<ChatMessage>,
    allSupportMessages: Map<String, List<ChatMessage>>,
    allPrivateMessages: Map<String, List<ChatMessage>>,
    privateChatOrderId: String,
    acceptedOrderData: RideOrder?,
    activeTrackedOrderId: String,
    onUpdateBalance: (Int, Int) -> Unit,
    onBannerMsg: (String) -> Unit,
    onUpdateUnreadCounts: (chat: Int, admin: Int, myOrders: Int, privateCounts: Map<String, Int>, driverSupport: Int) -> Unit,
    onClearAcceptedOrder: () -> Unit,
    onGpsChanged: (Boolean) -> Unit,
    onScreenOn: () -> Unit
) {
    // The server refused the saved login (passcode changed, banned, device mismatch, or missing proof).
    val signInRequired by authViewModel.signInRequired.collectAsState()
    LaunchedEffect(signInRequired) {
        val message = signInRequired ?: return@LaunchedEffect
        authViewModel.setLoginBannerReason(message)
        authViewModel.consumeSignInRequired()
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        authViewModel.logoutUser(preserveLoginBannerReason = true) {
            prefs.edit().clear().commit()
            runCatching { navController.navigate("LOGIN") { popUpTo(0) } }
        }
    }

    val role = rawUserAccount?.role ?: "Driver"
    val isStaff = role == "Admin" || role == "SuperAdmin" || role == "Super Admin" || role == "Monitor" || role == "Moderator"

    val bannerSessionEpoch by com.christayza.pickuptaxi.utils.SessionEventGate.sessionEpoch.collectAsState()
    val latestIsCustomer by rememberUpdatedState(role.equals("Customer", ignoreCase = true))
    val latestBannerCallback by rememberUpdatedState(onBannerMsg)
    fun onSystemBanner(message: String) {
        if (!latestIsCustomer) latestBannerCallback(message)
    }
    // Customer lifecycle sounds are order-state driven, independent of message
    // banners and screen navigation. Only this Customer's witnessed active ride.
    val customerAudioForeground by AppSyncCoordinator.isForeground.collectAsState()
    LaunchedEffect(bannerSessionEpoch, allOrders, currentPhone, role, customerAudioForeground) {
        if (!role.equals("Customer", ignoreCase = true) || currentPhone.isBlank() || bannerSessionEpoch.isBlank() || !customerAudioForeground) return@LaunchedEffect
        val accountId = rawUserAccount?.userId.orEmpty()
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        val ownedOrders = allOrders.filter { order ->
            order.customerPortalOrder && (order.createdBy.trim() == currentPhone.trim() ||
                (accountId.isNotBlank() && order.creatorId.trim() == accountId.trim()))
        }
        // Match the current Customer ride before visiting terminal history.
        ownedOrders.filter { it.acceptedBy.isNotBlank() && !it.iceOrder &&
            CustomerLifecycleEventPolicy.isAssignedRideStatus(it.status) }
            .maxByOrNull { it.timestamp }?.let { order ->
                com.christayza.pickuptaxi.utils.SessionEventGate.runIfCurrent(bannerSessionEpoch) {
                    CustomerLifecycleEventPolicy.witnessActive(context, accountId, order.id, bannerSessionEpoch)
                }
            }
        ownedOrders.sortedBy { it.timestamp }.forEach { order ->
            val activeKey = "$accountId:${order.id}:active"
            val status = order.status.trim().lowercase()
            val played = setOf("departed", "completed").filter { prefs.getBoolean("$accountId:${order.id}:$it", false) }.toSet()
            val event = CustomerLifecycleEventPolicy.nextSound(status, order.distanceOver100m, prefs.getBoolean(activeKey, false), played)
            if (event != null) com.christayza.pickuptaxi.utils.SessionEventGate.runIfCurrent(bannerSessionEpoch) {
                CustomerLifecycleEventPolicy.playOnce(context, accountId, order.id, event, bannerSessionEpoch)
            }
        }
    }
    val latestIsStaff by rememberUpdatedState(isStaff)
    val latestPhone by rememberUpdatedState(currentPhone)
    val latestUserId by rememberUpdatedState(rawUserAccount?.userId.orEmpty())

    LaunchedEffect(currentPhone) {
        withContext(Dispatchers.IO) {
            var handledRefreshVersion = AppSyncCoordinator.refreshVersion.value
            while (currentPhone.isNotEmpty()) {
                AppSyncCoordinator.isForeground.filter { it }.first()
                try {
                    val query = AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_USERS,
                        queries = listOf(Query.equal("phone", currentPhone), Query.limit(1))
                    )

                    if (query.documents.isNotEmpty()) {
                        val obj = query.documents.first()
                        val data = obj.data
                        val serverDeviceId = data["currentDeviceId"] as? String ?: ""
                        val localDeviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)

                        if (serverDeviceId.isNotEmpty() && serverDeviceId != localDeviceId) {
                            withContext(Dispatchers.Main) {
                                val reason = "အခြား ဖုန်းတစ်လုံးမှ သင့်အကောင့်ကို ဝင်ရောက်သွားပါသဖြင့် ထွက်လိုက်ပါပြီ။"
                                authViewModel.setLoginBannerReason(reason)
                                Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
                                authViewModel.logoutUser(preserveLoginBannerReason = true) {
                                    prefs.edit().clear().commit()
                                    navController.navigate("LOGIN") { popUpTo(0) }
                                }
                            }
                            break
                        }

                        val balance = (data["balance"] as? Number)?.toInt() ?: 0
                        val cashWallet = (data["cashWallet"] as? Number)?.toInt() ?: 0
                        onUpdateBalance(balance, cashWallet)
                    }
                } catch (e: Exception) {}
                val signalledVersion = withTimeoutOrNull(300_000L) {
                    AppSyncCoordinator.refreshVersion
                        .filter { it != handledRefreshVersion }
                        .first()
                }
                handledRefreshVersion =
                    signalledVersion ?: AppSyncCoordinator.refreshVersion.value
            }
        }
    }

    LaunchedEffect(rawUserAccount) {
        com.christayza.pickuptaxi.utils.NotificationSoundManager.setActiveAccount(context, rawUserAccount)
        rawUserAccount?.let { account ->
            chatViewModel.initialize(userId = account.userId, role = account.role, phone = account.phone)
        }
    }

    LaunchedEffect(bannerSessionEpoch, currentPhone, role) {
        val expectedBannerEpoch = bannerSessionEpoch
        chatViewModel.incomingNotification.collect { msg ->
            if (!com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(expectedBannerEpoch)) return@collect
            if (latestIsCustomer &&
                (msg.senderId == "system" || msg.senderRole.equals("System", ignoreCase = true) ||
                 (!msg.message.startsWith("[Private-") && !msg.message.startsWith("[Support-") &&
                  !msg.type.trim().equals("chat_bell", ignoreCase = true)))) return@collect
            val isSupportChat = msg.message.startsWith("[Support-")
            val isSystemWarning = msg.message.startsWith("⚠️  System:")
            val isAdminGroup = msg.message.startsWith("[Admin Group]")
            val routingPrefix = Regex("^\\[(?:Private|Support)-[^\\]]+]").find(msg.message)?.value.orEmpty()

            if (msg.type.trim().equals("chat_bell", ignoreCase = true)) {
                playMessageSound(context)
                vibrateChatBell(context)
                val bannerText = if (routingPrefix.isNotBlank()) {
                    "$routingPrefix Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ"
                } else {
                    "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ"
                }
                onBannerMsg(bannerText)
            } else if (msg.type.trim().equals("admin_connect_request", ignoreCase = true)) {
                if (latestIsStaff) {
                    playMessageSound(context)
                    vibrateChatBell(context)
                    val bodyText = msg.text.ifBlank { msg.message.substringAfter("] ", msg.message) }
                        .ifBlank { "Admin နှင့်ချိတ်ဆက်ရန် တောင်းဆိုထားပါသည်" }
                    val bannerText = if (routingPrefix.isNotBlank()) "$routingPrefix $bodyText" else msg.message
                    onBannerMsg(bannerText)
                }
            } else if (isSystemWarning || msg.senderId == "system") {
                val typeKey = msg.type.trim().lowercase()
                val privateOrderId = Regex("^\\[Private-([^]]+)]")
                    .find(msg.message)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()
                val privateOrder = privateOrderId
                    .takeIf { it.isNotBlank() }
                    ?.let { id -> allOrders.firstOrNull { it.id == id } }

                val roleControlled = typeKey == "customer_contacting" ||
                    typeKey == "trip_completed"
                val scheduledReminderAudioOwned =
                    typeKey == "order_scheduled_reminder" ||
                        typeKey == "order_scheduled_reminder_t20"
                val lifecycleSoundAllowed = !roleControlled || (
                    privateOrder != null &&
                        com.christayza.pickuptaxi.utils.SystemNotificationAudio.shouldPlayLifecycleAudio(
                            type = typeKey,
                            currentPhone = currentPhone,
                            creatorPhone = privateOrder.createdBy,
                            driverPhone = privateOrder.acceptedBy
                        )
                    )

                val isNewDeposit =
                    typeKey == "money_sound" &&
                        com.christayza.pickuptaxi.utils.SystemNotificationAudio.isNewDepositNotice(msg.message)

                if (isNewDeposit) {
                    playMoneySound(context, msg.message)
                    onSystemBanner(msg.message)
                } else {
                    onSystemBanner(msg.message)

                    // The non-target lifecycle participant remains notified but silent.
                    if (lifecycleSoundAllowed) {
                        val customPlayed = com.christayza.pickuptaxi.utils.SystemNotificationAudio.playForChat(
                            context = context,
                            type = msg.type,
                            text = msg.message
                        )
                        if (!customPlayed &&
                            !com.christayza.pickuptaxi.utils.SystemNotificationAudio.isDedicatedLifecycleType(typeKey) &&
                            !scheduledReminderAudioOwned
                        ) {
                            if (typeKey == "money_sound") {
                                playMoneySound(context, msg.message)
                            } else {
                                playSystemSound(context)
                            }
                        }
                    }
                }
            } else if (isSupportChat) {
                val rawSenderRole = msg.senderRole.replace(" ", "").lowercase()
                val senderIsStaff = rawSenderRole == "admin" || rawSenderRole == "superadmin" ||
                        rawSenderRole == "monitor" || rawSenderRole == "moderator" ||
                        msg.senderPhone.equals("admin", ignoreCase = true) ||
                        msg.senderId == "system"

                if (latestIsStaff) {
                    if (!senderIsStaff) {
                        onBannerMsg(msg.message)
                        playAdminSound(context)
                    }
                } else {
                    if (senderIsStaff) {
                        onBannerMsg(msg.message)
                        playAdminSound(context)
                    }
                }
            } else if (isAdminGroup) {
                if (latestIsStaff) {
                    onBannerMsg(msg.message)
                    playAdminSound(context)
                }
            } else {
                onBannerMsg(msg.message)
                playMessageSound(context)
            }
        }
    }

    LaunchedEffect(currentPhone, isOfflineMode) {
        if (currentPhone.isEmpty() || isOfflineMode) return@LaunchedEffect
        val effectScope = this

        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_CHATS}.documents"
        var subscription: AppRealtimeHub.Subscription? = null

        fun closeDirectListener() {
            try { subscription?.close() } catch (_: Exception) {}
            subscription = null
        }

        fun attachDirectListener() {
            if (subscription != null || !AppSyncCoordinator.isForeground.value) return

            try {
                subscription = AppRealtimeHub.subscribe(channel) { event ->
                    val isCreateEvent = event.events.any { it.contains(".create") }
                    val isUpdateEvent = event.events.any { it.contains(".update") }
                    if (isCreateEvent || isUpdateEvent) {
                        @Suppress("UNCHECKED_CAST")
                        val payload = event.payload as? Map<String, Any> ?: return@subscribe
                        val chatCategory = payload["chatCategory"] as? String ?: ""
                        val channelId = payload["channelId"] as? String ?: ""
                        val text = payload["text"] as? String ?: ""
                        val type = payload["type"] as? String ?: ""
                        val isAdminConnectReqNoti =
                            chatCategory == "system_notifications" &&
                                (type.equals("admin_connect_request", ignoreCase = true) ||
                                    text.startsWith("ADMIN_CHAT_REQ|"))
                        if (!isCreateEvent && !isAdminConnectReqNoti) return@subscribe

                        if (chatCategory == "system_notifications" && (channelId == latestPhone || channelId == "global")) {
                            // One foreground realtime listener owns the event.
                            // Notification history receives a crash-isolated copy.
                            runCatching { AppNotificationCenter.recordRemotePayload(payload) }
                            if (isAdminConnectReqNoti) return@subscribe
                            effectScope.launch(Dispatchers.Main + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                                val staff = latestIsStaff

                                if (
                                    text.startsWith("ACCEPT_NOTI_V4|") &&
                                    (
                                        !role.equals("Customer", ignoreCase = true) ||
                                        text.split("|").getOrNull(5).orEmpty() == latestPhone
                                    )
                                ) {
                                    val parts = text.split("|")
                                    if (parts.size >= 6) {
                                        val orderDisplayId = parts[1]
                                        val acceptedUserId = parts[2]
                                        val acceptedPhone = parts[3]
                                        val isAcceptingUser = latestUserId == acceptedUserId || latestPhone == acceptedPhone
                                        if (!isAcceptingUser) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။")
                                        }
                                    }
                                } else if (!role.equals("Customer", ignoreCase = true) && text.startsWith("ACCEPT_NOTI_V3|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val orderDisplayId = parts[1]
                                        val acceptedUserId = parts[2]
                                        val acceptedPhone = parts[3]
                                        val isAcceptingUser = latestUserId == acceptedUserId || latestPhone == acceptedPhone
                                        if (!isAcceptingUser) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။")
                                        }
                                    }
                                } else if (!role.equals("Customer", ignoreCase = true) && text.startsWith("ACCEPT_NOTI_V2|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 3) {
                                        val acceptedUserId = parts[2]
                                        if (latestUserId != acceptedUserId) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။")
                                        }
                                    }
                                } else if (!role.equals("Customer", ignoreCase = true) && text.startsWith("ACCEPT_NOTI|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val userIdFallback = parts[3]
                                        if (latestUserId != userIdFallback) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $userIdFallback မှ ကောက်ယူသွားပါပြီ။")
                                        }
                                    }
                                } else if (
                                    text.startsWith("FREEZE_NOTI|") &&
                                    (!role.equals("Customer", ignoreCase = true) ||
                                        text.split("|").getOrNull(2).orEmpty() == latestPhone)
                                ) {
                                    val parts = text.split("|")
                                    if (parts.size >= 3) {
                                        val frozenId = OrderDisplayId.fromLegacyEventToken(parts[1])
                                        val displayMsg = if (latestPhone == parts[2]) "❌ သင့် $frozenId ဖျက်သိမ်းလိုက်ပါပြီ။" else "❌ $frozenId ဖျက်သိမ်းလိုက်ပါပြီ။"
                                        onSystemBanner(displayMsg)
                                    }
                                } else if (!role.equals("Customer", ignoreCase = true) && text.startsWith("CANCEL_NOTI|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val orderVisId = parts[1]
                                        val cancelerName = parts[2]
                                        val driverPhone = parts[3]
                                        if (latestPhone == driverPhone || staff) {
                                            onSystemBanner("❌ ${OrderDisplayId.fromLegacyEventToken(orderVisId)} ကို $cancelerName မှ ပယ်ဖျက်လိုက်ပါသည်။")
                                            playSystemSound(context)
                                        }
                                    }
                                } else if (channelId == latestPhone) {
                                    onSystemBanner(text)
                                    val reminderAudioOwned =
                                        type == "order_scheduled_reminder" ||
                                            type == "order_scheduled_reminder_t20"
                                    if (type == "money_sound") playMoneySound(context, text)
                                    else if (type != "silent" && !reminderAudioOwned) playSystemSound(context)
                                } else if (channelId == "global" && staff) {
                                    onSystemBanner(text)
                                    val reminderAudioOwned =
                                        type == "order_scheduled_reminder" ||
                                            type == "order_scheduled_reminder_t20"
                                    if (type == "money_sound") playMoneySound(context, text)
                                    else if (type != "silent" && !reminderAudioOwned) playSystemSound(context)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("AppNavigatorEffects", "Direct listener attach failed", e)
            }
        }

        try {
            combine(
                AppSyncCoordinator.isForeground,
                AppSyncCoordinator.refreshVersion
            ) { foreground, version -> foreground to version }
                .distinctUntilChanged()
                .collect { (foreground, _) ->
                    val request = AppSyncCoordinator.lastRequest.value
                    if (!foreground) closeDirectListener()
                    else if (subscription == null || (request.refreshChat && request.reconnectRealtime)) attachDirectListener()
                }
        } finally {
            closeDirectListener()
        }
    }

    LaunchedEffect(Unit) {
        val savedVersion = prefs.getString("APP_VERSION", "")
        if (savedVersion != APP_VERSION) {
            withContext(Dispatchers.IO) {
                try { context.cacheDir.deleteRecursively() } catch (_: Exception) {}
            }
            prefs.edit().putString("APP_VERSION", APP_VERSION).apply()
        }

        val hasAllPerms = AppResumeStatePolicy.hasMandatoryPermissions(context)
        val savedPhone = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
        val savedRole = prefs.getString("USER_ROLE", "").orEmpty().trim().ifBlank {
            if (prefs.getBoolean("CALLME_CUSTOMER_MODE", false)) "Customer" else "Driver"
        }

        if (hasAllPerms && savedPhone.isNotEmpty()) {
            val resumeSubRoute = AppResumeStatePolicy.selectStartupRestoreSubRoute(
                restoredFromSystem = restoredFromSystem,
                fastResume = fastResume,
                hasPendingNotificationTarget = NotificationTapRouteStore.target.value != null,
                savedRoute = prefs.getString(AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE, ""),
                savedAtMs = prefs.getLong(AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE_AT_MS, 0L),
                nowMs = System.currentTimeMillis(),
                homeHub = initialDestination,
                role = savedRole
            )
            if (resumeSubRoute != null && navController.currentDestination?.route == initialDestination) {
                runCatching {
                    navController.navigate(resumeSubRoute) { launchSingleTop = true }
                }
            }

            val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
            val restoredAccount = authViewModel.restoreUser(savedPhone, deviceId)
            val hardRejected = authViewModel.signInRequired.value != null
            if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                android.util.Log.w(
                    "SessionReconnect",
                    "app=callme startup restoreUser active=${com.christayza.pickuptaxi.utils.SessionEventGate.isActive()} banner=${authViewModel.reconnectingBanner.value} signInRequired=$hardRejected route=${navController.currentDestination?.route ?: currentRoute}"
                )
            }
            if (!hardRejected && restoredAccount != null) {
                if (restoredAccount.firstLogin && navController.currentDestination?.route != "CHANGE_PASSWORD") {
                    runCatching {
                        navController.navigate("CHANGE_PASSWORD") {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                } else if (!restoredFromSystem) {
                    val lastScreen = prefs.getString("LAST_SCREEN", "")
                    val canonicalHub = AppResumeStatePolicy.homeHubForRole(restoredAccount.role, lastScreen)
                    if (canonicalHub != initialDestination &&
                        navController.currentDestination?.route == initialDestination
                    ) {
                        runCatching {
                            navController.navigate(canonicalHub) {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
        }
    }

    // Retry automatic session hydration on network return (un-gated) and bounded foreground backoff
    // whenever there is a saved login, the session gate is closed, and signInRequired is null.
    val savedPhoneForReconnect = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
    val reconnectShouldRun = com.taxi.core.session.SessionReconnectPolicy.shouldAttemptRestore(
        hasSavedLogin = savedPhoneForReconnect.isNotEmpty(),
        sessionGateActive = bannerSessionEpoch.isNotBlank(),
        hasSignInRequired = signInRequired != null,
        isForeground = customerAudioForeground,
        currentRoute = currentRoute
    )
    LaunchedEffect(reconnectShouldRun, savedPhoneForReconnect) {
        if (!reconnectShouldRun) return@LaunchedEffect
        com.taxi.core.session.SessionReconnectPolicy.runForegroundReconnectLoop(
            networkAvailableVersion = AppSyncCoordinator.networkAvailableVersion,
            isSessionGateActive = { com.christayza.pickuptaxi.utils.SessionEventGate.isActive() },
            hasSignInRequired = { authViewModel.signInRequired.value != null },
            onAttemptRestore = {
                if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                    android.util.Log.w(
                        "SessionReconnect",
                        "app=callme attempting restoreUser netVer=${AppSyncCoordinator.networkAvailableVersion.value} route=${navController.currentDestination?.route ?: currentRoute}"
                    )
                }
                val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
                val restored = authViewModel.restoreUser(savedPhoneForReconnect, deviceId)
                if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                    android.util.Log.w(
                        "SessionReconnect",
                        "app=callme restoreUser result active=${com.christayza.pickuptaxi.utils.SessionEventGate.isActive()} banner=${authViewModel.reconnectingBanner.value} signInRequired=${authViewModel.signInRequired.value != null} route=${navController.currentDestination?.route ?: currentRoute}"
                    )
                }
                if (restored != null && authViewModel.signInRequired.value == null) {
                    if (restored.firstLogin && navController.currentDestination?.route != "CHANGE_PASSWORD") {
                        runCatching {
                            navController.navigate("CHANGE_PASSWORD") {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    } else if (!restoredFromSystem) {
                        val lastScreen = prefs.getString("LAST_SCREEN", "")
                        val canonicalHub = AppResumeStatePolicy.homeHubForRole(restored.role, lastScreen)
                        if (canonicalHub != initialDestination &&
                            navController.currentDestination?.route == initialDestination
                        ) {
                            runCatching {
                                navController.navigate(canonicalHub) {
                                    popUpTo(navController.graph.id) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                }
                com.christayza.pickuptaxi.utils.SessionEventGate.isActive()
            }
        )
    }

    LaunchedEffect(currentRoute, navBackStackEntry?.arguments) {
        if (currentRoute in setOf("DRIVER_DASHBOARD", "ADMIN_HUB", "SUPER_ADMIN_HUB", "MONITOR_HUB")) {
            prefs.edit().putString("LAST_SCREEN", currentRoute).apply()
        }
        AppResumeStatePolicy.recordRoute(
            prefs = prefs,
            routeTemplate = currentRoute,
            orderIdArg = navBackStackEntry?.arguments?.getString("orderId"),
            phoneArg = navBackStackEntry?.arguments?.getString("phone")
        )
    }

    val chatReadRevision by com.taxi.core.feature.chat.ChatReadState.changes.collectAsState()
    LaunchedEffect(allSupportMessages, allAdminMessages, allPrivateMessages, currentPhone,
                   rawUserAccount?.role, rawUserAccount?.userId, chatReadRevision, allOrders, bannerSessionEpoch) {
        if (currentPhone.isBlank() || !com.christayza.pickuptaxi.utils.SessionEventGate.isActive()) {
            onUpdateUnreadCounts(0, 0, 0, emptyMap(), 0)
            return@LaunchedEffect
        }
        val myId = rawUserAccount?.userId.orEmpty()
        val userRole = rawUserAccount?.role.orEmpty()
        val epochAtStart = bannerSessionEpoch
        val computed = withContext(Dispatchers.Default) {
            runCatching { ChatReadState.migrateLegacy(currentPhone) }
            AppNotificationCenter.refreshChatReadState()
            val staff = ChatReadPolicy.isStaff(userRole)
            fun unread(msg: ChatMessage, category: String, channel: String): Boolean =
                !msg.type.trim().equals("chat_bell", ignoreCase = true) &&
                    ChatReadPolicy.incoming(msg, category, channel, myId, currentPhone, staff) &&
                    !ChatReadState.isRead(currentPhone, category, channel, msg, staff)
            val supportCount = allSupportMessages.entries.sumOf { (phone, messages) ->
                messages.count { unread(it, "support_chats", phone) }
            }
            val driverSupportCount = if (!com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(epochAtStart)) 0 else {
                com.christayza.pickuptaxi.feature.chat.SupportUnreadScope.driverCount(
                    allSupportMessages, currentPhone, myId
                ) { message ->
                    ChatReadState.isRead(currentPhone, "support_chats", currentPhone, message, staff = false)
                }
            }
            val adminCount = if (staff) allAdminMessages.count { unread(it, "admin_group_chat", "global") } else 0
            var myOrders = 0
            val privateCounts = mutableMapOf<String, Int>()
            val ordersById = allOrders.associateBy { it.id }
            allPrivateMessages.forEach { (id, messages) ->
                val order = ordersById[id]
                if (order != null && (order.createdBy == currentPhone || order.acceptedBy == currentPhone)) {
                    val count = messages.count { unread(it, "private_messages", id) }
                    privateCounts[id] = count
                    if (order.createdBy == currentPhone) myOrders += count
                }
            }
            UnreadCountsSnapshot(supportCount, adminCount, myOrders, privateCounts, driverSupportCount)
        }
        // A list is not a conversation: do not clear all private badges on CUSTOMER_ORDERS_SCREEN.
        onUpdateUnreadCounts(
            computed.supportCount,
            computed.adminCount,
            computed.myOrders,
            computed.privateCounts,
            computed.driverSupportCount
        )
    }

    LaunchedEffect(allOrders, currentPhone) {
        if (currentPhone.isNotEmpty()) {
            allOrders.forEach { order ->
                if (order.acceptedBy == currentPhone && order.status == "cancelled" && acceptedOrderData?.id == order.id) {
                    if (!isOfflineMode) {
                        onSystemBanner("❌ ${OrderDisplayId.forOrder(order)} ကို ပယ်ဖျက်လိုက်ပါပြီ။")
                        playSystemSound(context)
                    }
                    onClearAcceptedOrder()
                    if (activeTrackedOrderId == order.id) {
                        meterViewModel.forceStopTracking()
                        Toast.makeText(context, "ခရီးသည်မှ Order ဖျက်လိုက်သဖြင့် မီတာရပ်သွားပါပြီ။", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                com.taxi.core.core.concurrency.CrashGuard.run("ScreenGpsReceiver") {
                    if (intent?.action == Intent.ACTION_SCREEN_ON) onScreenOn()
                    if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) onGpsChanged(checkGpsEnabled(context))
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
}

private data class UnreadCountsSnapshot(
    val supportCount: Int,
    val adminCount: Int,
    val myOrders: Int,
    val privateCounts: Map<String, Int>,
    val driverSupportCount: Int
)

internal object CustomerLifecycleEventPolicy {
    private val audioLock = Any()
    fun playOnce(context: android.content.Context, accountId: String, orderId: String, event: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() || event !in setOf("departed", "completed") ||
            !com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        if (!prefs.getBoolean("$accountId:$orderId:active", false) ||
            prefs.getString("$accountId:$orderId:active_epoch", "") != expectedEpoch ||
            prefs.getString("last_active_$accountId", "") != orderId) return@synchronized false
        val key = "$accountId:$orderId:$event"
        if (prefs.getBoolean(key, false)) return@synchronized true
        val rawId = if (event == "departed") R.raw.satinhtwetkhwar else R.raw.end
        val played = com.christayza.pickuptaxi.utils.CustomerLifecycleAudio.play(context, rawId, expectedEpoch)
        if (played) prefs.edit().putBoolean(key, true).commit()
        played
    }

    fun witnessActive(context: android.content.Context, accountId: String, orderId: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() ||
            !com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$accountId:$orderId:active", true)
            .putString("$accountId:$orderId:active_epoch", expectedEpoch)
            .putString("last_active_$accountId", orderId).commit()
    }

    // The active order fence is shared by tracking, push and the order list. A
    // completed-only historical notification must never manufacture a live ride.
    fun canPlayTrackedEvent(context: android.content.Context, accountId: String, orderId: String, event: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() || event !in setOf("departed", "completed") ||
            !com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        if (event == "departed") {
            // Exact authorized Customer tracking stage retains its 100m rule.
            witnessActive(context, accountId, orderId, expectedEpoch)
        }
        prefs.getBoolean("$accountId:$orderId:active", false) &&
            prefs.getString("$accountId:$orderId:active_epoch", "") == expectedEpoch &&
            prefs.getString("last_active_$accountId", "") == orderId
    }

    fun isAssignedRideStatus(status: String): Boolean = status.trim().lowercase() in
        setOf("claimed", "accepted", "assigned", "active", "in_progress", "started", "driving", "arrived", "waiting")
    fun nextSound(status: String, distanceOver100m: Boolean, witnessedActive: Boolean, played: Set<String>): String? {
        if (!witnessedActive) return null
        if (status == "completed") return if ("completed" in played) null else "completed"
        if (status in setOf("cancelled", "canceled", "frozen", "deleted", "expired", "rejected")) return null
        return if (distanceOver100m && "departed" !in played) "departed" else null
    }
}
