package com.christayza.pickuptaxi.ui.screens.driver.meter

import androidx.compose.foundation.layout.size

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.feature.orders.domain.OrderWalletPolicy

import com.taxi.core.core.domain.AccountRole
import com.taxi.core.core.domain.orderStatus

import com.christayza.pickuptaxi.services.FloatingWidgetService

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.christayza.pickuptaxi.ui.screens.driver.getLocalizedExtraName
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.*
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.LatLng
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.material.icons.filled.Map
import com.taxi.core.utils.findActivity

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
    com.christayza.pickuptaxi.feature.ridelocation.DriverLocationCapabilityEffect()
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
    val responsiveHeaderPhone = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 430
    val compactHeight = configuration.screenHeightDp < 700

    val meterViewModel: MeterViewModel = com.christayza.pickuptaxi.viewmodels.meter.MeterRuntime.get(context.applicationContext)
    val extraChargesMap by meterViewModel.extraChargesMap.collectAsState()
    // Label stays "Active Users"; the number is the server's GPS-based fleet count (polled every 30 s).
    val driverActiveTaxis by com.taxi.core.repository.ActiveTaxiCountRepository.count.collectAsState()
    val activeUserBoostSettings by com.christayza.pickuptaxi.feature.settings.ActiveUserSettingsRepository.settings.collectAsState()
    val settingsPollingEpoch by com.christayza.pickuptaxi.utils.SessionEventGate.sessionEpoch.collectAsState()
    val settingsPollingVisible = com.christayza.pickuptaxi.utils.visiblePollingAllowed(settingsPollingEpoch)
    LaunchedEffect(settingsPollingVisible) {
        if (!settingsPollingVisible) return@LaunchedEffect
        // The setting lives in AppSettings, which realtime already announces. Read it
        // when it changes (plus a 10-minute safety read) instead of every 30 s per driver (200 drivers = 400 calls/min).
        val changed = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val subscription = runCatching {
            com.christayza.pickuptaxi.utils.AppRealtimeHub.subscribe(
                "databases.${com.christayza.pickuptaxi.utils.AppwriteClient.DATABASE_ID}.collections.${com.christayza.pickuptaxi.utils.AppwriteClient.COL_SETTINGS}.documents"
            ) { changed.trySend(Unit) }
        }.getOrNull()
        try {
            while (true) {
                runCatching { com.christayza.pickuptaxi.feature.settings.ActiveUserSettingsRepository.refresh() }
                kotlinx.coroutines.withTimeoutOrNull(600_000L) { changed.receive() }
            }
        } finally {
            subscription?.close()
        }
    }
    // The boost follows the time-of-day slots (Myanmar time); re-check every minute.
    var boostClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(activeUserBoostSettings.slots.isNotEmpty()) {
        if (activeUserBoostSettings.slots.isEmpty()) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L + 50L)
            boostClock = System.currentTimeMillis()
        }
    }
    val activeUsersCount = com.christayza.pickuptaxi.feature.settings.ActiveUserDisplayPolicy.displayCount(
        actualActiveTaxis = driverActiveTaxis,
        enabled = activeUserBoostSettings.enabled,
        boostAmount = activeUserBoostSettings.amountAt(boostClock)
    )
    var showExtraChargeDialog by remember { mutableStateOf(false) }
    val frozenCustomerFixedFare by meterViewModel.isCustomerFixedFare.collectAsState()
    var showStartConfirm by remember { mutableStateOf(false) }
    var connectedOrderIdForStart by remember { mutableStateOf("") }
    var isStartingTrip by remember { mutableStateOf(false) }
    var showStopConfirm by remember { mutableStateOf(false) }
    var showManualStartDialog by remember { mutableStateOf(false) }
    val meterPrefs = remember(context) {
        context.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
    }
    var isEnglishMode by remember(meterPrefs) {
        mutableStateOf(meterPrefs.getBoolean("IS_ENGLISH_MODE", false))
    }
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
            com.christayza.pickuptaxi.utils.ConnectedOrderCustomerCoordinator.connectAndDial(
                context = context,
                orderId = order.id,
                customerPhone = customerPhone,
                driverUserId = currentUserAccount?.userId.orEmpty(),
                driverPhone = currentProfile?.phone.orEmpty(),
                driverName = currentProfile?.name.orEmpty().ifBlank { "Driver" }
            )
        } else {
            Toast.makeText(context, "Customer phone number မရှိပါ။", Toast.LENGTH_SHORT).show()
        }
    }

    val myAcceptedOrders = remember(allOrders, currentProfile?.phone) {
        allOrders.filter {
            !it.isManualTrip &&
                !OrderDisplayId.forOrder(it).startsWith("Man-", ignoreCase = true) &&
                (it.status == "accepted" || it.status == "in_progress") &&
                it.acceptedBy == currentProfile?.phone
        }.sortedBy { it.timestamp }
    }
    com.christayza.pickuptaxi.ui.components.orders.AcceptedOrderCustomerReminderHost(
        currentPhone = sessionPhone,
        orders = allOrders
    )

    var taxiIconYellow by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconActive by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconOffline by remember { mutableStateOf<BitmapDescriptor?>(null) }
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
        Toast.makeText(context, "ငွေလက်ကျန် ၂၀၀၀ ကျပ်အောက် ဖြစ်နေပါသဖြင့် Order လက်ခံ/တင်ခွင့် မရှိပါ။", Toast.LENGTH_LONG).show()
        val phone = currentProfile?.phone ?: ""
        if (phone.isNotEmpty()) {
            scope.launch {
                try {
                    AppwriteClient.databases.createDocument(
                        AppwriteClient.DATABASE_ID, AppwriteClient.COL_CHATS, ID.unique(), mapOf(
                            "customId" to UUID.randomUUID().toString(), "chatCategory" to "support_chats", "channelId" to phone,
                            "senderId" to "system", "senderName" to "System Auto Message", "senderPhone" to "Admin", "senderRole" to "Admin",
                            "text" to "⚠️ သတိပေးချက်: သင့်အကောင့်၌ ငွေလက်ကျန်မှာ ၂၀၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် Order များကို လက်ခံ/တင်ခွင့် မရှိပါ။ ကျေးဇူးပြု၍ Wallet သို့ ငွေဖြည့်သွင်းပေးပါ။",
                            "timestamp" to System.currentTimeMillis(), "isRead" to false
                        )
                    )
                } catch(e: Exception){}
            }
        }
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
                Toast.makeText(context, "ခရီးသည်မှ Order ပယ်ဖျက်လိုက်သဖြင့် မီတာရပ်တန့်သွားပါပြီ။", Toast.LENGTH_LONG).show()
            }
            // Completion must be proved again by exact backend UUID + TripRecord.
            if (newOrder.id == activeTrackedOrderId && trackingType == "APP" &&
                newOrder.status.equals("completed", ignoreCase = true) &&
                newOrder.acceptedBy == currentProfile?.phone) {
                meterViewModel.reconcileCompletedAppTrip(newOrder.id)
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
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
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
            title = { Text("Floating Window ခွင့်ပြုရန်") },
            text = {
                Text("App ပြင်ပတွင် Order popup နှင့် ခရီးစဉ် km/ဈေးနှုန်း ပြရန် ‘Display over other apps’ ကို ခွင့်ပြုပါ။")
            },
            confirmButton = {
                TextButton(onClick = {
                    showOverlayPermissionDialog = false
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }) { Text("Setting ဖွင့်မည်") }
            },
            dismissButton = {
                TextButton(onClick = { showOverlayPermissionDialog = false }) { Text("နောက်မှ") }
            }
        )
    }

    LaunchedEffect(distance, activeTrackedOrderId) {
        val orderId = activeTrackedOrderId
        val departureThresholdKm = if (allOrders.firstOrNull { it.id == orderId }?.customerPortalOrder == true) 0.1 else 0.05
        if (trackingType == "APP" && orderId != null && distance >= departureThresholdKm && !hasSentDeparture) {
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
                    val departureMarked = runCatching {
                        com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                            action = "MARK_ORDER_DISTANCE_THRESHOLD",
                            payload = org.json.JSONObject().put("orderId", orderId)
                        )
                    }.isSuccess
                    if (!departureMarked) {
                        hasSentDeparture = false
                        return@launch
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

    // Display the core's accepted movement event.
    // UI location changes must never toggle Waiting or count distance.
    LaunchedEffect(showWaitingWarning) {
        if (showWaitingWarning) {
            playAlarmSoundAndVibrate(context)
            localShowWaitWarning = true
        } else {
            localShowWaitWarning = false
            stopAlarmSound()
        }
    }

    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
    var lastAcceptedLoc by remember { mutableStateOf<Location?>(null) }
    var lastAcceptedTime by remember { mutableLongStateOf(0L) }

    LaunchedEffect(currentLocationState) {
        val loc = currentLocationState ?: return@LaunchedEffect
        AppLog.d("GPS_CALLBACK", "TaxiMeterApp received a location update")

        // Wide indoor/cached fixes are valid for showing the Driver Mode map.
        // MeterViewModel keeps its own strict <=35m charging filter, so accepting
        // this point here cannot add noisy distance or fare.
        if (loc.hasAccuracy() && loc.accuracy > 3_000f) return@LaunchedEffect
        val bearing = if (loc.hasBearing()) loc.bearing else 0f

        val currentTime = System.currentTimeMillis()
        val currentIsIdle = !currentIsTracking || currentIsWaitingTimerRunning
        var acceptPoint = false

        val previousAccepted = lastAcceptedLoc
        if (previousAccepted == null) {
            acceptPoint = true
        } else {
            val dist = previousAccepted.distanceTo(loc)
            val timeSinceLastAccept = currentTime - lastAcceptedTime
            if (currentIsIdle) {
                if (dist >= 10f || timeSinceLastAccept >= 10000L) acceptPoint = true
            } else {
                val bearingChange = Math.abs(bearing - previousAccepted.bearing)
                val normalizedBearingChange = if (bearingChange > 180) 360f - bearingChange else bearingChange
                if (dist >= 12f) acceptPoint = true
                else if (dist >= 3f && normalizedBearingChange >= 15f) acceptPoint = true
                else if (timeSinceLastAccept >= 4000L) acceptPoint = true
            }
        }

        if (acceptPoint) {
            lastAcceptedLoc = loc
            lastAcceptedTime = currentTime
            onLocationUpdate(loc.latitude, loc.longitude, loc, bearing)
        }
    }

    // Idle GPS/presence is centralized in ActiveDriverPresenceManager.

    val startSelectableAppOrders = if (connectedOrderIdForStart.isNotBlank()) {
        myAcceptedOrders.filter { it.id == connectedOrderIdForStart }
    } else {
        myAcceptedOrders
    }

    if (showStartConfirm) {
        StartTripConfirmDialog(
            isEnglishMode = isEnglishMode,
            myAcceptedOrders = startSelectableAppOrders,
            showManualOption = connectedOrderIdForStart.isBlank(),
            isBusy = isStartingTrip,
            onDismiss = { if (!isStartingTrip) showStartConfirm = false },
            onManualClick = {
                if (isStartingTrip) return@StartTripConfirmDialog
                val balance = currentUserAccount?.balance ?: 0
                if (!OrderWalletPolicy.canCreateOrAccept(balance)) triggerLowBalanceAlert() else { showStartConfirm = false; showManualStartDialog = true }
            },
            onAppOrderClick = appOrderStart@{ order ->
                if (isStartingTrip) return@appOrderStart
                if (
                    order.isManualTrip ||
                    OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true)
                ) {
                    // Defense in depth only. Correct manual trips are already
                    // excluded from myAcceptedOrders, so never call suspend UI
                    // APIs from this non-suspend click callback.
                    showStartConfirm = false
                    return@appOrderStart
                }
                val startEpoch = com.christayza.pickuptaxi.utils.SessionEventGate.snapshot()?.epoch
                    ?: return@appOrderStart
                isStartingTrip = true
                // The meter starts only after the server authorizes START_ORDER.
                scope.launch {
                    try {
                        runCatching {
                            // Await the meter-owned operation; never send a second START_ORDER from UI.
                            val start = meterViewModel.startAppTrip(
                                phone = currentProfile?.phone.orEmpty(), orderId = order.id,
                                isDong = order.isDongOrder, price = order.dongPrice,
                                serviceFeeAmt = order.serviceFee
                            )
                            check(start?.await() == true) { "မီတာ စတင်နိုင်ခြင်းမရှိသေးပါ။" }
                        }.onSuccess {
                            if (!com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(startEpoch)) return@onSuccess
                            showStartConfirm = false
                            connectedOrderIdForStart = ""
                            // The meter-owned start above already committed this trip.
                            PrivateChatSystemEventCoordinator.enqueueArrived(
                                orderId = order.id,
                                driverUserId = currentUserAccount?.userId.orEmpty(),
                                driverPhone = currentProfile?.phone.orEmpty(),
                                driverName = currentProfile?.name.orEmpty().ifBlank { "Driver" },
                                latitude = currentLat,
                                longitude = currentLng
                            )
                        }.onFailure { error ->
                            showStartConfirm = false
                            Log.e("TaxiMeterApp", "START_ORDER server authorization failed", error)
                            snackbarHostState.showSnackbar(
                                error.message?.takeIf { it.isNotBlank() }
                                    ?: if (isEnglishMode)
                                        "Trip start validation failed. Please try again."
                                    else
                                        "ခရီးစဉ် စတင်ရန် server စစ်ဆေးမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"
                            )
                        }
                    } finally {
                        isStartingTrip = false
                    }
                }
            }
        )
    }

    if (showManualStartDialog) {
        ManualStartDialog(
            isEnglishMode = isEnglishMode,
            isBusy = isStartingTrip,
            onDismiss = { if (!isStartingTrip) showManualStartDialog = false },
            onStart = manualStart@{ type, price ->
                if (isStartingTrip) return@manualStart
                val startBalance = currentUserAccount?.balance ?: 0
                if (!OrderWalletPolicy.canCreateOrAccept(startBalance)) {
                    showManualStartDialog = false
                    triggerLowBalanceAlert()
                    return@manualStart
                }

                val manualDong = type == "DONG"

                // A NEW manual trip may not start without live validation.
                if (
                    isOfflineMode ||
                    currentProfile == null ||
                    currentUserAccount == null ||
                    !com.taxi.core.core.compat.BackendCapabilityRegistry.current().orderIdV2Enabled
                ) {
                    showManualStartDialog = false
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (isEnglishMode)
                                "Cannot verify wallet balance. Reconnect before starting a manual trip."
                            else
                                "Wallet လက်ကျန်ကို live စစ်ဆေးမရသဖြင့် လက်တားခရီးစဉ်အသစ် မစတင်နိုင်ပါ။ Internet ပြန်ချိတ်ပြီး ထပ်စမ်းပါ။"
                        )
                    }
                    return@manualStart
                }

                val startEpoch = com.christayza.pickuptaxi.utils.SessionEventGate.snapshot()?.epoch
                    ?: return@manualStart
                isStartingTrip = true
                scope.launch {
                    try {
                        if (!meterViewModel.canStartMeterTrip()) {
                            showManualStartDialog = false
                            return@launch
                        }
                        com.christayza.pickuptaxi.repository.ManualActiveTripCoordinator.create(
                            profile = currentProfile,
                            account = currentUserAccount,
                            settings = settings,
                            isDongOrder = manualDong,
                            dongPrice = price
                        ).onSuccess { manualOrder ->
                            showManualStartDialog = false
                            if (!com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(startEpoch)) return@onSuccess
                            onStartTracking("MANUAL", manualOrder.id, manualDong, price, 0)
                        }.onFailure { error ->
                            showManualStartDialog = false
                            if (
                                error.message == "CALLMETAXI_LOW_BALANCE_2000" ||
                                error.message?.contains("၂၀၀၀") == true ||
                                error.message?.contains("2000") == true
                            ) {
                                triggerLowBalanceAlert()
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
            onDismiss = { showStaffActiveOrders = false },
            staffRole = currentUserAccount?.role.orEmpty(),
            isEnglishMode = isEnglishMode
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState, gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.fillMaxWidth(0.8f)) {
                MeterDrawerContent(
                    currentProfile = currentProfile, currentUserAccount = currentUserAccount,
                    isEnglishMode = isEnglishMode, unreadChatCount = unreadChatCount,
                    activeCount = activeCount, myOrdersUnreadBadge = myOrdersUnreadBadge,
                    onToggleLanguage = {
                        val next = !isEnglishMode
                        isEnglishMode = next
                        meterPrefs.edit().putBoolean("IS_ENGLISH_MODE", next).apply()
                    },
                    isOfflineMode = isOfflineMode, onToggleOffline = onToggleOffline,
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
                Column(modifier = Modifier.shadow(4.dp).background(SurfaceColor)) {
                    TopAppBar(
                        title = {
                            Column(
                                modifier = Modifier.padding(vertical = 1.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    "CallMe",
                                    color = PrimaryColor,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 24.sp,
                                    maxLines = 1,
                            lineHeight = 28.sp)
                                Text(
                                    "Active Users $activeUsersCount",
                                    color = PrimaryColor.copy(alpha = 0.48f),
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    softWrap = false,
                                    maxLines = 1
                                )
                            }
                        },
                        navigationIcon = { IconButton(onClick = { val now = System.currentTimeMillis(); if (now - lastMenuClick > 1000) { lastMenuClick = now; scope.launch { drawerState.open() } } }) { Icon(Icons.Default.Menu, "", tint = PrimaryColor, modifier = Modifier.size(32.dp)) } },
                        actions = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    modifier = Modifier.clickable { val balance = currentUserAccount?.balance ?: 0; if (!OrderWalletPolicy.canCreateOrAccept(balance)) triggerLowBalanceAlert() else onNavigateToDispatch() }.padding(horizontal = if (responsiveHeaderPhone) 2.dp else 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.AddCircle, "New Order", tint = PrimaryColor, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(4.dp))
                                    if (!responsiveHeaderPhone) {
                                        Text(if(isEnglishMode) "New Order" else "Order တင်ရန်", color = PrimaryColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    }
                                }
                                if (canViewStaffTrackingMap) {
                                    IconButton(onClick = { onNavigate("STAFF_PORTAL_LIVE_MAP") }) {
                                        Icon(
                                            Icons.Default.Map,
                                            contentDescription = "Tracking Map",
                                            tint = PrimaryColor
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    onRefresh()
                                    Toast.makeText(context, "အချက်အလက်များ ပြန်လည်ရယူနေပါသည်...", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor)
                                }
                            }
                        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (compactPhone) 10.dp else 16.dp,
                                vertical = if (compactHeight) 4.dp else if (compactPhone) 7.dp else 10.dp
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = if (compactPhone) 6.dp else 16.dp)) {
                            val barItems = mutableListOf<@Composable () -> Unit>()
                            myAcceptedOrders.filter { it.id != activeTrackedOrderId }.forEach { order ->
                                barItems.add {
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(modifier = Modifier.size(10.dp).background(Color(0xFFFFC107), CircleShape)); Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f).clickable { onNavigate("CUSTOMER_ORDERS_SCREEN") }) {
                                            val dongStr = if (order.isDongOrder) " [ဒုံး: ${order.dongPrice.toLong()}]" else ""
                                            Text(if(isEnglishMode) "Accepted Trip$dongStr" else "လက်ခံထားသော ခရီးစဉ်$dongStr", color = Color(0xFF1976D2), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text("ID: ${OrderDisplayId.forOrder(order)}", color = Color.Gray, fontSize = 11.sp)
                                        }
                                        Row {
                                            val customerPhone = order.customerPhone.trim()
                                            if (customerPhone.isNotEmpty()) IconButton(onClick = { contactCustomer(order) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Phone, "Call customer", tint = Color(0xFF388E3C), modifier = Modifier.size(20.dp)) }
                                            Box {
                                                IconButton(onClick = { onOpenPrivateChat(order.id) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.ChatBubbleOutline, "Chat", tint = PrimaryColor, modifier = Modifier.size(20.dp)) }
                                                val unread = unreadPrivateCounts[order.id] ?: 0
                                                if (unread > 0) Box(modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).background(Color.Red, CircleShape).size(16.dp), contentAlignment = Alignment.Center) { Text(unread.toString(), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold) }
                                            }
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
                                        Box(modifier = Modifier.size(10.dp).background(Color(0xFF4CAF50), CircleShape)); Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (trackedOrder != null) {
                                                val dongStr = if (trackedOrder.isDongOrder) " [ဒုံး: ${trackedOrder.dongPrice.toLong()}]" else ""
                                                Text(if(isEnglishMode) "Driving App Order$dongStr" else "App Order$dongStr ဖြင့် မောင်းနှင်နေပါသည်", color = Color(0xFF388E3C), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                Text("ID: ${OrderDisplayId.forOrder(trackedOrder)}", color = Color.Gray, fontSize = 11.sp)
                                            } else {
                                                val dongStr = if (isDongOrder) " [ဒုံး: ${dongPrice.toLong()}]" else ""
                                                Text(if(isEnglishMode) "Driving Manual Order$dongStr" else "လက်တား Order$dongStr ဖြင့် မောင်းနှင်နေပါသည်", color = Color(0xFFE53935), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            }
                                        }
                                        if (trackedOrder != null) {
                                            Row {
                                                val customerPhone = trackedOrder.customerPhone.trim()
                                                if (customerPhone.isNotBlank()) {
                                                    IconButton(
                                                        onClick = { contactCustomer(trackedOrder) },
                                                        modifier = Modifier.size(32.dp)
                                                    ) {
                                                        Icon(Icons.Default.Phone, "Call customer", tint = Color(0xFF388E3C), modifier = Modifier.size(20.dp))
                                                    }
                                                }
                                                Box {
                                                    IconButton(
                                                        onClick = { onOpenPrivateChat(trackedOrder.id) },
                                                        modifier = Modifier.size(32.dp)
                                                    ) {
                                                        Icon(Icons.Default.ChatBubbleOutline, "Chat creator", tint = PrimaryColor, modifier = Modifier.size(20.dp))
                                                    }
                                                    val unread = unreadPrivateCounts[trackedOrder.id] ?: 0
                                                    if (unread > 0) {
                                                        Box(
                                                            modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).background(Color.Red, CircleShape).size(16.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Text(unread.toString(), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            val displayItems = barItems.takeLast(if (compactHeight) 1 else 2)
                            if (displayItems.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { Box(modifier = Modifier.size(10.dp).background(Color.Gray, CircleShape)); Spacer(modifier = Modifier.width(8.dp)); Text(if(isEnglishMode) "No Active Orders" else "လက်ရှိ Order မရှိပါ", color = Color.Gray, fontSize = 15.sp) }
                            else { displayItems.forEachIndexed { index, content -> if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0xFFEEEEEE)); content() } }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(activeCount.toString(), fontSize = if (compactPhone) 28.sp else 36.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFFB0BEC5))
                            if (isStaffAccount) {
                                IconButton(
                                    onClick = { showStaffActiveOrders = true },
                                    modifier = Modifier.size(if (compactPhone) 34.dp else 40.dp)
                                ) {
                                    Icon(
                                        Icons.Default.LocalTaxi,
                                        contentDescription = "လက်ရှိ Active Order များ",
                                        tint = Color(0xFFFFB300),
                                        modifier = Modifier.size(if (compactPhone) 25.dp else 30.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                Column {
                MeterBottomBar(
                    isEnglishMode = isEnglishMode, isTracking = isTracking, trackingType = trackingType,
                    isDongOrder = isDongOrder, dongPrice = dongPrice, distance = distance,
                    fare = fare,
                    accumulatedWaitSeconds = accumulatedWaitSeconds, isWaitingTimerRunning = isWaitingTimerRunning,
                    showWaitingWarning = showWaitingWarning, localShowWaitWarning = localShowWaitWarning,
                    activeTrackedOrderId = activeTrackedOrderId, allOrders = allOrders,
                    currentUserAccount = currentUserAccount, myAcceptedOrders = myAcceptedOrders,
                    // Opening START and continuing an already accepted order are
                    // never wallet-gated. The manual-create branch remains gated.
                    isStartingTrip = isStartingTrip,
                    onStartClick = {
                        if (isStartingTrip) return@MeterBottomBar
                        isStartingTrip = true
                        scope.launch {
                            try {
                                runCatching {
                                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                                        action = "GET_CONNECTED_ORDER_STATE"
                                    )
                                }.onSuccess { state ->
                                    connectedOrderIdForStart = state.optString("connectedOrderId").trim()
                                    if (connectedOrderIdForStart.isNotBlank()) {
                                        val connectedOrderVisible = myAcceptedOrders.any {
                                            it.id == connectedOrderIdForStart
                                        }
                                        if (connectedOrderVisible) {
                                            showStartConfirm = true
                                        } else {
                                            snackbarHostState.showSnackbar(
                                                "Customer နှင့်ချိတ်ဆက်ထားသော App Order ကို Active Orders မှ ပြန်စစ်ပါ။"
                                            )
                                        }
                                    } else if (myAcceptedOrders.isEmpty()) {
                                        showManualStartDialog = true
                                    } else {
                                        showStartConfirm = true
                                    }
                                }.onFailure { error ->
                                    snackbarHostState.showSnackbar(
                                        error.message?.takeIf { it.isNotBlank() }
                                            ?: "Customer ချိတ်ဆက်မှုအခြေအနေ စစ်ဆေးမရပါ။"
                                    )
                                }
                            } finally {
                                isStartingTrip = false
                            }
                        }
                    },
                    onStopClick = { showStopConfirm = true },
                    onToggleWaitTimer = onToggleWaitTimer,
                    onDismissWaitWarning = { onDismissWaitWarning(); localShowWaitWarning = false; stopAlarmSound() },
                    // Demands are allowed on fixed-price Customer trips too.
                    onShowExtraChargeDialog = { showExtraChargeDialog = true },
                    allowDemandsOnFixed = frozenCustomerFixedFare
                )
                }
            }
        ) { paddingValues ->
            Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
                LaunchedEffect(Unit) { taxiIconYellow = createCarBitmap(0); taxiIconActive = createCarBitmap(1); taxiIconOffline = createCarBitmap(2) }
                var isMapVisible by remember { mutableStateOf(true) }
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) isMapVisible = true else if (event == Lifecycle.Event.ON_STOP) isMapVisible = false }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                if (isMapVisible) {
                    SharedGoogleMap(
                        currentLat = currentLat, currentLng = currentLng, currentBearing = currentBearing,
                        routePoints = currentRoute, routeSegments = currentRouteSegments, markerIcon = if (isOfflineMode) taxiIconOffline else if (isTracking) taxiIconActive else taxiIconYellow,
                        startLatLng = startLatLng, isTracking = isTracking,
                        customerPickupOrder = allOrders.firstOrNull {
                            com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupMarkerPolicy.eligible(
                                it.customerPortalOrder, it.isManualTrip, it.iceOrder, it.distanceOver100m,
                                it.status, it.acceptedBy, sessionPhone)
                        }
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    val navigationOrder = allOrders.firstOrNull { it.id == activeTrackedOrderId && it.acceptedBy == sessionPhone }
                        ?: myAcceptedOrders.firstOrNull()
                    val showCustomerFlowQueue = myAcceptedOrders.any { it.customerPortalOrder }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (compactHeight) 110.dp else 160.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        com.christayza.pickuptaxi.feature.customerflow.DriverOrderNavigation(
                            navigationOrder, isTracking && navigationOrder?.id == activeTrackedOrderId)
                        if (showCustomerFlowQueue) com.christayza.pickuptaxi.feature.customerflow.CustomerFlowQueue(onAcceptedOrder = { id ->
                            meterViewModel.refreshCustomerFareMode(id)
                        })
                    }

                    // Keep creator orders visible without making the app bar taller.
                    // The panel floats over the map and manages its own LazyColumn scroll
                    // (never wrapped in an outer verticalScroll).
                    // Every poster (staff too) sees the orders they posted.
                    if (creatorActiveOrders.isNotEmpty()) {
                        CreatorOrderStatusPanel(
                            orders = creatorActiveOrders,
                            onOpenPrivateChat = onOpenPrivateChat,
                            modifier = Modifier
                                .padding(
                                    horizontal = if (compactPhone) 6.dp else 10.dp,
                                    vertical = if (compactHeight) 4.dp else 8.dp
                                )
                        )
                    }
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
