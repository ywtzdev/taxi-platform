package com.chris.mingalarpar.ui.screens.customer

import org.json.JSONObject
import coil.compose.AsyncImage
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale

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

internal data class ShowcasePlace(val name: String, val subtitle: String, val point: LatLng)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerShowcaseBookingUx(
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

    var showRideOptions by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val fused = remember { LocationServices.getFusedLocationProviderClient(context) }
    var previewPoint by remember { mutableStateOf<LatLng?>(null) }
    var showRideChooser by remember { mutableStateOf(false) }
    var bookingMapLoaded by remember { mutableStateOf(false) }
    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(16.8053, 96.1561), 12.8f)
    }
    var homeCameraUserControlled by remember { mutableStateOf(false) }

    LaunchedEffect(camera) {
        snapshotFlow { camera.isMoving to camera.cameraMoveStartedReason.name }
            .collectLatest { (moving, reason) ->
                if (moving && reason == "GESTURE") {
                    homeCameraUserControlled = true
                }
            }
    }

    LaunchedEffect(Unit) {
        val fine =
            ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        val coarse =
            ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

        if (fine || coarse) {
            fused.getCurrentLocation(
                Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                null
            ).addOnSuccessListener { loc ->
                if (loc != null) {
                    val p = LatLng(loc.latitude, loc.longitude)
                    // Only jump the self-hosted Yangon map to GPS when inside Yangon coverage;
                    // outside Yangon, keep the map centered on Yangon so tiles never appear blank.
                    if (isWithinYangonCoverage(p)) {
                        previewPoint = p
                        if (!homeCameraUserControlled) {
                            camera.position =
                                CameraPosition.fromLatLngZoom(p, 14.5f)
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(pickupPoint, dropoffPoint, bookingMapLoaded) {
        if (bookingMapLoaded && pickupPoint != null && dropoffPoint != null &&
            isWithinYangonCoverage(pickupPoint) && isWithinYangonCoverage(dropoffPoint)
        ) {
            homeCameraUserControlled = false
            val bounds = com.google.android.gms.maps.model.LatLngBounds.builder()
                .include(pickupPoint).include(dropoffPoint).build()
            runCatching { camera.animate(CameraUpdateFactory.newLatLngBounds(bounds, 100)) }
        }
    }
    LaunchedEffect(quoteRoute, bookingMapLoaded) {
        if (bookingMapLoaded && quoteRoute.size >= 2) {
            homeCameraUserControlled = false
            val bounds = com.google.android.gms.maps.model.LatLngBounds.builder()
            quoteRoute.forEach { bounds.include(it) }
            runCatching { camera.animate(CameraUpdateFactory.newLatLngBounds(bounds.build(), 100)) }
        }
    }
    val bookingDensity = LocalDensity.current
    var bookingPanelHeightPx by remember { mutableIntStateOf(0) }
    val bookingPanelHeight = with(bookingDensity) { bookingPanelHeightPx.toDp() }
    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        SelfHostedCustomerMap(modifier = Modifier.fillMaxSize(), camera = camera, pins = listOfNotNull(pickupPoint, dropoffPoint, previewPoint), roadRoute = quoteRoute, onLoaded = { bookingMapLoaded = true })

        quote?.optJSONObject("route")?.optString("attribution")?.takeIf { it.isNotBlank() && quoteRoute.size >= 2 }?.let { attribution ->
            Surface(modifier = Modifier.align(Alignment.TopEnd).padding(top = 88.dp, end = 10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), shape = RoundedCornerShape(4.dp)) {
                Text(attribution, modifier = Modifier.padding(4.dp), style = MaterialTheme.typography.labelSmall)
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenMenu) { Icon(Icons.Default.Menu, "Menu") }
                // The supplied emblem replaces the placeholder branding, Customer only.
                MingalarCustomerEmblem()
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text("Mingalar Par Taxi", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                com.chris.mingalarpar.ui.components.NotificationBellButton(
                    onClick = onOpenNotifications,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        val walletNumberFormat = remember { java.text.NumberFormat.getNumberInstance(Locale.US) }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .imePadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 84.dp)
                .fillMaxWidth()
                .heightIn(max = (maxHeight - 80.dp).coerceAtLeast(0.dp) * 0.56f)
                .onSizeChanged { bookingPanelHeightPx = it.height },
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 16.dp
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "ခရီးစဉ် အသစ်",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        wallet?.let { "${walletNumberFormat.format(it)} Ks" } ?: "— Ks",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Black
                    )
                }

                Surface(
                    onClick = onPickupMap,
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(14.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("စမှတ်", fontWeight = FontWeight.Bold)
                            Text(
                                pickupName.ifBlank { "စမှတ်" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Surface(
                    onClick = onDropoffMap,
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Place,
                            null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("ဆုံးမှတ်", fontWeight = FontWeight.Bold)
                            Text(
                                dropoffName.ifBlank { "ဆုံးမှတ်" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        Icon(Icons.Default.Search, null)
                    }
                }

                // Admin-created SavedLocation collection replaces hard-coded quick shortcuts.

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = { showRideOptions = !showRideOptions }) { Icon(Icons.Default.Tune, "Ride options") }
                }

                CustomerVehicleChoice(requestedVehicleClass, busy, onVehicleClass)
                CustomerOptionalNoteTags(noteTags, busy, onNoteTag)
                if (noteTags.isNotEmpty() || note.isNotBlank()) com.chris.mingalarpar.ui.components.orders.CustomerBookingNoteText(
                    com.chris.mingalarpar.utils.CustomerBookingNotePolicy.compose(noteTags, note), prefix = "မှတ်ချက်: "
                )
                if (showRideOptions) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("CASH", "WALLET").forEach { value ->
                                FilterChip(
                                    selected = payment == value,
                                    onClick = { onPayment(value) },
                                    label = { Text(if (value == "CASH") "Cash" else "Wallet") }
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onToggleRecording,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(when { recording -> "Stop voice recording"; hasAudio -> "Record voice again (optional, max 15s)"; else -> "Add voice (optional, max 15s)" })
                        }

                        OutlinedTextField(
                            value = note,
                            onValueChange = onNote,
                            label = { Text("Note (optional)") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2
                        )

                        }
                    }
                }

                CustomerBookingWalletGate(wallet)
                CustomerFareQuoteCard(quote, quoteBusy, quoteError, quoteValid, busy, onRefreshQuote)
                Button(
                    onClick = onCreateOrder,
                    enabled = !busy && !recording && pickupPoint != null && requestedVehicleClass != null &&
                            com.chris.mingalarpar.utils.CustomerBookingRequirements.hasDetails(dropoffPoint != null, com.chris.mingalarpar.utils.CustomerBookingNotePolicy.compose(noteTags, note), hasAudio) &&
                            (wallet ?: 0) >= 3000 && quoteValid && !quoteBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Text(if (busy) "Booking..." else "ကားခေါ်မည်", fontWeight = FontWeight.Bold)
                }

                if (message.isNotBlank()) {
                    Text(
                        message,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (
                            message.contains("မရ") ||
                            message.contains("လိုအပ်")
                        ) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        FilledTonalIconButton(onClick = {
            homeCameraUserControlled = false
            (pickupPoint ?: previewPoint)?.let { point -> scope.launch {
                camera.animate(CameraUpdateFactory.newLatLngZoom(point, 15f))
            } }
            onFreshPickup()
        }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = bookingPanelHeight + 96.dp)) {
            Icon(Icons.Default.MyLocation, "Current location")
        }

                NavigationBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = true,
                        onClick = {},
                        icon = { Icon(Icons.Default.Home, null) },
                        label = { Text("Home") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onWallet,
                        icon = { Icon(Icons.Default.AccountBalanceWallet, null) },
                        label = { Text("Wallet") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onMyOrders,
                        icon = { Icon(Icons.Default.ListAlt, null) },
                        label = { Text("Orders") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onProfile,
                        icon = { Icon(Icons.Default.Person, null) },
                        label = { Text("Profile") }
                    )
                }

        if (showRideChooser) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
                shadowElevation = 22.dp,
                tonalElevation = 4.dp
            ) {
                Column(
                    Modifier
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Choose Your Ride",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showRideChooser = false }) {
                            Text("Close")
                        }
                    }

                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                2.dp,
                                MaterialTheme.colorScheme.primary,
                                RoundedCornerShape(20.dp)
                            ),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("🚕", style = MaterialTheme.typography.headlineMedium)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Mingalar Par Taxi",
                                    fontWeight = FontWeight.Black,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    "All eligible drivers",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Vehicle: ${requestedVehicleClass ?: "ရွေးပါ"}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            Icon(
                                Icons.Default.CheckCircle,
                                null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    CustomerVehicleChoice(requestedVehicleClass, busy, onVehicleClass)
                    CustomerOptionalNoteTags(noteTags, busy, onNoteTag)
                    if (noteTags.isNotEmpty() || note.isNotBlank()) com.chris.mingalarpar.ui.components.orders.CustomerBookingNoteText(
                        com.chris.mingalarpar.utils.CustomerBookingNotePolicy.compose(noteTags, note), prefix = "မှတ်ချက်: "
                    )
                    Text("Payment", fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("CASH", "WALLET").forEach { value ->
                            FilterChip(
                                selected = payment == value,
                                onClick = { onPayment(value) },
                                label = {
                                    Text(
                                        if (value == "CASH") "Cash"
                                        else "Trip Wallet"
                                    )
                                }
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onToggleRecording,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            when {
                                recording -> "Stop voice recording"
                                hasAudio -> "Record voice again (optional, max 15s)"
                                else -> "Add voice (optional, max 15s)"
                            }
                        )
                    }

                    OutlinedTextField(
                        value = note,
                        onValueChange = onNote,
                        label = { Text("Note (optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2
                    )

                    CustomerBookingWalletGate(wallet)
                    CustomerFareQuoteCard(quote, quoteBusy, quoteError, quoteValid, busy, onRefreshQuote)
                    Button(
                        onClick = onCreateOrder,
                        enabled = !busy && !recording &&
                            pickupPoint != null && requestedVehicleClass != null &&
                            com.chris.mingalarpar.utils.CustomerBookingRequirements.hasDetails(dropoffPoint != null, com.chris.mingalarpar.utils.CustomerBookingNotePolicy.compose(noteTags, note), hasAudio) &&
                            (wallet ?: 0) >= 3000 && quoteValid && !quoteBusy,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) { Text(if (busy) "Finding a driver..." else "Choose your ride", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}
