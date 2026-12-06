package com.christayza.pickuptaxi.ui.screens.customer

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import com.christayza.pickuptaxi.ui.components.dialog.TripReceiptDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import android.os.SystemClock
import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.media.MediaRecorder
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import kotlinx.coroutines.delay
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.maps.model.LatLng
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.ID
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.taxi.core.ui.screens.customer.CustomerReceiptMapper

private enum class CustomerMapTarget { PICKUP, DROPOFF }
private val CustomerSurface = Color(0xFFF4F7F5)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerHomeScreen(
    currentUserAccount: UserAccount?,
    allOrders: List<RideOrder>,
    onMyOrders: () -> Unit,
    onOpenPrivateChat: (String) -> Unit,
    onOpenSupportChat: () -> Unit,
    onHistory: () -> Unit,
    onProfile: () -> Unit,
    onNotifications: () -> Unit,
    onLogout: () -> Unit
) {
    val context = LocalContext.current
    val customerIdentityPrefs = remember(context) {
        context.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
    }
    val customerDisplayName =
        currentUserAccount?.driverName?.trim()?.takeIf { it.isNotBlank() }
            ?: customerIdentityPrefs.getString("CALLME_CUSTOMER_NAME", "").orEmpty().trim()
                .ifBlank { "Customer" }
    val customerDisplayId =
        currentUserAccount?.userId?.trim()?.takeIf { it.isNotBlank() }
            ?: customerIdentityPrefs.getString("LOGGED_IN_USER_ID", "").orEmpty().trim()
                .ifBlank { "CID" }

    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    androidx.activity.compose.BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    val fused = remember { LocationServices.getFusedLocationProviderClient(context) }
    val walletEpoch by SessionEventGate.sessionEpoch.collectAsState()
    val walletLifecycleOwner = LocalLifecycleOwner.current
    val cachedAvatarOwnerId = currentUserAccount?.userId?.trim()?.takeIf { it.isNotBlank() }
        ?: customerIdentityPrefs.getString("LOGGED_IN_USER_ID", "").orEmpty().trim()
    var customerAvatar by remember(cachedAvatarOwnerId, walletEpoch) {
        mutableStateOf(
            if (cachedAvatarOwnerId.isBlank()) "" else customerIdentityPrefs.getString("customer_avatar_$cachedAvatarOwnerId", "").orEmpty()
        )
    }
    fun refreshCustomerAvatar() {
        if (walletEpoch.isBlank() || currentUserAccount == null) return
        val expected = walletEpoch; val cid = currentUserAccount.userId
        scope.launch {
            try {
                val profile = V39BusinessApi.call("CUSTOMER_PROFILE_GET", expectedSessionEpoch = expected).getJSONObject("profile")
                require(profile.getString("userId") == cid)
                SessionEventGate.runIfCurrent(expected) {
                    customerAvatar = profile.optString("profileImageUrl")
                    customerIdentityPrefs.edit().putString("customer_avatar_$cid", customerAvatar).apply()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the last verified avatar. */ }
        }
    }
    val customerPhone = currentUserAccount?.phone.orEmpty().trim()
    val customerId = currentUserAccount?.userId.orEmpty().trim()

    var plannedOrderId by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf(UUID.randomUUID().toString()) }
    var quoteBusy by remember { mutableStateOf(false) }
    var quoteError by remember { mutableStateOf("") }
    var quoteRefresh by remember { mutableStateOf(0) }
    var pickup by remember(customerId, walletEpoch) { mutableStateOf<LatLng?>(null) }
    var dropoff by remember(customerId, walletEpoch) { mutableStateOf<LatLng?>(null) }
    var pickupName by remember(customerId, walletEpoch) { mutableStateOf("") }
    var dropoffName by remember(customerId, walletEpoch) { mutableStateOf("") }
    var note by remember(customerId, walletEpoch) { mutableStateOf("") }
    var dispatch by remember(customerId, walletEpoch) { mutableStateOf("DISTANCE") }
    var quote by remember(plannedOrderId, walletEpoch, pickup, dropoff, dispatch) { mutableStateOf<JSONObject?>(null) }
    var busy by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var message by remember(customerId, walletEpoch) { mutableStateOf("") }
    var mapTarget by remember(customerId, walletEpoch) { mutableStateOf<CustomerMapTarget?>(null) }
    var recorder by remember(customerId, walletEpoch) { mutableStateOf<MediaRecorder?>(null) }
    var recordingLease by remember(customerId, walletEpoch) { mutableStateOf<Long?>(null) }
    var audioFile by remember(customerId, walletEpoch) { mutableStateOf<File?>(null) }
    var recording by remember(customerId, walletEpoch) { mutableStateOf(false) }

    LaunchedEffect(currentUserAccount?.userId, currentUserAccount?.role) {
        val isCustomer = true
        context.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("CALLME_CUSTOMER_MODE", true).putString("USER_ROLE", "Customer").apply()
        if (isCustomer) {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (token.isNotBlank()) {
                    scope.launch {
                        runCatching {
                            V39BusinessApi.call(
                                "CUSTOMER_FCM_TOKEN_SYNC",
                                JSONObject().put("fcmToken", token)
                            )
                        }
                    }
                }
            }
        }
    }
    val terminalStatuses = remember {
        setOf("completed", "cancelled", "canceled", "rejected", "frozen", "ice", "deleted", "archived", "expired", "complete")
    }
    var cancelledSearchId by remember(customerId, walletEpoch) { mutableStateOf("") }
    var cancelBusy by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var cancelError by remember(customerId, walletEpoch) { mutableStateOf<String?>(null) }
    // An acknowledged booking does not wait for the Driver cookie feed.
    var customerHomeRows by remember(customerId, walletEpoch) { mutableStateOf<List<RideOrder>>(emptyList()) }
    var customerHomeLoaded by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var customerHomeFeedError by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var customerBookingAck by remember(customerId, walletEpoch) { mutableStateOf<RideOrder?>(null) }
    var customerBookingRefresh by remember(customerId, walletEpoch) { mutableIntStateOf(0) }
    val customerPresentedOrders = CustomerBookingPresentation.merge(
        if (customerHomeLoaded) customerHomeRows else allOrders, customerBookingAck, customerId)
    val activeOrder = remember(customerPresentedOrders, customerId, cancelledSearchId) {
        customerPresentedOrders.filter { it.id != cancelledSearchId && CustomerBookingPresentation.active(it, customerId) }
            .maxByOrNull { it.timestamp }
    }
    val latestCustomerPresentation by rememberUpdatedState(activeOrder ?: customerBookingAck)

    val trackingForeground by AppSyncCoordinator.isForeground.collectAsState()
    LaunchedEffect(customerId, walletEpoch, trackingForeground, customerBookingRefresh) {
        if (customerId.isBlank() || walletEpoch.isBlank() || !trackingForeground) return@LaunchedEffect
        val expectedEpoch = walletEpoch
        var consecutiveFailures = 0
        while (true) {
            try {
                val rows = CustomerHomeOrderReader.current(customerId, expectedEpoch, latestCustomerPresentation)
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    customerHomeRows = rows
                    customerHomeLoaded = true
                    customerHomeFeedError = false
                    if (rows.any { it.id == customerBookingAck?.id }) customerBookingAck = null
                }
                consecutiveFailures = 0
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(6)
                SessionEventGate.runIfCurrent(expectedEpoch) { customerHomeFeedError = true }
            }
            val errorBackoff = when (consecutiveFailures) {
                1 -> 5_000L
                2 -> 10_000L
                3 -> 20_000L
                else -> 60_000L
            }
            delay(if (consecutiveFailures > 0) errorBackoff
                else if (!customerHomeLoaded) 5_000L
                else if (latestCustomerPresentation?.acceptedBy?.isNotBlank() == true) 15_000L
                else if (latestCustomerPresentation != null) 5_000L else 60_000L)
        }
    }
    // A chat message or an order push for this Customer (the driver added or removed a
    // demand, the trip changed) re-reads the current ride at once instead of waiting for the next 15 s refresh.
    LaunchedEffect(customerId, walletEpoch) {
        if (customerId.isBlank() || walletEpoch.isBlank()) return@LaunchedEffect
        kotlinx.coroutines.flow.merge(
            AppSyncCoordinator.chatRefresh.drop(1).map { 0 },
            AppSyncCoordinator.refreshVersion.drop(1).map { 0 }
        ).collect {
            if (latestCustomerPresentation?.acceptedBy?.isNotBlank() == true) {
                delay(400L) // let the server finish the write the push announced
                customerBookingRefresh++
            }
        }
    }
    val trackingOrderId = activeOrder?.id.orEmpty()
    val acceptedPhone = activeOrder?.acceptedBy.orEmpty().trim()
    var liveDriverPoint by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<LatLng?>(null) }
    var lastVerifiedDriverFix by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf(0L) }
    var liveDriverBearing by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<Float?>(null) }
    var liveRoutePoints by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<List<LatLng>>(emptyList()) }
    var liveRouteAttribution by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("") }
    var liveRouteIsRoad by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf(false) }
    var liveRideStage by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("") }
    var liveDriverInfo by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<JSONObject?>(null) }
    var liveTrackingMessage by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("Waiting for driver GPS") }
    var liveTrackingError by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf(false) }
    val trackingStatus = activeOrder?.status.orEmpty().trim().lowercase().replace("_", "")
    LaunchedEffect(trackingOrderId, acceptedPhone, walletEpoch, trackingForeground, trackingStatus) {
        liveTrackingError = false
        if (!trackingForeground || trackingOrderId.isBlank() || acceptedPhone.isBlank() || walletEpoch.isBlank()) return@LaunchedEffect
        val expectedEpoch = walletEpoch
        var lastRouteRequestAt = 0L
        var lastRouteTarget = ""
        while (true) {
            try {
                val wantedTarget = if (activeOrder?.let { com.taxi.core.ui.components.orders.TransferOrderUiPolicy.hasStarted(it, liveRideStage) } == true) "destination" else "pickup"
                val routeNow = android.os.SystemClock.elapsedRealtime()
                val requestRoute = lastRouteRequestAt == 0L || wantedTarget != lastRouteTarget || routeNow - lastRouteRequestAt >= 10_000L
                if (requestRoute) { lastRouteRequestAt = routeNow; lastRouteTarget = wantedTarget }
                val response = V39BusinessApi.call(
                    "CUSTOMER_DRIVER_TRACKING",
                    JSONObject().put("orderId", trackingOrderId).put("includeRoute", requestRoute).put("routeProvider", "self-hosted-only").put("routeTarget", wantedTarget).put("includeDriverInfo", liveDriverInfo == null),
                    expectedSessionEpoch = expectedEpoch
                )
                if (response.optString("orderId") != trackingOrderId) throw IllegalStateException("Tracking order mismatch")
                val driver = response.optJSONObject("driver")
                val lat = driver?.optDouble("lat", Double.NaN) ?: Double.NaN
                val lng = driver?.optDouble("lng", Double.NaN) ?: Double.NaN
                // The driver's fix time is server time; judge its age on the server clock
                // (a Customer phone clock a little behind made every position look "from the future": no car).
                val age = com.christayza.pickuptaxi.utils.ServerClock.now() - (driver?.optLong("lastUpdated", 0L) ?: 0L)
                val point = if (driver?.optString("phone") == acceptedPhone &&
                    lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 &&
                    !(lat == 0.0 && lng == 0.0) && age in -10_000L..180_000L) LatLng(lat, lng) else null
                val route = response.optJSONObject("route")
                val decoded = if (route?.optBoolean("available", false) == true && route.optString("provider") == "self-hosted-ors")
                    decodeCustomerPickupRoute(route.optString("encodedPolyline")) else emptyList()
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    if (requestRoute) liveRouteAttribution = if (decoded.size >= 2) route?.optString("attribution").orEmpty() else ""
                    liveTrackingMessage = when (response.optString("driverLocationState")) {
                        "missing" -> "Driver GPS မပို့ရသေးပါ"
                        "stale" -> "Driver GPS အဟောင်းဖြစ်နေပါသည် • အသစ်စောင့်နေသည်"
                        "invalid" -> "Driver GPS မမှန်ကန်ပါ • အသစ်စောင့်နေသည်"
                        "closed" -> "ဒီ Order ပြီးဆုံး/ပိတ်ထားပါသည်"
                        else -> "Waiting for driver GPS"
                    }
                    liveRideStage = response.optString("rideStage")
                    val verifiedStatus = response.optString("status")
                    if (verifiedStatus.isNotBlank()) {
                        customerHomeRows = customerHomeRows.map { row ->
                            if (row.id == trackingOrderId) row.copy(status = verifiedStatus,
                                distanceOver100m = row.distanceOver100m || liveRideStage == "departed") else row
                        }
                    }
                    // Tracking may
                    // advance before the order-list distance flag refreshes.
                    val event = liveRideStage
                    if (event in setOf("departed", "completed") &&
                        com.christayza.pickuptaxi.navigation.CustomerLifecycleEventPolicy.canPlayTrackedEvent(
                            context, customerId, trackingOrderId, event, expectedEpoch)) {
                        com.christayza.pickuptaxi.navigation.CustomerLifecycleEventPolicy.playOnce(
                            context, customerId, trackingOrderId, event, expectedEpoch)
                    }
                    response.optJSONObject("driverInfo")?.let { liveDriverInfo = it }
                    liveTrackingError = false
                    val incomingFix = driver?.optLong("lastUpdated", 0L) ?: 0L
                    if (point == null || incomingFix >= lastVerifiedDriverFix) {
                        liveDriverPoint = point
                        liveDriverBearing = if (point != null) driver?.optDouble("bearing", Double.NaN)
                            ?.takeIf { it.isFinite() && it in 0.0..360.0 }?.toFloat() else null
                        if (point != null) lastVerifiedDriverFix = incomingFix
                    }
                    if (point == null) {
                        liveRoutePoints = emptyList(); liveRouteIsRoad = false
                    } else if (requestRoute) {
                        liveRoutePoints = decoded; liveRouteIsRoad = decoded.size >= 2
                    } // Keep the last confirmed road line between throttled route refreshes.
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    liveTrackingError = true
                    // A transient refresh failure does not erase a still-fresh confirmed position.
                    if (lastVerifiedDriverFix <= 0L || com.christayza.pickuptaxi.utils.ServerClock.now() - lastVerifiedDriverFix > 180_000L) {
                        liveRouteAttribution = ""
                        liveDriverPoint = null; liveDriverBearing = null; liveRoutePoints = emptyList(); liveRouteIsRoad = false
                    }
                }
            }
            delay(5_000L)
        }
    }

    val rideLifecyclePrefs = remember(context) { context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE) }
    val lastRidePrefKey = "last_active_$customerDisplayId"
    var lastPresentedActiveOrderId by remember(currentUserAccount?.userId, walletEpoch) {
        mutableStateOf(rideLifecyclePrefs.getString(lastRidePrefKey, null))
    }
    var completedPresentationOrder by remember(currentUserAccount?.userId) { mutableStateOf<RideOrder?>(null) }
    LaunchedEffect(activeOrder?.id, customerPresentedOrders) {
        if (activeOrder != null) {
            lastPresentedActiveOrderId = activeOrder.id
            rideLifecyclePrefs.edit().putString(lastRidePrefKey, activeOrder.id).apply()
            completedPresentationOrder = null
        } else {
            val lastId = lastPresentedActiveOrderId
            if (!lastId.isNullOrBlank()) {
                val completed = customerPresentedOrders.firstOrNull {
                    it.id == lastId && it.status.trim().lowercase() == "completed" && it.customerPortalOrder &&
                        (customerId.isNotBlank() && it.creatorId.trim() == customerId)
                }
                if (completed != null) {
                    completedPresentationOrder = completed
                    lastPresentedActiveOrderId = null
                }
            }
        }
    }

    var customerReceipt by remember(completedPresentationOrder?.id, walletEpoch) { mutableStateOf<JSONObject?>(null) }
    var receiptError by remember(completedPresentationOrder?.id, walletEpoch) { mutableStateOf(false) }
    var receiptDismissed by remember(completedPresentationOrder?.id, walletEpoch) {
        mutableStateOf(rideLifecyclePrefs.getBoolean("receipt_dismissed:${completedPresentationOrder?.id}", false))
    }
    var receiptRetry by remember(completedPresentationOrder?.id, walletEpoch) { mutableStateOf(0) }
    LaunchedEffect(completedPresentationOrder?.id, walletEpoch, trackingForeground, receiptDismissed, receiptRetry) {
        val orderId = completedPresentationOrder?.id ?: return@LaunchedEffect
        if (walletEpoch.isBlank() || !trackingForeground || receiptDismissed) return@LaunchedEffect
        val expectedEpoch = walletEpoch
        var pollAttempt = 0
        while (true) {
            try {
                val response = V39BusinessApi.call("CUSTOMER_RIDE_RECEIPT", JSONObject().put("orderId", orderId), expectedSessionEpoch = expectedEpoch)
                if (response.optString("orderId") != orderId) throw IllegalStateException("Receipt order mismatch")
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    customerReceipt = response.optJSONObject("receipt")
                    receiptError = false
                }
                if (response.optBoolean("ready") && customerReceipt != null) break
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { SessionEventGate.runIfCurrent(expectedEpoch) { receiptError = true } }
            pollAttempt = (pollAttempt + 1).coerceAtMost(4)
            delay(when (pollAttempt) {
                1 -> 5_000L
                2 -> 10_000L
                3 -> 20_000L
                else -> 30_000L
            })
        }
    }
    completedPresentationOrder?.takeIf { !receiptDismissed }?.let { completed ->
        CustomerRideReceiptDialog(completed, customerReceipt, receiptError,
            onRetry = { receiptRetry++ }, onDismiss = {
                receiptDismissed = true
                rideLifecyclePrefs.edit().putBoolean("receipt_dismissed:${completed.id}", true).apply()
            })
    }

    fun cancelSearching(allowDriverCompensation: Boolean = false) {
        val order = activeOrder ?: return
        if (cancelBusy || walletEpoch.isBlank() || customerId.isBlank() || order.creatorId.trim() != customerId) return
        if (!com.christayza.pickuptaxi.utils.CustomerOrderSafetyPolicy.searching(order.status, order.acceptedBy, order.acceptedById, order.isManualTrip, order.distanceOver100m) || liveRideStage in setOf("arrived", "departed")) return
        val expectedDriverId = order.acceptedById.trim()
        // Searching cancellation cannot silently cancel a newly accepted ride without confirmation.
        if (!allowDriverCompensation && order.acceptedBy.isNotBlank()) return
        if (allowDriverCompensation && (order.acceptedBy.isBlank() || expectedDriverId.isBlank())) return
        val id = order.id
        val epoch = walletEpoch
        cancelBusy = true; cancelError = null
        scope.launch {
            try {
                val payload = JSONObject().put("orderId", id)
                    .put("allowDriverCompensation", allowDriverCompensation)
                if (allowDriverCompensation) payload.put("expectedDriverId", expectedDriverId)
                val result = V39BusinessApi.call("CUSTOMER_CANCEL_SEARCH", payload, expectedSessionEpoch = epoch)
                require(result.optString("orderId") == id && result.optBoolean("cancelled"))
                SessionEventGate.runIfCurrent(epoch) { cancelledSearchId = id }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { SessionEventGate.runIfCurrent(epoch) {
                cancelError = if (allowDriverCompensation) "ဖျက်သိမ်းမရသေးပါ • ခရီးစဉ်အခြေအနေကို ပြန်စစ်ပါ"
                else "Driver လက်ခံထားပါက ဖျက်သိမ်းရန် အတည်ပြုပြီး ထပ်မံကြိုးစားပါ"
            } }
            finally { SessionEventGate.runIfCurrent(epoch) { cancelBusy = false } }
        }
    }

    LaunchedEffect(currentUserAccount?.userId, walletEpoch) { refreshCustomerAvatar() }
    DisposableEffect(walletLifecycleOwner, currentUserAccount?.userId, walletEpoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) { refreshCustomerAvatar() }
        }
        walletLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { walletLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var locationBusy by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var pickupRequest by remember(customerId, walletEpoch) { mutableStateOf(0) }
    var bookingPending by remember(customerId, walletEpoch) { mutableStateOf(false) }
    var locationPermissionEpoch by remember { mutableStateOf<String?>(null) }
    var microphonePermissionEpoch by remember { mutableStateOf<String?>(null) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val owner = locationPermissionEpoch
        locationPermissionEpoch = null
        if (CustomerBookingCleanupPolicy.ownsPermission(owner, walletEpoch) && SessionEventGate.isCurrent(owner.orEmpty())) {
            locationBusy = false
            if (grants.values.any { it }) pickupRequest++
            else { bookingPending = false; message = "Location permission လိုအပ်ပါသည်။" }
        }
    }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val owner = microphonePermissionEpoch
        microphonePermissionEpoch = null
        if (CustomerBookingCleanupPolicy.ownsPermission(owner, walletEpoch) && SessionEventGate.isCurrent(owner.orEmpty()) && !granted)
            message = "Microphone permission လိုအပ်ပါသည်။"
    }
    fun freshPickup() {
        if (busy || recording || locationBusy) return
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            if (locationPermissionEpoch != null) { bookingPending = false; return }
            locationPermissionEpoch = walletEpoch
            locationBusy = true
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else pickupRequest++
    }
    LaunchedEffect(customerId, walletEpoch) {
        if (customerId.isNotBlank() && walletEpoch.isNotBlank() && pickup == null && activeOrder == null) freshPickup()
    }
    LaunchedEffect(pickupRequest, customerId, walletEpoch) {
        if (pickupRequest == 0 || walletEpoch.isBlank()) return@LaunchedEffect
        locationBusy = true
        val epoch = walletEpoch; val previous = pickup; val previousName = pickupName
        val token = CancellationTokenSource()
        try {
            val fix = withTimeout(15_000L) {
                suspendCancellableCoroutine<android.location.Location?> { continuation ->
                    continuation.invokeOnCancellation { token.cancel() }
                    try {
                        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token)
                            .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                            .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
                            .addOnCanceledListener { continuation.cancel() }
                    } catch (error: Exception) { if (continuation.isActive) continuation.resumeWithException(error) }
                }
            }
            require(fix != null && CustomerBookingCleanupPolicy.usableFix(fix.latitude, fix.longitude,
                (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000L))
            val resolvedPoint = LatLng(fix.latitude, fix.longitude)
            val resolvedName = CustomerPlaceSearch.resolveName(context, resolvedPoint, epoch)
            SessionEventGate.runIfCurrent(epoch) {
                // A manually selected location wins over an in-flight GPS/name request.
                if (pickup == previous && pickupName == previousName) {
                    pickup = resolvedPoint
                    pickupName = resolvedName
                    message = ""
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            SessionEventGate.runIfCurrent(epoch) { bookingPending = false; message = "လက်ရှိ Location မရသေးပါ။ GPS ဖွင့်ပြီး ပြန်ကြိုးစားပါ။" }
        } finally { token.cancel(); SessionEventGate.runIfCurrent(epoch) { locationBusy = false } }
    }
    var recordingStartedAt by remember(customerId, walletEpoch) { mutableStateOf(0L) }
    var audioDurationMs by remember(customerId, walletEpoch) { mutableStateOf(0L) }
    fun stopRecording(expectedLease: Long? = recordingLease, keep: Boolean = true) {
        if (expectedLease == null || recordingLease != expectedLease) return
        val lease = recordingLease; recordingLease = null
        val stopped = runCatching { recorder?.stop() }.isSuccess
        runCatching { recorder?.release() }
        recorder = null; recording = false
        val duration = SystemClock.elapsedRealtime() - recordingStartedAt
        val clip = audioFile
        if (CustomerBookingCleanupPolicy.validAudio(keep && stopped, duration, clip?.length() ?: 0L)) {
            audioDurationMs = duration.coerceAtMost(120_000L); message = ""
        } else { clip?.delete(); audioFile = null; audioDurationMs = 0L }
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
    }
    fun startRecording() {
        if (recording || busy || locationBusy || bookingPending) return
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (microphonePermissionEpoch != null) return
            microphonePermissionEpoch = walletEpoch
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO); return
        }
        var ownedLease: Long? = null
        if (!com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.acquireExclusive(context) {
                if (recordingLease == ownedLease) stopRecording(ownedLease, keep = false)
            }) {
            message = "အသံဖမ်းမရပါ: " + com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.lastFailureReason(); return
        }
        ownedLease = com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.currentLeaseId()
        recordingLease = ownedLease
        audioFile?.delete(); audioFile = null; audioDurationMs = 0L
        runCatching {
            val file = File(context.cacheDir,"customer_order_${System.currentTimeMillis()}.m4a")
            audioFile = file
            @Suppress("DEPRECATION")
            val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder = r
            r.setOnErrorListener { _, _, _ -> stopRecording(ownedLease, keep = false) }
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopRecording(ownedLease) }
            check(com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.verifySilence(ownedLease))
            r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); r.setMaxDuration(120_000)
            r.setOutputFile(file.absolutePath); r.prepare(); r.start()
            recordingStartedAt = SystemClock.elapsedRealtime(); recording = true; message = ""
        }.onFailure { stopRecording(ownedLease, keep = false); message = it.message ?: "အသံဖမ်းမရပါ" }
    }
    DisposableEffect(walletLifecycleOwner, customerId, walletEpoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) { bookingPending = false; stopRecording(keep = false) }
        }
        walletLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { walletLifecycleOwner.lifecycle.removeObserver(observer); stopRecording(keep = false); audioFile?.delete() }
    }

    // One debounced quote per point/type change; explicit retry shares the same server 5-request draft budget.
    LaunchedEffect(plannedOrderId, pickup, dropoff, dispatch, walletEpoch, quoteRefresh) {
        quote = null; quoteError = ""; quoteBusy = false
        val p = pickup ?: return@LaunchedEffect
        if (walletEpoch.isBlank()) return@LaunchedEffect
        val d = dropoff ?: return@LaunchedEffect; val expectedEpoch = walletEpoch; val exactDraft = plannedOrderId
        quoteBusy = true
        try {
            delay(600)
            val args = JSONObject().put("orderDocumentId", exactDraft).put("dispatchType", dispatch)
                .put("pickupLat", p.latitude).put("pickupLng", p.longitude)
            if (d != null) args.put("dropoffLat", d.latitude).put("dropoffLng", d.longitude)
            val verified = V39BusinessApi.call("CUSTOMER_FARE_QUOTE", args, expectedSessionEpoch = expectedEpoch)
            require(verified.getBoolean("fixed") == (d != null)) { "Quote mode မမှန်ပါ" }
            require(verified.getInt("adminCommissionKs") in 0..100_000_000)
            if (d != null) {
                require(verified.getString("quoteToken").isNotBlank())
                require(verified.getLong("expiresAt") > System.currentTimeMillis())
                require(verified.getInt("baseFareKs") in 0..100_000_000)
                require(verified.getInt("totalFareKs").toLong() == verified.getInt("baseFareKs").toLong() + verified.getInt("adminCommissionKs"))
                require(verified.getInt("totalFareKs") in 0..100_000_000)
            }
            SessionEventGate.runIfCurrent(expectedEpoch) {
                if (plannedOrderId == exactDraft && pickup == p && dropoff == d) quote = verified
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            SessionEventGate.runIfCurrent(expectedEpoch) { quoteError = com.christayza.pickuptaxi.feature.customerflow.customerBookingError(error) }
        } finally {
            if (SessionEventGate.isCurrent(expectedEpoch) && plannedOrderId == exactDraft && pickup == p && dropoff == d) quoteBusy = false
        }
    }
    var quoteExpired by remember(quote) {
        val exp = quote?.optLong("expiresAt") ?: 0L
        mutableStateOf(quote == null || exp <= System.currentTimeMillis())
    }
    LaunchedEffect(quote) {
        val currentQuote = quote
        if (currentQuote == null) {
            quoteExpired = true
            return@LaunchedEffect
        }
        val remainingMs = currentQuote.optLong("expiresAt") - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            quoteExpired = true
        } else {
            quoteExpired = false
            delay(remainingMs)
            quoteExpired = true
        }
    }
    com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupSharingEffect(activeOrder, liveRideStage)
    val quoteValid = quote != null && !quoteExpired
    val quoteRoute = remember(quote) {
        quote?.optJSONObject("route")?.optString("encodedPolyline")?.let(::decodeCustomerPickupRoute).orEmpty()
    }

    fun createOrder() {
        if (busy || recording || activeOrder != null) return
        if (!customerHomeLoaded) { message = "လက်ရှိ Order အခြေအနေကို ပြန်စစ်နေပါသည်။"; customerBookingRefresh++; return }
        if (!CustomerBookingCleanupPolicy.hasBookingDetails(dropoff != null, note, audioFile != null && audioDurationMs > 0L)) return
        val account=currentUserAccount ?: run { message="Customer account မရပါ"; return }
        val p=pickup ?: run { bookingPending = true; freshPickup(); return }
        val bookedQuote = quote?.takeIf { quoteValid }
        if (dropoff != null && bookedQuote?.optBoolean("fixed") != true) { message="လက်ရှိဈေးနှုန်းကို အရင်တွက်ပါ"; return }
        val expectedEpoch = walletEpoch; val id = plannedOrderId; val d = dropoff
        val bookedDispatch = "DISTANCE"; val bookedPickupName = pickupName; val bookedDropoffName = dropoffName
        val bookedNote = note
        val bookedAudioDuration = audioDurationMs
        val voice = audioFile?.takeIf { it.exists() && it.length() > 0 }
        busy = true; message = ""
        scope.launch {
            runCatching {
                // Customer must not inherit the shared Appwrite Account cookie session.
                val audioUrl = if (voice != null) {
                    try {
                        withContext(Dispatchers.IO) {
                            CustomerAnonymousOrderAudioUploader.upload(context, voice)
                        }
                    } catch (error: Exception) {
                        throw error
                    }
                } else {
                    ""
                }
                val now=System.currentTimeMillis()
                val data=JSONObject()
                    .put("customId",id).put("customerPhone",account.phone)
                    .put("pickupAddress",bookedPickupName.ifBlank{"${p.latitude}, ${p.longitude}"})
                    .put("dropoffAddress",bookedDropoffName)
                    .put("pickupLat",p.latitude).put("pickupLng",p.longitude)
                    .put("mapLink","https://maps.google.com/?q=${p.latitude},${p.longitude}")
                    .put("audioBase64",audioUrl).put("status","pending").put("timestamp",now)
                    .put("isDongOrder",(d != null)).put("dongPrice",0).put("appCommission",0).put("adminOrderCommission",0)
                    .put("serviceFee",0).put("customServiceFee",0).put("domeFee",0).put("excludedDriverIds",org.json.JSONArray())
                    .put("isLocked",false).put("isScheduled",false).put("scheduledAt",0)
                    .put("alertRevision",1).put("alertRequestedAt",now).put("alertExpiresAt",now+120000).put("scheduledReminderSentAt",0)
                    .put("dispatchRevision",1).put("dispatchType",bookedDispatch)
                    .put("dispatchCenterLat",if(bookedDispatch=="DISTANCE")p.latitude else 0.0)
                    .put("dispatchCenterLng",if(bookedDispatch=="DISTANCE")p.longitude else 0.0)
                    .put("dispatchCenterName",bookedPickupName).put("dispatchCenterSource","CUSTOMER_PICKUP").put("dispatchCenterRef","")
                    .put("dispatchStartedAt",now).put("dispatchWave","").put("dispatchHasClaim",false).put("dispatchClaimRevealAt",0)
                    .put("audioDurationMs",bookedAudioDuration).put("customerPortalOrder",true).put("paymentMethod","CASH")
                    .put("customerNote",bookedNote.trim().take(1000)).put("requestedVehicleClass","OTHERS")
                if(d!=null) data.put("dropoffMapLink","https://maps.google.com/?q=${d.latitude},${d.longitude}").put("dropoffLat",d.latitude).put("dropoffLng",d.longitude)
                val created=V39BusinessApi.call("CREATE_ORDER",JSONObject().put("orderDocumentId",id).put("operationKey","customer-order:$id").put("quoteToken",if (d != null) bookedQuote?.optString("quoteToken").orEmpty() else "").put("orderData",data), expectedSessionEpoch = expectedEpoch)
                if (!SessionEventGate.isCurrent(expectedEpoch)) throw CancellationException("Customer session changed")
                check(created.optString("orderId") == id) { "Booking acknowledgement does not match requested order" }
                val display=created.optString("displayId").ifBlank{id.takeLast(8)}
                val acknowledgedStatus = created.getString("status")
                if (created.optBoolean("recovered")) {
                    // Recovery must use the original server row, never changed draft locations or a new quote.
                    val recovered = CustomerHomeOrderReader.current(customerId, expectedEpoch, null)
                    check(recovered.any { it.id == id } || CustomerBookingPresentation.closed(acknowledgedStatus)) { "Original booking is still being checked" }
                    customerHomeRows = recovered; customerHomeLoaded = true
                } else {
                    val seed = JSONObject(data.toString()).put("creatorId", customerId).put("createdBy", account.phone)
                        .put("customerPortalOrder", true).put("visibleOrderId", display).put("orderDisplayIdV2", display)
                        .put("customerName", customerDisplayName)
                    if (d != null && bookedQuote != null) seed.put("dongPrice", bookedQuote.getInt("baseFareKs"))
                        .put("adminOrderCommission", bookedQuote.getInt("adminCommissionKs")).put("cost", bookedQuote.getInt("totalFareKs"))
                    val wire = mutableMapOf<String, Any>()
                    seed.keys().forEach { key -> if (!seed.isNull(key)) wire[key] = seed.get(key) }
                    val projection = com.christayza.pickuptaxi.repository.OrderDocumentMapper.fromWire(wire, id)
                    customerBookingAck = CustomerBookingPresentation.acknowledge(projection, id, created.getString("orderId"), acknowledgedStatus, customerId)
                }
                customerBookingRefresh++
                plannedOrderId=UUID.randomUUID().toString();quote=null
                pickup=null;dropoff=null;pickupName="";dropoffName="";note="";audioFile?.delete();audioFile=null;audioDurationMs=0L;dispatch="DISTANCE"
                message=""
            }.onFailure {
                if (it is CancellationException) throw it
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    // Keep plannedOrderId/operationKey unchanged after an uncertain response.
                    val errorCode = (it as? com.taxi.core.backend.V39BackendException)?.code.orEmpty()
                    message = if (errorCode.startsWith("CUSTOMER_QUOTE_") || errorCode.startsWith("CUSTOMER_ROUTE_") || errorCode == "CUSTOMER_PRICING_INVALID") {
                        quote = null; quoteRefresh++
                        com.christayza.pickuptaxi.feature.customerflow.customerBookingError(it)
                    } else "Order အခြေအနေကို ပြန်စစ်နေပါသည်။ ခလုတ်ကို ထပ်မနှိပ်သေးပါနှင့်။"
                    customerBookingRefresh++
                }
            }
            SessionEventGate.runIfCurrent(expectedEpoch) { busy=false }
        }
    }

    LaunchedEffect(bookingPending, pickup, dropoff, quoteValid, quoteBusy, quoteError, walletEpoch) {
        if (bookingPending && pickup != null && (dropoff == null || (quoteValid && !quoteBusy))) {
            bookingPending = false; createOrder()
        } else if (bookingPending && quoteError.isNotBlank() && !quoteBusy) bookingPending = false
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            CustomerIdentityDrawerContent(
                displayName = customerDisplayName,
                avatarUrl = customerAvatar,
                customerId = customerDisplayId,
                onMyOrders = onMyOrders,
                onHistory = onHistory,
                onProfile = onProfile,
                onNotifications = onNotifications,
                onSupportChat = onOpenSupportChat,
                onLogout = onLogout,
                onClose = { scope.launch { drawerState.close() } }
            )
        }
    ) {
        Scaffold(containerColor = CustomerSurface) { pad ->
            if (completedPresentationOrder != null) {
                CustomerShowcaseCompletionUx(
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    fareKs = customerReceipt?.takeIf { it.has("cost") }?.optInt("cost") ?: completedPresentationOrder!!.cost,
                    onReceipt = {
                        rideLifecyclePrefs.edit().remove("receipt_dismissed:${completedPresentationOrder?.id}").apply()
                        receiptDismissed = false; receiptRetry++
                    },
                    order = completedPresentationOrder!!,
                    onDone = {
                        rideLifecyclePrefs.edit().remove(lastRidePrefKey).apply()
                        lastPresentedActiveOrderId = null
                        completedPresentationOrder = null
                    },
                    onMyOrders = onMyOrders
                )
            } else if (activeOrder == null) {
                CustomerBookingPanel(
                    modifier = Modifier.fillMaxSize().padding(pad),
                    pickupPoint = pickup, dropoffPoint = dropoff, quote = quote,
                    quoteBusy = quoteBusy, quoteError = quoteError, quoteValid = quoteValid,
                    quoteRoute = quoteRoute, onRefreshQuote = { quoteRefresh++ },
                    onClearDropoff = { if (!busy) { dropoff = null; dropoffName = "" } },
                    pickupName = pickupName,
                    dropoffName = dropoffName,
                    note = note,
                    dispatch = dispatch,
                    recording = recording,
                    hasAudio = !recording && audioDurationMs > 0L && audioFile != null,
                    busy = busy || locationBusy || bookingPending || !customerHomeLoaded,
                    message = message.ifBlank { if (customerHomeFeedError) "သင့် Order အခြေအနေ ပြန်ယူမရသေးပါ။ အင်တာနက်ချိတ်ပြီး ပြန်စောင့်ပါ။"
                        else if (!customerHomeLoaded) "လက်ရှိ Order အခြေအနေကို စစ်နေပါသည်။" else "" },
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    onOpenNotifications = onNotifications,
                        onMyOrders = onMyOrders,
                    onFreshPickup = { if (!busy) freshPickup() },
                    onPickupMap = { if (!busy) mapTarget = CustomerMapTarget.PICKUP },
                    onDropoffMap = { if (!busy) mapTarget = CustomerMapTarget.DROPOFF },
                    onStartRecording = { startRecording() },
                    onStopRecording = { keep -> stopRecording(keep = keep) },
                    onNote = { note = it.take(1000) },
                    onDispatch = { if (!busy) dispatch = "DISTANCE" },
                    onCreateOrder = { createOrder() }
                )
            } else {
                Column(Modifier.fillMaxSize().padding(pad)) {
                com.christayza.pickuptaxi.feature.customerflow.CustomerDestinationChangeControl(activeOrder)
                CustomerRidePanel(
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    modifier = Modifier.weight(1f),
                    order = activeOrder,
                    liveDriverPoint = liveDriverPoint,
                    liveDriverBearing = liveDriverBearing,
                    liveTrackingError = liveTrackingError,
        liveTrackingMessage = liveTrackingMessage,
                    liveRoutePoints = liveRoutePoints,
                    liveRouteIsRoad = liveRouteIsRoad,
                    liveRouteAttribution = liveRouteAttribution,
                    onMyOrders = onMyOrders,
                    onOpenOrderChat = { onOpenPrivateChat(activeOrder.id) },
                    rideStage = if (activeOrder.distanceOver100m) "departed" else liveRideStage,
                    driverInfo = liveDriverInfo,
                    onOpenSupportChat = onOpenSupportChat,
                    onCancel = { allowCompensation -> cancelSearching(allowCompensation) }, cancelBusy = cancelBusy, cancelError = cancelError
                )
                }
            }
        }
    }

    mapTarget?.let { target ->
        CustomerMapPicker(
            target = target,
            initial = if (target == CustomerMapTarget.PICKUP) pickup else dropoff,
            onDismiss = { mapTarget = null },
            onSelected = { p, cleanLabel ->
                if (target == CustomerMapTarget.PICKUP) {
                    pickup = p
                    pickupName = cleanLabel
                } else {
                    dropoff = p
                    dropoffName = cleanLabel
                }
                mapTarget = null
            }
        )
    }
}

