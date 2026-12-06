package com.chris.mingalarpar.navigation

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.location.LocationManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.models.APP_VERSION
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppNotificationCenter
import com.chris.mingalarpar.utils.checkGpsEnabled
import com.chris.mingalarpar.viewmodels.AuthViewModel
import com.chris.mingalarpar.viewmodels.ChatViewModel
import com.chris.mingalarpar.viewmodels.meter.MeterViewModel
import io.appwrite.Query
import com.chris.mingalarpar.utils.AppRealtimeHub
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
    val resId = context.resources.getIdentifier("message_sound", "raw", context.packageName)
    com.chris.mingalarpar.utils.AppAudioRegistry.playRaw(context, resId)
}

fun playMoneySound(context: Context) {
    val resId = context.resources.getIdentifier("money_sound", "raw", context.packageName)
    com.chris.mingalarpar.utils.AppAudioRegistry.playRaw(context, resId)
}

fun playAdminSound(context: Context) {
    val resId = context.resources.getIdentifier("admin_sound", "raw", context.packageName)
    com.chris.mingalarpar.utils.AppAudioRegistry.playRaw(context, resId)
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
    initialDestination: String = "WELCOME",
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
    onFreezeBanner: (orderDisplayId: String, creatorPhone: String) -> Unit,
    onUpdateUnreadCounts: (chat: Int, admin: Int, myOrders: Int, privateCounts: Map<String, Int>) -> Unit,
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

    val bannerSessionEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    val latestBannerSessionEpoch by rememberUpdatedState(bannerSessionEpoch)
    val latestIsCustomer by rememberUpdatedState(role.equals("Customer", ignoreCase = true))
    val latestBannerCallback by rememberUpdatedState(onBannerMsg)
    fun onGuardedBanner(message: String, expectedEpoch: String = latestBannerSessionEpoch) {
        if (com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) {
            latestBannerCallback(message)
        }
    }
    fun onSystemBanner(message: String, expectedEpoch: String = latestBannerSessionEpoch) {
        if (!latestIsCustomer && com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) {
            latestBannerCallback(message)
        }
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
                com.chris.mingalarpar.utils.SessionEventGate.runIfCurrent(bannerSessionEpoch) {
                    CustomerLifecycleEventPolicy.witnessActive(context, accountId, order.id, bannerSessionEpoch)
                }
            }
        ownedOrders.sortedBy { it.timestamp }.forEach { order ->
            val activeKey = "$accountId:${order.id}:active"
            val status = order.status.trim().lowercase()
            val played = setOf("departed", "completed").filter { prefs.getBoolean("$accountId:${order.id}:$it", false) }.toSet()
            val event = CustomerLifecycleEventPolicy.nextSound(status, order.distanceOver100m, prefs.getBoolean(activeKey, false), played)
            if (event != null) com.chris.mingalarpar.utils.SessionEventGate.runIfCurrent(bannerSessionEpoch) {
                CustomerLifecycleEventPolicy.playOnce(context, accountId, order.id, event, bannerSessionEpoch)
            }
        }
    }
    val latestIsStaff by rememberUpdatedState(isStaff)
    val latestTakenRole by rememberUpdatedState(role)
    val latestPhone by rememberUpdatedState(currentPhone)

    // V140: only the fixed audited Driver cohort is eligible for an automatic completion prompt.
    LaunchedEffect(rawUserAccount?.userId, currentPhone, rawUserAccount?.firstLogin) {
        val account = rawUserAccount ?: return@LaunchedEffect
        if (account.role.equals("Customer", true)) return@LaunchedEffect
        if (currentPhone.isBlank() || account.firstLogin) return@LaunchedEffect

        var state = runCatching { com.chris.mingalarpar.repository.ProfileVehicleRepository.vehicleState() }.getOrNull()
        if (state == null) {
            kotlinx.coroutines.delay(1_200L)
            state = runCatching { com.chris.mingalarpar.repository.ProfileVehicleRepository.vehicleState() }.getOrNull()
        }
        if (state == null) {
            kotlinx.coroutines.delay(2_500L)
            state = runCatching { com.chris.mingalarpar.repository.ProfileVehicleRepository.vehicleState() }.getOrNull()
        }
        val confirmedState = state ?: run {
            // Unknown/network failure is NOT the same as an unassigned Vehicle Class.
            // Keep the current screen and let the next authenticated lifecycle retry verify it.
            onSystemBanner("Vehicle Class အခြေအနေကို Server မှ စစ်ဆေး၍မရသေးပါ။ Internet ပြန်ကောင်းချိန် အလိုအလျောက် ပြန်စစ်ပါမည်။")
            return@LaunchedEffect
        }

        val canonical = com.chris.mingalarpar.utils.VehicleChoicePolicy.normalize(confirmedState.vehicleClass)
        val mustComplete = confirmedState.promptRequired && !confirmedState.conflict &&
            !confirmedState.locked && canonical == null
        if (mustComplete && currentRoute != "VEHICLE_CLASS_REQUIRED") {
            runCatching { navController.navigate("VEHICLE_CLASS_REQUIRED") { launchSingleTop = true } }
        }
        // A valid selection ends onboarding permanently; Edit Profile can change the saved value.
    }
    val latestUserId by rememberUpdatedState(rawUserAccount?.userId.orEmpty())

    LaunchedEffect(currentPhone, role) {
        if (role.equals("Customer", true)) return@LaunchedEffect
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
                        val localDeviceId = com.chris.mingalarpar.core.backend.DeviceIdentityStore.getOrCreate(context)

                        if (serverDeviceId.isNotEmpty() && serverDeviceId != localDeviceId) {
                            withContext(Dispatchers.Main) {
                                val reason = com.chris.mingalarpar.utils.AppText.t("Your account was signed in on another phone, so you have been signed out.", "အခြား ဖုန်းတစ်လုံးမှ သင့်အကောင့်ကို ဝင်ရောက်သွားပါသဖြင့် ထွက်လိုက်ပါပြီ။")
                                authViewModel.setLoginBannerReason(reason)
                                Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
                                authViewModel.logoutUser(preserveLoginBannerReason = true) {
                                    prefs.edit().clear().commit()
                                    runCatching { navController.navigate("LOGIN") { popUpTo(0) } }
                                }
                            }
                            break
                        }

                        val ownerId = data["userId"]?.toString().orEmpty()
                        val balance = com.chris.mingalarpar.utils.LowWalletAlerts.observe(
                            context, ownerId, data["balance"], obj.updatedAt, "account_snapshot"
                        )
                        if (balance != null) withContext(Dispatchers.Main) {
                            if (latestUserId == ownerId) onUpdateBalance(balance, balance)
                        }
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

    val chatSessionEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    // Reuse the process-wide connection; subscribe only to this account document.
    // No fleet-wide account reader or additional polling loop.
    LaunchedEffect(rawUserAccount?.objectId, rawUserAccount?.userId, chatSessionEpoch) {
        val account = rawUserAccount ?: return@LaunchedEffect
        if (account.role.equals("Customer", true)) return@LaunchedEffect
        if (account.objectId.isBlank() || account.userId.isBlank() || chatSessionEpoch.isBlank()) return@LaunchedEffect
        val expectedEpoch = chatSessionEpoch
        com.chris.mingalarpar.utils.LifecycleSoundPlayer.onSession(context, currentPhone)
        var walletSubscription: AppRealtimeHub.Subscription? = null
        try {
            walletSubscription = AppRealtimeHub.subscribe(
                "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_USERS}.documents.${account.objectId}"
            ) { event ->
                @Suppress("UNCHECKED_CAST")
                val payload = event.payload as? Map<String, Any> ?: return@subscribe
                if (payload["\$id"]?.toString() != account.objectId ||
                    payload["userId"]?.toString() != account.userId ||
                    !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@subscribe
                val balance = com.chris.mingalarpar.utils.LowWalletAlerts.observe(
                    context, account.userId, payload["balance"], payload["\$updatedAt"]?.toString().orEmpty(), "account_realtime"
                ) ?: return@subscribe
                launch(Dispatchers.Main) {
                    if (com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch))
                        onUpdateBalance(balance, balance)
                }
            }
            // One exact snapshot after subscribe closes the login/initial-event gap.
            // It is not a polling loop; revision checks reject late stale responses.
            val walletSnapshot = withContext(Dispatchers.IO) {
                AppwriteClient.databases.getDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    documentId = account.objectId
                )
            }
            if (walletSnapshot.data["userId"]?.toString() == account.userId &&
                com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) {
                val initialBalance = com.chris.mingalarpar.utils.LowWalletAlerts.observe(
                    context, account.userId, walletSnapshot.data["balance"], walletSnapshot.updatedAt, "session_snapshot"
                )
                if (initialBalance != null) onUpdateBalance(initialBalance, initialBalance)
            }
            kotlinx.coroutines.awaitCancellation()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Existing authenticated snapshot/refresh remains available if realtime
            // is temporarily unavailable. Do not crash navigation or add a busy loop.
            android.util.Log.w("MPLowWallet", "OWN_WALLET_REALTIME_UNAVAILABLE; SNAPSHOT_FALLBACK_ACTIVE")
            kotlinx.coroutines.awaitCancellation()
        } finally {
            runCatching { walletSubscription?.close() }
        }
    }

    LaunchedEffect(allOrders) {
        chatViewModel.updateCachedOrders(allOrders)
    }

    LaunchedEffect(rawUserAccount?.userId, rawUserAccount?.phone, rawUserAccount?.role, chatSessionEpoch) {
        val account = rawUserAccount
        if (account != null && chatSessionEpoch.isNotBlank()) {
            chatViewModel.initialize(userId = account.userId, role = account.role, phone = account.phone)
        } else {
            chatViewModel.clearSession()
        }
    }

    LaunchedEffect(Unit) {
        chatViewModel.incomingNotification.collect { msg ->
            val currentEpoch = latestBannerSessionEpoch
            if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(currentEpoch)) return@collect
            if (!com.chris.mingalarpar.utils.TakenNoticePolicy.allowedText(latestTakenRole, latestUserId, latestPhone, msg.message)) return@collect
            if (msg.message.startsWith("FREEZE_NOTI|")) {
                val parts = msg.message.split("|")
                if (parts.size >= 3) onFreezeBanner(parts[1], parts[2])
                return@collect
            }
            val isSupportChat = msg.message.startsWith("[Support-")
            val isSystemWarning = msg.message.startsWith("⚠️  System:")
            val isAdminGroup = msg.message.startsWith("[Admin Group]")
            val routingPrefix = Regex("^\\[(?:Private|Support)-[^\\]]+]").find(msg.message)?.value.orEmpty()
            if (msg.type.trim().equals("sos", ignoreCase = true) && latestIsStaff) {
                com.chris.mingalarpar.utils.SosRedAlert.receive(
                    context, "chat:" + msg.documentId.ifBlank { msg.id }, msg.message
                )
                return@collect
            }

            if (msg.type.trim().equals("chat_bell", ignoreCase = true)) {
                playMessageSound(context)
                vibrateChatBell(context)
                val bannerText = if (routingPrefix.isNotBlank()) {
                    "$routingPrefix Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ"
                } else {
                    "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ"
                }
                onGuardedBanner(bannerText, currentEpoch)
            } else if (msg.type.trim().equals("admin_connect_request", ignoreCase = true)) {
                if (latestIsStaff) {
                    playMessageSound(context)
                    vibrateChatBell(context)
                    val bodyText = msg.text.ifBlank { msg.message.substringAfter("] ", msg.message) }
                        .ifBlank { "Admin နှင့်ချိတ်ဆက်ရန် တောင်းဆိုထားပါသည်" }
                    val bannerText = if (routingPrefix.isNotBlank()) "$routingPrefix $bodyText" else msg.message
                    onGuardedBanner(bannerText, currentEpoch)
                }
            } else if (isSystemWarning || msg.senderId == "system") {
                if (latestIsCustomer) return@collect
                onSystemBanner(msg.message, currentEpoch)
                val customPlayed = com.chris.mingalarpar.utils.SystemNotificationAudio.playForChat(
                    context = context,
                    type = msg.type,
                    text = msg.message,
                    eventId = msg.id
                )
                if (!customPlayed) {
                    if (msg.type == "money_sound") playMoneySound(context)
                    else playMessageSound(context)
                }
            } else if (isSupportChat) {
                val rawSenderRole = msg.senderRole.replace(" ", "").lowercase()
                val senderIsStaff = rawSenderRole == "admin" || rawSenderRole == "superadmin" ||
                        rawSenderRole == "monitor" || rawSenderRole == "moderator" ||
                        msg.senderPhone.equals("admin", ignoreCase = true) ||
                        msg.senderId == "system"

                if (latestIsStaff) {
                    if (!senderIsStaff) {
                        onGuardedBanner(msg.message, currentEpoch)
                        playAdminSound(context)
                    }
                } else {
                    if (senderIsStaff) {
                        onGuardedBanner(msg.message, currentEpoch)
                        playAdminSound(context)
                    }
                }
            } else if (isAdminGroup) {
                if (latestIsStaff) {
                    onGuardedBanner(msg.message, currentEpoch)
                    playAdminSound(context)
                }
            } else {
                onGuardedBanner(msg.message, currentEpoch)
                playMessageSound(context)
            }
        }
    }

    LaunchedEffect(currentPhone, isOfflineMode, bannerSessionEpoch) {
        val expectedEpoch = bannerSessionEpoch
        if (currentPhone.isEmpty() || isOfflineMode || !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@LaunchedEffect
        val directListenerScope = this

        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_CHATS}.documents"
        var subscription: AppRealtimeHub.Subscription? = null

        fun closeDirectListener() {
            try { subscription?.close() } catch (_: Exception) {}
            subscription = null
        }

        fun attachDirectListener() {
            if (subscription != null || !AppSyncCoordinator.isForeground.value) return
            if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return

            try {
                subscription = AppRealtimeHub.subscribe(channel) { event ->
                    if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@subscribe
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
                        if (!com.chris.mingalarpar.utils.TakenNoticePolicy.allowedText(latestTakenRole, latestUserId, latestPhone, text)) return@subscribe

                        if (chatCategory == "system_notifications" && (channelId == latestPhone || channelId == "global")) {
                            // One foreground realtime listener owns the event.
                            // Notification history receives a crash-isolated copy.
                            runCatching { AppNotificationCenter.recordRemotePayload(payload) }
                            if (isAdminConnectReqNoti) return@subscribe
                            directListenerScope.launch(Dispatchers.Main + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                                if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@launch
                                if (!com.chris.mingalarpar.utils.TakenNoticePolicy.allowedText(latestTakenRole, latestUserId, latestPhone, text)) return@launch
                                val staff = latestIsStaff

                                if (text.startsWith("ACCEPT_NOTI_V4|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 6) {
                                        val orderDisplayId = parts[1]
                                        val acceptedUserId = parts[2]
                                        val acceptedPhone = parts[3]
                                        val isAcceptingUser = latestUserId == acceptedUserId || latestPhone == acceptedPhone
                                        if (!isAcceptingUser) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", expectedEpoch)
                                        }
                                    }
                                } else if (text.startsWith("ACCEPT_NOTI_V3|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val orderDisplayId = parts[1]
                                        val acceptedUserId = parts[2]
                                        val acceptedPhone = parts[3]
                                        val isAcceptingUser = latestUserId == acceptedUserId || latestPhone == acceptedPhone
                                        if (!isAcceptingUser) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", expectedEpoch)
                                        }
                                    }
                                } else if (text.startsWith("ACCEPT_NOTI_V2|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 3) {
                                        val acceptedUserId = parts[2]
                                        if (latestUserId != acceptedUserId) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", expectedEpoch)
                                        }
                                    }
                                } else if (text.startsWith("ACCEPT_NOTI|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val userIdFallback = parts[3]
                                        if (latestUserId != userIdFallback) {
                                            onSystemBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $userIdFallback မှ ကောက်ယူသွားပါပြီ။", expectedEpoch)
                                        }
                                    }
                                } else if (text.startsWith("FREEZE_NOTI|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 3) onFreezeBanner(parts[1], parts[2])
                                } else if (text.startsWith("CANCEL_NOTI|")) {
                                    val parts = text.split("|")
                                    if (parts.size >= 4) {
                                        val orderVisId = parts[1]
                                        val cancelerName = parts[2]
                                        val driverPhone = parts[3]
                                        if (latestPhone == driverPhone || staff) {
                                            onSystemBanner("❌ ${OrderDisplayId.fromLegacyEventToken(orderVisId)} ကို $cancelerName မှ ပယ်ဖျက်လိုက်ပါသည်။", expectedEpoch)
                                            com.chris.mingalarpar.utils.AppAudioRegistry.playNotification(context)
                                        }
                                    }
                                } else if (channelId == latestPhone) {
                                    onSystemBanner(text, expectedEpoch)
                                    if (type == "money_sound") playMoneySound(context)
                                    else if (type != "silent") com.chris.mingalarpar.utils.AppAudioRegistry.playNotification(context)
                                } else if (channelId == "global" && staff) {
                                    onSystemBanner(text, expectedEpoch)
                                    if (type == "money_sound") playMoneySound(context)
                                    else if (type != "silent") com.chris.mingalarpar.utils.AppAudioRegistry.playNotification(context)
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
                    if (!foreground) {
                        closeDirectListener()
                    } else if (request.refreshChat && request.reconnectRealtime) {
                        closeDirectListener()
                        attachDirectListener()
                    } else if (subscription == null) {
                        attachDirectListener()
                    }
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
        val cachedRole = prefs.getString("USER_ROLE", "").orEmpty().trim().ifBlank {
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
                role = cachedRole
            )
            if (resumeSubRoute != null && navController.currentDestination?.route == initialDestination) {
                runCatching {
                    navController.navigate(resumeSubRoute) { launchSingleTop = true }
                }
            }

            val deviceId = com.chris.mingalarpar.core.backend.DeviceIdentityStore.getOrCreate(context)
            val restoredAccount = authViewModel.restoreUser(savedPhone, deviceId)
            val hardRejected = authViewModel.signInRequired.value != null
            if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                android.util.Log.w(
                    "SessionReconnect",
                    "app=mingalarpar startup restoreUser active=${com.chris.mingalarpar.utils.SessionEventGate.isActive()} banner=${authViewModel.reconnectingBanner.value} signInRequired=$hardRejected route=${navController.currentDestination?.route ?: currentRoute}"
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
            isSessionGateActive = { com.chris.mingalarpar.utils.SessionEventGate.isActive() },
            hasSignInRequired = { authViewModel.signInRequired.value != null },
            onAttemptRestore = {
                if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                    android.util.Log.w(
                        "SessionReconnect",
                        "app=mingalarpar attempting restoreUser netVer=${AppSyncCoordinator.networkAvailableVersion.value} route=${navController.currentDestination?.route ?: currentRoute}"
                    )
                }
                val deviceId = com.chris.mingalarpar.core.backend.DeviceIdentityStore.getOrCreate(context)
                val restored = authViewModel.restoreUser(savedPhoneForReconnect, deviceId)
                if (android.util.Log.isLoggable("SessionReconnect", android.util.Log.DEBUG)) {
                    android.util.Log.w(
                        "SessionReconnect",
                        "app=mingalarpar restoreUser result active=${com.chris.mingalarpar.utils.SessionEventGate.isActive()} banner=${authViewModel.reconnectingBanner.value} signInRequired=${authViewModel.signInRequired.value != null} route=${navController.currentDestination?.route ?: currentRoute}"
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
                com.chris.mingalarpar.utils.SessionEventGate.isActive()
            }
        )
    }

    val routePhoneArg = navBackStackEntry?.arguments?.getString("phone")
        ?.let { raw -> runCatching { android.net.Uri.decode(raw) }.getOrDefault(raw) }
        ?.trim()
        .orEmpty()
    val routeOrderIdArg = navBackStackEntry?.arguments?.getString("orderId")
        ?.let { raw -> runCatching { android.net.Uri.decode(raw) }.getOrDefault(raw) }
        ?.trim()
        .orEmpty()
    val openSupportPhone = when {
        currentRoute == "ADMIN_SUPPORT_CHAT_SCREEN/{phone}" -> routePhoneArg
        currentRoute.startsWith("ADMIN_SUPPORT_CHAT_SCREEN/") ->
            routePhoneArg.ifBlank {
                val tail = currentRoute.substringAfterLast("/")
                runCatching { android.net.Uri.decode(tail) }.getOrDefault(tail)
                    .takeUnless { it == "{phone}" }
                    .orEmpty()
            }
        currentRoute.startsWith("SUPPORT_CHAT/") ->
            routePhoneArg.ifBlank { currentRoute.substringAfterLast("/") }
        else -> ""
    }
    val openPrivateOrderId = when {
        currentRoute == "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}" -> routeOrderIdArg.ifBlank { privateChatOrderId }
        currentRoute.startsWith("PRIVATE_CHAT_SCREEN_WITH_ID/") ->
            routeOrderIdArg.ifBlank {
                val tail = currentRoute.substringAfterLast("/")
                runCatching { android.net.Uri.decode(tail) }.getOrDefault(tail)
                    .takeUnless { it == "{orderId}" }
                    .orEmpty()
            }.ifBlank { privateChatOrderId }
        currentRoute == "PRIVATE_CHAT_SCREEN" -> privateChatOrderId
        currentRoute == "HISTORY_CHAT_VIEWER" -> privateChatOrderId
        currentRoute.startsWith("PRIVATE_CHAT/") ->
            routeOrderIdArg.ifBlank { currentRoute.substringAfterLast("/") }
        else -> ""
    }

    LaunchedEffect(currentRoute, openSupportPhone, openPrivateOrderId) {
        if (currentRoute in setOf("DRIVER_DASHBOARD", "ADMIN_HUB", "SUPER_ADMIN_HUB", "MONITOR_HUB")) {
            prefs.edit().putString("LAST_SCREEN", currentRoute).apply()
        }
        AppResumeStatePolicy.recordRoute(
            prefs = prefs,
            routeTemplate = currentRoute,
            orderIdArg = routeOrderIdArg,
            phoneArg = routePhoneArg
        )

        when {
            currentRoute == "CHAT_SCREEN" -> {
                chatViewModel.markAsRead("support_chats", currentPhone)
                prefs.edit().putLong("LAST_SEEN_SUPPORT", System.currentTimeMillis()).apply()
            }
            currentRoute == "ADMIN_GROUP_CHAT" -> {
                chatViewModel.markAsRead("admin_group_chat", "")
                prefs.edit().putLong("LAST_SEEN_ADMIN_GROUP", System.currentTimeMillis()).apply()
            }
            openSupportPhone.isNotBlank() && currentRoute.startsWith("ADMIN_SUPPORT_CHAT_SCREEN") -> {
                chatViewModel.markAsRead("support_chats", openSupportPhone)
                prefs.edit().putLong("LAST_SEEN_ADMIN_SUPPORT_$openSupportPhone", System.currentTimeMillis()).apply()
            }
            openSupportPhone.isNotBlank() && currentRoute.startsWith("SUPPORT_CHAT/") -> {
                chatViewModel.markAsRead("support_chats", openSupportPhone)
                if (isStaff) {
                    prefs.edit().putLong("LAST_SEEN_ADMIN_SUPPORT_$openSupportPhone", System.currentTimeMillis()).apply()
                } else {
                    prefs.edit().putLong("LAST_SEEN_SUPPORT", System.currentTimeMillis()).apply()
                }
            }
            openPrivateOrderId.isNotBlank() -> {
                chatViewModel.markAsRead("private_messages", openPrivateOrderId)
                prefs.edit().putLong("LAST_SEEN_PRIVATE_$openPrivateOrderId", System.currentTimeMillis()).apply()
            }
            currentRoute == "CUSTOMER_ORDERS_SCREEN" -> {
                val now = System.currentTimeMillis()
                prefs.edit().apply {
                    allPrivateMessages.keys.forEach { oid -> putLong("LAST_SEEN_PRIVATE_$oid", now) }
                }.apply()
            }
        }
    }

    LaunchedEffect(
        allSupportMessages,
        allAdminMessages,
        allPrivateMessages,
        currentRoute,
        currentPhone,
        openSupportPhone,
        openPrivateOrderId
    ) {
        // Realtime/history can arrive after route entry. While the actual chat is
        // open, advance only the local per-channel cursor so already-viewed rows
        // can never become unread again. No Appwrite read/write is added here.
        fun advanceSeen(key: String, timestamp: Long?) {
            val value = timestamp ?: return
            if (value <= 0L) return
            val previous = prefs.getLong(key, 0L)
            if (value > previous) prefs.edit().putLong(key, value).apply()
        }

        when {
            currentRoute == "CHAT_SCREEN" -> {
                advanceSeen(
                    "LAST_SEEN_SUPPORT",
                    allSupportMessages[currentPhone].orEmpty().maxOfOrNull { it.timestamp }
                )
            }
            currentRoute == "ADMIN_GROUP_CHAT" -> {
                advanceSeen(
                    "LAST_SEEN_ADMIN_GROUP",
                    allAdminMessages.maxOfOrNull { it.timestamp }
                )
            }
            openSupportPhone.isNotBlank() && currentRoute.startsWith("ADMIN_SUPPORT_CHAT_SCREEN") -> {
                advanceSeen(
                    "LAST_SEEN_ADMIN_SUPPORT_$openSupportPhone",
                    allSupportMessages[openSupportPhone].orEmpty().maxOfOrNull { it.timestamp }
                )
            }
            openSupportPhone.isNotBlank() && currentRoute.startsWith("SUPPORT_CHAT/") -> {
                val key = if (isStaff) "LAST_SEEN_ADMIN_SUPPORT_$openSupportPhone" else "LAST_SEEN_SUPPORT"
                advanceSeen(
                    key,
                    allSupportMessages[openSupportPhone].orEmpty().maxOfOrNull { it.timestamp }
                )
            }
            openPrivateOrderId.isNotBlank() -> {
                advanceSeen(
                    "LAST_SEEN_PRIVATE_$openPrivateOrderId",
                    allPrivateMessages[openPrivateOrderId].orEmpty().maxOfOrNull { it.timestamp }
                )
            }
        }
    }

    LaunchedEffect(
        allSupportMessages,
        allAdminMessages,
        allPrivateMessages,
        allOrders,
        currentPhone,
        rawUserAccount?.role,
        rawUserAccount?.userId,
        currentRoute,
        openSupportPhone,
        openPrivateOrderId,
        bannerSessionEpoch
    ) {
        if (currentPhone.isBlank() || !com.chris.mingalarpar.utils.SessionEventGate.isActive()) {
            onUpdateUnreadCounts(0, 0, 0, emptyMap())
            return@LaunchedEffect
        }
        val myUserId = rawUserAccount?.userId.orEmpty()
        val rawRole = rawUserAccount?.role.orEmpty()
        val epochAtStart = bannerSessionEpoch
        val computed = withContext(Dispatchers.Default) {
            var supportCount = 0
            var adminGroupCount = 0
            var myOrdersCount = 0
            val privateCounts = mutableMapOf<String, Int>()
            val roleKey = rawRole
                .replace(" ", "")
                .replace("_", "")
                .lowercase()
            val staff = roleKey in setOf("admin", "superadmin", "monitor", "moderator")

            fun messageSenderIsStaff(msg: ChatMessage): Boolean {
                val senderRole = msg.senderRole
                    .replace(" ", "")
                    .replace("_", "")
                    .lowercase()
                return senderRole in setOf("admin", "superadmin", "monitor", "moderator")
            }

            if (staff) {
                allSupportMessages.forEach { (phone, messages) ->
                    if (openSupportPhone != phone) {
                        val lastSeen = prefs.getLong("LAST_SEEN_ADMIN_SUPPORT_$phone", 0L)
                        supportCount += messages.count { msg ->
                            !msg.type.trim().equals("chat_bell", ignoreCase = true) &&
                                msg.senderId != "system" &&
                                !messageSenderIsStaff(msg) &&
                                msg.senderId != myUserId &&
                                msg.senderPhone != currentPhone &&
                                msg.timestamp > lastSeen
                        }
                    }
                }

                if (currentRoute != "ADMIN_GROUP_CHAT") {
                    val lastSeenAdminGroup = prefs.getLong("LAST_SEEN_ADMIN_GROUP", 0L)
                    adminGroupCount = allAdminMessages.count { msg ->
                        !msg.type.trim().equals("chat_bell", ignoreCase = true) &&
                            msg.senderId != myUserId &&
                            msg.senderPhone != currentPhone &&
                            msg.timestamp > lastSeenAdminGroup
                    }
                }
            } else {
                val supportOpen = currentRoute == "CHAT_SCREEN" || currentRoute.startsWith("SUPPORT_CHAT/")
                if (!supportOpen) {
                    val lastSeenSupport = prefs.getLong("LAST_SEEN_SUPPORT", 0L)
                    supportCount = allSupportMessages[currentPhone].orEmpty().count { msg ->
                        !msg.type.trim().equals("chat_bell", ignoreCase = true) &&
                            msg.senderId != myUserId &&
                            (msg.senderId == "system" || messageSenderIsStaff(msg)) &&
                            msg.timestamp > lastSeenSupport
                    }
                }
            }

            val ordersById = allOrders.associateBy { it.id }
            allPrivateMessages.forEach { (orderId, messages) ->
                val order = ordersById[orderId]
                if (order != null && (order.createdBy == currentPhone || order.acceptedBy == currentPhone)) {
                    val lastSeen = prefs.getLong("LAST_SEEN_PRIVATE_$orderId", 0L)
                    val unreadCount = if (openPrivateOrderId == orderId) {
                        0
                    } else {
                        messages.count { msg ->
                            !msg.type.trim().equals("chat_bell", ignoreCase = true) &&
                                msg.timestamp > lastSeen &&
                                msg.senderPhone != currentPhone &&
                                msg.senderId != myUserId
                        }
                    }
                    privateCounts[orderId] = unreadCount
                    if (order.createdBy == currentPhone) myOrdersCount += unreadCount
                }
            }

            if (currentRoute == "CUSTOMER_ORDERS_SCREEN") myOrdersCount = 0

            if (openPrivateOrderId.isNotBlank()) {
                privateCounts.remove(openPrivateOrderId)
            }

            UnreadCountsSnapshot(supportCount, adminGroupCount, myOrdersCount, privateCounts)
        }
        if (com.chris.mingalarpar.utils.SessionEventGate.isCurrent(epochAtStart)) {
            onUpdateUnreadCounts(
                computed.supportCount,
                computed.adminGroupCount,
                computed.myOrdersCount,
                computed.privateCounts
            )
        }
    }

    LaunchedEffect(allOrders, currentPhone) {
        if (currentPhone.isNotEmpty()) {
            allOrders.forEach { order ->
                if (order.acceptedBy == currentPhone && order.status == "cancelled" && acceptedOrderData?.id == order.id) {
                    if (!isOfflineMode) {
                        onSystemBanner("❌ ${OrderDisplayId.forOrder(order)} ကို ပယ်ဖျက်လိုက်ပါပြီ။")
                        com.chris.mingalarpar.utils.AppAudioRegistry.playNotification(context)
                    }
                    onClearAcceptedOrder()
                    if (activeTrackedOrderId == order.id) {
                        meterViewModel.forceStopTracking()
                        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("The meter stopped because the passenger cancelled the order.", "ခရီးသည်မှ အော်ဒါ ဖျက်လိုက်သဖြင့် မီတာရပ်သွားပါပြီ။"), Toast.LENGTH_LONG).show()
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
        var registered = false
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            registered = true
        }
        onDispose {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
    }
}

private data class UnreadCountsSnapshot(
    val supportCount: Int,
    val adminGroupCount: Int,
    val myOrdersCount: Int,
    val privateCounts: Map<String, Int>
)
