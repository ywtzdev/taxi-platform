package com.chris.mingalarpar.ui.screens.driver.meter

import androidx.compose.runtime.remember

import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.Composable

import androidx.compose.material3.TextButton

import androidx.compose.material3.Text

import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.foundation.layout.height

import androidx.compose.foundation.layout.Row


import androidx.compose.foundation.layout.Arrangement

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import com.taxi.core.core.domain.AccountRole
import com.taxi.core.core.domain.orderStatus

import com.chris.mingalarpar.services.FloatingWidgetService

import android.provider.Settings

import android.net.Uri

import android.content.Intent

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.util.Log
import com.taxi.core.core.logging.AppLog
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.screens.driver.getLocalizedExtraName
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.*
import com.chris.mingalarpar.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.LatLng
import io.appwrite.ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Map
import com.taxi.core.utils.findActivity
import com.taxi.core.utils.OrderEventBus

@SuppressLint("MissingPermission")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaxiMeterApp(
    fusedLocationClient: com.google.android.gms.location.FusedLocationProviderClient, currentProfile: DriverProfile?, currentUserAccount: UserAccount?,
    settings: AppSettings, activeCount: Int, unreadChatCount: Int,
    allOrders: List<RideOrder>, unreadPrivateCounts: Map<String, Int>, globalBannerMsg: String?,
    allTrips: List<TripRecord> = emptyList(),
    isTracking: Boolean, trackingType: String, isDongOrder: Boolean, dongPrice: Int,
    distance: Double, fare: Int, extraStops: Int, minusStops: Int,
    accumulatedWaitSeconds: Int, isWaitingTimerRunning: Boolean, showWaitingWarning: Boolean,
    onToggleWaitTimer: () -> Unit, onDismissWaitWarning: () -> Unit,
    lastLocation: Location?, currentLat: Double, currentLng: Double, currentBearing: Float, startLatLng: LatLng?, tripStartTime: Long, currentRoute: List<LatLng>, currentRouteSegments: List<List<LatLng>>,
    isOfflineMode: Boolean, onToggleOffline: () -> Unit,
    onLocationUpdate: (Double, Double, Location, Float) -> Unit,
    onStartTracking: (String, String?, Boolean, Int, Int) -> Unit,
    onStopTracking: () -> Unit,
    activeTrackedOrderId: String?,
    onAddStop: () -> Unit,
    onMinusStop: () -> Unit,
    onNavigate: (String) -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToDispatch: () -> Unit,
    onNavigateToMyOrders: () -> Unit,
    onOpenPrivateChat: (String) -> Unit,
    onRefresh: () -> Unit,
    onBackToAdmin: (() -> Unit)?,
    myOrdersUnreadBadge: String,
    onLogout: () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val activity = context.findActivity()
    val accountRole = AccountRole.fromWire(currentUserAccount?.role)
    val canViewStaffTrackingMap =
        accountRole == AccountRole.SUPER_ADMIN ||
        accountRole == AccountRole.ADMIN ||
        accountRole == AccountRole.MONITOR
    val isStaffAccount = accountRole.canCreateStaffOrder
    val sessionPhone = currentPhoneIdentity(currentProfile, currentUserAccount)
    val sessionUserId = currentUserAccount?.userId.orEmpty()
    var settledManualIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val creatorActiveOrders = remember(allOrders, sessionPhone, sessionUserId) {
        allOrders.filter { order ->
            order.orderStatus.isActiveForCreatorPanel &&
                ((sessionPhone.isNotBlank() && order.createdBy == sessionPhone) ||
                    (sessionUserId.isNotBlank() && order.creatorId == sessionUserId))
        }.sortedByDescending { it.timestamp }
    }
    val staffActiveOrders = remember(allOrders, allTrips, isStaffAccount, settledManualIds) {
        if (!isStaffAccount) emptyList()
        else com.taxi.core.repository.StaffActiveManualOrderPolicy.filterActiveStaffOrders(
            allOrders = allOrders,
            allTrips = allTrips,
            serverSettledManualIds = settledManualIds
        )
    }
    val compactPhone = configuration.screenWidthDp < 380
    val responsiveHeaderPhone = configuration.screenWidthDp <= 430
    // 320/360/390/430dp stay icon-only; wider phones may show the Order label.
    val headerActionGap = when {
        configuration.screenWidthDp <= 360 -> 6.dp
        configuration.screenWidthDp <= 430 -> 10.dp
        else -> 16.dp
    }
    val compactHeight = configuration.screenHeightDp < 700

    val meterViewModel: MeterViewModel = com.chris.mingalarpar.viewmodels.meter.MeterRuntime.get(context.applicationContext)
    val extraChargesMap by meterViewModel.extraChargesMap.collectAsState()
    // Label stays "Active Users"; the number is the server's GPS-based fleet count (polled every 30 s).
    val driverActiveTaxis by com.taxi.core.repository.ActiveTaxiCountRepository.count.collectAsState()
    val activeUsersCount = driverActiveTaxis

    var showSingleStopDialog by remember { mutableStateOf(false) }
    var showExtraChargeDialog by remember { mutableStateOf(false) }
    val customerFixedFare by meterViewModel.isCustomerFixedFare.collectAsState()
    var showStartConfirm by remember { mutableStateOf(false) }
    var isStartingTrip by remember { mutableStateOf(false) }
    // UI state mirrors server truth; V39 remains authoritative.
    var connectedOrderIdForStart by remember { mutableStateOf("") }
    var connectedOrderStateKnown by remember { mutableStateOf(false) }
    var creatorOrdersMinimized by remember { mutableStateOf(false) }
    var creatorOrderManagement by remember { mutableStateOf<RideOrder?>(null) }
    var showStopConfirm by remember { mutableStateOf(false) }
    var showManualStartDialog by remember { mutableStateOf(false) }
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value
    var localShowWaitWarning by remember { mutableStateOf(false) }

    val currentLocationState by LocationTracker.currentLocation.collectAsState()

    // Driver Mode must not depend only on the background presence lifecycle. Ask
    // Fused Location for a cached fix and one bounded fresh fix whenever this
    // screen enters composition, then feed both through the shared tracker.
    LaunchedEffect(Unit) {
        ActiveDriverPresenceManager.refreshLocation()
        val hasLocationPermission =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasLocationPermission) {
            fusedLocationClient.lastLocation.addOnSuccessListener { location ->
                if (location != null &&
                    location.latitude in -90.0..90.0 &&
                    location.longitude in -180.0..180.0 &&
                    !(location.latitude == 0.0 && location.longitude == 0.0) &&
                    (!location.hasAccuracy() || location.accuracy <= 3_000f)
                ) {
                    LocationTracker.updateLocation(location)
                }
            }
            val cancellation = CancellationTokenSource()
            launch {
                delay(12_000L)
                cancellation.cancel()
            }
            fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                cancellation.token
            ).addOnSuccessListener { location ->
                if (location != null &&
                    location.latitude in -90.0..90.0 &&
                    location.longitude in -180.0..180.0 &&
                    !(location.latitude == 0.0 && location.longitude == 0.0) &&
                    (!location.hasAccuracy() || location.accuracy <= 3_000f)
                ) {
                    LocationTracker.updateLocation(location)
                }
            }
        }
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()

    suspend fun refreshConnectedOrderLock(): String {
        val state = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
            action = "GET_CONNECTED_ORDER_STATE",
            payload = org.json.JSONObject()
        )
        return state.optString("connectedOrderId").trim()
    }

    LaunchedEffect(sessionUserId, sessionPhone) {
        if (sessionUserId.isBlank() && sessionPhone.isBlank()) {
            connectedOrderIdForStart = ""
            connectedOrderStateKnown = false
        } else {
            runCatching { refreshConnectedOrderLock() }
                .onSuccess { connectedOrderId ->
                    connectedOrderIdForStart = connectedOrderId
                    connectedOrderStateKnown = true
                }
                .onFailure {
                    // Unknown must never be interpreted as "no exclusive lock".
                    connectedOrderStateKnown = false
                }
        }
    }

    var lastMenuClick by remember { mutableLongStateOf(0L) }
    var showStaffActiveOrders by remember { mutableStateOf(false) }
    val manualVisibilityCandidates = remember(allOrders, isStaffAccount) {
        if (!isStaffAccount) emptyList()
        else allOrders.filter { it.isManualTrip && it.orderStatus.isActiveForCreatorPanel }
    }
    val manualVisibilityKey = remember(manualVisibilityCandidates) {
        manualVisibilityCandidates.joinToString("|") {
            "${it.id}:${it.acceptedById}:${it.timestamp}:${it.status}"
        }
    }
    LaunchedEffect(isStaffAccount, showStaffActiveOrders, manualVisibilityKey) {
        if (!isStaffAccount) {
            settledManualIds = emptySet()
            return@LaunchedEffect
        }
        if (manualVisibilityCandidates.isEmpty()) {
            settledManualIds = emptySet()
            return@LaunchedEffect
        }
        val activeIds = manualVisibilityCandidates.mapTo(HashSet()) { it.id }
        val proved = com.taxi.core.repository.ManualSettledVisibility
            .provedSettledIds(manualVisibilityCandidates)
        settledManualIds = (settledManualIds.intersect(activeIds)) + proved
    }

    val contactCustomer: (RideOrder) -> Unit = { order ->
        val customerPhone = order.customerPhone.trim()
        if (customerPhone.isNotBlank()) {
            android.util.Log.i("MPPhoneProof", "customer_tap=map route=server_connect")
            com.chris.mingalarpar.utils.ConnectedOrderCustomerCoordinator.connectAndDial(
                context = context,
                orderId = order.id,
                customerPhone = customerPhone,
                driverUserId = sessionUserId,
                driverPhone = sessionPhone,
                driverName = currentProfile?.name.orEmpty().ifBlank { currentUserAccount?.driverName.orEmpty() }.ifBlank { "Driver" }
            )
        } else {
            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Customer phone number is unavailable.", "ခရီးသည် ဖုန်းနံပါတ် မရှိပါ။"), Toast.LENGTH_SHORT).show()
        }
    }

    // GPS/map updates recompose this screen frequently. Rebuild this list only when
    // the order snapshot or the driver's phone actually changes.
    val myAcceptedOrders = remember(allOrders, sessionUserId, sessionPhone) {
        allOrders.filter { AcceptedOrderSelection.ownedActiveApp(it, sessionUserId, sessionPhone) }
            .sortedBy { it.timestamp }
    }
    val mapCommunicationTargets = remember(
        allOrders,
        currentProfile,
        currentUserAccount,
        unreadPrivateCounts
    ) {
        buildMapOrderCommunicationTargets(
            orders = allOrders,
            currentProfile = currentProfile,
            currentAccount = currentUserAccount,
            unreadPrivateCounts = unreadPrivateCounts
        )
    }

    var taxiIconYellow by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconActive by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconOffline by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var waitStartLoc by remember { mutableStateOf<Location?>(null) }
    var hasSentDeparture by remember(activeTrackedOrderId) { mutableStateOf(false) }

    LaunchedEffect(activeTrackedOrderId, allOrders) {
        val activeOrder = activeTrackedOrderId?.let { id -> allOrders.find { it.id == id } }
        if (activeOrder?.distanceOver100m == true) hasSentDeparture = true
    }

    val currentIsTracking by rememberUpdatedState(isTracking)
    val currentIsOffline by rememberUpdatedState(isOfflineMode)
    val currentIsWaitingTimerRunning by rememberUpdatedState(isWaitingTimerRunning)
    val snackbarHostState = remember { SnackbarHostState() }
    var previousOrders by remember { mutableStateOf(allOrders) }

    val triggerLowBalanceAlert = {
        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Your balance is below 3,000 Ks, so you cannot create a new order.", "ငွေလက်ကျန် ၃၀၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် အော်ဒါအသစ်တင်ခြင်း မပြုနိုင်ပါ။"), Toast.LENGTH_LONG).show()
        // Local preflight feedback only. The authenticated order command checks
        // the live wallet; clients cannot impersonate system support messages.
    }

    // Separate from App order creation3000; Manual is1500 in1.4.0.
    val triggerLowAcceptedOrderBalanceAlert = {
        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t(
            "At least 1,500 Ks is required to accept or start an App Order.",
            "App Order လက်ခံရန် သို့မဟုတ် စတင်ရန် ငွေလက်ကျန် အနည်းဆုံး ၁၅၀၀ ကျပ် လိုအပ်ပါသည်။"
        ), Toast.LENGTH_LONG).show()
    }

    val triggerLowManualBalanceAlert = {
        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t(
            "At least 1,500 Ks is required to start a Manual trip.",
            "လက်တားခရီးစဉ် စတင်ရန် ငွေလက်ကျန် အနည်းဆုံး ၁၅၀၀ ကျပ် လိုအပ်ပါသည်။"
        ), Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(allOrders) {
        val oldMap = previousOrders.associateBy { it.id }
        for (newOrder in allOrders) {
            val oldOrder = oldMap[newOrder.id]
            if (newOrder.status == "accepted" && (oldOrder == null || oldOrder.status != "accepted")) {
                val myRole = currentUserAccount?.role ?: ""
                if (myRole == "Admin" || myRole == "SuperAdmin" || myRole == "Super Admin") {
                    val driverName = newOrder.acceptedByName.ifEmpty { newOrder.acceptedById }
                }
            }
            if (newOrder.id == activeTrackedOrderId && newOrder.status == "cancelled") {
                meterViewModel.forceStopTracking()
                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("The meter stopped because the passenger cancelled the order.", "ခရီးသည်မှ အော်ဒါ ပယ်ဖျက်လိုက်သဖြင့် မီတာရပ်တန့်သွားပါပြီ။"), Toast.LENGTH_LONG).show()
            }
        }
        previousOrders = allOrders
    }

    var showOverlayPermissionDialog by remember {
        mutableStateOf(!Settings.canDrawOverlays(context))
    }
    val lifecycleOwnerForApp = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwnerForApp, isTracking) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    onRefresh()
                    if (isTracking && Settings.canDrawOverlays(context)) {
                        FloatingWidgetService.arm(context)
                        FloatingWidgetService.hide(context)
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    if (isTracking && Settings.canDrawOverlays(context)) {
                        FloatingWidgetService.show(context)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwnerForApp.lifecycle.addObserver(observer)
        onDispose { lifecycleOwnerForApp.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isTracking) {
        if (isTracking) {
            if (Settings.canDrawOverlays(context)) FloatingWidgetService.arm(context)
            else showOverlayPermissionDialog = true
        } else {
            FloatingWidgetService.stop(context)
        }
    }

    if (showOverlayPermissionDialog && !Settings.canDrawOverlays(context)) {
        AlertDialog(
            onDismissRequest = { showOverlayPermissionDialog = false },
            title = { Text(com.chris.mingalarpar.utils.AppText.t("Allow floating window", "ပေါ်လွင်ပြတင်းပေါက် ခွင့်ပြုရန်")) },
            text = {
                Text(com.chris.mingalarpar.utils.AppText.t("Allow “Display over other apps” to show order popups and trip distance/fare outside the app.", "အက်ပ်ပြင်ပတွင် အော်ဒါ ပေါ်လွင်ပြတင်းပေါက်နှင့် ခရီးစဉ်ကီလိုမီတာ/ဈေးနှုန်း ပြရန် ‘အခြားအက်ပ်များပေါ်တွင် ပြရန်’ ခွင့်ပြုပါ။"))
            },
            confirmButton = {
                TextButton(onClick = {
                    showOverlayPermissionDialog = false
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                }) { Text(com.chris.mingalarpar.utils.AppText.t("Open settings", "ဆက်တင် ဖွင့်မည်")) }
            },
            dismissButton = {
                TextButton(onClick = { showOverlayPermissionDialog = false }) { Text(com.chris.mingalarpar.utils.AppText.t("Later", "နောက်မှ")) }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }

    LaunchedEffect(distance, activeTrackedOrderId) {
        val orderId = activeTrackedOrderId
        if (trackingType == "APP" && orderId != null && distance >= SubagentGoPolicy.APP_DEPARTURE_DISTANCE_KM && !hasSentDeparture) {
            val trackedOrder = allOrders.find {
                    it.id == orderId &&
                        !it.isManualTrip &&
                        !OrderDisplayId.forOrder(it).startsWith("Man-", ignoreCase = true)
                }
            if (trackedOrder != null && !trackedOrder.distanceOver100m) {
                // Set locally first so recomposition/retry cannot fire twice. The
                // coordinator also uses a deterministic Appwrite document id.
                hasSentDeparture = true
                scope.launch {
                    runCatching {
                        com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                            action = "MARK_ORDER_DISTANCE_THRESHOLD",
                            payload = org.json.JSONObject().put("orderId", orderId)
                        )
                    }
                    PrivateChatSystemEventCoordinator.enqueueDeparted(
                        orderId = orderId,
                        driverUserId = currentUserAccount?.userId.orEmpty(),
                        driverPhone = currentProfile?.phone.orEmpty(),
                        driverName = currentProfile?.name.orEmpty().ifBlank { "Driver" }
                    )
                }
            }
        }
    }

    LaunchedEffect(isWaitingTimerRunning) { waitStartLoc = if (isWaitingTimerRunning) currentLocationState else null }

    LaunchedEffect(currentLat, currentLng) {
        val waitingOrigin = waitStartLoc
        if (isWaitingTimerRunning &&
            waitingOrigin != null &&
            currentLat != 0.0 &&
            currentLng != 0.0
        ) {
            val results = FloatArray(1)
            Location.distanceBetween(waitingOrigin.latitude, waitingOrigin.longitude, currentLat, currentLng, results)
            if (results[0] > SubagentGoPolicy.WAITING_MOVEMENT_WARNING_METERS.toFloat()) {
                waitStartLoc = null
                onToggleWaitTimer()
                playAlarmSoundAndVibrate(context)
                localShowWaitWarning = true
            }
        }
    }

    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }

    // Idle GPS/presence is centralized in ActiveDriverPresenceManager.

    // One canonical Android start path is shared by the chooser and the direct
    // connected-order shortcut. V39 remains the authoritative START_ORDER gate.
    fun startAppOrderAuthoritatively(order: RideOrder, alreadyLocked: Boolean = false) {
        if (!alreadyLocked && isStartingTrip) return
        if (
            order.isManualTrip ||
            OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true)
        ) {
            showStartConfirm = false
            if (alreadyLocked) isStartingTrip = false
            return
        }

        if (
            connectedOrderIdForStart.isNotBlank() &&
            order.id != connectedOrderIdForStart
        ) {
            if (alreadyLocked) isStartingTrip = false
            scope.launch {
                snackbarHostState.showSnackbar(
                    if (isEnglishMode)
                        "Only the connected App Order can be started."
                    else
                        "Customer နှင့် ချိတ်ဆက်ထားသော App Order တစ်ခုတည်းကိုသာ စတင်နိုင်ပါသည်။"
                )
            }
            return
        }

        val startBalance = currentUserAccount?.balance ?: 0
        if (startBalance < 1500) {
            if (alreadyLocked) isStartingTrip = false
            triggerLowAcceptedOrderBalanceAlert()
            return
        }

        isStartingTrip = true
        showStartConfirm = false
        showManualStartDialog = false
        scope.launch {
            try {
                runCatching {
                    com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                        action = "START_ORDER",
                        payload = org.json.JSONObject()
                            .put("orderId", order.id)
                    )
                }.onSuccess {
                    onStartTracking(
                        "APP",
                        order.id,
                        order.isDongOrder,
                        order.dongPrice,
                        order.serviceFee
                    )
                    PrivateChatSystemEventCoordinator.enqueueArrived(
                        orderId = order.id,
                        driverUserId = currentUserAccount?.userId.orEmpty(),
                        driverPhone = currentProfile?.phone.orEmpty(),
                        driverName = currentProfile?.name.orEmpty().ifBlank { "Driver" },
                        latitude = currentLat,
                        longitude = currentLng
                    )
                }.onFailure { error ->
                    Log.e("TaxiMeterApp", "START_ORDER server authorization failed", error)
                    if (error.message?.contains("LOW_ORDER_WALLET_1500") == true) {
                        triggerLowAcceptedOrderBalanceAlert()
                    } else if (
                        error.message?.contains("LOW_ORDER_WALLET_3000") == true ||
                        error.message?.contains("LOW_DRIVER_WALLET_2000") == true ||
                        error.message?.contains("၃၀၀၀") == true ||
                        error.message?.contains("3000") == true ||
                        error.message?.contains("၂၀၀၀") == true ||
                        error.message?.contains("2000") == true
                    ) {
                        triggerLowBalanceAlert()
                    } else {
                        snackbarHostState.showSnackbar(
                            error.message?.takeIf { it.isNotBlank() }
                                ?: if (isEnglishMode)
                                    "Trip start validation failed. Please try again."
                                else
                                    "ခရီးစဉ် စတင်ရန် server စစ်ဆေးမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"
                        )
                    }
                }
            } finally {
                isStartingTrip = false
            }
        }
    }

    // Once customer_contacting locks A, the start chooser contains A only.
    val startSelectableAppOrders = remember(myAcceptedOrders, connectedOrderIdForStart) {
        if (connectedOrderIdForStart.isNotBlank()) {
            myAcceptedOrders.filter { it.id == connectedOrderIdForStart }
        } else {
            myAcceptedOrders
        }
    }

    if (showStartConfirm) {
        StartTripConfirmDialog(
            isEnglishMode = isEnglishMode,
            myAcceptedOrders = startSelectableAppOrders,
            showManualOption = connectedOrderStateKnown && connectedOrderIdForStart.isBlank(),
            onDismiss = { showStartConfirm = false },
            onManualClick = manualChoice@{
                if (!connectedOrderStateKnown || connectedOrderIdForStart.isNotBlank()) {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (isEnglishMode)
                                "Finish the connected App Order before starting a hand-hail trip."
                            else
                                "Customer နှင့် ချိတ်ဆက်ထားသော App Order ကို အရင်ပြီးစီးမှ လက်တားခရီးစဉ် စတင်နိုင်ပါမည်။"
                        )
                    }
                    return@manualChoice
                }
                val balance = currentUserAccount?.balance ?: 0
                if (balance < 1500) triggerLowManualBalanceAlert() else { showStartConfirm = false; showManualStartDialog = true }
            },
            onAppOrderClick = appOrderStart@{ order ->
                startAppOrderAuthoritatively(order)
            }
        )
    }

    if (showManualStartDialog) {
        ManualStartDialog(
            isEnglishMode = isEnglishMode,
            onDismiss = { showManualStartDialog = false },
            onStart = manualStart@{ type, price ->
                if (isStartingTrip) return@manualStart
                // Server rechecks too; this closes a stale/open-dialog bypass.
                if (!connectedOrderStateKnown || connectedOrderIdForStart.isNotBlank()) {
                    showManualStartDialog = false
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (isEnglishMode)
                                "A connected App Order is active. Hand-hail is locked."
                            else
                                "Customer နှင့် ချိတ်ဆက်ထားသော App Order ရှိနေသဖြင့် လက်တားခရီးစဉ်အသစ် ပိတ်ထားပါသည်။"
                        )
                    }
                    return@manualStart
                }

                val startBalance = currentUserAccount?.balance ?: 0
                if (startBalance < 1500) {
                    showManualStartDialog = false
                    triggerLowManualBalanceAlert()
                    return@manualStart
                }

                showManualStartDialog = false
                val manualDong = type == "DONG"

                // A NEW manual trip may not start without live validation.
                if (
                    isOfflineMode ||
                    currentProfile == null ||
                    currentUserAccount == null ||
                    !com.taxi.core.core.compat.BackendCapabilityRegistry.current().orderIdV2Enabled
                ) {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (isEnglishMode)
                                "Cannot verify wallet balance. Reconnect before starting a manual trip."
                            else
                                "Walletကို live စစ်ဆေးမရသဖြင့် လက်တားခရီးစဉ်အသစ် မစတင်နိုင်ပါ။ Internet ပြန်ချိတ်ပြီး ထပ်စမ်းပါ။"
                        )
                    }
                    return@manualStart
                }

                isStartingTrip = true
                scope.launch {
                    try {
                        com.chris.mingalarpar.repository.ManualActiveTripCoordinator.create(
                            profile = currentProfile,
                            account = currentUserAccount,
                            settings = settings,
                            isDongOrder = manualDong,
                            dongPrice = price
                        ).onSuccess { manualOrder ->
                            onStartTracking("MANUAL", manualOrder.id, manualDong, price, 0)
                        }.onFailure { error ->
                            if (
                                error.message == "MINGALARPAR_LOW_MANUAL_BALANCE_1500" ||
                                error.message?.contains("LOW_ORDER_WALLET_1500") == true ||
                                error.message?.contains("၁၅၀၀") == true ||
                                error.message?.contains("1500") == true
                            ) {
                                triggerLowManualBalanceAlert()
                            } else {
                                snackbarHostState.showSnackbar(
                                    error.message?.takeIf { it.isNotBlank() }
                                        ?: if (isEnglishMode)
                                            "Manual trip validation failed. Please try again."
                                        else
                                            "လက်တားခရီးစဉ် စစ်ဆေးမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"
                                )
                            }
                        }
                    } finally {
                        isStartingTrip = false
                    }
                }
            }
        )
    }

    if (showStopConfirm) {
        StopTripConfirmDialog(
            isEnglishMode = isEnglishMode,
            onDismiss = { showStopConfirm = false },
            onConfirm = { stopAlarmSound(); showStopConfirm = false; onStopTracking() }
        )
    }

    LaunchedEffect(isTracking) { if (!isTracking) showSingleStopDialog = false }
    if (showSingleStopDialog && isTracking) {
        com.chris.mingalarpar.ui.screens.driver.meter.SingleStopDialog(
            count = extraChargesMap["သုံးပင်ထောက်"] ?: 0,
            isEnglish = isEnglishMode,
            onAdd = { meterViewModel.addExtraCharge("သုံးပင်ထောက်") },
            onRemove = { meterViewModel.minusExtraCharge("သုံးပင်ထောက်") },
            onDismiss = { showSingleStopDialog = false }
        )
    }
    if (showExtraChargeDialog) {
        ExtraChargesBottomSheet(
            isEnglishMode = isEnglishMode, settings = settings, extraChargesMap = extraChargesMap,
            onDismiss = { showExtraChargeDialog = false },
            onAddCharge = { meterViewModel.addExtraCharge(it) },
            onMinusCharge = { meterViewModel.minusExtraCharge(it) },
            getLocalizedExtraName = { name, isEn -> getLocalizedExtraName(name, isEn) }
        )
    }

    if (showStaffActiveOrders) {
        StaffActiveOrdersDialog(
            orders = staffActiveOrders,
            onOpenPrivateChat = onOpenPrivateChat,
            onDismiss = { showStaffActiveOrders = false }
        )
    }

    val openCreateOrder: () -> Unit = {
        val balance = currentUserAccount?.balance ?: 0
        if (balance < 3000) {
            LowWalletAlerts.attempt(context, sessionUserId, currentUserAccount?.balance, "create_blocked")
            triggerLowBalanceAlert()
        } else onNavigateToDispatch()
    }

    ModalNavigationDrawer(
        drawerState = drawerState, gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.fillMaxWidth(0.8f),
    drawerShape = androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
        drawerContainerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft) {
                MeterDrawerContent(
                    currentProfile = currentProfile, currentUserAccount = currentUserAccount,
                    isEnglishMode = isEnglishMode, unreadChatCount = unreadChatCount,
                    activeCount = activeCount, myOrdersUnreadBadge = myOrdersUnreadBadge,
                    onToggleLanguage = { com.chris.mingalarpar.utils.AppLanguageState.setEnglish(context, !isEnglishMode) },
                    isOfflineMode = isOfflineMode,
                    onToggleOffline = onToggleOffline,
                    onNavigate = onNavigate, onNavigateToHistory = onNavigateToHistory,
                    onNavigateToMyOrders = onNavigateToMyOrders, onLogout = onLogout,
                    closeDrawer = { scope.launch { drawerState.close() } },
                    onBackToAdmin = onBackToAdmin
                )
            }
        }
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Column(modifier = Modifier.shadow(6.dp).background(MPBrand.SurfaceSoft)) {
                    TopAppBar(
                        title = {
                            Column(
                                modifier = Modifier.padding(vertical = 1.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    "Mingalar Par",
                                    color = MPBrand.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = if (responsiveHeaderPhone) 16.sp else 18.sp,
                                    maxLines = 1
                                )
                                Text(
                                    "$activeUsersCount ACTIVE USERS",
                                    color = MPBrand.Gold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (responsiveHeaderPhone) 10.sp else 11.sp,
                                    lineHeight = if (responsiveHeaderPhone) 11.sp else 12.sp,
                                    softWrap = false,
                                    maxLines = 1
                                )
                            }
                        },
                        navigationIcon = { IconButton(onClick = { val now = System.currentTimeMillis(); if (now - lastMenuClick > 1000) { lastMenuClick = now; scope.launch { drawerState.open() } } }) { Icon(Icons.Default.Menu, "Menu", tint = MPBrand.White) } },
                        actions = {
                            // Order / Tracking Map / SOS each owns a bounded slot. Narrow
                            // phones reduce only the gap/label, never stack hit targets.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(headerActionGap)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .height(44.dp)
                                        .widthIn(min = 44.dp)
                                        .clickable { openCreateOrder() }
                                        .padding(horizontal = if (responsiveHeaderPhone) 8.dp else 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.AddCircle, "New Order", tint = MPBrand.Gold, modifier = Modifier.size(22.dp))
                                        if (!responsiveHeaderPhone) {
                                            Spacer(Modifier.width(4.dp))
                                            Text(if(isEnglishMode) "New Order" else "Order တင်ရန်", color = MPBrand.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                                        }
                                    }
                                }
                                if (canViewStaffTrackingMap) {
                                    IconButton(
                                        onClick = { onNavigate("STAFF_PORTAL_LIVE_MAP") },
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Map,
                                            contentDescription = "Tracking Map",
                                            tint = MPBrand.White
                                        )
                                    }
                                }
                                if (isTracking) {
                                    Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                        SosMapButton(
                                            currentUserAccount = currentUserAccount,
                                            fusedLocationClient = fusedLocationClient
                                        )
                                    }
                                }
                            }
                        }, colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MPBrand.White)
                            .padding(
                                horizontal = if (compactPhone) 10.dp else 16.dp,
                                vertical = if (compactHeight) 6.dp else if (compactPhone) 8.dp else 11.dp
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = if (compactPhone) 6.dp else 16.dp)) {
                            val barItems = mutableListOf<@Composable () -> Unit>()
                            startSelectableAppOrders.filter { it.id != activeTrackedOrderId }.forEach { order ->
                                barItems.add {
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(modifier = Modifier.size(10.dp).background(MPBrand.Gold, CircleShape)); Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f).clickable { onNavigate("CUSTOMER_ORDERS_SCREEN") }) {
                                            val dongStr = if (order.isDongOrder) " [ဒုံး: ${order.dongPrice}]" else ""
                                            Text(if(isEnglishMode) "Accepted Trip$dongStr" else "လက်ခံထားသော ခရီးစဉ်$dongStr", color = MPBrand.Navy, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                                            Text("ID: ${OrderDisplayId.forOrder(order)}", color = MPBrand.Muted, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                            if (isTracking) {
                                barItems.add {
                                    val trackedOrder = if (trackingType == "APP" && activeTrackedOrderId != null) {
                                        allOrders.find {
                                            it.id == activeTrackedOrderId &&
                                                !it.isManualTrip &&
                                                !OrderDisplayId.forOrder(it).startsWith("Man-", ignoreCase = true)
                                        }
                                    } else null
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(modifier = Modifier.size(10.dp).background(MPBrand.Success, CircleShape)); Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (trackedOrder != null) {
                                                val dongStr = if (trackedOrder.isDongOrder) " [ဒုံး: ${trackedOrder.dongPrice}]" else ""
                                                Text(if(isEnglishMode) "Driving App Order$dongStr" else "App Order$dongStr ဖြင့် မောင်းနှင်နေပါသည်", color = MPBrand.Success, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                                                Text("ID: ${OrderDisplayId.forOrder(trackedOrder)}", color = MPBrand.Muted, fontSize = 12.sp)
                                            } else {
                                                val dongStr = if (isDongOrder) " [ဒုံး: $dongPrice]" else ""
                                                Text(if(isEnglishMode) "Driving Manual Order$dongStr" else "လက်တား Order$dongStr ဖြင့် မောင်းနှင်နေပါသည်", color = MPBrand.Red, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            val displayItems = barItems.takeLast(if (compactHeight) 1 else 2)
                            if (displayItems.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { Box(modifier = Modifier.size(10.dp).background(MPBrand.Muted, CircleShape)); Spacer(modifier = Modifier.width(8.dp)); Text(if(isEnglishMode) "Ready for new orders" else "Order အသစ်များအတွက် အသင့်ရှိပါသည်", color = MPBrand.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                            else { displayItems.forEachIndexed { index, content -> if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 5.dp), color = MPBrand.Divider); content() } }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "$activeCount active",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MPBrand.Blue
                                )
                            if (isStaffAccount) {
                                IconButton(
                                    onClick = { showStaffActiveOrders = true },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Default.LocalTaxi,
                                        contentDescription = com.chris.mingalarpar.utils.AppText.t("Current active orders", "လက်ရှိ အသုံးပြုနိုင် အော်ဒါ များ"),
                                        tint = MPBrand.Gold,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                MeterBottomBar(
                    isEnglishMode = isEnglishMode, isTracking = isTracking, trackingType = trackingType,
                    isDongOrder = isDongOrder, dongPrice = dongPrice, distance = distance, fare = fare,
                    accumulatedWaitSeconds = accumulatedWaitSeconds, isWaitingTimerRunning = isWaitingTimerRunning,
                    showWaitingWarning = showWaitingWarning, localShowWaitWarning = localShowWaitWarning,
                    activeTrackedOrderId = activeTrackedOrderId, allOrders = allOrders,
                    currentUserAccount = currentUserAccount, myAcceptedOrders = startSelectableAppOrders,
                    onStartClick = {
                        if (isStartingTrip) return@MeterBottomBar
                        val balance = currentUserAccount?.balance ?: 0
                        if (balance < 1500) {
                            triggerLowAcceptedOrderBalanceAlert()
                        } else {
                            // Never offer Manual/another App Order from stale local state.
                            isStartingTrip = true
                            scope.launch {
                                var handedOffToStartOrder = false
                                try {
                                    val startRequestEpoch = SessionEventGate.snapshot()?.epoch
                                    runCatching { refreshConnectedOrderLock() }
                                        .onSuccess { connectedOrderId ->
                                            if (!SessionEventGate.isCurrent(startRequestEpoch)) return@launch
                                            connectedOrderIdForStart = connectedOrderId
                                            connectedOrderStateKnown = true
                                            if (connectedOrderId.isNotBlank()) {
                                                // There is no choice to make: customer_contacting has already
                                                // selected the only legal App Order, so START goes straight to it.
                                                val connectedOrder = myAcceptedOrders.firstOrNull { it.id == connectedOrderId }
                                                    ?: runCatching {
                                                        com.chris.mingalarpar.repository.OrderRepository().getOrderByIdExact(connectedOrderId)
                                                    }.getOrNull()?.takeIf {
                                                        it.id == connectedOrderId && AcceptedOrderSelection.ownedActiveApp(it, sessionUserId, sessionPhone)
                                                    }
                                                if (!SessionEventGate.isCurrent(startRequestEpoch)) return@launch
                                                if (connectedOrder != null) {
                                                    OrderEventBus.triggerOrderSync(connectedOrder.id, "CONNECTED_EXACT_RECOVERY")
                                                    showManualStartDialog = false
                                                    showStartConfirm = false
                                                    handedOffToStartOrder = true
                                                    startAppOrderAuthoritatively(connectedOrder, alreadyLocked = true)
                                                } else {
                                                    showManualStartDialog = false
                                                    showStartConfirm = false
                                                    snackbarHostState.showSnackbar(
                                                        if (isEnglishMode)
                                                            "Connected App Order is still loading. Refresh and try again."
                                                        else
                                                            "ချိတ်ဆက်ထားသော App Order ကို မရသေးပါ။ Refresh လုပ်ပြီး ထပ်စမ်းပါ။"
                                                    )
                                                }
                                            } else if (myAcceptedOrders.isEmpty()) {
                                                showStartConfirm = false
                                                if (balance < 1500) {
                                                    showManualStartDialog = false
                                                    triggerLowManualBalanceAlert()
                                                } else {
                                                    showManualStartDialog = true
                                                }
                                            } else {
                                                showManualStartDialog = false
                                                showStartConfirm = true
                                            }
                                        }
                                        .onFailure { error ->
                                            connectedOrderStateKnown = false
                                            showManualStartDialog = false
                                            showStartConfirm = false
                                            Log.e("TaxiMeterApp", "GET_CONNECTED_ORDER_STATE failed", error)
                                            snackbarHostState.showSnackbar(
                                                if (isEnglishMode)
                                                    "Cannot verify connected order state. Reconnect and try again."
                                                else
                                                    "Customer ချိတ်ဆက်မှုအခြေအနေကို server မှ စစ်ဆေးမရပါ။ Internet ပြန်ချိတ်ပြီး ထပ်စမ်းပါ။"
                                            )
                                        }
                                } finally {
                                    if (!handedOffToStartOrder) {
                                        isStartingTrip = false
                                    }
                                }
                            }
                        }
                    },
                    onStopClick = { showStopConfirm = true },
                    onToggleWaitTimer = onToggleWaitTimer,
                    onDismissWaitWarning = { onDismissWaitWarning(); localShowWaitWarning = false; stopAlarmSound() },
                    onShowExtraChargeDialog = { showExtraChargeDialog = true },
                    allowDemandsOnFixed = customerFixedFare,
                    isStartingTrip = isStartingTrip
                )
            },
            containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
        ) { paddingValues ->
            Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
                LaunchedEffect(Unit) {
                    taxiIconYellow = MeterMapMarkerCache.car(0)
                    taxiIconActive = MeterMapMarkerCache.car(1)
                    taxiIconOffline = MeterMapMarkerCache.car(2)
                }

                val passengerOrder = myAcceptedOrders.firstOrNull { it.id == activeTrackedOrderId }
                    ?: myAcceptedOrders.firstOrNull { it.customerPortalOrder }
                val passengerPoint = passengerOrder?.takeIf {
                    it.customerPortalOrder && !isTracking && it.pickupLat.isFinite() && it.pickupLng.isFinite() &&
                        it.pickupLat in -90.0..90.0 && it.pickupLng in -180.0..180.0 && !(it.pickupLat == 0.0 && it.pickupLng == 0.0)
                }?.let { LatLng(it.pickupLat, it.pickupLng) }
                val passengerIcon = remember(context) {
                    MeterMapMarkerCache.passenger(context.resources.displayMetrics.density)
                }
                val additionalMarkers = remember(passengerPoint, passengerIcon) {
                    listOfNotNull(passengerPoint?.let { it to passengerIcon })
                }
                SharedGoogleMap(
                    currentLat = currentLat, currentLng = currentLng, currentBearing = currentBearing,
                    routePoints = currentRoute, routeSegments = currentRouteSegments, markerIcon = if (isOfflineMode) taxiIconOffline else if (isTracking) taxiIconActive else taxiIconYellow,
                    startLatLng = startLatLng, isTracking = isTracking,
                    additionalMarkers = additionalMarkers
                )

                if (isTracking) {
                    SingleStopMapButton(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 18.dp), extraChargesMap["သုံးပင်ထောက်"] ?: 0, isEnglishMode) { showSingleStopDialog = true }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                ) {
                    MapOrderCommunicationControls(
                        targets = mapCommunicationTargets,
                        isEnglishMode = isEnglishMode,
                        onCallCustomer = contactCustomer,
                        onDialPhone = { phone -> openDialerApp(context, phone) },
                        onOpenPrivateChat = onOpenPrivateChat,
                        sosButton = {
                            val acceptedAwaitingStart = myAcceptedOrders.firstOrNull {
                                it.status.equals("accepted", ignoreCase = true)
                            }
                            androidx.compose.material3.Surface(
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                                color = if (acceptedAwaitingStart == null) androidx.compose.ui.graphics.Color(0xFFD32F2F)
                                        else androidx.compose.ui.graphics.Color(0xFF198754),
                                shadowElevation = 5.dp
                            ) {
                                androidx.compose.material3.Text(
                                    text = if (acceptedAwaitingStart == null) "Mingalarpar Taxi"
                                    else "အော်ဒါလက်ခံထားပါသည် (${com.chris.mingalarpar.feature.orders.domain.OrderDisplayId.forOrder(acceptedAwaitingStart)})",
                                    modifier = androidx.compose.ui.Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                    color = androidx.compose.ui.graphics.Color.White,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        modifier = Modifier.padding(
                            horizontal = if (compactPhone) 12.dp else 18.dp,
                            vertical = if (compactHeight) 8.dp else 12.dp
                        )
                    )

                    // Keep creator orders visible without making the app bar taller.
                    // Stacked directly below the communication bar so they never overlap on 360dp phones.
                    if (creatorActiveOrders.isNotEmpty()) {
                        CreatorOrderStatusPanel(
                            orders = creatorActiveOrders,
                            onOpenPrivateChat = onOpenPrivateChat,
                            onOpenOrderManagement = { creatorOrderManagement = it },
                            minimized = creatorOrdersMinimized,
                            onToggleMinimized = { creatorOrdersMinimized = !creatorOrdersMinimized },
                            modifier = Modifier
                                .align(if (creatorOrdersMinimized) Alignment.End else Alignment.CenterHorizontally)
                                .padding(
                                    start = if (compactPhone) 6.dp else 10.dp,
                                    end = if (compactPhone) 6.dp else 10.dp,
                                    bottom = if (compactHeight) 4.dp else 8.dp
                                )
                        )
                    }
                }

                creatorOrderManagement?.let { order ->
                    CreatorOrderManagementDialog(
                        order = order,
                        currentUserAccount = currentUserAccount,
                        onDismiss = { creatorOrderManagement = null },
                        onOpenPrivateChat = { orderId ->
                            creatorOrderManagement = null
                            onOpenPrivateChat(orderId)
                        },
                        onOpenSupportChat = {
                            creatorOrderManagement = null
                            val role = currentUserAccount?.role.orEmpty()
                                .replace(" ", "").replace("_", "").lowercase()
                            if (role in setOf("superadmin", "admin", "monitor")) {
                                onNavigate("ADMIN_SUPPORT_CHAT_SCREEN/${currentUserAccount?.phone.orEmpty()}")
                            } else {
                                onNavigate("CHAT_SCREEN")
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun currentPhoneIdentity(
    profile: DriverProfile?,
    account: UserAccount?
): String = profile?.phone.orEmpty().trim()
    .ifBlank { account?.phone.orEmpty().trim() }
    .ifBlank { account?.userId.orEmpty().trim() }

private object MeterMapMarkerCache {
    private val carIcons = java.util.concurrent.ConcurrentHashMap<Int, BitmapDescriptor>()
    @Volatile private var passengerIcon: BitmapDescriptor? = null

    fun car(state: Int): BitmapDescriptor? =
        carIcons[state] ?: createCarBitmap(state)?.also { carIcons[state] = it }

    fun passenger(density: Float): BitmapDescriptor? =
        passengerIcon ?: runCatching {
            com.google.android.gms.maps.model.BitmapDescriptorFactory.fromBitmap(
                com.chris.mingalarpar.utils.passengerMarkerBitmap(density)
            )
        }.getOrNull()?.also { passengerIcon = it }
}