@Composable
private fun CustomerBookingPanel(
    modifier: Modifier,
    pickupPoint: LatLng?, dropoffPoint: LatLng?, quote: JSONObject?,
    quoteBusy: Boolean, quoteError: String, quoteValid: Boolean, quoteRoute: List<LatLng>,
    onRefreshQuote: () -> Unit, onClearDropoff: () -> Unit,
    pickupName: String,
    dropoffName: String,
    note: String,
    dispatch: String,
    recording: Boolean,
    hasAudio: Boolean,
    busy: Boolean,
    message: String,
    onOpenMenu: () -> Unit,
    onOpenNotifications: () -> Unit,
    onMyOrders: () -> Unit,
    onFreshPickup: () -> Unit,
    onPickupMap: () -> Unit,
    onDropoffMap: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: (Boolean) -> Unit,
    onNote: (String) -> Unit,
    onDispatch: (String) -> Unit,
    onCreateOrder: () -> Unit
) {
    CustomerShowcaseBookingUx(
        modifier = modifier,
        pickupPoint = pickupPoint, dropoffPoint = dropoffPoint, quote = quote,
        quoteBusy = quoteBusy, quoteError = quoteError, quoteValid = quoteValid,
        quoteRoute = quoteRoute, onRefreshQuote = onRefreshQuote, onClearDropoff = onClearDropoff,
        pickupName = pickupName,
        dropoffName = dropoffName,
        note = note,
        dispatch = dispatch,
        recording = recording,
        hasAudio = hasAudio,
        busy = busy,
        message = message,
        onOpenMenu = onOpenMenu,
        onOpenNotifications = onOpenNotifications,
        onMyOrders = onMyOrders,
        onFreshPickup = onFreshPickup,
        onPickupMap = onPickupMap,
        onDropoffMap = onDropoffMap,
        onStartRecording = onStartRecording,
        onStopRecording = onStopRecording,
        onNote = onNote,
        onDispatch = onDispatch,
        onCreateOrder = onCreateOrder
    )
}

