package com.chris.mingalarpar.ui.screens.customer

import org.json.JSONObject
import coil.compose.AsyncImage
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import com.chris.mingalarpar.utils.decodeBase64ToBitmap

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
internal fun CustomerShowcaseMapPicker(
    title: String,
    initial: LatLng?,
    onDismiss: () -> Unit,
    onSelected: (LatLng, String) -> Unit,
    onRemove: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val fused = remember { LocationServices.getFusedLocationProviderClient(context) }

    var query by remember(title) { mutableStateOf("") }
    val validInitial = initial?.takeIf(::isWithinYangonCoverage)
    var point by remember(title, initial) {
        mutableStateOf(validInitial ?: YANGON_COVERAGE_CENTER)
    }
    var label by remember(title, initial) {
        mutableStateOf(if (validInitial == null) "" else "Selected location")
    }
    var hasSelection by remember(title, initial) { mutableStateOf(validInitial != null) }
    var searching by remember(title) { mutableStateOf(false) }
    var searchResults by remember(title) {
        mutableStateOf<List<ShowcasePlace>>(emptyList())
    }
    val placeEpoch = remember(title) { com.chris.mingalarpar.utils.SessionEventGate.snapshot()?.epoch.orEmpty() }
    var savedSearchRows by remember(title, placeEpoch) { mutableStateOf(CustomerPlaceSearch.cachedSaved(context)) }
    var searchRevision by remember(title) { mutableIntStateOf(0) }
    var placeSearchError by remember(title) { mutableStateOf<String?>(null) }
    LaunchedEffect(placeEpoch) {
        try { savedSearchRows = CustomerPlaceSearch.refreshSaved(context, placeEpoch) }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { placeSearchError = "Saved စာရင်းအသစ် မရသေးပါ။ ဖုန်းထဲရှိစာရင်းကို သုံးနေသည်။" }
    }
    var savedLocationChooserOpen by remember(title) { mutableStateOf(false) }

    var mapLoaded by remember(title) { mutableStateOf(false) }
    var gestureMovedMap by remember(title) { mutableStateOf(false) }

    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            point,
            if (validInitial == null) 12.8f else 16f
        )
    }

    fun samePoint(a: LatLng, b: LatLng): Boolean {
        return kotlin.math.abs(a.latitude - b.latitude) < 0.0000005 &&
            kotlin.math.abs(a.longitude - b.longitude) < 0.0000005
    }

    fun resolveLabel(p: LatLng) {
        scope.launch {
            val nice = try { OfflineYangonPlaces.nearbyName(context, p).orEmpty() }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { "" }

            if (com.chris.mingalarpar.utils.SessionEventGate.isCurrent(placeEpoch) && samePoint(point, p) && nice.isNotBlank()) {
                label = nice
            }
        }
    }

    fun selectPoint(
        p: LatLng,
        name: String? = null,
        animate: Boolean = true
    ) {
        point = p
        label = name?.takeIf { it.isNotBlank() } ?: "Pinned location"
        hasSelection = true
        gestureMovedMap = false

        if (name.isNullOrBlank()) resolveLabel(p)

        if (animate && mapLoaded) {
            scope.launch {
                try {
                    camera.animate(
                        CameraUpdateFactory.newLatLngZoom(
                            p,
                            camera.position.zoom.coerceAtLeast(16f)
                        ),
                        260
                    )
                } catch (_: kotlinx.coroutines.CancellationException) {
                }
            }
        } else if (!mapLoaded) {
            camera.position = CameraPosition.fromLatLngZoom(
                p,
                camera.position.zoom.coerceAtLeast(16f)
            )
        }
    }

    val customerPickerContext = androidx.compose.ui.platform.LocalContext.current
    val customerPickerFusedLocationClient = remember(customerPickerContext) {
        com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(customerPickerContext)
    }
    var currentLocationRequestKey by remember(title) { mutableIntStateOf(0) }
    var currentLocationBusy by remember(title) { mutableStateOf(false) }
    var currentLocationError by remember(title) { mutableStateOf<String?>(null) }

    val customerPickerLocationPermissionLauncher =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->
            val granted =
                result[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                result[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (granted) currentLocationRequestKey += 1
            else currentLocationError = "Location permission လိုအပ်ပါသည်"
        }

    LaunchedEffect(currentLocationRequestKey) {
        if (currentLocationRequestKey <= 0) return@LaunchedEffect
        val fineGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            customerPickerContext, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarseGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            customerPickerContext, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) {
            currentLocationError = "Location permission လိုအပ်ပါသည်"
            return@LaunchedEffect
        }
        currentLocationBusy = true
        currentLocationError = null

        fun acceptLocation(location: android.location.Location?): Boolean {
            if (location == null ||
                location.latitude !in -90.0..90.0 ||
                location.longitude !in -180.0..180.0 ||
                (location.latitude == 0.0 && location.longitude == 0.0)) return false
            val p = LatLng(location.latitude, location.longitude)
            if (!isWithinYangonCoverage(p)) {
                currentLocationBusy = false
                currentLocationError = "လက်ရှိ GPS သည် ရန်ကုန် ဝန်ဆောင်မှုဧရိယာ ပြင်ပဖြစ်နေပါသည်။ မြေပုံပေါ်မှ ရန်ကုန်နေရာကို ရွေးပေးပါ။"
                return true
            }
            selectPoint(p, "Current Location")
            currentLocationBusy = false
            currentLocationError = null
            return true
        }

        try {
            val fix = com.taxi.core.utils.CustomerLocationFix.current(customerPickerFusedLocationClient)
            if (!acceptLocation(fix)) currentLocationError = "Current Location မရသေးပါ။ GPS ဖွင့်ပြီး Retry လုပ်ပါ"
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: SecurityException) { currentLocationError = "Location permission လိုအပ်ပါသည်" }
        catch (_: Exception) { currentLocationError = "Current Location မရသေးပါ။ GPS ဖွင့်ပြီး Retry လုပ်ပါ" }
        finally { currentLocationBusy = false }
    }

    fun commitSelection() {
        if (!hasSelection) {
            onDismiss()
            return
        }
        onSelected(point, label.ifBlank { "Pinned location" })
    }

    fun dismissOrCommit() {
        if (hasSelection) commitSelection() else onDismiss()
    }

    // Every input edit queries the app's saved data first; only zero matches
    // invoke the shared regional index. No Android Geocoder / provider quota.
    LaunchedEffect(query, savedSearchRows, searchRevision, placeEpoch) {
        val q = query.trim()
        searchResults = emptyList()
        if (q.isBlank()) return@LaunchedEffect
        try {
            searching = true
            val rows = CustomerPlaceSearch.search(context, q, savedSearchRows, placeEpoch)
            if (query.trim() == q && com.chris.mingalarpar.utils.SessionEventGate.isCurrent(placeEpoch)) {
                searchResults = rows.map { ShowcasePlace(it.name, it.subtitle, it.point) }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { placeSearchError = "နေရာစာရင်း ဖွင့်မရသေးပါ။ ပြန်ကြိုးစားပါ။" }
        finally { if (query.trim() == q) searching = false }
    }

    LaunchedEffect(camera) {
        snapshotFlow { camera.isMoving to camera.cameraMoveStartedReason.name }
            .collectLatest { (moving, reason) ->
                if (moving && reason == "GESTURE") {
                    gestureMovedMap = true
                } else if (!moving && gestureMovedMap) {
                    gestureMovedMap = false
                    val p = camera.position.target
                    point = p
                    label = "Pinned location"
                    hasSelection = true
                    resolveLabel(p)
                }
            }
    }

    Dialog(
        onDismissRequest = { dismissOrCommit() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        if (savedLocationChooserOpen) {
            com.chris.mingalarpar.feature.locations.SavedLocationPickerDialog(
                title = if (title.contains("Pick", ignoreCase = true))
                    "Choose saved pickup" else "Choose saved destination",
                onDismiss = { savedLocationChooserOpen = false },
                onSelect = { location ->
                    selectPoint(LatLng(location.latitude, location.longitude), location.name)
                    searchResults = emptyList()
                    savedLocationChooserOpen = false
                }
            )
        }
        Surface(
            Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(Modifier.fillMaxSize()) {
                // Map owns the full screen.
                SelfHostedCustomerMap(modifier = Modifier.fillMaxSize(), camera = camera, onLoaded = { mapLoaded = true }, onClick = { selectPoint(it) })

                // Fixed center pin: the map moves underneath it.
                Icon(
                    Icons.Default.Place,
                    contentDescription = "Selected location pin",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(44.dp)
                )

                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    shadowElevation = 8.dp
                ) {
                    Column(
                        Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = { dismissOrCommit() }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                            }
                            OutlinedTextField(
                                value = query, onValueChange = { query = it },
                                placeholder = { Text("Search location", style = MaterialTheme.typography.bodySmall) },
                                singleLine = true, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                                textStyle = MaterialTheme.typography.bodyMedium
                            )
                            IconButton(onClick = { searchRevision++ }, enabled = !searching, modifier = Modifier.size(40.dp)) {
                                if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Default.Search, "Search")
                            }
                            TextButton(onClick = { savedLocationChooserOpen = true }) { Text("Saved") }
                        }
                        currentLocationError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
                        placeSearchError?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                        HorizontalDivider()
if (searchResults.isNotEmpty()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 170.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                searchResults.take(6).forEach { place ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectPoint(place.point, place.name)
                                                searchResults = emptyList()
                                            }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Place,
                                            null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(9.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(place.name, fontWeight = FontWeight.Bold)
                                            Text(
                                                place.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                FilledTonalIconButton(
                    onClick = {
                        currentLocationError = null
                        val fine = ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val coarse = ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (fine || coarse) currentLocationRequestKey += 1
                        else customerPickerLocationPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    },
                    enabled = !currentLocationBusy,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 16.dp, bottom = 150.dp)
                ) {
                    if (currentLocationBusy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.MyLocation, "My location")
                }

                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                    shadowElevation = 12.dp
                ) {
                    Column(
                        Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Place,
                                null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (hasSelection) "Selected location"
                                    else "Move the map under the pin",
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (hasSelection)
                                        label.ifBlank { "Pinned location" }
                                    else
                                        "Drag, search, or tap a place",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (onRemove != null) {
                            TextButton(onClick = onRemove, modifier = Modifier.fillMaxWidth()) {
                                Text("Destination ဖြုတ်မည်")
                            }
                        }
                        Button(
                            onClick = { commitSelection() },
                            enabled = hasSelection,
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Text(
                                if (title.contains("Pick", ignoreCase = true))
                                    "Confirm Pick-up"
                                else
                                    "Confirm Destination",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The drop-off point is stored as a Google Maps link
 * ("...?q=lat,lng"). Parse it strictly and reject anything out of range, so a bad row
 * never draws a pin somewhere else.
 */
internal fun customerDropoffPoint(link: String): LatLng? {
    val match = Regex("""(-?\d{1,3}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)""").find(link) ?: return null
    val lat = match.groupValues[1].toDoubleOrNull() ?: return null
    val lng = match.groupValues[2].toDoubleOrNull() ?: return null
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
    return LatLng(lat, lng)
}

@Composable
internal fun CustomerShowcaseCompletionUx(order: RideOrder, fareKs: Int, onOpenMenu: () -> Unit, onDone: () -> Unit, onMyOrders: () -> Unit, onReceipt: () -> Unit) {
    var ratingMode by remember(order.id) { mutableStateOf(false) }
    var rating by remember(order.id) { mutableIntStateOf(5) }
    var comment by remember(order.id) { mutableStateOf("") }
    var selectedTag by remember(order.id) { mutableStateOf("Great Driver") }

    if (!ratingMode) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth()) { IconButton(onClick = onOpenMenu) { Icon(Icons.Default.Menu, "Open menu") } }
            Spacer(Modifier.height(8.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(92.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)) }
            }
            Text("ခရီးစဉ် ပြီးဆုံးပါပြီ", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            Text("${java.text.NumberFormat.getIntegerInstance(Locale.getDefault()).format(fareKs)} Ks", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
            MingalarCustomerRouteSummary(order.pickupAddress, order.dropoffAddress)
            Text(SimpleDateFormat("dd MMM yyyy • hh:mm a", Locale.getDefault()).format(Date()), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { ratingMode = true }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) { Text("Rate Your Driver", fontWeight = FontWeight.Bold) }
            Button(onClick = onReceipt, modifier = Modifier.fillMaxWidth()) { Text("ပြေစာ ကြည့်မည်") }
            TextButton(onClick = onDone) { Text("ပင်မစာမျက်နှာ") }
        }
    } else {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(22.dp))
            Text("How was your ride?", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            Text("Help us improve", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(64.dp)) {
                Box(contentAlignment = Alignment.Center) { Text(order.acceptedByName.ifBlank { "D" }.take(1).uppercase(), fontWeight = FontWeight.Black) }
            }
            Text(order.acceptedByName.ifBlank { "Driver" }, fontWeight = FontWeight.Black)
            if (order.carNo.isNotBlank()) Text(order.carNo, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.Center) {
                (1..5).forEach { i -> IconButton(onClick = { rating = i }) { Icon(Icons.Default.Star, "$i stars", tint = if (i <= rating) Color(0xFFFFB300) else MaterialTheme.colorScheme.outlineVariant) } }
            }
            val tags = listOf("Great Driver", "Clean Car", "On Time", "Friendly", "Safe Ride", "Good Service")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tags.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        row.forEach { tag -> FilterChip(selected = selectedTag == tag, onClick = { selectedTag = tag }, label = { Text(tag, maxLines = 1) }, modifier = Modifier.weight(1f)) }
                    }
                }
            }
            OutlinedTextField(value = comment, onValueChange = { comment = it.take(200) }, label = { Text("Add a comment (optional)") }, supportingText = { Text("${comment.length}/200") }, modifier = Modifier.fillMaxWidth(), minLines = 4)
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) { Text("Submit", fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
internal fun CustomerFareQuoteCard(quote: JSONObject?, loading: Boolean, error: String, valid: Boolean,
    booking: Boolean, onRefresh: () -> Unit) {
    if (!loading && error.isBlank() && (quote == null || !quote.optBoolean("fixed")) && (quote == null || valid)) return
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        when {
            loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
            quote != null && quote.optBoolean("fixed") -> {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("ကျသင့်ငွေ", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text("${java.text.NumberFormat.getIntegerInstance().format(quote.optInt("totalFareKs"))} Ks",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (!loading && !booking && (error.isNotBlank() || quote != null && !valid))
            TextButton(onClick = onRefresh) { Text("ဈေးနှုန်း ပြန်တွက်မည်") }
    }
}

@Composable
internal fun CustomerBookingWalletGate(wallet: Int?) {
    if (wallet == null || wallet < 3000) Text(
        if (wallet == null) "Trip Wallet စစ်ဆေးနေပါသည်" else "ကားခေါ်ရန် Trip Wallet အနည်းဆုံး 3,000 Ks လိုအပ်ပါသည်",
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerVehicleChoice(selected: String?, busy: Boolean, onSelect: (String) -> Unit) {
    Text("ကားအမျိုးအစား ရွေးပါ", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("EV", "FIELDER", "OTHERS").forEach { value ->
            FilterChip(selected = selected == value, enabled = !busy, onClick = { onSelect(value) },
                label = { Column {
                    Text(when (value) { "FIELDER" -> "Fielder"; "OTHERS" -> "Others"; else -> "EV" },
                        style = MaterialTheme.typography.labelMedium)
                    Text(if (value == "OTHERS") "အပိုကြေးမရှိ" else "+1,000 Ks", style = MaterialTheme.typography.labelSmall)
                } }, colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFFFFEBEE), selectedLabelColor = Color(0xFFC62828)),
                modifier = Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerOptionalNoteTags(selected: Set<String>, busy: Boolean, onToggle: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.chris.mingalarpar.utils.CustomerBookingNotePolicy.labels.forEach { label ->
            val goods = label == "ကုန်ပို"
            FilterChip(selected = label in selected, enabled = !busy, onClick = { onToggle(label) },
                label = { Text(label, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = if (goods) Color(0xFFFFEBEE) else MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = if (goods) Color(0xFFC62828) else MaterialTheme.colorScheme.onSecondaryContainer),
                modifier = Modifier.weight(1f))
        }
    }
    Text("မှတ်ချက် (optional) • အပိုကြေးမရှိ", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
