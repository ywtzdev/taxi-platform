package com.chris.mingalarpar.navigation

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp

import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppNotificationCenter
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.DriverAvailability
import com.chris.mingalarpar.utils.SubagentGoPolicy
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.chris.mingalarpar.services.IncomingOrderOverlayService
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.chris.mingalarpar.utils.LocationTracker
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.screens.auth.StartupIntroOverlay
import com.chris.mingalarpar.utils.RegistrationAlertCoordinator
import com.chris.mingalarpar.utils.checkGpsEnabled
import com.chris.mingalarpar.utils.playNotificationSound
import com.chris.mingalarpar.viewmodels.AuthViewModel
import com.chris.mingalarpar.viewmodels.ChatViewModel
import com.chris.mingalarpar.viewmodels.OrderViewModel
import com.chris.mingalarpar.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.FusedLocationProviderClient

@Composable
fun AppNavigator(
    fusedLocationClient: FusedLocationProviderClient,
    authViewModel: AuthViewModel,
    orderViewModel: OrderViewModel,
    chatViewModel: ChatViewModel,
    meterViewModel: MeterViewModel,
    onStartupIntroVisibilityChanged: (Boolean) -> Unit = {},
    restoredFromSystem: Boolean = false
) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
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
                "app=mingalarpar restored=$restoredFromSystem start=$initialDestination route=$currentRoute stack=[${navController.debugBackStackRoutes()}]"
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
    // Customer role cannot fall through to Driver/staff navigation after restore.
    LaunchedEffect(rawUserAccount?.role, currentRoute) {
        val customer = rawUserAccount?.role.equals("Customer", true) ||
            (rawUserAccount == null && prefs.getBoolean("CALLME_CUSTOMER_MODE", false))
        val allowed = currentRoute.startsWith("CUSTOMER_") ||
            currentRoute.startsWith("PRIVATE_CHAT_SCREEN") ||
            currentRoute in setOf("SPLASH", "LOGIN", "PERMISSION_INTRO", "WELCOME", "ACCOUNT_TYPE", "NOTIFICATION_CENTER", "CHAT_SCREEN", "TOP_UP_SCREEN")
        if (customer && !allowed) runCatching {
            navController.navigate("CUSTOMER_HOME") {
                popUpTo(currentRoute) { inclusive = true }; launchSingleTop = true
            }
        }
    }
    val pendingChatNotificationTarget by NotificationTapRouteStore.target.collectAsState()
    LaunchedEffect(pendingChatNotificationTarget, currentPhone, rawUserAccount?.role, currentRoute) {
        val target = pendingChatNotificationTarget ?: return@LaunchedEffect
        if (currentRoute == "LOGIN" || currentRoute == "WELCOME") {
            NotificationTapRouteStore.clear()
            return@LaunchedEffect
        }
        if (currentPhone.isBlank() || rawUserAccount == null) return@LaunchedEffect
        if (currentRoute == "SPLASH" || currentRoute == "PERMISSION_INTRO") return@LaunchedEffect
        val role = rawUserAccount?.role.orEmpty().trim().lowercase().replace(" ", "")
        val isStaff = role in setOf("superadmin", "admin", "monitor", "moderator")
        val encoded = android.net.Uri.encode(target.channelId)
        val route = when (target.category) {
            "private_messages" -> "PRIVATE_CHAT_SCREEN_WITH_ID/$encoded"
            "support_chats" -> if (isStaff) "ADMIN_SUPPORT_CHAT_SCREEN/$encoded" else "CHAT_SCREEN"
            else -> ""
        }
        if (route.isNotBlank()) runCatching { navController.navigate(route) { launchSingleTop = true } }
        NotificationTapRouteStore.consume(target.nonce)
    }

    val currentProfile by authViewModel.currentProfile.collectAsState()

    val announcementLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val announcementEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    DisposableEffect(announcementEpoch, currentPhone, rawUserAccount?.userId, rawUserAccount?.role, announcementLifecycleOwner) {
        val canHearAnnouncements = announcementEpoch.isNotBlank() &&
            currentPhone.isNotBlank() &&
            rawUserAccount != null &&
            !rawUserAccount!!.role.equals("Customer", ignoreCase = true)
        if (canHearAnnouncements) {
            com.chris.mingalarpar.feature.announcement.runtime.AnnouncementRuntime.start(context)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START && canHearAnnouncements) {
                com.chris.mingalarpar.feature.announcement.runtime.AnnouncementRuntime.catchUp(context)
            }
        }
        announcementLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            announcementLifecycleOwner.lifecycle.removeObserver(observer)
            com.chris.mingalarpar.feature.announcement.runtime.AnnouncementRuntime.stop(context)
        }
    }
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
            com.chris.mingalarpar.utils.FcmTokenSync.sync(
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

    var realTimeBalance by remember(rawUserAccount?.userId) { mutableStateOf<Int?>(null) }
    var realTimeCash by remember(rawUserAccount?.userId) { mutableStateOf<Int?>(null) }
    val displayUserAccount = rawUserAccount?.let { account ->
        account.copy(balance = realTimeBalance ?: account.balance, cashWallet = realTimeCash ?: account.cashWallet)
    }

    val allOrders by orderViewModel.allOrders.collectAsState()
    val allTrips by orderViewModel.allTrips.collectAsState()
    LaunchedEffect(allOrders, currentPhone, rawUserAccount?.role) {
        if (rawUserAccount?.role.equals("Customer", true)) {
            AppNotificationCenter.updateCustomerOrderScope(currentPhone,
                allOrders.filter { it.customerPortalOrder && it.createdBy.trim() == currentPhone.trim() }
                    .map { it.id.trim() }.filter { it.isNotBlank() }.toSet())
        }
    }
    val allPrivateMessages by chatViewModel.privateMessages.collectAsState()
    val allAdminMessages by chatViewModel.adminMessages.collectAsState()
    val allSupportMessages by chatViewModel.supportMessages.collectAsState()

    val activeTrackedOrderId by meterViewModel.activeTrackedOrderId.collectAsState()
    val isTripTracking by meterViewModel.isTracking.collectAsState()
    val tripReceiptData by meterViewModel.tripReceiptData.collectAsState()

    val sosEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    var orderDialogData by remember(sosEpoch) { mutableStateOf<RideOrder?>(null) }
    var acceptedOrderData by remember(sosEpoch) { mutableStateOf<RideOrder?>(null) }
    var privateChatOrderId by remember(sosEpoch) { mutableStateOf("") }
    var globalBannerMsg by remember(sosEpoch) { mutableStateOf<String?>(null) }
    val sosAlert by com.chris.mingalarpar.utils.SosRedAlert.alert.collectAsState()
    LaunchedEffect(sosEpoch, rawUserAccount?.role) {
        com.chris.mingalarpar.utils.SosRedAlert.reconcile(context)
    }
    val isSuperAdmin = rawUserAccount?.role.equals(
        "SuperAdmin",
        ignoreCase = true
    )

    val ignoredOrderIds = remember(sosEpoch) { androidx.compose.runtime.mutableStateListOf<String>() }
    val smartOfferRevision by SmartDispatchOfferStore.visibilityRevision.collectAsState()
    var isGpsEnabled by remember { mutableStateOf(checkGpsEnabled(context)) }
    val appStartTime = remember(sosEpoch) { com.chris.mingalarpar.utils.ServerClock.now() }
    val offlineOwnerKey = rawUserAccount?.userId?.takeIf { it.isNotBlank() } ?: currentPhone
    var isOfflineMode by remember(offlineOwnerKey) {
        mutableStateOf(DriverAvailability.isOfflineFor(context, offlineOwnerKey))
    }
    com.chris.mingalarpar.core.backend.DispatchOfferRealtimeEffect(rawUserAccount?.userId.orEmpty(),isOfflineMode)

    val assignedCustomerRideId = allOrders.firstOrNull { order ->
        order.customerPortalOrder && currentPhone.isNotBlank() &&
            order.acceptedBy.trim() == currentPhone.trim() &&
            order.acceptedById.trim() == rawUserAccount?.userId.orEmpty().trim() &&
            !order.iceOrder && CustomerLifecycleEventPolicy.isAssignedRideStatus(order.status)
    }?.id.orEmpty()
    LaunchedEffect(assignedCustomerRideId, currentPhone) {
        ActiveDriverPresenceManager.updateAssignedCustomerRide(assignedCustomerRideId, currentPhone)
    }
    LaunchedEffect(currentPhone, rawUserAccount?.role, isOfflineMode, isTripTracking) {
        orderViewModel.toggleOfflineMode(isOfflineMode)
        DriverAvailability.setOfflineFor(context, offlineOwnerKey, isOfflineMode)
        ActiveDriverPresenceManager.updateSession(
            newPhone = currentPhone,
            role = rawUserAccount?.role ?: "Driver",
            isOffline = isOfflineMode,
            isTracking = isTripTracking
        )
        if (isOfflineMode) {
            orderDialogData = null
            IncomingOrderOverlayService.dismissAll(context)
        }
    }

    var unreadChatCount by remember { mutableIntStateOf(0) }
    var unreadAdminChatCount by remember { mutableIntStateOf(0) }
    var myOrdersUnreadCount by remember { mutableIntStateOf(0) }
    var privateUnreadCounts by remember { mutableStateOf(mapOf<String, Int>()) }

    // AppNavigator.globalBannerMsg is the visible in-app banner source. Route BOTH
    // authoritative RideOrder freeze transitions and legacy FREEZE_NOTI fallbacks
    // through this one callback, so a freeze can neither disappear on a dead state
    // holder nor display twice.
    val freezeBannerSeenAt = remember(currentPhone, rawUserAccount?.userId) {
        mutableMapOf<String, Long>()
    }
    fun showFrozenBanner(orderDisplayId: String, creatorPhone: String) {
        if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(sosEpoch)) return
        val frozenId = OrderDisplayId.fromLegacyEventToken(orderDisplayId)
        val now = System.currentTimeMillis()
        val cutoff = now - SubagentGoPolicy.FREEZE_BANNER_DEDUPE_MS
        freezeBannerSeenAt.entries.removeAll { it.value < cutoff }
        val previous = freezeBannerSeenAt[frozenId]
        if (previous != null && now - previous < SubagentGoPolicy.FREEZE_BANNER_DEDUPE_MS) return
        freezeBannerSeenAt[frozenId] = now
        globalBannerMsg = if (currentPhone == creatorPhone) {
            "❄️ သင့် $frozenId ရေခဲသွားပါပြီ။"
        } else {
            "❄️ $frozenId ရေခဲသွားပါပြီ။"
        }
    }

    var frozenSnapshotPrimed by remember(currentPhone, rawUserAccount?.userId) {
        mutableStateOf(false)
    }
    var previousFrozenByOrder by remember(currentPhone, rawUserAccount?.userId) {
        mutableStateOf<Map<String, Boolean>>(emptyMap())
    }
    LaunchedEffect(allOrders, currentPhone, rawUserAccount?.userId) {
        if (!frozenSnapshotPrimed && allOrders.isEmpty()) return@LaunchedEffect

        val currentFrozen = allOrders.associate { order ->
            order.id to SubagentGoPolicy.isFrozen(order.status, order.iceOrder)
        }

        if (frozenSnapshotPrimed) {
            allOrders.forEach { order ->
                val wasFrozen = previousFrozenByOrder[order.id] == true
                val isFrozen = currentFrozen[order.id] == true
                if (!wasFrozen && isFrozen) {
                    showFrozenBanner(
                        orderDisplayId = OrderDisplayId.forOrder(order),
                        creatorPhone = order.createdBy
                    )
                }
            }
        } else {
            frozenSnapshotPrimed = true
        }

        previousFrozenByOrder = currentFrozen
    }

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
            .joinToString("|") { "${it.id}:${it.dispatchWave}" }
    }
    // Keep visibility fail-closed, but repair transient session/network misses and later waves.
    LaunchedEffect(smartOfferProbeKey, currentPhone, rawUserAccount?.userId, isOfflineMode) {
        if (!isOfflineMode && currentPhone.isNotBlank() && rawUserAccount != null && smartOfferProbeKey.isNotBlank()) {
            val ids = allOrders.filter { order ->
                order.dispatchRevision == 1 && order.status == "pending" && !order.iceOrder &&
                    order.createdBy != currentPhone && order.creatorId != rawUserAccount?.userId
            }.map { it.id }.distinct().take(100)

            if (ids.isNotEmpty()) {
                repeat(12) { attempt ->
                    val unresolved = ids.filterNot { SmartDispatchOfferStore.isOffered(context, it) }
                    if (unresolved.isEmpty()) return@LaunchedEffect
                    SmartDispatchOfferStore.refreshFromBackend(context, unresolved)
                    if (unresolved.none { !SmartDispatchOfferStore.isOffered(context, it) }) return@LaunchedEffect
                    kotlinx.coroutines.delay(if (attempt < 5) 5_000L else 10_000L)
                }
            }
        }
    }
    // Current Orders now uses the SAME per-user DispatchOffer truth as popup/audio/
    // animated-button visibility for every Smart dispatch type. A RideOrder realtime
    // row alone can never bypass STAFF 30s, distance waves, exclusions or recipient
    // assignment. Creator keeps seeing their own order; receivers require an offer.
    val activeOrders by remember(
        allOrders,
        currentPhone,
        rawUserAccount?.userId,
        rawUserAccount?.role,
        isOfflineMode,
        smartOfferRevision
    ) {
        derivedStateOf {
            allOrders.filter { order ->
                val pendingAndUntaken = order.status.trim().lowercase() == "pending" &&
                    !order.iceOrder && order.acceptedBy.isBlank() && order.acceptedById.isBlank()
                if (!pendingAndUntaken) return@filter false

                val currentUserId = rawUserAccount?.userId.orEmpty()
                val explicitlyExcluded = order.excludedDriverIds.any { excluded ->
                    excluded == currentPhone || (currentUserId.isNotBlank() && excluded == currentUserId)
                }
                if (explicitlyExcluded) return@filter false

                val ownOrder =
                    order.createdBy == currentPhone ||
                        (currentUserId.isNotBlank() && order.creatorId == currentUserId)
                val hasDurableOffer = SmartDispatchOfferStore.isOffered(context, order.id)

                SubagentGoPolicy.smartCurrentOrderVisible(
                    dispatchRevision = order.dispatchRevision,
                    ownOrder = ownOrder,
                    isOffline = isOfflineMode,
                    hasDurableOffer = hasDurableOffer
                )
            }
        }
    }
    val iceOrders by remember(allOrders) { derivedStateOf { allOrders.filter { it.iceOrder } } }
    val adminHistoryOrders by remember(allOrders) { derivedStateOf { allOrders } }

    // Close a currently visible order immediately when realtime says it was
    // accepted, frozen, completed, cancelled, or otherwise became unavailable.
    LaunchedEffect(allOrders, orderDialogData?.id) {
        val showing = orderDialogData ?: return@LaunchedEffect
        val latest = allOrders.firstOrNull { it.id == showing.id } ?: return@LaunchedEffect
        val status = latest.status.trim().lowercase()
        val available = !latest.iceOrder && status in ORDER_POPUP_ACTIVE_STATUSES
        if (!available) {
            if (showing.id !in ignoredOrderIds) ignoredOrderIds.add(showing.id)
            orderDialogData = null
            IncomingOrderOverlayService.dismiss(context, showing.id)
        } else if (latest != showing) {
            orderDialogData = latest
        }
    }

    // Realtime/allOrders is the instant close path. Keep only a slow per-dialog
    // recovery check for a deleted row or a temporarily disconnected socket.
    LaunchedEffect(orderDialogData?.id) {
        val orderId = orderDialogData?.id ?: return@LaunchedEffect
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
                if (orderId !in ignoredOrderIds) ignoredOrderIds.add(orderId)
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
        onBannerMsg = { message ->
            if (com.chris.mingalarpar.utils.SessionEventGate.isCurrent(sosEpoch)) {
                globalBannerMsg = message
            }
        },
        onFreezeBanner = { orderDisplayId, creatorPhone ->
            showFrozenBanner(orderDisplayId, creatorPhone)
        },
        onUpdateUnreadCounts = { chat, admin, myOrders, privateCounts ->
            unreadChatCount = chat; unreadAdminChatCount = admin; myOrdersUnreadCount = myOrders; privateUnreadCounts = privateCounts
        },
        onClearAcceptedOrder = { acceptedOrderData = null },
        onGpsChanged = { isGpsEnabled = it },
        onScreenOn = { orderViewModel.refreshAll("SCREEN_ON") }
    )
    // SOS remains visible until acknowledged; native notification owns its audio lifetime.

    val receivesRegistrationAlerts =
        isSuperAdmin ||
            rawUserAccount?.role.orEmpty().trim().equals("Admin", ignoreCase = true) ||
            rawUserAccount?.role.orEmpty().trim().equals("Monitor", ignoreCase = true)

    LaunchedEffect(receivesRegistrationAlerts, sosEpoch) {
        RegistrationAlertCoordinator.init(context)
        RegistrationAlertCoordinator.setSuperAdminActive(
            receivesRegistrationAlerts
        )
        if (!receivesRegistrationAlerts) return@LaunchedEffect

        RegistrationAlertCoordinator.alerts.collect { alert ->
            val text = if (alert.count > 1) {
                "[Registration] ${alert.count} ယောက် Register request အသစ်ဝင်လာပါသည်"
            } else {
                val identity = alert.phone.ifBlank { alert.name }
                "[Registration] ${alert.name} ($identity) Register လုပ်ထားပါသည်"
            }
            if (!isOfflineMode && com.chris.mingalarpar.utils.SessionEventGate.isCurrent(sosEpoch)) {
                globalBannerMsg = text
                playNotificationSound(context)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            RegistrationAlertCoordinator.setSuperAdminActive(false)
        }
    }

    val customerRegistrationStaff = rawUserAccount?.role?.trim()?.lowercase() in
        setOf("superadmin", "super admin", "admin", "monitor")
    LaunchedEffect(customerRegistrationStaff, sosEpoch) {
        if (!customerRegistrationStaff || !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(sosEpoch)) return@LaunchedEffect
        com.taxi.core.utils.CustomerRegistrationAlertCoordinator.alerts.collect { alert ->
            if (!isOfflineMode && com.chris.mingalarpar.utils.SessionEventGate.isCurrent(sosEpoch)) {
                val identity = alert.userId.ifBlank { alert.phone }
                globalBannerMsg = "[Registration] Customer အသစ် • ${alert.name} ($identity)"
                playNotificationSound(context)
            }
        }
    }

    LaunchedEffect(globalBannerMsg, sosEpoch) {
        if (globalBannerMsg != null) { delay(3500); globalBannerMsg = null }
    }

    LaunchedEffect(Unit) {
        com.chris.mingalarpar.feature.ticker.TickerBannerRepository.start(context)
    }

    val tickerState by com.chris.mingalarpar.feature.ticker.TickerBannerRepository.state.collectAsState()
    val showTickerBanner = com.taxi.core.feature.ticker.TickerBannerPolicy.isVisible(tickerState)

    com.chris.mingalarpar.ui.theme.MingalarCustomerTheme(
        enabled = displayUserAccount?.role.equals("Customer", ignoreCase = true) ||
            currentRoute == "CUSTOMER_REGISTER" || currentRoute == "ACCOUNT_TYPE"
    ) {
    Column(modifier = Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background)) {
        if (showTickerBanner) {
            com.taxi.core.feature.ticker.TickerBanner(
                text = tickerState.text,
                containerColor = com.chris.mingalarpar.ui.screens.settings.MingalarparTickerColors.containerColor(),
                contentColor = com.chris.mingalarpar.ui.screens.settings.MingalarparTickerColors.contentColor(),
                accentColor = com.chris.mingalarpar.ui.screens.settings.MingalarparTickerColors.accentColor(),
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
            // SOS red banner overlay
        SosEmergencyBanner(
            message = sosAlert?.body,
            warning = sosAlert?.warning,
            onAcknowledge = { sosAlert?.let { com.chris.mingalarpar.utils.SosRedAlert.acknowledge(context, it.token) } },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 88.dp, start = 12.dp, end = 12.dp)
        )

        if (!isGpsEnabled && currentRoute !in setOf("SPLASH", "PERMISSION_INTRO", "WELCOME", "GET_STARTED", "LOGIN", "REGISTRATION_TERMS",
        "GUIDE_TERMS", "SOFTWARE_TERMS", "REGISTER", "CHANGE_PASSWORD")) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(com.chris.mingalarpar.utils.AppText.t("GPS is turned off", "GPS ပိတ်နေပါသည်"), fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger) },
                text = { Text(com.chris.mingalarpar.utils.AppText.t("location (GPS) must be enabled to use Mingalar Par Taxi. Please enable it now.", "Mingalar Par Taxi အသုံးပြုရန် တည်နေရာ (GPS) ဖွင့်ပေးရန် လိုအပ်ပါသည်။ ကျေးဇူးပြု၍ ယခုပဲ သွားဖွင့်ပါ။")) },
                confirmButton = {
                    Button(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } }, colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Open GPS settings", "GPS သွားဖွင့်မည်"), color = SecondaryColor) }
                },
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
            )
        }

        AppNavGraph(
            navController = navController, context = context, prefs = prefs, fusedLocationClient = fusedLocationClient,
            authViewModel = authViewModel, orderViewModel = orderViewModel, meterViewModel = meterViewModel,
            currentRoute = currentRoute, safeNavigate = safeNavigate, currentPhone = currentPhone,
            displayUserAccount = displayUserAccount, currentProfile = currentProfile, allOrders = allOrders,
            allTrips = allTrips, activeOrders = activeOrders, iceOrders = iceOrders, adminHistoryOrders = adminHistoryOrders,
            allPrivateMessages = allPrivateMessages, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount,
            myOrdersUnreadCount = myOrdersUnreadCount, privateUnreadCounts = privateUnreadCounts,
            isOfflineMode = isOfflineMode, onToggleOffline = {
                isOfflineMode = !isOfflineMode
                DriverAvailability.setOfflineFor(context, offlineOwnerKey, isOfflineMode)
                orderViewModel.toggleOfflineMode(isOfflineMode)
                if (isOfflineMode) {
                    orderDialogData = null
                    IncomingOrderOverlayService.dismissAll(context)
                }
                if (isOfflineMode) Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Offline mode is enabled.", "အော့ဖ်လိုင်းပုံစံ ဖွင့်ထားပါသည်။"), Toast.LENGTH_SHORT).show()
                else Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("You are online.", "အွန်လိုင်း ဖြစ်ပါပြီ။"), Toast.LENGTH_SHORT).show()
            },
            handleRefresh = { orderViewModel.refreshAll("MANUAL_REFRESH") },
            setOrderDialogData = { orderDialogData = it },
            privateChatOrderId = privateChatOrderId,
            setPrivateChatOrderId = { privateChatOrderId = it },
            globalBannerMsg = globalBannerMsg, activeTrackedOrderId = activeTrackedOrderId ?: "",
            currentLat = 0.0, currentLng = 0.0, currentBearing = 0f,
            startDestination = initialDestination
        )

        val reconnectingBanner by authViewModel.reconnectingBanner.collectAsState()
        val signInRequiredForBanner by authViewModel.signInRequired.collectAsState()
        val showReconnectingBanner = com.taxi.core.session.SessionReconnectPolicy.shouldShowReconnectingBanner(
            hasSavedLogin = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().isNotBlank(),
            sessionGateActive = sosEpoch.isNotBlank(),
            hasSignInRequired = signInRequiredForBanner != null,
            transientRestoreFailure = reconnectingBanner,
            currentRoute = currentRoute
        )

        AppOverlays(
            context = context, currentPhone = currentPhone, displayUserAccount = displayUserAccount,
            currentProfile = currentProfile, activeOrders = activeOrders, ignoredOrderIds = ignoredOrderIds,
            appStartTime = appStartTime, globalBannerMsg = globalBannerMsg, orderDialogData = orderDialogData,
            setOrderDialogData = { orderDialogData = it }, acceptedOrderData = acceptedOrderData,
            setAcceptedOrderData = { acceptedOrderData = it }, tripReceiptData = tripReceiptData,
            clearTripReceipt = { meterViewModel.clearTripReceipt() }, orderViewModel = orderViewModel,
            currentLat = 0.0, currentLng = 0.0, onNavigate = { route -> runCatching { navController.navigate(route) { launchSingleTop = true } } },
            showReconnectingBanner = showReconnectingBanner,
            onRetryReconnect = {
                val savedPhone = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
                if (savedPhone.isNotEmpty()) {
                    val deviceId = com.chris.mingalarpar.core.backend.DeviceIdentityStore.getOrCreate(context)
                    authViewModel.loginUser(savedPhone, deviceId)
                }
            }
        )
    
        // Top-most cold-start presentation layer. Skipped when a stored login
        // exists or when restoring from system state.
        StartupIntroOverlay(
            onVisibilityChanged = onStartupIntroVisibilityChanged,
            skipIntro = skipStartupIntro
        )
        }
    }
}
}

@SuppressLint("RestrictedApi")
private fun androidx.navigation.NavHostController.debugBackStackRoutes(): String =
    currentBackStack.value.mapNotNull { it.destination.route }.joinToString(" -> ")

private val ORDER_POPUP_ACTIVE_STATUSES = setOf("pending", "available", "active", "new")
private const val ORDER_POPUP_STATUS_POLL_MS = 10_000L
