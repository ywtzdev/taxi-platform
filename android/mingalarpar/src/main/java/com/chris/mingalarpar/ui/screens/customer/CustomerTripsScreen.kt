package com.chris.mingalarpar.ui.screens.customer

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.ActiveDriverLocation
import com.chris.mingalarpar.repository.ActiveDriverPresenceRepository
import com.chris.mingalarpar.repository.CustomerJourneyRepository
import com.chris.mingalarpar.ui.theme.MPBrand
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.CameraMoveStartedReason
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import com.chris.mingalarpar.ui.components.dialog.ReceiptMapControlButton
import com.taxi.core.ui.components.dialog.TripReceiptMapPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** MINGALARPAR_CUSTOMER_JOURNEY_V2 — own history + accepted driver map/contact + exact receipt. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerTripsScreen(
    currentUserId: String,
    currentPhone: String,
    onBack: () -> Unit,
    onWallet: () -> Unit,
    onOpenChat: (String) -> Unit
) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var rows by remember(currentUserId) { mutableStateOf(emptyList<JSONObject>()) }
    var cursor by remember { mutableStateOf("") }
    var selected by rememberSaveable(currentUserId) { mutableStateOf("") }
    var detail by remember(currentUserId) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var paging by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf<JSONObject?>(null) }
    var receiptPayment by remember { mutableStateOf("") }

    suspend fun refresh() {
        if (loading) return
        loading = true
        try {
            val first = CustomerJourneyRepository.trips()
            // Refresh the first page without losing already-loaded historical pages.
            val incoming = CustomerJourneyRepository.rows(first)
            rows = (incoming + rows)
                .distinctBy { it.optString("\$id") }
                .sortedByDescending { it.optLong("timestamp") }
            if (rows.size <= incoming.size) cursor = first.optString("nextCursor")
            if (selected.isBlank()) {
                selected = incoming.firstOrNull {
                    CustomerTripPresentation.active(it.optString("stage"))
                }?.optString("\$id").orEmpty()
            }
            val requested = selected
            if (requested.isNotBlank()) {
                val fresh = CustomerJourneyRepository.detail(requested)
                if (selected == requested) detail = fresh
            }
            error = ""
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            error = failure.message ?: "ခရီးစဉ် ဖတ်မရပါ။ Refresh ပြန်လုပ်ပါ။"
        } finally {
            loading = false
        }
    }

    val activeOrderIds = remember(rows, selected, detail) {
        buildSet {
            rows.asSequence()
                .filter { CustomerTripPresentation.active(it.optString("stage")) }
                .map { it.optString("\$id") }
                .filter { it.isNotBlank() }
                .forEach { add(it) }
            if (selected.isNotBlank() && CustomerTripPresentation.active(detail?.optString("stage").orEmpty())) {
                add(selected)
            }
        }
    }

    CustomerJourneyUpdates(
        currentUserId,
        currentPhone,
        orderIds = activeOrderIds,
        repairActive = activeOrderIds.isNotEmpty(),
        onRefresh = { refresh() }
    )

    // Only the accepted driver's location is observed. The previous global map flow
    // delivered every driver's GPS update to this Customer screen.
    val trackedDriverPhone = remember(detail) {
        val data = detail
        val order = data?.optJSONObject("order")
        val driver = data?.optJSONObject("driver")
        if (data != null && CustomerTripPresentation.active(data.optString("stage"))) {
            driver?.optString("phone").orEmpty().ifBlank { order?.optString("acceptedBy").orEmpty() }
        } else ""
    }
    val liveDriver by remember(trackedDriverPhone) {
        ActiveDriverPresenceRepository.observeDriver(trackedDriverPhone)
    }.collectAsState(initial = null)

    LaunchedEffect(selected) {
        val requested = selected
        detail = null
        if (requested.isBlank()) return@LaunchedEffect
        try {
            val fresh = CustomerJourneyRepository.detail(requested)
            if (selected == requested) detail = fresh
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            error = failure.message.orEmpty()
        }
    }

    if (receipt != null) CustomerTripReceipt(receipt!!, receiptPayment) { receipt = null }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Order ပယ်ဖျက်မည်လား") },
            text = { Text("ယာဉ်မောင်း မလက်ခံရသေးသော Order ကိုသာ ပယ်ဖျက်မည်။") },
            confirmButton = {
                TextButton(
                    enabled = !cancelling,
                    onClick = {
                        confirmCancel = false
                        cancelling = true
                        scope.launch {
                            try {
                                V39BusinessApi.call(
                                    "CUSTOMER_CANCEL_ORDER",
                                    JSONObject().put("orderId", selected)
                                )
                                refresh()
                            } catch (failure: CancellationException) {
                                throw failure
                            } catch (failure: Exception) {
                                error = failure.message.orEmpty()
                            } finally {
                                cancelling = false
                            }
                        }
                    }
                ) { Text("ပယ်ဖျက်မည်") }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) { Text("မလုပ်တော့ပါ") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ကျွန်ုပ်၏ ခရီးစဉ်များ") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { scope.launch { refresh() } }, enabled = !loading) {
                        Text("Refresh")
                    }
                }
            )
        },
        containerColor = MPBrand.Background
    ) { padding ->
        var isLiveMapInteracting by remember { mutableStateOf(false) }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            userScrollEnabled = !isLiveMapInteracting,
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (error.isNotBlank()) item { Text(error, color = MPBrand.Danger) }
            if (loading) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }

            detail?.let { data ->
                val order = data.optJSONObject("order") ?: JSONObject()
                val driver = data.optJSONObject("driver")
                val stage = data.optString("stage")
                val driverPhone = driver?.optString("phone").orEmpty()
                    .ifBlank { order.optString("acceptedBy") }
                val acceptedDriverLocation = liveDriver?.takeIf { it.phone == driverPhone }
                val orderId = order.optString("\$id").ifBlank { selected }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MPBrand.White)
                    ) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                CustomerTripPresentation.label(stage),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MPBrand.Red
                            )
                            Text(
                                order.optString("orderDisplayIdV2")
                                    .ifBlank { order.optString("visibleOrderId").ifBlank { selected } }
                            )
                            Text("${order.optString("pickupAddress")} → ${order.optString("dropoffAddress")}")
                            if (order.optString("customerNote").isNotBlank()) {
                                com.chris.mingalarpar.ui.components.orders.CustomerBookingNoteText(
                                    order.optString("customerNote"), prefix = "မှတ်ချက်: "
                                )
                            }
                            if (stage != "CANCELLED") {
                                CustomerTripPresentation.steps.forEachIndexed { index, key ->
                                    Text(
                                        "${if (index <= CustomerTripPresentation.step(stage)) "●" else "○"}  ${CustomerTripPresentation.label(key)}",
                                        color = if (index <= CustomerTripPresentation.step(stage)) MPBrand.Red else MPBrand.Muted
                                    )
                                }
                            }
                            if (order.optString("acceptedById").isNotBlank()) {
                                Text("ယာဉ်မောင်း: ${order.optString("acceptedByName")} • ${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.optString("acceptedById"))}")
                                Text("ယာဉ်နံပါတ်: ${order.optString("carNo")}")
                            }

                            if (
                                stage in setOf("ACCEPTED", "CONTACTING", "ARRIVED", "IN_PROGRESS") &&
                                driverPhone.isNotBlank()
                            ) {
                                CustomerAcceptedDriverPanel(
                                    order = order,
                                    driver = driver,
                                    liveDriver = acceptedDriverLocation,
                                    onMapInteractionChanged = { isLiveMapInteracting = it },
                                    onChat = { onOpenChat(orderId) }
                                )
                            }

                            Text(
                                CustomerTripPresentation.payment(data.optString("paymentStatus")),
                                color = MPBrand.Navy
                            )
                            TextButton(onClick = onWallet) { Text("Trip Wallet / ငွေဖြည့်ရန်") }
                            if (data.optBoolean("receiptReady")) {
                                Button(onClick = {
                                    receipt = data.optJSONObject("trip")
                                    receiptPayment = data.optString("paymentStatus")
                                }) { Text("ခရီးစဉ်ပြေစာ ကြည့်မည်") }
                            } else if (stage == "COMPLETED") {
                                Text("ခရီးစဉ် ပြီးဆုံးပြီးပါပြီ။ ပြေစာကို ပြန်စစ်ရန် Refresh လုပ်ပါ။")
                            }
                            if (
                                stage in setOf("STAFF_REVIEW", "FINDING_DRIVER") &&
                                !order.optBoolean("dispatchHasClaim")
                            ) {
                                TextButton(
                                    onClick = { confirmCancel = true },
                                    enabled = !cancelling
                                ) { Text("Order ပယ်ဖျက်မည်") }
                            }
                        }
                    }
                }
            }

            item { Text("Trip History", fontWeight = FontWeight.Bold) }
            if (rows.isEmpty() && !loading) {
                item { Text("ခရီးစဉ် မရှိသေးပါ။", color = MPBrand.Muted) }
            }
            items(rows, key = { it.optString("\$id") }) { row ->
                val time = remember(row.optLong("timestamp")) {
                    SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                        .format(Date(row.optLong("timestamp")))
                }
                Card(Modifier.fillMaxWidth().clickable { selected = row.optString("\$id") }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            row.optString("orderDisplayIdV2").ifBlank { row.optString("visibleOrderId") },
                            fontWeight = FontWeight.Bold
                        )
                        Text("${row.optString("pickupAddress")} → ${row.optString("dropoffAddress")}")
                        Text(CustomerTripPresentation.label(row.optString("stage")), color = MPBrand.Red)
                        Text("$time • ${row.optString("paymentMethod", "CASH")}", fontSize = 12.sp)
                    }
                }
            }
            if (cursor.isNotBlank()) {
                item {
                    TextButton(
                        enabled = !paging,
                        onClick = {
                            if (!paging) {
                                paging = true
                                scope.launch {
                                    try {
                                        val out = CustomerJourneyRepository.trips(cursor)
                                        rows = (rows + CustomerJourneyRepository.rows(out))
                                            .distinctBy { it.optString("\$id") }
                                        cursor = out.optString("nextCursor")
                                    } catch (failure: CancellationException) {
                                        throw failure
                                    } catch (failure: Exception) {
                                        error = failure.message.orEmpty()
                                    } finally {
                                        paging = false
                                    }
                                }
                            }
                        }
                    ) { Text(if (paging) "ဖတ်နေသည်…" else "နောက်ထပ် ခရီးစဉ်များ") }
                }
            }
        }
    }
}

