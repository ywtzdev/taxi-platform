package com.chris.mingalarpar.ui.screens.customer

import com.chris.mingalarpar.ui.components.dialog.TripReceiptDialog
import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.media.MediaRecorder
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Notifications
import android.widget.Toast
import java.util.Locale
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.feature.locations.SavedLocationPickerDialog
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.utils.AppSyncCoordinator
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
private val CustomerSurface = Color(0xFFFAF8F5)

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
    onWallet: () -> Unit,
    onNotifications: () -> Unit,
    onLogout: () -> Unit
) {
    val context = LocalContext.current
    val customerIdentityPrefs = remember(context) {
        context.getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE)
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
    var wallet by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf<Int?>(null) }
    var walletRefreshing by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf(false) }
    var avatarRefreshing by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf(false) }
    var customerAvatar by remember(currentUserAccount?.userId, walletEpoch) {
        mutableStateOf(customerIdentityPrefs.getString("customer_avatar_${currentUserAccount?.userId}", "").orEmpty())
    }
    fun refreshCustomerAvatar() {
        if (avatarRefreshing || walletEpoch.isBlank() || currentUserAccount == null) return
        val expected = walletEpoch; val cid = currentUserAccount.userId
        avatarRefreshing = true
        scope.launch {
            try {
                val profile = V39BusinessApi.call("CUSTOMER_PROFILE_GET", expectedSessionEpoch = expected).getJSONObject("profile")
                require(profile.getString("userId") == cid)
                SessionEventGate.runIfCurrent(expected) {
                    customerAvatar = profile.optString("profileImageUrl")
                    customerIdentityPrefs.edit().putString("customer_avatar_$cid", customerAvatar).apply()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the last verified avatar; wallet has its own state. */ }
            finally { avatarRefreshing = false }
        }
    }
    var plannedOrderId by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf(UUID.randomUUID().toString()) }
    var quoteBusy by remember { mutableStateOf(false) }
    var quoteError by remember { mutableStateOf("") }
    var quoteRefresh by remember { mutableStateOf(0) }
    var pickup by remember { mutableStateOf<LatLng?>(null) }
    var dropoff by remember { mutableStateOf<LatLng?>(null) }
    var pickupName by remember { mutableStateOf("") }
    var dropoffName by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var requestedVehicleClass by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf<String?>(null) }
    var noteTags by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf<Set<String>>(emptySet()) }
    var dispatch by remember(currentUserAccount?.userId, walletEpoch) { mutableStateOf("DISTANCE") }
    var payment by remember { mutableStateOf("CASH") }
    var quote by remember(plannedOrderId, walletEpoch, pickup, dropoff, dispatch, requestedVehicleClass) { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var mapTarget by remember { mutableStateOf<CustomerMapTarget?>(null) }
    var savedTarget by remember { mutableStateOf<CustomerMapTarget?>(null) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingLease by remember { mutableStateOf<Long?>(null) }
    var audioFile by remember { mutableStateOf<File?>(null) }
    var recording by remember { mutableStateOf(false) }
    var recordingStarting by remember { mutableStateOf(false) }

    val customerPhone = currentUserAccount?.phone.orEmpty().trim()
    val customerId = currentUserAccount?.userId.orEmpty().trim()

    LaunchedEffect(currentUserAccount?.userId, currentUserAccount?.role) {
        val isCustomer = true
        context.getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE)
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
    val homeForeground by AppSyncCoordinator.isForeground.collectAsState()
    var homeOrders by remember(customerId, walletEpoch) { mutableStateOf<List<RideOrder>>(emptyList()) }
    var acknowledgedOrder by remember(customerId, walletEpoch) { mutableStateOf<RideOrder?>(null) }
    var homeRefresh by remember(customerId, walletEpoch) { mutableStateOf(0) }
    var homeLoaded by remember(customerId, walletEpoch) { mutableStateOf(false) }
    val visibleHomeOrders = remember(allOrders, homeOrders, acknowledgedOrder, homeLoaded, customerId) {
        val byId = allOrders.filterNot { homeLoaded && it.customerPortalOrder && it.creatorId.trim() == customerId }.associateBy { it.id }.toMutableMap()
        acknowledgedOrder?.let { byId[it.id] = it }
        homeOrders.forEach { byId[it.id] = it }
        byId.values.toList()
    }
    val activeOrder = remember(visibleHomeOrders, customerPhone, customerId, cancelledSearchId) {
        visibleHomeOrders.asSequence()
            .filter { it.customerPortalOrder && it.id != cancelledSearchId }
            .filter {
                customerId.isNotBlank() && it.creatorId.trim() == customerId
            }
            .filterNot { it.status.trim().lowercase() in terminalStatuses }
            .maxByOrNull { it.timestamp }
    }

    val hasActiveHomeOrder = activeOrder != null || acknowledgedOrder != null
    LaunchedEffect(customerId, walletEpoch, homeForeground, homeRefresh, hasActiveHomeOrder) {
        if (!homeForeground || customerId.isBlank() || walletEpoch.isBlank()) return@LaunchedEffect
        val expectedEpoch = walletEpoch
        while (true) {
            try {
                val tracked = acknowledgedOrder?.id ?: activeOrder?.id
                    ?: customerIdentityPrefs.getString("customer_home_order:$customerId", "").orEmpty()
                val response = V39BusinessApi.call("CUSTOMER_HOME_ORDERS",
                    JSONObject().apply { if (!tracked.isNullOrBlank()) put("orderId", tracked) },
                    expectedSessionEpoch = expectedEpoch)
                val items = response.getJSONArray("items")
                val loaded = (0 until items.length()).map { index ->
                    val item = items.getJSONObject(index)
                    val wire = mutableMapOf<String, Any>()
                    item.keys().forEach { key -> if (!item.isNull(key)) wire[key] = item.get(key) }
                    com.chris.mingalarpar.repository.OrderDocumentMapper.fromWire(wire, item.getString("id"))
                }
                require(loaded.all { it.customerPortalOrder && it.creatorId.trim() == customerId })
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    if (homeOrders != loaded) homeOrders = loaded
                    homeLoaded = true
                    val removedId = response.optString("removedOrderId")
                    if (removedId.isNotBlank()) {
                        if (acknowledgedOrder?.id == removedId) acknowledgedOrder = null
                        if (customerIdentityPrefs.getString("customer_home_order:$customerId", "") == removedId)
                            customerIdentityPrefs.edit().remove("customer_home_order:$customerId").apply()
                    }
                    acknowledgedOrder?.let { pending -> if (loaded.any { it.id == pending.id }) acknowledgedOrder = null }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Retain the last acknowledged snapshot on a transport failure. */ }
            val pollDelayMs = if (activeOrder != null || acknowledgedOrder != null) 5_000L else 30_000L
            delay(pollDelayMs)
        }
    }

    val trackingForeground by AppSyncCoordinator.isForeground.collectAsState()
    val trackingOrderId = activeOrder?.id.orEmpty()
    val acceptedPhone = activeOrder?.acceptedBy.orEmpty().trim()
    var liveDriverPoint by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<LatLng?>(null) }
    var liveDriverBearing by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<Float?>(null) }
    var liveRoutePoints by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<List<LatLng>>(emptyList()) }
    var liveRouteAttribution by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("") }
    var liveRouteIsRoad by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf(false) }
    var liveRideStage by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("") }
    var liveDriverInfo by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf<JSONObject?>(null) }
    var sosBusy by remember(trackingOrderId, walletEpoch) { mutableStateOf(false) }
    var sosError by remember(trackingOrderId, walletEpoch) { mutableStateOf<String?>(null) }
    fun sendRideSos() {
        if (sosBusy || trackingOrderId.isBlank() || walletEpoch.isBlank()) return
        val expectedEpoch = walletEpoch
        val expectedOrderId = trackingOrderId
        val keyName = "customer_sos_key_${customerDisplayId}_$expectedOrderId"
        val sosOperationKey = customerIdentityPrefs.getString(keyName, null) ?: UUID.randomUUID().toString().also {
            customerIdentityPrefs.edit().putString(keyName, it).apply()
        }
        sosBusy = true
        sosError = null
        scope.launch {
            try {
                val sent = V39BusinessApi.call("CUSTOMER_RIDE_SOS",
                    JSONObject().put("orderId", expectedOrderId).put("operationKey", sosOperationKey),
                    expectedSessionEpoch = expectedEpoch)
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    if (sent.optBoolean("sent") && sent.optString("orderId") == expectedOrderId) onOpenSupportChat()
                    else sosError = "SOS မပို့ရသေးပါ • ထပ်ကြိုးစားပါ"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                SessionEventGate.runIfCurrent(expectedEpoch) { sosError = "SOS မပို့ရသေးပါ • ထပ်ကြိုးစားပါ သို့မဟုတ် Admin Support Chat ဖွင့်ပါ" }
            } finally { SessionEventGate.runIfCurrent(expectedEpoch) { sosBusy = false } }
        }
    }
    var liveTrackingMessage by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf("Waiting for driver GPS") }
    var liveTrackingError by remember(trackingOrderId, acceptedPhone, walletEpoch) { mutableStateOf(false) }
    val trackingStatus = activeOrder?.status.orEmpty().trim().lowercase().replace("_", "")
    LaunchedEffect(trackingOrderId, acceptedPhone, walletEpoch, trackingForeground, trackingStatus) {
        if (trackingOrderId.isBlank() || acceptedPhone.isBlank() || walletEpoch.isBlank()) {
            liveDriverPoint = null
            liveDriverBearing = null
            liveRoutePoints = emptyList()
            liveRouteIsRoad = false
            liveRouteAttribution = ""
            liveTrackingMessage = "Waiting for driver GPS"
            liveTrackingError = false
            return@LaunchedEffect
        }
        if (!trackingForeground) return@LaunchedEffect
        liveTrackingError = false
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
                val point = if (driver?.optString("phone") == acceptedPhone &&
                    lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 &&
                    !(lat == 0.0 && lng == 0.0) && response.optString("driverLocationState") == "fresh") LatLng(lat, lng) else null
                val route = response.optJSONObject("route")
                val decoded = if (route?.optBoolean("available", false) == true && route.optString("provider") == "self-hosted-ors")
                    decodeCustomerPickupRoute(route.optString("encodedPolyline")) else emptyList()
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    if (requestRoute) liveRouteAttribution = if (decoded.size >= 2) route?.optString("attribution").orEmpty() else ""
                    val locationState = response.optString("driverLocationState")
                    liveTrackingMessage = when (locationState) {
                        "missing" -> "Driver GPS မပို့ရသေးပါ"
                        "stale" -> "Driver GPS အဟောင်းဖြစ်နေပါသည် • အသစ်စောင့်နေသည်"
                        "invalid" -> "Driver GPS မမှန်ကန်ပါ • အသစ်စောင့်နေသည်"
                        "closed" -> "ဒီ Order ပြီးဆုံး/ပိတ်ထားပါသည်"
                        else -> "Waiting for driver GPS"
                    }
                    liveRideStage = response.optString("rideStage")
                    val verifiedStatus = response.optString("status")
                    if (verifiedStatus.isNotBlank()) {
                        homeOrders = homeOrders.map { row ->
                            if (row.id == trackingOrderId) row.copy(status = verifiedStatus,
                                distanceOver100m = row.distanceOver100m || liveRideStage == "departed",
                                customerDemandFare = response.optInt("customerDemandFare", row.customerDemandFare)) else row
                        }
                    }
                    // Tracking may
                    // advance before the order-list distance flag refreshes.
                    val event = liveRideStage
                    if (event in setOf("departed", "completed") &&
                        com.chris.mingalarpar.navigation.CustomerLifecycleEventPolicy.canPlayTrackedEvent(
                            context, customerId, trackingOrderId, event, expectedEpoch)) {
                        com.chris.mingalarpar.navigation.CustomerLifecycleEventPolicy.playOnce(
                            context, customerId, trackingOrderId, event, expectedEpoch)
                    }
                    response.optJSONObject("driverInfo")?.let { liveDriverInfo = it }
                    liveTrackingError = false
                    if (point != null) {
                        liveDriverPoint = point
                        liveDriverBearing = driver?.optDouble("bearing", Double.NaN)
                            ?.takeIf { it.isFinite() && it in 0.0..360.0 }?.toFloat()
                        if (requestRoute) {
                            liveRoutePoints = decoded
                            liveRouteIsRoad = decoded.size >= 2
                        }
                    } else if (locationState == "closed") {
                        liveDriverPoint = null
                        liveDriverBearing = null
                        liveRoutePoints = emptyList()
                        liveRouteIsRoad = false
                    } // Keep the last confirmed driver marker and road line across brief stale/transient gaps.
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    liveTrackingError = true
                    // Retain last known driver marker and route to prevent map flicker on transient network errors.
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
    LaunchedEffect(activeOrder?.id, visibleHomeOrders) {
        if (activeOrder != null) {
            lastPresentedActiveOrderId = activeOrder.id
            rideLifecyclePrefs.edit().putString(lastRidePrefKey, activeOrder.id).apply()
            completedPresentationOrder = null
        } else {
            val lastId = lastPresentedActiveOrderId
            if (!lastId.isNullOrBlank()) {
                val completed = visibleHomeOrders.firstOrNull {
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
            delay(5_000L)
        }
    }
    completedPresentationOrder?.takeIf { !receiptDismissed }?.let { completed ->
        CustomerRideReceiptDialog(completed, customerReceipt, receiptError,
            onRetry = { receiptRetry++ }, onDismiss = {
                receiptDismissed = true
                rideLifecyclePrefs.edit().putBoolean("receipt_dismissed:${completed.id}", true).apply()
            })
    }

    fun refreshWallet() {
        if (walletRefreshing || walletEpoch.isBlank() || currentUserAccount == null) return
        val expectedEpoch = walletEpoch
        walletRefreshing = true
        scope.launch {
            try {
                val result = V39BusinessApi.call("CUSTOMER_WALLET_STATUS", expectedSessionEpoch = expectedEpoch)
                val value = if (result.has("customerTripBalance")) result.getInt("customerTripBalance") else result.getInt("walletBalance")
                require(value >= 0) { "Invalid Customer wallet balance" }
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    wallet = value
                    if (message.startsWith("Wallet balance မရပါ")) message = ""
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SessionEventGate.runIfCurrent(expectedEpoch) {
                    wallet = null
                    message = "Wallet balance မရပါ: ${error.message.orEmpty()}"
                }
            } finally {
                walletRefreshing = false
            }
        }
    }
    fun cancelSearching(allowDriverCompensation: Boolean = false) {
        val order = activeOrder ?: return
        if (cancelBusy || walletEpoch.isBlank() || customerId.isBlank() || order.creatorId.trim() != customerId) return
        if (order.distanceOver100m || liveRideStage in setOf("arrived", "departed")) return
        val expectedDriverId = order.acceptedById.trim()
        // Searching cancellation never silently opts into compensation if acceptance races it.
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
                SessionEventGate.runIfCurrent(epoch) { cancelledSearchId = id; refreshWallet() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { SessionEventGate.runIfCurrent(epoch) {
                cancelError = if (allowDriverCompensation) "ဖျက်သိမ်းမရသေးပါ • Wallet လက်ကျန်နှင့် ခရီးစဉ်အခြေအနေကို ပြန်စစ်ပါ"
                else "Driver လက်ခံထားပါက နစ်နာကြေးကို အတည်ပြုပြီး ထပ်မံဖျက်သိမ်းပါ"
            } }
            finally { SessionEventGate.runIfCurrent(epoch) { cancelBusy = false } }
        }
    }

    LaunchedEffect(currentUserAccount?.userId, walletEpoch) { refreshWallet(); refreshCustomerAvatar() }
    DisposableEffect(walletLifecycleOwner, currentUserAccount?.userId, walletEpoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) { refreshWallet(); refreshCustomerAvatar() }
        }
        walletLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { walletLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun freshPickup() {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            message = "Location permission လိုအပ်ပါသည်။"; return
        }
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).addOnSuccessListener { loc ->
            if (loc != null) {
                val point = LatLng(loc.latitude, loc.longitude)
                if (!isWithinYangonCoverage(point)) {
                    message = "လက်ရှိ GPS သည် ရန်ကုန် ဝန်ဆောင်မှုဧရိယာ ပြင်ပဖြစ်နေပါသည်။ မြေပုံပေါ်မှ ရန်ကုန်နေရာကို ရွေးပေးပါ။"
                } else {
                    pickup = point
                    pickupName = "Current Location (${String.format(Locale.US, "%.6f", loc.latitude)}, ${String.format(Locale.US, "%.6f", loc.longitude)})"
                    message = ""
                }
            } else {
                message = "လက်ရှိ Location မရပါ။"
            }
        }
    }

    fun stopRecording(expectedLease: Long? = recordingLease) {
        if (expectedLease == null || recordingLease != expectedLease) return
        val lease = recordingLease
        recordingLease = null
        recordingStarting = false
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null; recording = false
        com.chris.mingalarpar.utils.OrderRecordingAudioFocus.release(lease)
    }
    fun toggleRecording() {
        if (recording || recordingStarting) { stopRecording(); return }
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { message = "Microphone permission လိုအပ်ပါသည်။"; return }
        var ownedLease: Long? = null
        if (!com.chris.mingalarpar.utils.OrderRecordingAudioFocus.acquireExclusive(context) {
                if (recordingLease != ownedLease) return@acquireExclusive
                stopRecording(ownedLease)
                audioFile?.let { runCatching { it.delete() } }
                audioFile = null
                message = "အသံကြောင့် Recording ရပ်ထားပါသည်။ ပြန်ဖမ်းပါ။"
            }) {
            message = "အသံဖမ်းမရပါ: " + com.chris.mingalarpar.utils.OrderRecordingAudioFocus.lastFailureReason()
            return
        }
        ownedLease = com.chris.mingalarpar.utils.OrderRecordingAudioFocus.currentLeaseId()
        recordingLease = ownedLease
        recordingStarting = true
        val previousAudio = audioFile
        audioFile = null
        scope.launch {
            var createdFile: File? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    previousAudio?.let { runCatching { it.delete() } }
                    File(context.cacheDir, "customer_order_${System.currentTimeMillis()}.m4a")
                }
                createdFile = file
                if (recordingLease != ownedLease) {
                    withContext(Dispatchers.IO) { runCatching { file.delete() } }
                    return@launch
                }
                @Suppress("DEPRECATION")
                val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
                recorder = r // Own it before configuration/prepare can fail.
                r.setOnErrorListener { _, _, _ ->
                    if (recordingLease == ownedLease) {
                        stopRecording(ownedLease)
                        runCatching { file.delete() }
                        audioFile = null
                    }
                }
                r.setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopRecording(ownedLease)
                }
                check(com.chris.mingalarpar.utils.OrderRecordingAudioFocus.verifySilence(ownedLease))
                withContext(Dispatchers.IO) {
                    r.setAudioSource(MediaRecorder.AudioSource.MIC)
                    r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    r.setMaxDuration(15_000)
                    r.setAudioChannels(1)
                    r.setAudioSamplingRate(44_100)
                    r.setAudioEncodingBitRate(64_000)
                    r.setOutputFile(file.absolutePath)
                    r.prepare()
                }
                if (recordingLease != ownedLease || recorder !== r) {
                    runCatching { r.release() }
                    withContext(Dispatchers.IO) { runCatching { file.delete() } }
                    return@launch
                }
                r.start()
                audioFile = file
                recording = true
                message = "အသံဖမ်းနေပါသည်..."
            } catch (cancelled: CancellationException) {
                stopRecording(ownedLease)
                createdFile?.let { f -> withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { f.delete() } } }
                throw cancelled
            } catch (error: Throwable) {
                stopRecording(ownedLease)
                createdFile?.let { f -> withContext(Dispatchers.IO) { runCatching { f.delete() } } }
                message = error.message ?: "အသံဖမ်းမရပါ"
            } finally {
                recordingStarting = false
            }
        }
    }
    com.chris.mingalarpar.utils.RecordingSilenceGuard(recording, recordingLease) {
        stopRecording()
        audioFile?.let { runCatching { it.delete() } }
        audioFile = null
        message = "အသံကြောင့် Recording ရပ်ထားပါသည်။ ပြန်ဖမ်းပါ။"
    }
    DisposableEffect(walletLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) stopRecording()
        }
        walletLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { walletLifecycleOwner.lifecycle.removeObserver(observer); stopRecording() }
    }

    // One debounced quote per point/type change; explicit retry shares the same server 5-request draft budget.
    LaunchedEffect(plannedOrderId, pickup, dropoff, dispatch, requestedVehicleClass, walletEpoch, quoteRefresh) {
        quote = null; quoteError = ""; quoteBusy = false
        val p = pickup ?: return@LaunchedEffect
        if (walletEpoch.isBlank()) return@LaunchedEffect
        val exactVehicle = requestedVehicleClass ?: return@LaunchedEffect
        val exactDispatch = dispatch
        val d = dropoff; val expectedEpoch = walletEpoch; val exactDraft = plannedOrderId
        quoteBusy = true
        try {
            delay(600)
            val args = JSONObject().put("orderDocumentId", exactDraft).put("dispatchType", exactDispatch).put("requestedVehicleClass", exactVehicle)
                .put("pickupLat", p.latitude).put("pickupLng", p.longitude)
            if (d != null) args.put("dropoffLat", d.latitude).put("dropoffLng", d.longitude)
            val verified = V39BusinessApi.call("CUSTOMER_FARE_QUOTE", args, expectedSessionEpoch = expectedEpoch)
            require(verified.getString("requestedVehicleClass") == exactVehicle) { "Vehicle quote မမှန်ပါ" }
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
                if (plannedOrderId == exactDraft && pickup == p && dropoff == d && dispatch == exactDispatch && requestedVehicleClass == exactVehicle) quote = verified
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            SessionEventGate.runIfCurrent(expectedEpoch) { if (plannedOrderId == exactDraft && pickup == p && dropoff == d && dispatch == exactDispatch && requestedVehicleClass == exactVehicle) quoteError = error.message ?: "ဈေးနှုန်းတွက်မရပါ။ ပြန်စမ်းပါ" }
        } finally {
            if (SessionEventGate.isCurrent(expectedEpoch) && plannedOrderId == exactDraft && pickup == p && dropoff == d && dispatch == exactDispatch && requestedVehicleClass == exactVehicle) quoteBusy = false
        }
    }
    var quoteExpired by remember(quote) { mutableStateOf(false) }
    LaunchedEffect(quote) {
        val currentQuote = quote
        if (currentQuote == null) {
            quoteExpired = false
            return@LaunchedEffect
        }
        val remainingMs = currentQuote.optLong("expiresAt") - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            quoteExpired = true
            return@LaunchedEffect
        }
        quoteExpired = false
        delay(remainingMs + 50L)
        quoteExpired = true
    }
    val quoteValid = requestedVehicleClass != null &&
        quote != null &&
        quote!!.optString("requestedVehicleClass") == requestedVehicleClass &&
        !quoteExpired
    val quoteRoute = remember(quote) {
        quote?.optJSONObject("route")?.optString("encodedPolyline")?.let(::decodeCustomerPickupRoute).orEmpty()
    }

    fun createOrder() {
        if (busy || activeOrder != null) return
        val account=currentUserAccount ?: run { message="Customer account မရပါ"; return }
        val bookedVehicle = requestedVehicleClass ?: run { message="ကားအမျိုးအစား ရွေးပါ"; return }
        if (wallet == null || wallet!! < 3000) { message="ကားခေါ်ရန် Trip Wallet အနည်းဆုံး 3,000 Ks လိုအပ်ပါသည်"; return }
        val p=pickup ?: run { message="Pickup Location ရွေးပါ"; return }
        val bookedQuote = quote?.takeIf { quoteValid } ?: run { message="လက်ရှိဈေးနှုန်းကို အရင်တွက်ပါ"; return }
        val expectedEpoch = walletEpoch; val id = plannedOrderId; val d = dropoff
        val bookedDispatch = dispatch; val bookedPickupName = pickupName; val bookedDropoffName = dropoffName
        val bookedPayment = payment; val bookedNote = com.chris.mingalarpar.utils.CustomerBookingNotePolicy.compose(noteTags, note)
        val voice = audioFile?.takeIf { it.exists() && it.length() > 0 }
        if (!com.chris.mingalarpar.utils.CustomerBookingRequirements.hasDetails(d != null, bookedNote, voice != null)) { message="ဆုံးမှတ်မပါလျှင် စာ သို့မဟုတ် အသံဖိုင် ထည့်ပါ"; return }
        scope.launch {
            busy=true; message=""
            runCatching {
                // Customer must not inherit the shared Appwrite Account cookie session.
                val audioUrl = if (voice != null) {
                    try {
                        withContext(Dispatchers.IO) {
                            CustomerAnonymousOrderAudioUploader.upload(context, voice)
                        }
                    } catch (uploadError: Exception) {
                        Toast.makeText(
                            context,
                            "အသံဖိုင် တင်၍မရပါ။ ထပ်ကြိုးစားပါ။",
                            Toast.LENGTH_LONG
                        ).show()
                        throw IllegalStateException("အသံဖိုင် မတင်နိုင်ပါ။ ထပ်ကြိုးစားပါ သို့မဟုတ် အသံဖိုင်ပြန်သွင်းပါ", uploadError)
                    }
                } else {
                    ""
                }
                require(com.chris.mingalarpar.utils.CustomerBookingRequirements.hasDetails(d != null, bookedNote, audioUrl.isNotBlank())) { "အသံဖိုင် မတင်နိုင်ပါ။ စာထည့်ပါ သို့မဟုတ် အသံဖိုင် ပြန်တင်ပါ" }
                val voiceDurationMs = if (voice != null && audioUrl.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        val metadata = android.media.MediaMetadataRetriever()
                        try {
                            metadata.setDataSource(voice.absolutePath)
                            metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceIn(1L,15_000L)
                                ?: throw IllegalStateException("အသံဖိုင်ကြာချိန် မဖတ်နိုင်ပါ။ အသံပြန်သွင်းပါ")
                        } finally { runCatching { metadata.release() } }
                    }
                } else 0L
                val now=System.currentTimeMillis()
                val data=JSONObject()
                    .put("customId",id).put("customerPhone",account.phone)
                    .put("pickupAddress",bookedPickupName.ifBlank{"${p.latitude}, ${p.longitude}"})
                    .put("dropoffAddress",bookedDropoffName)
                    .put("pickupLat",p.latitude).put("pickupLng",p.longitude)
                    .put("mapLink","https://maps.google.com/?q=${p.latitude},${p.longitude}")
                    .put("audioBase64",audioUrl).put("status","pending").put("timestamp",now)
                    .put("isDongOrder",bookedQuote.getBoolean("fixed")).put("dongPrice",0).put("appCommission",0).put("adminOrderCommission",0)
                    .put("serviceFee",0).put("customServiceFee",0).put("domeFee",0).put("excludedDriverIds",org.json.JSONArray())
                    .put("isLocked",false).put("isScheduled",false).put("scheduledAt",0)
                    .put("alertRevision",1).put("alertRequestedAt",now).put("alertExpiresAt",now+120000).put("scheduledReminderSentAt",0)
                    .put("dispatchRevision",1).put("dispatchType",bookedDispatch)
                    .put("dispatchCenterLat",if(bookedDispatch=="DISTANCE")p.latitude else 0.0)
                    .put("dispatchCenterLng",if(bookedDispatch=="DISTANCE")p.longitude else 0.0)
                    .put("dispatchCenterName",bookedPickupName).put("dispatchCenterSource","CUSTOMER_PICKUP").put("dispatchCenterRef","")
                    .put("dispatchStartedAt",now).put("dispatchWave","").put("dispatchHasClaim",false).put("dispatchClaimRevealAt",0)
                    .put("audioDurationMs",voiceDurationMs).put("customerPortalOrder",true).put("paymentMethod",bookedPayment)
                    .put("customerNote",bookedNote.trim().take(1000)).put("requestedVehicleClass",bookedVehicle)
                if(d!=null) data.put("dropoffMapLink","https://maps.google.com/?q=${d.latitude},${d.longitude}").put("dropoffLat",d.latitude).put("dropoffLng",d.longitude)
                val created=V39BusinessApi.call("CREATE_ORDER",JSONObject().put("orderDocumentId",id).put("operationKey","customer-order:$id").put("quoteToken",bookedQuote.optString("quoteToken")).put("orderData",data), expectedSessionEpoch = expectedEpoch)
                if (!SessionEventGate.isCurrent(expectedEpoch)) throw CancellationException("Customer session changed")
                val display=created.optString("displayId").ifBlank{id.takeLast(8)}
                require(created.getString("orderId") == id) { "Booking order mismatch" }
                val wire = mutableMapOf<String, Any>()
                data.keys().forEach { key -> if (!data.isNull(key)) wire[key] = data.get(key) }
                wire["creatorId"] = account.userId
                wire["createdBy"] = account.phone
                wire["visibleOrderId"] = display
                wire["status"] = created.optString("status").ifBlank { "pending" }
                wire["dongPrice"] = bookedQuote.optInt("baseFareKs")
                wire["adminOrderCommission"] = bookedQuote.optInt("adminCommissionKs")
                acknowledgedOrder = com.chris.mingalarpar.repository.OrderDocumentMapper.fromWire(wire, id)
                customerIdentityPrefs.edit().putString("customer_home_order:${account.userId}", id).apply()
                completedPresentationOrder = null
                homeRefresh++
                plannedOrderId=UUID.randomUUID().toString();quote=null
                voice?.let { uploaded -> withContext(Dispatchers.IO) { runCatching { uploaded.delete() } } }
                pickup=null;dropoff=null;pickupName="";dropoffName="";note="";noteTags=emptySet();requestedVehicleClass=null;audioFile=null;payment="CASH";dispatch="DISTANCE"
                refreshWallet(); message=""
            }.onFailure {
                if (it is CancellationException) throw it
                SessionEventGate.runIfCurrent(expectedEpoch) { message=it.message ?: "Order တင်မရပါ" }
            }
            SessionEventGate.runIfCurrent(expectedEpoch) { busy=false }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            CustomerIdentityDrawerContent(
                displayName = customerDisplayName,
                avatarUrl = customerAvatar,
                customerId = customerDisplayId,
                onWallet = onWallet,
                onMyOrders = onMyOrders,
                onHistory = onHistory,
                onProfile = onProfile,
                onNotifications = onNotifications,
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
                    wallet = wallet,
                    pickupPoint = pickup, dropoffPoint = dropoff, quote = quote,
                    quoteBusy = quoteBusy, quoteError = quoteError, quoteValid = quoteValid,
                    quoteRoute = quoteRoute, onRefreshQuote = { quoteRefresh++ },
                    onClearDropoff = { if (!busy) { dropoff = null; dropoffName = "" } },
                    pickupName = pickupName,
                    dropoffName = dropoffName,
                    note = note, requestedVehicleClass = requestedVehicleClass, noteTags = noteTags,
                    dispatch = dispatch,
                    payment = payment,
                    recording = recording,
                    hasAudio = audioFile != null,
                    busy = busy,
                    message = message,
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    onOpenNotifications = onNotifications,
                    onProfile = onProfile,
                    onWallet = onWallet,
                    onMyOrders = onMyOrders,
                    onFreshPickup = { if (!busy) freshPickup() },
                    onPickupMap = { if (!busy) mapTarget = CustomerMapTarget.PICKUP },
                    onPickupSaved = { if (!busy) savedTarget = CustomerMapTarget.PICKUP },
                    onDropoffMap = { if (!busy) mapTarget = CustomerMapTarget.DROPOFF },
                    onDropoffSaved = { if (!busy) savedTarget = CustomerMapTarget.DROPOFF },
                    onToggleRecording = { toggleRecording() },
                    onNote = { if (!busy) note = it.take(1000) },
                    onVehicleClass = { if (!busy && requestedVehicleClass != it) { quote = null; requestedVehicleClass = it } },
                    onNoteTag = { tag -> if (!busy) noteTags = if (tag in noteTags) noteTags - tag else noteTags + tag },
                    onDispatch = { if (!busy) dispatch = "DISTANCE" },
                    onPayment = { payment = it },
                    onCreateOrder = { createOrder() }
                )
            } else {
                CustomerRidePanel(
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    modifier = Modifier.fillMaxSize().padding(pad),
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
                    onSos = { sendRideSos() }, sosBusy = sosBusy, sosError = sosError,
                    onCancel = { allowCompensation -> cancelSearching(allowCompensation) }, cancelBusy = cancelBusy, cancelError = cancelError
                )
            }
        }
    }

    savedTarget?.let { target -> SavedLocationPickerDialog(title=if(target==CustomerMapTarget.PICKUP)"Pickup Saved Location" else "Drop-off Saved Location",onDismiss={savedTarget=null},onSelect={ loc -> val p=LatLng(loc.latitude,loc.longitude); if(target==CustomerMapTarget.PICKUP){pickup=p;pickupName=loc.name}else{dropoff=p;dropoffName=loc.name};savedTarget=null }) }
    mapTarget?.let { target ->
        CustomerMapPicker(
            target = target,
            initial = if (target == CustomerMapTarget.PICKUP) pickup else dropoff,
            onDismiss = { mapTarget = null },
            onRemove = if (target == CustomerMapTarget.DROPOFF && dropoff != null) {
                { dropoff = null; dropoffName = ""; mapTarget = null }
            } else null,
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
    wallet: Int?,
    pickupPoint: LatLng?, dropoffPoint: LatLng?, quote: JSONObject?,
    quoteBusy: Boolean, quoteError: String, quoteValid: Boolean, quoteRoute: List<LatLng>,
    onRefreshQuote: () -> Unit, onClearDropoff: () -> Unit,
    pickupName: String,
    dropoffName: String,
    note: String, requestedVehicleClass: String?, noteTags: Set<String>,
    dispatch: String,
    payment: String,
    recording: Boolean,
    hasAudio: Boolean,
    busy: Boolean,
    message: String,
    onOpenMenu: () -> Unit,
    onOpenNotifications: () -> Unit,
    onProfile: () -> Unit,
    onWallet: () -> Unit,
    onMyOrders: () -> Unit,
    onFreshPickup: () -> Unit,
    onPickupMap: () -> Unit,
    onPickupSaved: () -> Unit,
    onDropoffMap: () -> Unit,
    onDropoffSaved: () -> Unit,
    onToggleRecording: () -> Unit,
    onNote: (String) -> Unit,
    onVehicleClass: (String) -> Unit, onNoteTag: (String) -> Unit,
    onDispatch: (String) -> Unit,
    onPayment: (String) -> Unit,
    onCreateOrder: () -> Unit
) {
    CustomerShowcaseBookingUx(
        modifier = modifier,
        wallet = wallet,
        pickupPoint = pickupPoint, dropoffPoint = dropoffPoint, quote = quote,
        quoteBusy = quoteBusy, quoteError = quoteError, quoteValid = quoteValid,
        quoteRoute = quoteRoute, onRefreshQuote = onRefreshQuote, onClearDropoff = onClearDropoff,
        pickupName = pickupName,
        dropoffName = dropoffName,
        note = note, requestedVehicleClass = requestedVehicleClass, noteTags = noteTags,
        dispatch = dispatch,
        payment = payment,
        recording = recording,
        hasAudio = hasAudio,
        busy = busy,
        message = message,
        onOpenMenu = onOpenMenu,
        onOpenNotifications = onOpenNotifications,
        onProfile = onProfile,
        onWallet = onWallet,
        onMyOrders = onMyOrders,
        onFreshPickup = onFreshPickup,
        onPickupMap = onPickupMap,
        onPickupSaved = onPickupSaved,
        onDropoffMap = onDropoffMap,
        onDropoffSaved = onDropoffSaved,
        onToggleRecording = onToggleRecording,
        onNote = onNote, onVehicleClass = onVehicleClass, onNoteTag = onNoteTag,
        onDispatch = onDispatch,
        onPayment = onPayment,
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
    onSos: () -> Unit, sosBusy: Boolean, sosError: String?,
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
        onOpenSupportChat = onOpenSupportChat, onSos = onSos, sosBusy = sosBusy, sosError = sosError,
        onCancel = onCancel, cancelBusy = cancelBusy, cancelError = cancelError
    )
}

@Composable
private fun CustomerMapPicker(target:CustomerMapTarget,initial:LatLng?,onDismiss:()->Unit,onRemove:(()->Unit)?=null,onSelected:(LatLng,String)->Unit){
    CustomerShowcaseMapPicker(
        title = if (target == CustomerMapTarget.PICKUP) "Set Pick-up Location" else "Search Destination",
        initial = initial,
        onDismiss = onDismiss,
        onRemove = onRemove,
        onSelected = onSelected
    )
}

@Composable
private fun CustomerIdentityDrawerContent(
    displayName: String,
    avatarUrl: String,
    customerId: String,
    onWallet: () -> Unit,
    onMyOrders: () -> Unit,
    onHistory: () -> Unit,
    onProfile: () -> Unit,
    onNotifications: () -> Unit,
    onLogout: () -> Unit,
    onClose: () -> Unit
) {
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = 340.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MingalarCustomerEmblem()
                        Spacer(Modifier.weight(1f))
                        Text("MINGALAR PAR", style = MaterialTheme.typography.labelLarge)
                    }
                    Surface(Modifier.size(64.dp), shape = androidx.compose.foundation.shape.CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer) {
                        Box(contentAlignment = Alignment.Center) {
                            if (avatarUrl.isNotBlank()) coil.compose.AsyncImage(model = avatarUrl, contentDescription = "Customer Profile",
                                modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            else Text(displayName.trim().take(1).ifBlank { "C" }.uppercase(),
                                style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    Text(displayName.ifBlank { "Customer" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("ID: ${customerId.ifBlank { "CID" }}", style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(12.dp))
            NavigationDrawerItem(label = { Text("Edit Profile") }, icon = { Icon(Icons.Default.Edit, null) }, selected = false, onClick = { onClose(); onProfile() })
            NavigationDrawerItem(label = { Text("Wallet") }, icon = { Icon(Icons.Default.AccountBalanceWallet, null) }, selected = false, onClick = { onClose(); onWallet() })
            NavigationDrawerItem(label = { Text("My Orders") }, icon = { Icon(Icons.Default.ListAlt, null) }, selected = false, onClick = { onClose(); onMyOrders() })
            NavigationDrawerItem(label = { Text("History") }, icon = { Icon(Icons.Default.History, null) }, selected = false, onClick = { onClose(); onHistory() })
            NavigationDrawerItem(label = { Text("Notification Center") }, icon = { Icon(Icons.Default.Notifications, null) }, selected = false, onClick = { onClose(); onNotifications() })
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            NavigationDrawerItem(label = { Text("Logout", color = MaterialTheme.colorScheme.error) }, icon = { Icon(Icons.Default.Logout, null, tint = MaterialTheme.colorScheme.error) }, selected = false, onClick = { onClose(); onLogout() })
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
