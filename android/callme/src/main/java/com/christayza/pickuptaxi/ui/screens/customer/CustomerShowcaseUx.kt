package com.christayza.pickuptaxi.ui.screens.customer

import org.json.JSONObject
import coil.compose.AsyncImage
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale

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
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Person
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
internal fun CustomerShowcaseBookingUx(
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

    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val fused = remember { LocationServices.getFusedLocationProviderClient(context) }
    var previewPoint by remember { mutableStateOf<LatLng?>(null) }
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
                    previewPoint = p

                    if (!homeCameraUserControlled) {
                        camera.position =
                            CameraPosition.fromLatLngZoom(p, 14.5f)
                    }
                }
            }
        }
    }

    LaunchedEffect(pickupPoint, dropoffPoint, bookingMapLoaded) {
        if (bookingMapLoaded && pickupPoint != null && dropoffPoint != null) {
            homeCameraUserControlled = false
            val bounds = com.google.android.gms.maps.model.LatLngBounds.builder()
                .include(pickupPoint).include(dropoffPoint).build()
            runCatching { camera.animate(CameraUpdateFactory.newLatLngBounds(bounds, 100)) }
        }
    }
    val bookingDensity = LocalDensity.current
    var bookingPanelHeightPx by remember { mutableIntStateOf(0) }
    val bookingPanelHeight = with(bookingDensity) { bookingPanelHeightPx.toDp() }
    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        SelfHostedCustomerMap(modifier = Modifier.fillMaxSize(), camera = camera, pins = listOfNotNull(pickupPoint, dropoffPoint), roadRoute = quoteRoute, onLoaded = { bookingMapLoaded = true })

        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            shadowElevation = 8.dp
        ) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onOpenMenu) {
                    Icon(Icons.Default.Menu, "Menu")
                }
                Image(
                    painter = painterResource(R.drawable.callmetaxi_mark),
                    contentDescription = "Call Me Taxi logo",
                    modifier = Modifier.size(34.dp),
                    contentScale = ContentScale.Fit
                )
                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                    Text(
                        "Call Me Taxi",
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "Your Ride, Any Time",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                com.christayza.pickuptaxi.ui.components.NotificationBellButton(
                    onClick = onOpenNotifications,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        val sheetBottomPad = maxOf(80.dp, imeBottom)
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = sheetBottomPad)
                .fillMaxWidth()
                .heightIn(max = (maxHeight - sheetBottomPad).coerceAtLeast(160.dp) * if (imeBottom > 0.dp) 0.85f else 0.56f)
                .onSizeChanged { bookingPanelHeightPx = it.height },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            shadowElevation = 16.dp
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (pickupPoint != null && dropoffPoint != null && quoteValid && quote?.optBoolean("fixed") == true) {
                    Surface(color = Color(0xFFFFE7E7), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text("လမ်း/တံတား/လေဆိပ်/အဝေးပြေးကားဂိတ်/လူပို/ကုန်အပို/Pet အခြေအနေအပေါ်မူတည်ပြီး ၂၀၀၀ မှ ၃၀၀၀ အထိ စျေးနှုန်း ပိုမိုကောက်ခံနိုင်ပါသည်၊",
                            color = Color(0xFFB71C1C), style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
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
                            Text("Pickup", fontWeight = FontWeight.Bold)
                            Text(
                                pickupName.ifBlank { "စမှတ်" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        IconButton(onClick = onFreshPickup) {
                            Icon(Icons.Default.MyLocation, "Use GPS")
                        }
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
                            Text("Choose destination", fontWeight = FontWeight.Bold)
                            Text(
                                dropoffName.ifBlank { "ဆုံးမှတ်" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (dropoffPoint != null) {
                            TextButton(onClick = onClearDropoff, enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                Text("ဆုံးမှတ် ဖယ်မည်", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        } else Icon(Icons.Default.Search, null)
                    }
                }

                CustomerPushToTalk(recording, hasAudio, !busy, onStartRecording, onStopRecording)

                OutlinedTextField(
                    value = note, onValueChange = onNote,
                    label = { Text("Note") }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), minLines = 1, maxLines = 3
                )

                CustomerFareQuoteCard(quote, quoteBusy, quoteError, quoteValid, busy, onRefreshQuote)
                Button(
                    onClick = onCreateOrder,
                    enabled = !busy && !recording && CustomerBookingCleanupPolicy.hasBookingDetails(dropoffPoint != null, note, hasAudio) && (dropoffPoint == null || (quoteValid && !quoteBusy)),
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Text(if (busy) "Booking..." else "Book a ride (ကားခေါ်ရန်)", fontWeight = FontWeight.Bold)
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

                NavigationBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = true,
                        onClick = {},
                        icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                        label = { Text("Home") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onMyOrders,
                        icon = { Icon(Icons.AutoMirrored.Filled.ListAlt, contentDescription = "Orders") },
                        label = { Text("Orders") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onOpenMenu,
                        icon = { Icon(Icons.Default.Person, contentDescription = "Profile") },
                        label = { Text("Profile") }
                    )
                }

    }
}