@Composable
private fun CustomerAcceptedDriverPanel(
    order: JSONObject,
    driver: JSONObject?,
    liveDriver: ActiveDriverLocation?,
    onMapInteractionChanged: (Boolean) -> Unit,
    onChat: () -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val latestOnInteraction by rememberUpdatedState(onMapInteractionChanged)
    val driverPhone = driver?.optString("phone").orEmpty().ifBlank { order.optString("acceptedBy") }
    val driverName = driver?.optString("name").orEmpty()
        .ifBlank { order.optString("acceptedByName") }
        .ifBlank { order.optString("acceptedById") }
    val carNo = driver?.optString("carNo").orEmpty().ifBlank { order.optString("carNo") }
    val pickup = jsonPoint(order, "pickupLat", "pickupLng")
    val dropoff = jsonPoint(order, "dropoffLat", "dropoffLng")
    val live = liveDriver?.let { LatLng(it.lat, it.lng) }
    val camera = rememberCameraPositionState()
    var isTouchingMap by remember { mutableStateOf(false) }
    var userAdjustedCamera by remember(order.optString("\$id")) { mutableStateOf(false) }
    var initializedCamera by remember(order.optString("\$id")) { mutableStateOf(false) }

    val isCameraGestureMoving =
        camera.isMoving && camera.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE
    LaunchedEffect(isCameraGestureMoving) {
        if (isCameraGestureMoving) userAdjustedCamera = true
    }
    LaunchedEffect(isTouchingMap, isCameraGestureMoving) {
        latestOnInteraction(isTouchingMap || isCameraGestureMoving)
    }
    DisposableEffect(Unit) {
        onDispose { latestOnInteraction(false) }
    }

    LaunchedEffect(live?.latitude, live?.longitude, pickup?.latitude, pickup?.longitude) {
        val target = live ?: pickup ?: dropoff ?: return@LaunchedEffect
        if (!initializedCamera) {
            initializedCamera = true
            try {
                camera.animate(CameraUpdateFactory.newLatLngZoom(target, 15f), durationMs = 500)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {}
        } else if (!userAdjustedCamera) {
            try {
                val keepZoom = camera.position.zoom.takeIf { it >= TripReceiptMapPolicy.MIN_ZOOM } ?: 15f
                camera.animate(CameraUpdateFactory.newLatLngZoom(target, keepZoom), durationMs = 500)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {}
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MPBrand.SurfaceSoft),
        border = BorderStroke(1.dp, MPBrand.Red.copy(alpha = 0.20f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CustomerDriverAvatar(driver)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(driverName.ifBlank { "Assigned Driver" }, fontWeight = FontWeight.Black, color = MPBrand.Navy)
                    if (order.optString("acceptedById").isNotBlank()) {
                        Text(com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.optString("acceptedById")), fontSize = 12.sp, color = MPBrand.Muted)
                    }
                    if (carNo.isNotBlank()) Text("Car: $carNo", fontWeight = FontWeight.Bold, color = MPBrand.Red)
                    Text(
                        if (live != null) "Live driver location" else "Driver location ကို စောင့်နေသည်…",
                        fontSize = 12.sp,
                        color = if (live != null) MPBrand.Success else MPBrand.Muted
                    )
                }
            }

            if (live != null || pickup != null || dropoff != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val pressed = event.changes.any { it.pressed }
                                    if (isTouchingMap != pressed) {
                                        isTouchingMap = pressed
                                        latestOnInteraction(pressed || isCameraGestureMoving)
                                    }
                                }
                            }
                        }
                ) {
                    GoogleMap(
                        modifier = Modifier.fillMaxSize(),
                        cameraPositionState = camera,
                        properties = MapProperties(
                            isMyLocationEnabled = false,
                            minZoomPreference = TripReceiptMapPolicy.MIN_ZOOM,
                            maxZoomPreference = TripReceiptMapPolicy.MAX_ZOOM
                        ),
                        uiSettings = MapUiSettings(
                            myLocationButtonEnabled = false,
                            zoomControlsEnabled = false,
                            zoomGesturesEnabled = true,
                            scrollGesturesEnabled = true,
                            scrollGesturesEnabledDuringRotateOrZoom = true,
                            mapToolbarEnabled = false
                        )
                    ) {
                        live?.let {
                            Marker(
                                state = remember(it) { MarkerState(position = it) },
                                title = driverName.ifBlank { "Driver" },
                                snippet = "Live location"
                            )
                        }
                        pickup?.let {
                            Marker(state = remember(it) { MarkerState(position = it) }, title = "Pickup")
                        }
                        dropoff?.let {
                            Marker(state = remember(it) { MarkerState(position = it) }, title = "Destination")
                        }
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ReceiptMapControlButton(
                            icon = Icons.Default.Add,
                            contentDescription = "Zoom In",
                            onClick = {
                                userAdjustedCamera = true
                                val target = TripReceiptMapPolicy.nextZoomIn(camera.position.zoom)
                                scope.launch { runCatching { camera.animate(CameraUpdateFactory.zoomTo(target), 200) } }
                            }
                        )
                        ReceiptMapControlButton(
                            icon = Icons.Default.Remove,
                            contentDescription = "Zoom Out",
                            onClick = {
                                userAdjustedCamera = true
                                val target = TripReceiptMapPolicy.nextZoomOut(camera.position.zoom)
                                scope.launch { runCatching { camera.animate(CameraUpdateFactory.zoomTo(target), 200) } }
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onChat,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red)
                ) {
                    Icon(Icons.Default.Chat, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Private Chat")
                }
                OutlinedButton(
                    enabled = driverPhone.isNotBlank(),
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(driverPhone)}"))
                            )
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Phone, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Call")
                }
            }
        }
    }
}

