package com.chris.mingalarpar.ui.screens.customer

import org.json.JSONObject
import coil.compose.AsyncImage
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.taxi.core.utils.CustomerContactPolicy
import com.taxi.core.utils.CustomerTrackingPresentation
import android.content.pm.PackageManager
import android.location.Geocoder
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ChatBubbleOutline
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import com.taxi.core.models.RideOrder
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.chris.mingalarpar.ui.screens.customer.MetroCameraUpdateFactory as CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.chris.mingalarpar.ui.screens.customer.rememberMetroCameraState as rememberCameraPositionState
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
    onSos: () -> Unit, sosBusy: Boolean, sosError: String?,
    onCancel: (Boolean) -> Unit, cancelBusy: Boolean, cancelError: String?
) {
    val context = LocalContext.current
    val accepted = order.acceptedBy.trim().isNotBlank()
    val inTrip = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.hasStarted(order, rideStage)
    val arrived = rideStage == "arrived"
    val canCancel = CustomerTrackingPresentation.canCancel(accepted, arrived, inTrip)
    var showCompensationConfirm by remember(order.id, order.acceptedBy) { mutableStateOf(false) }
    val density = LocalDensity.current
    var sheetHeightPx by remember(order.id) { mutableStateOf(0) }
    val driverName = driverInfo?.optString("name").orEmpty().ifBlank { order.acceptedByName.ifBlank { "Driver" } }
    val driverCarNo = driverInfo?.optString("carNo").orEmpty().ifBlank { order.carNo }
    val profileImageUrl = driverInfo?.optString("profileImageUrl").orEmpty().ifBlank { driverInfo?.optString("profilePicBase64").orEmpty().takeIf { it.startsWith("https://") }.orEmpty() }
    val profilePicBase64 = driverInfo?.optString("profilePicBase64").orEmpty()
    val profileBitmap = rememberBase64ImageBitmap(profilePicBase64, maxEdge = 256)
    val fareNumberFormat = remember { java.text.NumberFormat.getIntegerInstance(Locale.US) }
    val pickupValid = order.pickupLat.isFinite() && order.pickupLng.isFinite() &&
        order.pickupLat in -90.0..90.0 && order.pickupLng in -180.0..180.0 &&
        !(order.pickupLat == 0.0 && order.pickupLng == 0.0)
    val pickupPoint = if (pickupValid) LatLng(order.pickupLat, order.pickupLng) else LatLng(16.8409, 96.1735)
    // Drop-off coordinates are only persisted as a
    // map link, so parse them locally. No routing/map request is made to show the pin.
    val destinationPoint = remember(order.dropoffMapLink) { customerDropoffPoint(order.dropoffMapLink) }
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

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        CustomerLiveTrackingMap(
            motionKey = "accepted-driver-${order.id}-${order.acceptedBy}",
            camera = camera,
            pickupPoint = pickupPoint,
            pickupValid = pickupValid,
            accepted = accepted,
            inTrip = inTrip,
            liveDriverPoint = liveDriverPoint,
            liveDriverBearing = liveDriverBearing,
            liveRoutePoints = liveRoutePoints,
            liveRouteIsRoad = liveRouteIsRoad,
            destinationPoint = destinationPoint,
            onLoaded = { mapLoaded = true }
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalIconButton(onClick = onOpenMenu) {
                    Icon(Icons.Default.Menu, "Open menu")
                }
                if (accepted && !followDriver) {
                    FilledTonalIconButton(onClick = { followDriver = true }) {
                        Icon(Icons.Default.MyLocation, if (liveDriverPoint != null) "Recenter on driver" else "Recenter on pickup")
                    }
                }
            }

            if (accepted) {
                Surface(
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (inTrip) "စတင်ထွက်ခွာနေပါသည်" else if (arrived) "Driver ရောက်ပါပြီ" else "Driver is on the way",
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.Black,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!inTrip && !arrived && !liveTrackingError) {
                                approximateEtaText?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                            }
                        }
                    }
                }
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
                    Icon(Icons.Default.DirectionsCar, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (liveRouteIsRoad && liveRouteAttribution.isNotBlank()) {
            Surface(
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 8.dp, end = 8.dp, bottom = with(density) { sheetHeightPx.toDp() } + 8.dp),
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
            ) {
                Text(liveRouteAttribution, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()
                .heightIn(max = maxHeight * 0.50f)
                .onSizeChanged { sheetHeightPx = it.height },
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 15.dp
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Customer-portal orders (CS-xxx) are never
                // transferable. The customer ride-tracking screen must not expose a transfer
                // action, so OrderTransferSection is intentionally not rendered here.
                if (order.customerPortalOrder) {
                    if (order.customerNote.isNotBlank()) com.chris.mingalarpar.ui.components.orders.CustomerBookingNoteText(order.customerNote)
                    if (order.isDongOrder) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("ကျသင့်ငွေ", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text("${fareNumberFormat.format(order.dongPrice.toLong() + order.adminOrderCommission + order.customerDemandFare)} Ks",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }

                }
                if (order.isDongOrder && order.customerDemandFare > 0) Text(
                    "Demand +${fareNumberFormat.format(order.customerDemandFare)} Ks", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary
                )
                if (!accepted) {
                    Text(
                        "Searching • ကားရှာနေပါသည်",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black
                    )
                    Button(
                        onClick = { onCancel(false) },
                        enabled = !cancelBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text(
                            if (cancelBusy) "ဖျက်သိမ်းနေပါသည်…" else "Cancel • ဖျက်သိမ်းမည်",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    cancelError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text(
                        order.visibleOrderId.ifBlank { order.id.takeLast(8) },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onMyOrders,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    ) { Text("View Order", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                } else {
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
                                } else Icon(Icons.Default.Person, "Driver profile", Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                driverName,
                                fontWeight = FontWeight.Black,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text("User ID: ${driverInfo?.optString("userId").orEmpty().ifBlank { com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.acceptedById) }}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (driverCarNo.isNotBlank()) Text(driverCarNo, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Default.DirectionsCar, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    if (sosError != null) Text(sosError, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (inTrip) {
                            FilledTonalButton(
                                onClick = onOpenSupportChat,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                            ) { Text("Admin Support Chat", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            Button(
                                onClick = onSos,
                                enabled = !sosBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                            ) {
                                if (sosBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onError)
                                else Text("SOS", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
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
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                            ) {
                                Icon(Icons.Default.Call, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Call", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FilledTonalButton(
                                onClick = onOpenOrderChat,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                            ) { Icon(Icons.Default.ChatBubbleOutline, null, Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Message", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    if (canCancel) {
                        OutlinedButton(
                            onClick = { showCompensationConfirm = true },
                            enabled = !cancelBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text(
                                if (cancelBusy) "ဖျက်သိမ်းနေပါသည်…" else "Cancel • ဖျက်သိမ်းမည်",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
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
            text = { Text("Driver လက်ခံထားပြီးဖြစ်ပါသည်။ ဖျက်သိမ်းပါက Customer Wallet မှ 2,000 Ks နှုတ်ပြီး Driver Wallet သို့ နစ်နာကြေး ပေးပါမည်။") },
            confirmButton = {
                TextButton(enabled = !cancelBusy, onClick = { showCompensationConfirm = false; onCancel(true) }) {
                    Text("Pay 2,000 Ks & Cancel")
                }
            },
            dismissButton = { TextButton(onClick = { showCompensationConfirm = false }) { Text("Keep ride") } }
        )
    }

}

/**
 * Isolated map-only child composable owning the 30fps verified taxi motion loop so
 * smooth car interpolation never recomposes the ride bottom sheet or action buttons.
 */
@Composable
private fun CustomerLiveTrackingMap(
    motionKey: String,
    camera: MetroCameraState,
    pickupPoint: LatLng,
    pickupValid: Boolean,
    accepted: Boolean,
    inTrip: Boolean,
    liveDriverPoint: LatLng?,
    liveDriverBearing: Float?,
    liveRoutePoints: List<LatLng>,
    liveRouteIsRoad: Boolean,
    destinationPoint: LatLng?,
    onLoaded: () -> Unit
) {
    val driverMotion = com.chris.mingalarpar.ui.components.maps.rememberVerifiedTaxiMotion(
        key = motionKey,
        target = liveDriverPoint ?: pickupPoint,
        reportedBearing = liveDriverBearing,
        route = if (liveRouteIsRoad) liveRoutePoints else emptyList()
    )
    SelfHostedCustomerMap(
        modifier = Modifier.fillMaxSize(),
        camera = camera,
        passenger = if (pickupValid && !inTrip) pickupPoint else null,
        driver = if (liveDriverPoint != null) driverMotion.marker.position else null,
        driverBearing = driverMotion.bearing,
        roadRoute = if (accepted && liveRouteIsRoad) liveRoutePoints else emptyList(),
        destination = if (inTrip) destinationPoint else null,
        onLoaded = onLoaded
    )
}
