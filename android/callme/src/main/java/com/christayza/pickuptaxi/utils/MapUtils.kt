package com.christayza.pickuptaxi.utils

import android.location.Location
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.RoundCap
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapType
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * While a driver map is on screen, read the phone's GPS every second ONLY to draw the car
 * (like Grab/Google Maps). Nothing of it is sent to the server, so the VPS load does not change; the presence and
 * trip publishing keep their own (slower) schedules. Stops as soon as the map leaves the screen.
 */
@Composable
private fun rememberMapLiveLocation(): Location? {
    val context = androidx.compose.ui.platform.LocalContext.current
    var live by remember { mutableStateOf<Location?>(null) }
    androidx.compose.runtime.DisposableEffect(context) {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return@DisposableEffect onDispose { }
        val client = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(context)
        val callback = object : com.google.android.gms.location.LocationCallback() {
            override fun onLocationResult(result: com.google.android.gms.location.LocationResult) {
                val fix = result.lastLocation ?: return
                if (!validMapCoordinate(fix.latitude, fix.longitude)) return
                if (fix.hasAccuracy() && fix.accuracy > 60f) return // indoor/poor fixes would make the car wander
                live = fix
            }
        }
        val request = com.google.android.gms.location.LocationRequest.Builder(
            com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, 1_000L
        ).setMinUpdateIntervalMillis(500L).setMinUpdateDistanceMeters(0f).build()
        runCatching {
            @Suppress("MissingPermission")
            client.requestLocationUpdates(request, callback, android.os.Looper.getMainLooper())
        }
        onDispose { runCatching { client.removeLocationUpdates(callback) } }
    }
    return live
}