@Composable
private fun CustomerDriverAvatar(driver: JSONObject?) {
    val url = driver?.optString("profileImageUrl").orEmpty().trim()
    val encoded = driver?.optString("profilePicBase64").orEmpty().trim()
    val bitmap = remember(encoded) {
        if (encoded.isBlank()) null else runCatching {
            val clean = encoded.substringAfter("base64,", encoded)
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }

    Surface(
        modifier = Modifier.size(68.dp),
        shape = CircleShape,
        color = MPBrand.White,
        border = BorderStroke(2.dp, MPBrand.Red.copy(alpha = 0.25f))
    ) {
        when {
            url.isNotBlank() -> AsyncImage(
                model = url,
                contentDescription = "Driver photo",
                modifier = Modifier.fillMaxSize().clip(CircleShape),
                contentScale = ContentScale.Crop
            )
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = "Driver photo",
                modifier = Modifier.fillMaxSize().clip(CircleShape),
                contentScale = ContentScale.Crop
            )
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = MPBrand.Red)
            }
        }
    }
}

private fun jsonPoint(order: JSONObject, latKey: String, lngKey: String): LatLng? {
    if (!order.has(latKey) || !order.has(lngKey)) return null
    val lat = order.optDouble(latKey, Double.NaN)
    val lng = order.optDouble(lngKey, Double.NaN)
    if (!lat.isFinite() || !lng.isFinite()) return null
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
    return LatLng(lat, lng)
}