@Composable
private fun CustomerRidePanel(
    onOpenMenu: () -> Unit,
    modifier: Modifier,
    order: RideOrder,
    liveDriverPoint: LatLng?,
    liveDriverBearing: Float?,
    liveTrackingError: Boolean,
    liveTrackingMessage: String,
    liveRoutePoints: List<LatLng>,
    liveRouteIsRoad: Boolean,
    liveRouteAttribution: String,
    onMyOrders: () -> Unit,
    onOpenOrderChat: () -> Unit,
    rideStage: String,
    driverInfo: JSONObject?,
    onOpenSupportChat: () -> Unit,
    onCancel: (Boolean) -> Unit, cancelBusy: Boolean, cancelError: String?
) {
    CustomerShowcaseRideUx(
        onOpenMenu = onOpenMenu,
        modifier = modifier,
        order = order,
        liveDriverPoint = liveDriverPoint,
        liveDriverBearing = liveDriverBearing,
        liveTrackingError = liveTrackingError,
        liveTrackingMessage = liveTrackingMessage,
        liveRoutePoints = liveRoutePoints,
        liveRouteIsRoad = liveRouteIsRoad,
        liveRouteAttribution = liveRouteAttribution,
        onMyOrders = onMyOrders,
        onOpenOrderChat = onOpenOrderChat,
        rideStage = rideStage, driverInfo = driverInfo,
        onOpenSupportChat = onOpenSupportChat,
        onCancel = onCancel, cancelBusy = cancelBusy, cancelError = cancelError
    )
}