@Composable
fun SharedGoogleMap(
    modifier: Modifier = Modifier,
    currentLat: Double,
    currentLng: Double,
    currentBearing: Float = 0f,
    routePoints: List<LatLng> = emptyList(),
    routeSegments: List<List<LatLng>> = emptyList(),
    markerIcon: BitmapDescriptor? = null,
    startLatLng: LatLng? = null,
    isTracking: Boolean = false,
    additionalMarkers: List<Pair<LatLng, BitmapDescriptor?>> = emptyList(),
    customerPickupOrder: com.taxi.core.models.RideOrder? = null
) {
    // The car and the camera follow the 1-second on-screen GPS; the shared tracker is the fallback.
    val liveFix = rememberMapLiveLocation()
    val sharedLat = currentLat; val sharedLng = currentLng; val sharedBearing = currentBearing
    @Suppress("NAME_SHADOWING") val currentLat = liveFix?.latitude ?: sharedLat
    @Suppress("NAME_SHADOWING") val currentLng = liveFix?.longitude ?: sharedLng
    @Suppress("NAME_SHADOWING") val currentBearing =
        liveFix?.takeIf { it.hasBearing() && it.hasSpeed() && it.speed > 1.5f }?.bearing ?: sharedBearing
    val hasLocation = validMapCoordinate(currentLat, currentLng)
    var locationWaitExpired by remember { mutableStateOf(false) }
    LaunchedEffect(hasLocation) {
        if (hasLocation) {
            locationWaitExpired = false
        } else {
            delay(8_000L)
            locationWaitExpired = true
        }
    }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            if (hasLocation) LatLng(currentLat, currentLng) else LatLng(16.8053, 96.1561),
            15f
        )
    }
    var initialLocationSet by remember { mutableStateOf(hasLocation) }
    var lastCameraTarget by remember {
        mutableStateOf(if (hasLocation) LatLng(currentLat, currentLng) else null)
    }
    var lastCameraMoveAt by remember { mutableStateOf(0L) }
    val cameraScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var customerPickupPoint by remember(customerPickupOrder?.id) { mutableStateOf<LatLng?>(null) }
    var customerPickupFramed by remember(customerPickupOrder?.id) { mutableStateOf(false) }
    LaunchedEffect(customerPickupOrder?.id, customerPickupPoint, hasLocation) {
        val customer = customerPickupPoint ?: return@LaunchedEffect
        if (customerPickupOrder == null || customerPickupFramed) return@LaunchedEffect
        // Frame the first confirmed point once. Later updates respect map gestures.
        delay(300L)
        val moved = runCatching {
            if (hasLocation) {
                val d = FloatArray(1)
                Location.distanceBetween(currentLat, currentLng, customer.latitude, customer.longitude, d)
                if (d[0] < 30f) cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(customer, 17f), 600)
                else {
                    val bounds = com.google.android.gms.maps.model.LatLngBounds.Builder()
                        .include(LatLng(currentLat, currentLng)).include(customer).build()
                    cameraPositionState.animate(CameraUpdateFactory.newLatLngBounds(bounds, 64), 600)
                }
            } else cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(customer, 17f), 600)
            true
        }.getOrDefault(false)
        if (moved) { customerPickupFramed = true; initialLocationSet = true }
    }

    LaunchedEffect(currentLat, currentLng, isTracking) {
        if (!validMapCoordinate(currentLat, currentLng)) return@LaunchedEffect
        val target = LatLng(currentLat, currentLng)
        if (!initialLocationSet) {
            cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(target, 15f), 700)
            initialLocationSet = true
            lastCameraTarget = target
            lastCameraMoveAt = System.currentTimeMillis()
        } else if (isTracking) {
            val previous = lastCameraTarget
            val now = System.currentTimeMillis()
            val movedMeters = if (previous == null) Float.MAX_VALUE else FloatArray(1).also { result ->
                Location.distanceBetween(
                    previous.latitude,
                    previous.longitude,
                    target.latitude,
                    target.longitude,
                    result
                )
            }[0]
            if (movedMeters >= 80f || now - lastCameraMoveAt >= 20_000L) {
                cameraPositionState.animate(CameraUpdateFactory.newLatLng(target), 300)
                lastCameraTarget = target
                lastCameraMoveAt = now
            }
        }
    }

    // Never replace the Driver Mode map with a full-screen spinner. A cold GPS,
    // indoor accuracy or an empty Android cache must not make the screen appear
    // frozen. Render the map immediately and overlay a compact status while the
    // first usable fix is being acquired.
    Box(modifier = modifier.fillMaxSize()) {
        GoogleMap(
            modifier = Modifier.fillMaxSize(),
            cameraPositionState = cameraPositionState,
            uiSettings = MapUiSettings(zoomControlsEnabled = false, myLocationButtonEnabled = false),
            properties = MapProperties(
                // The custom taxi marker already uses LocationTracker. Enabling the
                // Google Maps location layer starts a second location client.
                isMyLocationEnabled = false,
                mapType = MapType.NORMAL
            )
        ) {
            val recordedSegments = routeSegments.ifEmpty { listOf(routePoints) }
            for (segment in recordedSegments.filter { it.size >= 2 }) {
                Polyline(
                    points = segment,
                    color = Color.Black,
                    width = 10f,
                    jointType = JointType.ROUND,
                    startCap = RoundCap(),
                    endCap = RoundCap(),
                    geodesic = true
                )
            }
            startLatLng?.let { Marker(state = MarkerState(it), title = "စမှတ် (Start)") }
            if (markerIcon != null && hasLocation) {
                // Own car glides between GPS fixes instead of jumping.
                val ownCar = com.christayza.pickuptaxi.ui.components.maps.rememberVerifiedTaxiMotion(
                    "own-car", LatLng(currentLat, currentLng), currentBearing
                )
                Marker(
                    state = ownCar.marker,
                    title = "သင်၏ကား",
                    icon = markerIcon,
                    rotation = ownCar.bearing,
                    flat = true,
                    anchor = Offset(0.5f, 0.5f)
                )
            }
            additionalMarkers.forEach { (latLng, icon) ->
                Marker(state = MarkerState(latLng), icon = icon)
            }
            com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupMarker(customerPickupOrder) { customerPickupPoint = it }
        }

        if (customerPickupOrder != null && customerPickupPoint == null) {
            Text("Customer GPS ချိတ်ဆက်နေသည်", color = Color.Black,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 72.dp)
                    .background(Color.White).padding(horizontal = 10.dp, vertical = 6.dp))
        }
        if (!hasLocation && !locationWaitExpired) {
            androidx.compose.foundation.layout.Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
                    .background(Color.White)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    color = PrimaryColor,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Text("လက်ရှိတည်နေရာ ရယူနေသည်…", color = PrimaryColor)
            }
        }

        if (hasLocation) {
            SmallFloatingActionButton(
                onClick = {
                    cameraScope.launch {
                        cameraPositionState.animate(
                            CameraUpdateFactory.newLatLngZoom(LatLng(currentLat, currentLng), 16f),
                            450
                        )
                        lastCameraTarget = LatLng(currentLat, currentLng)
                        lastCameraMoveAt = System.currentTimeMillis()
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 18.dp),
                containerColor = Color.White,
                contentColor = PrimaryColor
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = "ကိုယ့်တည်နေရာသို့ ပြန်သွားမည်")
            }
        } else if (locationWaitExpired) {
            Text(
                text = "GPS တည်နေရာ မရသေးပါ — Map ကို ဆက်သုံးနိုင်သည်",
                color = PrimaryColor,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
                    .background(Color.White)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

private fun validMapCoordinate(lat: Double, lng: Double): Boolean =
    lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)