/** Uses only the settled server record; never recalculates a bill from local meter state. */
@Composable
private fun CustomerTripReceipt(trip: JSONObject, payment: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text = remember(trip.toString(), payment) {
        buildString {
            appendLine("MINGALARPAR TAXI • ခရီးစဉ်ပြေစာ")
            appendLine(
                trip.optString("orderDisplayIdV2")
                    .ifBlank { trip.optString("visibleOrderId").ifBlank { trip.optString("customId") } }
            )
            appendLine("${trip.optString("startPoint")} → ${trip.optString("endPoint")}")
            appendLine("Driver: ${trip.optString("driverName")} (${trip.optString("driverId")}) • ${trip.optString("carNo")}")
            appendLine("Distance: ${trip.optDouble("distance", 0.0)} km")
            appendLine("Distance fare: ${trip.optInt("distanceFare")} Ks")
            appendLine("Waiting fare: ${trip.optInt("waitingFare")} Ks")
            appendLine("Extra charges: ${trip.optInt("totalExtraChargesFare")} Ks")
            appendLine("Service fee: ${trip.optInt("serviceFee")} Ks")
            appendLine("စုစုပေါင်း ကျသင့်ငွေ: ${trip.optInt("cost")} Ks")
            appendLine(CustomerTripPresentation.payment(payment))
            appendLine("Driver Finish / server အတည်ပြုခရီးစဉ်")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ခရီးစဉ်ပြေစာ") },
        text = { LazyColumn { item { Text(text) } } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ပိတ်မည်") } },
        dismissButton = {
            TextButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, text)
                            },
                            "ခရီးစဉ်ပြေစာ မျှဝေရန်"
                        )
                    )
                }
            }) { Text("ပြေစာ မျှဝေမည်") }
        }
    )
}
