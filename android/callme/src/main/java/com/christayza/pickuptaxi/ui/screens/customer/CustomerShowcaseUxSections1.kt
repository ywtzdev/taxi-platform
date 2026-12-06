package com.christayza.pickuptaxi.ui.screens.customer

import org.json.JSONObject
import coil.compose.AsyncImage
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.utils.formatKs

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.taxi.core.utils.CustomerContactPolicy
import com.taxi.core.utils.CustomerTrackingPresentation
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import com.christayza.pickuptaxi.R
import com.taxi.core.models.RideOrder
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.christayza.pickuptaxi.ui.screens.customer.MetroCameraUpdateFactory as CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.christayza.pickuptaxi.ui.screens.customer.rememberMetroCameraState as rememberCameraPositionState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerShowcaseRideUx(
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
    val context = LocalContext.current
    val accepted = order.acceptedBy.trim().isNotBlank() || order.acceptedById.trim().isNotBlank() ||
        order.status.trim().lowercase() in setOf("accepted", "connected", "in_progress", "inprogress", "arrived", "started", "departed")
    val inTrip = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.hasStarted(order, rideStage)
    val arrived = rideStage == "arrived"
    val canCancel = CustomerTrackingPresentation.canCancel(accepted, arrived, inTrip)
    var showCompensationConfirm by remember(order.id, order.acceptedBy) { mutableStateOf(false) }
    val density = LocalDensity.current
    var sheetHeightPx by remember(order.id) { mutableStateOf(0) }
    val driverName = driverInfo?.optString("name").orEmpty().ifBlank { order.acceptedByName.ifBlank { "Driver" } }
    val driverCarNo = driverInfo?.optString("carNo").orEmpty().ifBlank { order.carNo }
    val profileImageUrl = driverInfo?.optString("profileImageUrl").orEmpty()
    val profilePicBase64 = driverInfo?.optString("profilePicBase64").orEmpty()
    val profileBitmap = rememberBase64ImageBitmap(profilePicBase64, maxEdge = 256)
    val pickupValid = order.pickupLat.isFinite() && order.pickupLng.isFinite() &&
        order.pickupLat in -90.0..90.0 && order.pickupLng in -180.0..180.0 &&
        !(order.pickupLat == 0.0 && order.pickupLng == 0.0)
    val pickupPoint = if (pickupValid) LatLng(order.pickupLat, order.pickupLng) else LatLng(16.8409, 96.1735)
    // Drop-off coordinates are only persisted as a map
    // link, so parse them locally. No routing/map request is made to show the pin.
    val destinationPoint = remember(order.dropoffMapLink) { parseDestinationPoint(order.dropoffMapLink) }
    val target = liveDriverPoint ?: pickupPoint

    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(target, if (accepted) 15f else 14f)
    }

    var mapLoaded by remember(order.id) { mutableStateOf(false) }
    val driverDialPhone = CustomerContactPolicy.dialPhone(order.transferDriverPhone.ifBlank { order.acceptedBy })
    var followDriver by remember(order.id) { mutableStateOf(true) }
    var userGestureInProgress by remember(order.id) { mutableStateOf(false) }

    LaunchedEffect(camera) {
        snapshotFlow { camera.isMoving to camera.cameraMoveStartedReason.name }
            .collectLatest { (moving, reason) ->
                if (moving && reason == "GESTURE") {
                    userGestureInProgress = true
                    followDriver = false
                } else if (!moving) {
                    userGestureInProgress = false
                }
            }
    }

    LaunchedEffect(
        mapLoaded,
        accepted,
        followDriver,
        userGestureInProgress,
        liveDriverPoint?.latitude,
        liveDriverPoint?.longitude,
        order.id,
        pickupPoint.latitude,
        pickupPoint.longitude
    ) {
        val p = liveDriverPoint ?: pickupPoint
        if (mapLoaded && followDriver && !userGestureInProgress) {
            try {
                camera.animate(
                    CameraUpdateFactory.newLatLngZoom(
                        p,
                        camera.position.zoom.coerceAtLeast(15f)
                    ),
                    520
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
            }
        }
    }

    val approximateEtaText = remember(liveDriverPoint, liveRoutePoints, liveRouteIsRoad, pickupPoint, pickupValid) {
        val point = liveDriverPoint
        if (point == null || !pickupValid) null else {
            val remainingRoad = if (liveRouteIsRoad) CustomerTrackingPresentation.remainingRouteMeters(
                CustomerTrackingPresentation.Point(point.latitude, point.longitude),
                liveRoutePoints.map { CustomerTrackingPresentation.Point(it.latitude, it.longitude) }
            ) else null
            val direct = FloatArray(1)
            android.location.Location.distanceBetween(point.latitude, point.longitude,
                pickupPoint.latitude, pickupPoint.longitude, direct)
            CustomerTrackingPresentation.approximateEtaMinutes(remainingRoad ?: direct[0].toDouble())?.let {
                "ခန့်မှန်း $it မိနစ်"
            }
        }
    }

    // Once the trip departs, frame the car and the
    // destination once. The approach road line stays off, so no extra route is drawn.
    var framedTripBounds by remember(order.id) { mutableStateOf(false) }
    LaunchedEffect(inTrip, mapLoaded, destinationPoint) {
        val drop = destinationPoint
        if (!inTrip || !mapLoaded || drop == null || framedTripBounds) return@LaunchedEffect
        framedTripBounds = true
        followDriver = false
        runCatching {
            val bounds = com.google.android.gms.maps.model.LatLngBounds.builder()
                .include(liveDriverPoint ?: pickupPoint).include(drop).build()
            camera.animate(CameraUpdateFactory.newLatLngBounds(bounds, 120))
        }
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        CustomerTrackingMapLayer(
            motionKey = "accepted-driver-${order.id}-${order.acceptedBy}-${liveDriverPoint != null}",
            camera = camera,
            pickupValid = pickupValid,
            pickupPoint = pickupPoint,
            inTrip = inTrip,
            accepted = accepted,
            liveDriverPoint = liveDriverPoint,
            liveDriverBearing = liveDriverBearing,
            liveRoutePoints = liveRoutePoints,
            liveRouteIsRoad = liveRouteIsRoad,
            destinationPoint = destinationPoint,
            onLoaded = { mapLoaded = true }
        )

        FilledTonalIconButton(
            onClick = onOpenMenu,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 10.dp)
        ) { Icon(Icons.Default.Menu, "Open menu") }

        if (accepted && !followDriver) {
            FilledTonalIconButton(
                onClick = { followDriver = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = with(density) { sheetHeightPx.toDp() } + 12.dp)
            ) {
                Icon(Icons.Default.MyLocation, if (liveDriverPoint != null) "Recenter on driver" else "Recenter on pickup")
            }
        }

        if (!accepted) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(bottom = 120.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
            ) {
                Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(110.dp)
                            .border(
                                2.dp,
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                CircleShape
                            )
                    )
                    CircularProgressIndicator(modifier = Modifier.size(72.dp), strokeWidth = 3.dp)
                    Text("🚕", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }

        if (accepted) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(start = 64.dp, end = 16.dp, top = 10.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                shadowElevation = 6.dp
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (inTrip) "စတင်ထွက်ခွာနေပါသည်" else if (arrived) "ကားရောက်နေပါပြီ" else "Driver is on the way",
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!inTrip && !arrived && !liveTrackingError) {
                            approximateEtaText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }

        if (liveRouteIsRoad && liveRouteAttribution.isNotBlank()) {
            Surface(
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 8.dp, end = 64.dp, bottom = with(density) { sheetHeightPx.toDp() } + 8.dp),
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
            ) {
                Text(liveRouteAttribution, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { sheetHeightPx = it.height },
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            shadowElevation = 15.dp
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = if (accepted) 18.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (accepted) 12.dp else 6.dp)
            ) {
                if (order.customerPortalOrder) {
                    if (order.isDongOrder) Text("ကျသင့်ငွေ: ${formatKs(order.dongPrice.toLong() + order.adminOrderCommission + order.customerDemandFare)}", style = if (accepted) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                    // Demands the driver added during the trip (live).
                    if (order.isDongOrder && order.customerDemandFare > 0) Text("ခရီးစဉ်ဈေး ${formatKs(order.dongPrice.toLong() + order.adminOrderCommission)} + Demand ${formatKs(order.customerDemandFare)}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

                }
                if (!accepted) {
                    Text(
                        "ကားရှာနေပါသည်",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black
                    )
                    Button(onClick = { onCancel(false) }, enabled = !cancelBusy, modifier = Modifier.fillMaxWidth().height(40.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text(if (cancelBusy) "ဖျက်သိမ်းနေပါသည်…" else "Cancel • ဖျက်သိမ်းမည်")
                    }
                    cancelError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text(
                        order.visibleOrderId.ifBlank { order.id.takeLast(8) },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onMyOrders,
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) { Text("View Order") }
                } else {
                    Text(
                        if (inTrip) "စတင်ထွက်ခွာနေပါသည်" else if (arrived) "ကားရောက်နေပါပြီ" else "Driver Found!",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black
                    )
                    if (arrived && !inTrip) Text(
                        driverCarNo.ifBlank { "ကားနံပါတ် မရသေးပါ" },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        if (inTrip) order.dropoffAddress else if (arrived) "Pickup နေရာတွင် စောင့်ဆိုင်းနေပါသည်" else "Your driver is on the way.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(54.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (profileImageUrl.startsWith("https://")) {
                                    AsyncImage(model = profileImageUrl, contentDescription = "Driver profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                                } else if (profileBitmap != null) {
                                    Image(bitmap = profileBitmap, contentDescription = "Driver profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                                } else Text(driverName.take(1).uppercase(), fontWeight = FontWeight.Black)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                driverName,
                                fontWeight = FontWeight.Black
                            )
                            Text("User ID: ${driverInfo?.optString("userId").orEmpty().ifBlank { order.acceptedById }}", style = MaterialTheme.typography.bodySmall)
                            if (!arrived && driverCarNo.isNotBlank()) Text(driverCarNo, fontWeight = FontWeight.SemiBold)
                        }
                        Text("🚕", style = MaterialTheme.typography.headlineMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (inTrip) {
                            FilledTonalButton(onClick = onOpenSupportChat, modifier = Modifier.weight(1f)) { Text("Message") }
                        } else {
                            FilledTonalButton(
                                enabled = driverDialPhone != null,
                                onClick = {
                                    driverDialPhone?.let { phone ->
                                        try {
                                            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))
                                        } catch (_: android.content.ActivityNotFoundException) {
                                            Toast.makeText(context, "ဖုန်းခေါ်သည့် app မတွေ့ပါ", Toast.LENGTH_SHORT).show()
                                        } catch (_: SecurityException) {
                                            Toast.makeText(context, "Dialer ဖွင့်မရပါ", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }, modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Call, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Call")
                            }
                            FilledTonalButton(onClick = onOpenOrderChat, modifier = Modifier.weight(1f)) { Text("Message") }
                        }
                    }
                    if (canCancel) {
                        Button(onClick = { showCompensationConfirm = true }, enabled = !cancelBusy,
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                            Text(if (cancelBusy) "ဖျက်သိမ်းနေပါသည်…" else "Cancel • ဖျက်သိမ်းမည်")
                        }
                        cancelError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    if (showCompensationConfirm && accepted && canCancel) {
        AlertDialog(
            onDismissRequest = { if (!cancelBusy) showCompensationConfirm = false },
            title = { Text("Cancel this ride?") },
            text = { Text("ဒီခရီးစဉ်ကို ဖျက်သိမ်းမည်လား။") },
            confirmButton = {
                TextButton(enabled = !cancelBusy, onClick = { showCompensationConfirm = false; onCancel(true) }) {
                    Text("Cancel")
                }
            },
            dismissButton = { TextButton(onClick = { showCompensationConfirm = false }) { Text("Keep ride") } }
        )
    }

}

/** Isolated map child composable so 30fps taxi motion never recomposes the ride bottom sheet. */
@Composable
private fun CustomerTrackingMapLayer(
    motionKey: String,
    camera: MetroCameraState,
    pickupValid: Boolean,
    pickupPoint: LatLng,
    inTrip: Boolean,
    accepted: Boolean,
    liveDriverPoint: LatLng?,
    liveDriverBearing: Float?,
    liveRoutePoints: List<LatLng>,
    liveRouteIsRoad: Boolean,
    destinationPoint: LatLng?,
    onLoaded: () -> Unit
) {
    val smoothDriverState = com.christayza.pickuptaxi.ui.components.maps.rememberVerifiedTaxiMotion(
        key = motionKey,
        target = liveDriverPoint ?: pickupPoint,
        reportedBearing = liveDriverBearing,
        route = if (liveRouteIsRoad) liveRoutePoints else emptyList()
    )
    SelfHostedCustomerMap(
        modifier = Modifier.fillMaxSize(),
        camera = camera,
        pins = if (pickupValid && !inTrip) listOf(pickupPoint) else emptyList(),
        driver = if (liveDriverPoint != null) smoothDriverState.marker.position else null,
        driverBearing = smoothDriverState.bearing,
        roadRoute = if (accepted && liveRouteIsRoad) liveRoutePoints else emptyList(),
        destination = if (inTrip) destinationPoint else null,
        onLoaded = onLoaded
    )
}
