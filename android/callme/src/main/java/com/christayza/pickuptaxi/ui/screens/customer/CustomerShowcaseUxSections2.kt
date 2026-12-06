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
internal fun CustomerShowcaseMapPicker(
    title: String,
    initial: LatLng?,
    onDismiss: () -> Unit,
    onSelected: (LatLng, String) -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    // Location labels and searches use the offline Yangon index.
    val fused = remember { LocationServices.getFusedLocationProviderClient(context) }

    var query by remember(title) { mutableStateOf("") }
    var point by remember(title, initial) {
        mutableStateOf(initial ?: LatLng(16.8053, 96.1561))
    }
    var label by remember(title, initial) {
        mutableStateOf(if (initial == null) "" else "Selected location")
    }
    var hasSelection by remember(title, initial) { mutableStateOf(initial != null) }
    var searching by remember(title) { mutableStateOf(false) }
    var searchResults by remember(title) {
        mutableStateOf<List<CustomerPlaceSuggestion>>(emptyList())
    }
    val placeEpoch = remember(title) { com.christayza.pickuptaxi.utils.SessionEventGate.snapshot()?.epoch.orEmpty() }
    val recentPlaces by remember(title, placeEpoch) { mutableStateOf(CustomerPlaceSearch.recent(context)) }
    val searchSession = remember(title, placeEpoch) { CustomerPlaceSearchSession() }
    var savedSearchPlaces by remember(title, placeEpoch) { mutableStateOf(CustomerPlaceSearch.cachedSaved(context)) }
    var savedSearchError by remember(title, placeEpoch) { mutableStateOf(false) }
    var offlineSavedRows by remember(title, placeEpoch) { mutableStateOf<List<com.christayza.pickuptaxi.feature.locations.SavedLocation>>(emptyList()) }
    var offlineLicenseVisible by remember(title, placeEpoch) { mutableStateOf(false) }
    var onlineRequestedFor by remember(title, placeEpoch) { mutableStateOf<String?>(null) }
    var remoteResultsFor by remember(title, placeEpoch) { mutableStateOf("") }
    var placeResolving by remember(title, placeEpoch) { mutableStateOf(false) }
    LaunchedEffect(placeEpoch) {
        try {
            val rows = CustomerPlaceSearch.refreshSaved(context, placeEpoch)
            val saved = CustomerPlaceSearch.offlineSavedLocations(context)
            if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch)) { savedSearchPlaces = rows; offlineSavedRows = saved }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch)) savedSearchError = true }
    }
    fun localSearch(typed: String): List<CustomerPlaceSuggestion> = CustomerPlaceSearch.localMatches(typed, savedSearchPlaces)
    var suggestionsVisible by remember(title) { mutableStateOf(true) }
    var searchRevision by remember(title) { mutableIntStateOf(0) }
    var labelRevision by remember(title) { mutableIntStateOf(0) }
    var selectedSearchPlace by remember(title) { mutableStateOf<CustomerPlace?>(null) }
    var confirming by remember(title) { mutableStateOf(false) }
    var searchError by remember(title) { mutableStateOf("") }

    var mapLoaded by remember(title) { mutableStateOf(false) }
    var gestureMovedMap by remember(title) { mutableStateOf(false) }

    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            point,
            if (initial == null) 12.8f else 16f
        )
    }

    fun samePoint(a: LatLng, b: LatLng): Boolean {
        return kotlin.math.abs(a.latitude - b.latitude) < 0.0000005 &&
            kotlin.math.abs(a.longitude - b.longitude) < 0.0000005
    }

    fun resolveLabel(p: LatLng) {
        val revision = ++labelRevision
        scope.launch {
            val nice = CustomerPlaceSearch.resolveName(context, p, placeEpoch)
            if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch) &&
                revision == labelRevision && samePoint(point, p)) label = nice
        }
    }

    fun selectPoint(
        p: LatLng,
        name: String? = null,
        animate: Boolean = true
    ) {
        labelRevision++
        selectedSearchPlace = null
        suggestionsVisible = false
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
            selectPoint(LatLng(location.latitude, location.longitude))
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
        if (placeResolving) return
        if (confirming) return
        if (!hasSelection) { onDismiss(); return }
        val selectedPoint = point
        val selectedLabel = label
        val selectedSearch = selectedSearchPlace
        val selectedRevision = labelRevision
        confirming = true
        scope.launch {
            try {
                val name = if (selectedLabel.isBlank() || selectedLabel in listOf("Pinned location", "Selected location", "Current Location"))
                    CustomerPlaceSearch.resolveName(context, selectedPoint, placeEpoch) else selectedLabel
                if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch) && selectedRevision == labelRevision && samePoint(point, selectedPoint)) {
                    CustomerPlaceSearch.rememberSelection(context, CustomerPlace(name, selectedSearch?.subtitle.orEmpty(), selectedPoint), placeEpoch)
                    onSelected(selectedPoint, name)
                }
            } finally { confirming = false }
        }
    }

    fun dismissOrCommit() { if (hasSelection) commitSelection() else onDismiss() }

    // Every typed search uses the device index; no paid requests.
    LaunchedEffect(query, searchRevision, placeEpoch, savedSearchPlaces) {
        val typed = query.trim()
        searchResults = emptyList()
        remoteResultsFor = ""
        searchError = ""
        searching = false
        if (!suggestionsVisible || typed.isBlank()) return@LaunchedEffect
        // Every edit searches saved data first, synchronously. Never invoke regional
        // search or show its old results while a saved match exists.
        val savedMatches = localSearch(typed)
        if (savedMatches.isNotEmpty()) {
            searchResults = savedMatches
            remoteResultsFor = typed
            return@LaunchedEffect
        }
        val focus = point
        searching = true
        try {
            val results = CustomerPlaceSearch.predictions(context, typed, focus, placeEpoch, searchSession)
            if (query.trim() == typed && suggestionsVisible && com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch)) {
                searchResults = results
                remoteResultsFor = typed
                if (results.isEmpty() && localSearch(typed).isEmpty()) searchError = "Offline စာရင်းတွင် မတွေ့ပါ။ အခြားခေါ်ဝေါ်ပုံဖြင့် ရှာပါ သို့မဟုတ် Pin ဖြင့်ရွေးပါ။"
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            if (query.trim() == typed) searchError = CustomerPlaceSearch.searchError(timeout)
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (failure: Exception) {
            if (query.trim() == typed && com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch)) searchError = CustomerPlaceSearch.searchError(failure)
        } finally { if (query.trim() == typed) searching = false }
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
                    selectedSearchPlace = null
                    suggestionsVisible = false
                    hasSelection = true
                    resolveLabel(p)
                }
            }
    }

    Dialog(
        onDismissRequest = { dismissOrCommit() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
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
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    shadowElevation = 8.dp
                ) {
                    Column(
                        Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = { dismissOrCommit() }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Default.ArrowBack, "Back")
                            }
                            OutlinedTextField(
                                value = query, onValueChange = { query = it.take(120); onlineRequestedFor = null; suggestionsVisible = true },
                                enabled = !placeResolving,
                                placeholder = { Text("Search location", style = MaterialTheme.typography.bodySmall) },
                                singleLine = true, modifier = Modifier.weight(1f).height(56.dp),
                                textStyle = MaterialTheme.typography.bodyMedium
                            )
                            IconButton(onClick = { suggestionsVisible = true; onlineRequestedFor = query.trim(); searchRevision++ }, enabled = !searching && !placeResolving && query.trim().length >= 2, modifier = Modifier.size(40.dp)) {
                                if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Default.Search, "Search")
                            }
                        }
                        com.christayza.pickuptaxi.feature.customerflow.SharedLocationExtras(
                            offlineLocations = offlineSavedRows,
                            frequentContent = { modifier -> CallMeFrequentPlaces(modifier) { place ->
                                selectPoint(place.point, place.name)
                                selectedSearchPlace = place
                                searchResults = emptyList()
                            } }
                        ) { selected, name ->
                            selectPoint(selected, name)
                            selectedSearchPlace = CustomerPlace(name, "Saved / Google Maps", selected)
                            searchResults = emptyList()
                        }
                        currentLocationError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
                        searchError.takeIf { it.isNotBlank() && suggestionsVisible }?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (savedSearchError) Text("သိမ်းထားသော နေရာစာရင်းအသစ် မရသေးပါ။ ဖုန်းထဲရှိစာရင်းကို ပြထားသည်။", style = MaterialTheme.typography.labelSmall)
                        if (placeResolving) LinearProgressIndicator(Modifier.fillMaxWidth())
                        val localPlaces = localSearch(query.trim())
                        val remotePlaces = if (remoteResultsFor == query.trim()) searchResults else emptyList()
                        IconButton(onClick = { offlineLicenseVisible = true }, modifier = Modifier.size(32.dp)) {
                            Text("ⓘ", style = MaterialTheme.typography.titleMedium)
                        }
                        if (offlineLicenseVisible) AlertDialog(
                            onDismissRequest = { offlineLicenseVisible = false },
                            title = { Text("Offline နေရာစာရင်း အချက်အလက်") },
                            text = {
                                val dataLicense = remember { context.assets.open("callme_yangon_data_license.txt").bufferedReader().use { it.readText() } }
                                Text(dataLicense, modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                            },
                            confirmButton = { TextButton(onClick = { offlineLicenseVisible = false }) { Text("ပိတ်မည်") } }
                        )
                        val shownPlaces = (if (localPlaces.isNotEmpty()) localPlaces else remotePlaces).distinctBy { item ->
                            item.point?.let { CustomerPlaceSearch.coordinateName(it) } ?: item.placeId ?: item.name
                        }
                        if (suggestionsVisible && query.trim().length >= 2 && remoteResultsFor != query.trim() && !searching && searchError.isBlank()) {
                            Text("ဖုန်းထဲက ရန်ကုန်တိုင်းစာရင်းတွင် ရှာနေပါသည်။", style = MaterialTheme.typography.labelSmall)
                        }
                        if (suggestionsVisible && shownPlaces.isNotEmpty()) {
                            if (query.trim().length < 2) Text("သိမ်းထားသောနှင့် သွားနေကျနေရာများ", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                            else Text("နေရာရှာဖွေမှု ရလဒ်များ", style = MaterialTheme.typography.labelMedium)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 170.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                shownPlaces.take(8).forEach { place ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !placeResolving) {
                                                val localPoint = place.point
                                                if (localPoint != null) {
                                                    selectPoint(localPoint, place.name)
                                                    selectedSearchPlace = CustomerPlace(place.name, place.subtitle, localPoint)
                                                    searchResults = emptyList()
                                                } else {
                                                    val expectedQuery = query.trim()
                                                    val expectedRevision = labelRevision
                                                    placeResolving = true
                                                    scope.launch {
                                                        try {
                                                            val resolved = CustomerPlaceSearch.resolveSuggestion(context, place, placeEpoch, searchSession)
                                                            if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch) && query.trim() == expectedQuery && labelRevision == expectedRevision) {
                                                                selectPoint(resolved.point, resolved.name)
                                                                selectedSearchPlace = resolved
                                                                searchResults = emptyList()
                                                            }
                                                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                                                        catch (failure: Exception) {
                                                            if (com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(placeEpoch)) searchError = CustomerPlaceSearch.searchError(failure)
                                                        } finally { placeResolving = false }
                                                    }
                                                }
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

                        Button(
                            onClick = { commitSelection() },
                            enabled = hasSelection && !placeResolving,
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
internal fun parseDestinationPoint(link: String): LatLng? {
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

    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy • hh:mm a", Locale.getDefault()) }

    if (!ratingMode) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth()) { IconButton(onClick = onOpenMenu) { Icon(Icons.Default.Menu, "Open menu") } }
            Spacer(Modifier.height(8.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(92.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)) }
            }
            Text("Trip Completed!", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            Text("${java.text.NumberFormat.getIntegerInstance(Locale.getDefault()).format(fareKs)} Ks", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
            Text("Thank you for riding with Call Me Taxi", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(dateFormat.format(Date()), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { ratingMode = true }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) { Text("Rate Your Driver", fontWeight = FontWeight.Bold) }
            Button(onClick = onReceipt, modifier = Modifier.fillMaxWidth()) { Text("ပြေစာ ကြည့်မည်") }
            TextButton(onClick = onDone) { Text("Done") }
        }
    } else {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                        row.forEach { tag -> FilterChip(selected = selectedTag == tag, onClick = { selectedTag = tag }, label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.weight(1f)) }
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
                Text("ကျသင့်ငွေ", style = MaterialTheme.typography.labelSmall)
                Text("${java.text.NumberFormat.getIntegerInstance().format(quote.optInt("totalFareKs"))} Ks",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black,
                    color = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color(0xFF087F5B) else Color(0xFF69F0AE))
            }
        }
        if (!loading && !booking && (error.isNotBlank() || quote != null && !valid))
            TextButton(onClick = onRefresh) { Text("ဈေးနှုန်း ပြန်တွက်မည်") }
    }
}

@Composable
internal fun CustomerPushToTalk(recording: Boolean, hasAudio: Boolean, enabled: Boolean,
    onStart: () -> Unit, onStop: (Boolean) -> Unit) {
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    val canRecord by rememberUpdatedState(enabled)
    // Stable gesture scope survives recording-state recomposition; cancellation discards the clip.
    Surface(shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().height(44.dp).pointerInput(Unit) {
            detectTapGestures(onPress = {
                if (canRecord) {
                    start()
                    var released = false
                    try { released = tryAwaitRelease() } finally { stop(released) }
                }
            })
        }) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(
                when { recording -> MaterialTheme.colorScheme.error; hasAudio -> androidx.compose.ui.graphics.Color(0xFF169B62)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant }))
            Text(when { recording -> "အသံဖမ်းနေပါသည်"; hasAudio -> "အသံဖမ်းယူမှုအောင်မြင်ပါသည်။"; else -> "ဖိထားပြီး အသံဖမ်းရန်" },
                color = if (hasAudio && !recording) Color(0xFF169B62) else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}