@Composable
private fun CustomerMapPicker(target:CustomerMapTarget,initial:LatLng?,onDismiss:()->Unit,onSelected:(LatLng,String)->Unit){
    CustomerShowcaseMapPicker(
        title = if (target == CustomerMapTarget.PICKUP) "Set Pick-up Location" else "Search Destination",
        initial = initial,
        onDismiss = onDismiss,
        onSelected = onSelected
    )
}

@Composable
private fun CustomerIdentityDrawerContent(
    displayName: String,
    avatarUrl: String,
    customerId: String,
    onMyOrders: () -> Unit,
    onHistory: () -> Unit,
    onProfile: () -> Unit,
    onNotifications: () -> Unit,
    onSupportChat: () -> Unit,
    onLogout: () -> Unit,
    onClose: () -> Unit
) {
    ModalDrawerSheet {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(min = 280.dp, max = 340.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                modifier = Modifier.size(76.dp),
                shape = androidx.compose.foundation.shape.CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (avatarUrl.isNotBlank()) coil.compose.AsyncImage(
                        model = avatarUrl, contentDescription = "Customer Profile",
                        modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop
                    ) else Text(
                        text = displayName.trim().take(1).ifBlank { "C" }.uppercase(),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = displayName.ifBlank { "Customer" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black
            )
            Text(
                text = "ID: ${customerId.ifBlank { "CID" }}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            NavigationDrawerItem(label = { Text("Edit Profile") }, selected = false, onClick = { onClose(); onProfile() })
            NavigationDrawerItem(label = { Text("My Orders") }, selected = false, onClick = { onClose(); onMyOrders() })
            NavigationDrawerItem(label = { Text("History") }, selected = false, onClick = { onClose(); onHistory() })
            NavigationDrawerItem(label = { Text("Support Chat") }, selected = false, onClick = { onClose(); onSupportChat() })
            NavigationDrawerItem(label = { Text("Notification Center") }, selected = false, onClick = { onClose(); onNotifications() })
            Spacer(Modifier.height(16.dp))
            Text("App Version ${com.christayza.pickuptaxi.models.APP_VERSION}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            NavigationDrawerItem(label = { Text("Logout") }, selected = false, onClick = { onClose(); onLogout() })
        }
    }
}

// Reject malformed/truncated route data rather than drawing a misleading path.
private fun decodeCustomerPickupRoute(encoded: String): List<LatLng> = runCatching {
    require(encoded.length <= 100_000)
    var index = 0
    var latitude = 0L
    var longitude = 0L
    val points = mutableListOf<LatLng>()
    fun delta(): Long {
        var value = 0L
        var shift = 0
        var chunk: Int
        do {
            require(index < encoded.length && shift <= 30)
            chunk = encoded[index++].code - 63
            require(chunk in 0..63)
            value = value or ((chunk and 31).toLong() shl shift)
            shift += 5
        } while (chunk >= 32)
        return if ((value and 1L) != 0L) (value shr 1).inv() else value shr 1
    }
    while (index < encoded.length) {
        latitude += delta(); longitude += delta()
        val lat = latitude / 100_000.0; val lng = longitude / 100_000.0
        require(lat in -90.0..90.0 && lng in -180.0..180.0 && points.size < 10_000)
        points += LatLng(lat, lng)
    }
    points
}.getOrDefault(emptyList())

// Only an authorized exact-order settlement response is rendered here.
@Composable
internal fun CustomerRideReceiptDialog(order: RideOrder, receipt: JSONObject?, failed: Boolean, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val trip = remember(receipt) { receipt?.let { runCatching { CustomerReceiptMapper.map(it) }.getOrNull() } }
    if (trip != null) {
        TripReceiptDialog(trip = trip, onDismiss = onDismiss, loadDetails = false)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ခရီးစဉ် ပြေစာ • ${order.visibleOrderId.ifBlank { order.id }}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (failed || receipt != null) Text("ပြေစာ ရယူမရသေးပါ • ထပ်ကြိုးစားပါ")
                else { CircularProgressIndicator(); Text("ခရီးပြီးဆုံးပါပြီ။ ပြေစာ ရယူနေပါသည်…") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ပိတ်မည်") } },
        dismissButton = { TextButton(onClick = onRetry) { Text("ထပ်ကြိုးစားမည်") } }
    )
}
