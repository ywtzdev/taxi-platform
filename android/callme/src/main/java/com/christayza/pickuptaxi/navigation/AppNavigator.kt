package com.christayza.pickuptaxi.navigation

import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppNotificationCenter
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.christayza.pickuptaxi.utils.BannerStackItem
import com.christayza.pickuptaxi.utils.BannerStackPolicy
import com.taxi.core.utils.DriverAvailability
import com.christayza.pickuptaxi.utils.GlobalChatListener
import com.christayza.pickuptaxi.services.IncomingOrderOverlayService
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.christayza.pickuptaxi.utils.LocationTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.screens.auth.StartupIntroOverlay
import com.christayza.pickuptaxi.utils.RegistrationAlertCoordinator
import com.christayza.pickuptaxi.utils.checkGpsEnabled
import com.christayza.pickuptaxi.utils.playNotificationSound
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.christayza.pickuptaxi.viewmodels.ChatViewModel
import com.christayza.pickuptaxi.viewmodels.OrderViewModel
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.FusedLocationProviderClient

@Composable
fun AppNavigator(
    fusedLocationClient: FusedLocationProviderClient,
    authViewModel: AuthViewModel,
    orderViewModel: OrderViewModel,
    chatViewModel: ChatViewModel,
    meterViewModel: MeterViewModel,
    restoredFromSystem: Boolean = false
) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
    val initialDestination = rememberSaveable {
        AppResumeStatePolicy.resolveInitialDestination(context, prefs)
    }
    val skipStartupIntro = rememberSaveable(restoredFromSystem) {
        AppResumeStatePolicy.shouldSkipStartupIntro(prefs, restoredFromSystem)
    }
    val fastResume = remember(restoredFromSystem) {
        AppResumeStatePolicy.shouldFastResume(prefs, restoredFromSystem)
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: initialDestination

    LaunchedEffect(navBackStackEntry?.id, currentRoute) {
        if (Log.isLoggable("AppNavBackStack", Log.DEBUG)) {
            Log.w(
                "AppNavBackStack",
                "app=callme restored=$restoredFromSystem start=$initialDestination route=$currentRoute stack=[${navController.debugBackStackRoutes()}]"
            )
        }
    }

    var navigationGateRoute by remember { mutableStateOf("") }
    var navigationGateAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(currentRoute) { navigationGateRoute = "" }

    val safeNavigate: (String) -> Unit = { route ->
        val now = System.currentTimeMillis()
        val duplicateTap = navigationGateRoute == route && now - navigationGateAt < 1_000L
        if (!duplicateTap && currentRoute != route &&
            !currentRoute.startsWith(route.substringBefore("/"))
        ) {
            navigationGateRoute = route
            navigationGateAt = now
            runCatching { navController.navigate(route) { launchSingleTop = true } }
                .onFailure { navigationGateRoute = "" }
        }
    }

    val currentPhone by authViewModel.currentPhone.collectAsState()
    LaunchedEffect(currentPhone) {
        if (currentPhone.isNotEmpty()) {
            com.taxi.core.utils.AppVersionTracker.track(context, currentPhone)
        }
    }
    val rawUserAccount by authViewModel.currentUserAccount.collectAsState()
    LaunchedEffect(rawUserAccount?.role, currentRoute) {
        val resolvedRole = rawUserAccount?.role?.trim()?.takeIf { it.isNotBlank() }
        val savedRole = prefs.getString("USER_ROLE", "").orEmpty().trim()
        val isCustomer =
            resolvedRole.equals("Customer", ignoreCase = true) ||
                (resolvedRole == null &&
                    (prefs.getBoolean("CALLME_CUSTOMER_MODE", false) ||
                        savedRole.equals("Customer", ignoreCase = true)))

        if (isCustomer) {
            prefs.edit()
                .putBoolean("CALLME_CUSTOMER_MODE", true)
                .putString("USER_ROLE", "Customer")
                .apply()
        } else if (resolvedRole != null) {
            prefs.edit().putBoolean("CALLME_CUSTOMER_MODE", false).apply()
        }

        val customerRoute = CustomerRoutePolicy.isAllowedForCustomer(currentRoute)

        if (isCustomer && !customerRoute && currentRoute != "SPLASH" && currentRoute != "LOGIN" &&
            currentRoute != "PERMISSION_INTRO" && currentRoute != "WELCOME") {
            navController.navigate("CUSTOMER_HOME") {
                popUpTo(currentRoute) { inclusive = true }
                launchSingleTop = true
            }
        }
    }
    val pendingChatNotificationTarget by NotificationTapRouteStore.target.collectAsState()
    LaunchedEffect(pendingChatNotificationTarget, currentPhone, rawUserAccount?.role) {
        val target = pendingChatNotificationTarget ?: return@LaunchedEffect
        if (currentPhone.isBlank() || rawUserAccount == null) return@LaunchedEffect
        val isStaff = CustomerRoutePolicy.isStaffRole(rawUserAccount?.role.orEmpty())
        val encoded = android.net.Uri.encode(target.channelId)
        val route = when (target.category) {
            "private_messages" -> "PRIVATE_CHAT_SCREEN_WITH_ID/$encoded"
            "support_chats" -> if (isStaff) "ADMIN_SUPPORT_CHAT_SCREEN/$encoded" else "CHAT_SCREEN"
            else -> ""
        }
        if (route.isNotBlank()) navController.navigate(route) { launchSingleTop = true }
        NotificationTapRouteStore.consume(target.nonce)
    }

    val currentProfile by authViewModel.currentProfile.collectAsState()

    LaunchedEffect(currentPhone, rawUserAccount?.userId) {
        val account = rawUserAccount
        if (account != null && currentPhone.isNotBlank()) {
            AppSyncCoordinator.markSessionReady(
                account.userId.ifBlank { currentPhone }
            )
            // onNewToken() is not enough: Firebase can issue a token before login,
            // when there is no saved phone yet. Re-sync the CURRENT token whenever
            // an authenticated session is hydrated so T-30 and all targeted pushes
            // always have a current UserAccount.fcmToken.
            com.christayza.pickuptaxi.utils.FcmTokenSync.sync(
                context = context,
                phone = currentPhone
            )
        } else if (currentPhone.isBlank()) {
            AppSyncCoordinator.clearSessionIdentity()
        }
    }

    LaunchedEffect(currentPhone, rawUserAccount?.userId, rawUserAccount?.role) {
        val account = rawUserAccount
        if (account != null && currentPhone.isNotBlank()) {
            AppNotificationCenter.start(
                context = context,
                userId = account.userId,
                phone = currentPhone,
                role = account.role
            )
        } else {
            AppNotificationCenter.stop(clearItems = true)
        }
    }

    var realTimeBalance by remember { mutableIntStateOf(0) }
    var realTimeCash by remember { mutableIntStateOf(0) }
    val displayUserAccount = rawUserAccount?.copy(balance = realTimeBalance, cashWallet = realTimeCash)

    val allOrders by orderViewModel.allOrders.collectAsState()
    val allTrips by orderViewModel.allTrips.collectAsState()
    val allPrivateMessages by chatViewModel.privateMessages.collectAsState()
    // Reuse the already-loaded order set as the participant/channel authority for private-chat notifications.
    LaunchedEffect(allOrders, currentPhone, rawUserAccount?.userId, rawUserAccount?.role) {
        val uid = rawUserAccount?.userId.orEmpty().trim()
        val channels = allOrders.asSequence()
            .filter { order ->
                order.id.isNotBlank() && (
                    order.createdBy.trim() == currentPhone.trim() ||
                    order.acceptedBy.trim() == currentPhone.trim() ||
                    (uid.isNotBlank() && order.creatorId.trim() == uid) ||
                    (uid.isNotBlank() && order.acceptedById.trim() == uid)
                )
            }
            .map { it.id.trim() }
            .distinct()
            .toList()
        chatViewModel.updateActivePrivateChannels(channels)
        AppNotificationCenter.updateCustomerOrderScope(
            currentPhone,
            allOrders.filter { it.customerPortalOrder && it.createdBy.trim() == currentPhone.trim() }
                .map { it.id.trim() }.filter { it.isNotBlank() }.toSet()
        )
    }

    val allAdminMessages by chatViewModel.adminMessages.collectAsState()
    val allSupportMessages by chatViewModel.supportMessages.collectAsState()

    val activeTrackedOrderId by meterViewModel.activeTrackedOrderId.collectAsState()
    val isTripTracking by meterViewModel.isTracking.collectAsState()
    val tripReceiptData by meterViewModel.tripReceiptData.collectAsState()

    val currentLoc by LocationTracker.currentLocation.collectAsState()
    val currentLat = currentLoc?.latitude ?: 0.0
    val currentLng = currentLoc?.longitude ?: 0.0
    val currentBearing = currentLoc?.takeIf { it.hasBearing() }?.bearing ?: 0f

    var orderDialogData by remember { mutableStateOf<RideOrder?>(null) }
    var acceptedOrderData by remember { mutableStateOf<RideOrder?>(null) }
    var privateChatOrderId by remember { mutableStateOf("") }
    val bannerSessionEpoch by com.christayza.pickuptaxi.utils.SessionEventGate.sessionEpoch.collectAsState()
    var globalBanners by remember(bannerSessionEpoch) { mutableStateOf<List<BannerStackItem>>(emptyList()) }
    var nextBannerId by remember(bannerSessionEpoch) { mutableLongStateOf(1L) }
    var lastConsumedSharedBannerId by remember(bannerSessionEpoch) { mutableLongStateOf(0L) }
    val enqueueGlobalBanner: (String) -> Unit = { rawMessage ->
        if (bannerSessionEpoch.isNotBlank() && rawMessage.isNotBlank()) {
            val nowMs = SystemClock.elapsedRealtime()
            val id = nextBannerId++
            globalBanners = BannerStackPolicy.enqueue(globalBanners, rawMessage, nowMs, id)
        }
    }
    // Service-originated Fake Order acceptance must enter the same local vertical stack
    // rendered by AppOverlays/BannerOverlay on the main Driver navigation host.
    val customerBannerRole = rawUserAccount?.role?.trim()?.takeIf { it.isNotBlank() }
        ?: prefs.getString("USER_ROLE", "").orEmpty()
    val isCustomerBannerAccount = customerBannerRole.equals("Customer", ignoreCase = true)
    LaunchedEffect(bannerSessionEpoch, isCustomerBannerAccount) {
        if (bannerSessionEpoch.isBlank()) return@LaunchedEffect
        GlobalChatListener.bannerEvents.collect { event ->
            if (event.id <= lastConsumedSharedBannerId) return@collect
            if (event.epoch != bannerSessionEpoch) return@collect
            if (isCustomerBannerAccount && !event.isChat) return@collect
            val nowMs = SystemClock.elapsedRealtime()
            val remainingMs = event.expiresAtElapsedMs - nowMs
            if (remainingMs <= 0L) return@collect
            lastConsumedSharedBannerId = event.id
            val id = nextBannerId++
            globalBanners = BannerStackPolicy.enqueue(
                current = globalBanners,
                rawMessage = event.message,
                nowMs = nowMs,
                nextId = id,
                ttlMs = remainingMs
            )
        }
    }
    val isSuperAdmin = rawUserAccount?.role.equals(
        "SuperAdmin",
        ignoreCase = true
    )

    val ignoredOrderIds = remember(bannerSessionEpoch) { androidx.compose.runtime.mutableStateListOf<String>() }
    val smartOfferRevision by SmartDispatchOfferStore.visibilityRevision.collectAsState()
    var isGpsEnabled by remember { mutableStateOf(checkGpsEnabled(context)) }
    val appStartTime = remember(bannerSessionEpoch) { com.christayza.pickuptaxi.utils.ServerClock.now() }
    val offlineOwnerKey = rawUserAccount?.userId?.takeIf { it.isNotBlank() } ?: currentPhone
    var isOfflineMode by remember(offlineOwnerKey) {
        mutableStateOf(DriverAvailability.isOfflineFor(context, offlineOwnerKey))
    }
    com.christayza.pickuptaxi.core.backend.DispatchOfferRealtimeEffect(
        userId = rawUserAccount?.userId.orEmpty(),
        offline = isOfflineMode
    )

    val assignedCustomerRideId = allOrders.firstOrNull { order ->
        order.customerPortalOrder && order.acceptedBy.trim() == currentPhone.trim() && currentPhone.isNotBlank() &&
            order.acceptedById.trim() == rawUserAccount?.userId.orEmpty().trim() && !order.iceOrder &&
            CustomerLifecycleEventPolicy.isAssignedRideStatus(order.status)
    }?.id.orEmpty()
    LaunchedEffect(currentPhone, rawUserAccount?.role, isOfflineMode, isTripTracking, assignedCustomerRideId) {
        ActiveDriverPresenceManager.updateAssignedCustomerRide(assignedCustomerRideId, currentPhone)
        orderViewModel.toggleOfflineMode(isOfflineMode)
        DriverAvailability.setOfflineFor(context, offlineOwnerKey, isOfflineMode)
        ActiveDriverPresenceManager.updateSession(
            newPhone = currentPhone,
            role = rawUserAccount?.role.orEmpty(),
            isOffline = isOfflineMode,
            isTracking = isTripTracking
        )
        if (isOfflineMode) {
            orderDialogData = null
            IncomingOrderOverlayService.dismissAll(context)
        }
    }

    // Separate personal-thread and staff-inbox counts (computed off Main Thread in AppNavigatorSideEffects).
    var driverSupportUnreadCount by remember { mutableIntStateOf(0) }
    var unreadChatCount by remember { mutableIntStateOf(0) }
    var unreadAdminChatCount by remember { mutableIntStateOf(0) }
    var myOrdersUnreadCount by remember { mutableIntStateOf(0) }
    var privateUnreadCounts by remember { mutableStateOf(mapOf<String, Int>()) }

    // RideOrder Realtime is global in the legacy data plane, so it must NEVER be
    // allowed to bypass server-side DispatchOffer wave assignment. Creator keeps
    // seeing their own order; receivers see Smart orders only after their private
    // offer has been recovered from V39/FCM. Legacy orders are unchanged.
    val smartOfferProbeKey = remember(allOrders, currentPhone, rawUserAccount?.userId) {
        allOrders.asSequence()
            .filter { order ->
                order.dispatchRevision == 1 &&
                    order.status == "pending" && !order.iceOrder &&
                    order.createdBy != currentPhone &&
                    order.creatorId != rawUserAccount?.userId
            }
            .sortedBy { it.id }
            .joinToString("|") { "${it.id}:${it.dispatchWave}:${it.dispatchStartedAt}:${it.alertRevision}" }
    }
    // A recipient step updates dispatchStartedAt even within the same wave.
    // Restart immediately for each step so a late target can recover a lost FCM.
    // Keep visibility fail-closed, but repair transient session/network misses and later waves.
    LaunchedEffect(smartOfferProbeKey, currentPhone, rawUserAccount?.userId, isOfflineMode, smartOfferRevision) {
        if (!isOfflineMode && currentPhone.isNotBlank() && rawUserAccount != null && smartOfferProbeKey.isNotBlank()) {
            val ids = allOrders.filter { order ->
                order.dispatchRevision == 1 && order.status == "pending" && !order.iceOrder &&
                    order.createdBy != currentPhone && order.creatorId != rawUserAccount?.userId
            }.map { it.id }.distinct().take(100)

            if (ids.isNotEmpty()) {
                repeat(12) { attempt ->
                    val distanceIds = allOrders.filter { order ->
                        order.id in ids && order.dispatchType.equals("DISTANCE", ignoreCase = true) &&
                            !(SmartDispatchOfferStore.isOfferedForOrder(context, order) &&
                                SmartDispatchOfferStore.wave(context, order.id) == "GLOBAL")
                    }.map { it.id }.toSet()
                    val repeatedIds = allOrders.filter { order ->
                        order.id in ids && order.alertRevision >= 2 &&
                            (SmartDispatchOfferStore.isSequential(context, order.id) ||
                                !SmartDispatchOfferStore.isOffered(context, order.id))
                    }.map { it.id }.toSet()
                    val unresolved = ids.filterNot { SmartDispatchOfferStore.isOffered(context, it) }
                    val requested = ids.filter { it in distanceIds || it in repeatedIds || it in unresolved }
                    if (requested.isEmpty()) return@LaunchedEffect
                    SmartDispatchOfferStore.refreshFromBackend(context, requested)
                    if (distanceIds.isEmpty() && repeatedIds.isEmpty() && unresolved.none { !SmartDispatchOfferStore.isOffered(context, it) }) return@LaunchedEffect
                    kotlinx.coroutines.delay(if (attempt < 5) 5_000L else 10_000L)
                }
            }
        }
    }
    val activeOrders by remember(allOrders, currentPhone, rawUserAccount?.userId, isOfflineMode, smartOfferRevision) {
        derivedStateOf {
            if (isOfflineMode) emptyList() else allOrders.filter { order ->
                val ownOrder = order.createdBy == currentPhone ||
                    (rawUserAccount?.userId?.isNotBlank() == true && order.creatorId == rawUserAccount?.userId)
                val smartVisible = order.dispatchRevision != 1 || ownOrder ||
                    SmartDispatchOfferStore.isOfferedForOrder(context, order)
                order.status == "pending" && !order.iceOrder &&
                    (order.excludedDriverIds.contains(currentPhone) != true) && smartVisible
            }
        }
    }
    val iceOrders by remember(allOrders) { derivedStateOf { allOrders.filter { it.iceOrder } } }
    val adminHistoryOrders by remember(allOrders) { derivedStateOf { allOrders } }

    // Close a currently visible order immediately when realtime says it was
    // accepted, frozen, completed, cancelled, or otherwise became unavailable.
    LaunchedEffect(allOrders, orderDialogData?.id, smartOfferRevision) {
        val showing = orderDialogData ?: return@LaunchedEffect
        val latest = allOrders.firstOrNull { it.id == showing.id } ?: return@LaunchedEffect
        val status = latest.status.trim().lowercase()
        val ownOrder = latest.createdBy == currentPhone ||
            (rawUserAccount?.userId?.isNotBlank() == true && latest.creatorId == rawUserAccount?.userId)
        val smartVisible = latest.dispatchRevision != 1 || ownOrder ||
            SmartDispatchOfferStore.isOfferedForOrder(context, latest)
        val available = !latest.iceOrder && status in ORDER_POPUP_ACTIVE_STATUSES && smartVisible
        if (!available) {
            val showingIgnoreKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(showing)
            if (smartVisible && showingIgnoreKey !in ignoredOrderIds) ignoredOrderIds.add(showingIgnoreKey)
            orderDialogData = null
            IncomingOrderOverlayService.dismiss(context, showing.id)
        } else if (latest != showing) {
            orderDialogData = latest
        }
    }

    // Realtime/allOrders is the instant close path. Keep only a slow per-dialog
    // recovery check for a deleted row or a temporarily disconnected socket.
    LaunchedEffect(orderDialogData?.id) {
        val showingDialog = orderDialogData ?: return@LaunchedEffect
        val orderId = showingDialog.id
        val showingIgnoreKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(showingDialog)
        while (true) {
            val available = withContext(Dispatchers.IO) {
                try {
                    val document = AppwriteClient.databases.getDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ORDERS,
                        documentId = orderId
                    )
                    val status = document.data["status"]?.toString().orEmpty().lowercase().ifBlank { "pending" }
                    val frozen = document.data["iceOrder"] as? Boolean ?: false
                    !frozen && status in ORDER_POPUP_ACTIVE_STATUSES
                } catch (error: Exception) {
                    val message = error.message.orEmpty().lowercase()
                    if (message.contains("404") || message.contains("not found")) false else null
                }
            }
            if (available == false) {
                if (showingIgnoreKey !in ignoredOrderIds) ignoredOrderIds.add(showingIgnoreKey)
                orderDialogData = null
                IncomingOrderOverlayService.dismiss(context, orderId)
                break
            }
            delay(ORDER_POPUP_STATUS_POLL_MS)
        }
    }

    // Execute Side Effects
    AppNavigatorSideEffects(
        context = context, prefs = prefs, navController = navController, currentRoute = currentRoute,
        navBackStackEntry = navBackStackEntry, fastResume = fastResume,
        restoredFromSystem = restoredFromSystem, initialDestination = initialDestination,
        authViewModel = authViewModel, chatViewModel = chatViewModel, meterViewModel = meterViewModel,
        currentPhone = currentPhone, isOfflineMode = isOfflineMode, rawUserAccount = rawUserAccount, allOrders = allOrders,
        allAdminMessages = allAdminMessages, allSupportMessages = allSupportMessages, allPrivateMessages = allPrivateMessages,
        privateChatOrderId = privateChatOrderId, acceptedOrderData = acceptedOrderData,
        activeTrackedOrderId = activeTrackedOrderId ?: "",
        onUpdateBalance = { b, c -> realTimeBalance = b; realTimeCash = c },
        onBannerMsg = enqueueGlobalBanner,
        onUpdateUnreadCounts = { chat, admin, myOrders, privateCounts, driverSupport ->
            unreadChatCount = chat; unreadAdminChatCount = admin; myOrdersUnreadCount = myOrders; privateUnreadCounts = privateCounts; driverSupportUnreadCount = driverSupport
        },
        onClearAcceptedOrder = { acceptedOrderData = null },
        onGpsChanged = { isGpsEnabled = it },
        onScreenOn = { orderViewModel.refreshAll("SCREEN_ON") }
    )

    LaunchedEffect(isSuperAdmin) {
        RegistrationAlertCoordinator.init(context)
        RegistrationAlertCoordinator.setSuperAdminActive(
            isSuperAdmin
        )
        if (!isSuperAdmin) return@LaunchedEffect

        RegistrationAlertCoordinator.alerts.collect { alert ->
            val text = if (alert.count > 1) {
                "[Registration] ${alert.count} ယောက် Register request အသစ်ဝင်လာပါသည်"
            } else {
                val identity = alert.phone.ifBlank { alert.name }
                "[Registration] ${alert.name} ($identity) Register လုပ်ထားပါသည်"
            }
            if (!isOfflineMode) {
                enqueueGlobalBanner(text)
                playNotificationSound(context)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            RegistrationAlertCoordinator.setSuperAdminActive(false)
        }
    }

    val customerRegistrationStaff = rawUserAccount?.role
        ?.trim()
        ?.lowercase() in setOf("superadmin", "super admin", "admin", "monitor")

    LaunchedEffect(customerRegistrationStaff) {
        if (!customerRegistrationStaff) return@LaunchedEffect
        com.taxi.core.utils.CustomerRegistrationAlertCoordinator.alerts.collect { alert ->
            if (!isOfflineMode) {
                val identity = alert.userId.ifBlank { alert.phone }
                enqueueGlobalBanner("[Registration] Customer အသစ် • ${alert.name} ($identity)")
                playNotificationSound(context)
            }
        }
    }

    LaunchedEffect(globalBanners, bannerSessionEpoch) {
        val delayMs = BannerStackPolicy.nextExpiryDelayMs(globalBanners, SystemClock.elapsedRealtime())
            ?: return@LaunchedEffect
        if (delayMs > 0L) delay(delayMs)
        globalBanners = BannerStackPolicy.pruneExpired(globalBanners, SystemClock.elapsedRealtime())
    }

    LaunchedEffect(currentPhone, displayUserAccount?.userId) {
        if (currentPhone.isNotBlank() && displayUserAccount != null) {
            com.christayza.pickuptaxi.feature.announcement.runtime.AnnouncementRuntime.start(context)
            com.christayza.pickuptaxi.feature.announcement.runtime.AnnouncementRuntime.catchUp(context)
        }
    }

    LaunchedEffect(Unit) {
        com.christayza.pickuptaxi.feature.ticker.TickerBannerRepository.start(context)
    }

    val tickerState by com.christayza.pickuptaxi.feature.ticker.TickerBannerRepository.state.collectAsState()
    val showTickerBanner = com.taxi.core.feature.ticker.TickerBannerPolicy.isVisible(tickerState)

    Column(modifier = Modifier.fillMaxSize().background(BackgroundColor)) {
        if (showTickerBanner) {
            com.taxi.core.feature.ticker.TickerBanner(
                text = tickerState.text,
                containerColor = com.christayza.pickuptaxi.ui.screens.settings.CallMeTickerColors.containerColor(),
                contentColor = com.christayza.pickuptaxi.ui.screens.settings.CallMeTickerColors.contentColor(),
                accentColor = com.christayza.pickuptaxi.ui.screens.settings.CallMeTickerColors.accentColor(),
                applyStatusBarPadding = true
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(
                    if (showTickerBanner) Modifier.consumeWindowInsets(WindowInsets.statusBars)
                    else Modifier
                )
        ) {
            if (!isGpsEnabled && currentRoute !in setOf("SPLASH", "PERMISSION_INTRO", "WELCOME", "LOGIN", "REGISTRATION_TERMS", "GUIDE_TERMS", "REGISTER", "CHANGE_PASSWORD")) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("GPS ပိတ်နေပါသည်", fontWeight = FontWeight.Bold, color = Color.Red) },
                text = { Text("Call Me Taxi အသုံးပြုရန် Location (GPS) ဖွင့်ပေးရန် လိုအပ်ပါသည်။ ကျေးဇူးပြု၍ ယခုပဲ သွားဖွင့်ပါ။") },
                confirmButton = {
                    Button(onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }, colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)) { Text("GPS သွားဖွင့်မည်", color = SecondaryColor) }
                },
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
            )
        }

        AppNavGraph(
            navController = navController, context = context, prefs = prefs, fusedLocationClient = fusedLocationClient,
            authViewModel = authViewModel, orderViewModel = orderViewModel, meterViewModel = meterViewModel,
            currentRoute = currentRoute, safeNavigate = safeNavigate, currentPhone = currentPhone,
            displayUserAccount = displayUserAccount, currentProfile = currentProfile, allOrders = allOrders,
            allTrips = allTrips, activeOrders = activeOrders, iceOrders = iceOrders, adminHistoryOrders = adminHistoryOrders,
            allPrivateMessages = allPrivateMessages, unreadChatCount = unreadChatCount, driverSupportUnreadCount = driverSupportUnreadCount, unreadAdminChatCount = unreadAdminChatCount,
            myOrdersUnreadCount = myOrdersUnreadCount, privateUnreadCounts = privateUnreadCounts,
            isOfflineMode = isOfflineMode, onToggleOffline = {
                isOfflineMode = !isOfflineMode
                DriverAvailability.setOfflineFor(context, offlineOwnerKey, isOfflineMode)
                orderViewModel.toggleOfflineMode(isOfflineMode)
                if (isOfflineMode) {
                    orderDialogData = null
                    IncomingOrderOverlayService.dismissAll(context)
                }
                if (isOfflineMode) Toast.makeText(context, "Offline မုဒ် ဖွင့်ထားပါသည်။", Toast.LENGTH_SHORT).show()
                else Toast.makeText(context, "Online ဖြစ်ပါပြီ။", Toast.LENGTH_SHORT).show()
            },
            handleRefresh = { orderViewModel.refreshAll("MANUAL_BUTTON") },
            setOrderDialogData = { orderDialogData = it },
            privateChatOrderId = privateChatOrderId,
            setPrivateChatOrderId = { privateChatOrderId = it },
            globalBannerMsg = globalBanners.lastOrNull()?.message, activeTrackedOrderId = activeTrackedOrderId ?: "",
            currentLat = currentLat, currentLng = currentLng, currentBearing = currentBearing,
            startDestination = initialDestination
        )

        val reconnectingBanner by authViewModel.reconnectingBanner.collectAsState()
        val signInRequiredForBanner by authViewModel.signInRequired.collectAsState()
        val showReconnectingBanner = com.taxi.core.session.SessionReconnectPolicy.shouldShowReconnectingBanner(
            hasSavedLogin = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().isNotBlank(),
            sessionGateActive = bannerSessionEpoch.isNotBlank(),
            hasSignInRequired = signInRequiredForBanner != null,
            transientRestoreFailure = reconnectingBanner,
            currentRoute = currentRoute
        )

        AppOverlays(
            context = context, currentPhone = currentPhone, displayUserAccount = displayUserAccount,
            currentProfile = currentProfile, activeOrders = activeOrders, ignoredOrderIds = ignoredOrderIds,
            appStartTime = appStartTime, globalBanners = globalBanners, orderDialogData = orderDialogData,
            setOrderDialogData = { orderDialogData = it }, acceptedOrderData = acceptedOrderData,
            setAcceptedOrderData = { acceptedOrderData = it }, tripReceiptData = tripReceiptData,
            clearTripReceipt = { meterViewModel.clearTripReceipt() }, orderViewModel = orderViewModel,
            currentLat = currentLat, currentLng = currentLng, onNavigate = { route -> navController.navigate(route) },
            showReconnectingBanner = showReconnectingBanner,
            onRetryReconnect = {
                val savedPhone = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
                if (savedPhone.isNotEmpty()) {
                    val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
                    authViewModel.loginUser(savedPhone, deviceId)
                }
            }
        )

        // Top-most cold-start presentation layer. Skipped when a stored login
        // exists or when restoring from system state.
        StartupIntroOverlay(skipIntro = skipStartupIntro)
        }
    }
}

@SuppressLint("RestrictedApi")
private fun androidx.navigation.NavHostController.debugBackStackRoutes(): String =
    currentBackStack.value.mapNotNull { it.destination.route }.joinToString(" -> ")

private val ORDER_POPUP_ACTIVE_STATUSES = setOf("pending", "available", "active", "new")
private const val ORDER_POPUP_STATUS_POLL_MS = 10_000L
