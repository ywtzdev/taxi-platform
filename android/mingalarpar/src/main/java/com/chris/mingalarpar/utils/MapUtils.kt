package com.chris.mingalarpar.utils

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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.MPBrand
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
    additionalMarkers: List<Pair<LatLng, BitmapDescriptor?>> = emptyList()
) {
    // Drawing-only GPS; network presence and Mingalarpar meter sampling stay unchanged.
    val liveFix = com.chris.mingalarpar.ui.components.maps.rememberMapLiveLocation()
    @Suppress("NAME_SHADOWING") val currentLat = liveFix?.latitude ?: currentLat
    @Suppress("NAME_SHADOWING") val currentLng = liveFix?.longitude ?: currentLng
    @Suppress("NAME_SHADOWING") val currentBearing = liveFix
        ?.takeIf { it.hasBearing() && it.hasSpeed() && it.speed > 1.5f }?.bearing ?: currentBearing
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

    LaunchedEffect(currentLat, currentLng, isTracking) {
        if (!validMapCoordinate(currentLat, currentLng)) return@LaunchedEffect
        val target = LatLng(currentLat, currentLng)
        if (!initialLocationSet) {
            try {
                cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(target, 15f), 700)
                initialLocationSet = true
                lastCameraTarget = target
                lastCameraMoveAt = System.currentTimeMillis()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {}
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
                try {
                    cameraPositionState.animate(CameraUpdateFactory.newLatLng(target), 300)
                    lastCameraTarget = target
                    lastCameraMoveAt = now
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {}
            }
        }
    }

    val mapUiSettings = remember {
        MapUiSettings(zoomControlsEnabled = false, myLocationButtonEnabled = false)
    }
    val mapProperties = remember {
        MapProperties(
            // The custom taxi marker already uses LocationTracker. Enabling the
            // Google Maps location layer starts a second location client.
            isMyLocationEnabled = false,
            mapType = MapType.NORMAL
        )
    }
    val roundCap = remember { RoundCap() }
    val effectiveSegments = remember(routeSegments, routePoints) {
        routeSegments.filter { it.isNotEmpty() }
            .ifEmpty { if (routePoints.isEmpty()) emptyList() else listOf(routePoints) }
    }

    // Never replace the Driver Mode map with a full-screen spinner. A cold GPS,
    // indoor accuracy or an empty Android cache must not make the screen appear
    // frozen. Render the map immediately and overlay a compact status while the
    // first usable fix is being acquired.
    Box(modifier = modifier.fillMaxSize()) {
        GoogleMap(
            modifier = Modifier.fillMaxSize(),
            cameraPositionState = cameraPositionState,
            uiSettings = mapUiSettings,
            properties = mapProperties
        ) {
            // Never draw an unresolved GPS gap as a road.
            effectiveSegments.forEachIndexed { segIdx, segment ->
                if (segment.size >= 2) {
                    key(segIdx) {
                        Polyline(
                            points = segment,
                            color = MPBrand.Blue,
                            width = 10f,
                            jointType = JointType.ROUND,
                            startCap = roundCap,
                            endCap = roundCap,
                            geodesic = true
                        )
                    }
                }
            }
            startLatLng?.let { pos ->
                val startMarkerState = remember(pos) { MarkerState(position = pos) }
                Marker(state = startMarkerState, title = "စမှတ် (Start)")
            }
            if (hasLocation) {
                val motion = com.chris.mingalarpar.ui.components.maps.rememberVerifiedTaxiMotion(
                    "own-car", LatLng(currentLat,currentLng), currentBearing,
                    liveFix?.elapsedRealtimeNanos?.div(1_000_000L) ?: 0L,
                    routeSegments.lastOrNull().orEmpty().ifEmpty { if(routeSegments.isEmpty())routePoints else emptyList() }
                )
                Marker(
                    state = motion.marker,
                    title = "သင်၏ကား",
                    icon = markerIcon,
                    rotation = motion.bearing,
                    flat = true,
                    anchor = Offset(0.5f, 0.5f)
                )
            }
            additionalMarkers.forEachIndexed { index, (latLng, icon) ->
                key(index, latLng.latitude, latLng.longitude) {
                    val markerState = remember(latLng) { MarkerState(position = latLng) }
                    Marker(state = markerState, icon = icon)
                }
            }
        }

        if (!hasLocation && !locationWaitExpired) {
            androidx.compose.foundation.layout.Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
                    .background(MPBrand.White, MPBrand.ButtonShape)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    color = MPBrand.Blue,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Text("လက်ရှိတည်နေရာ ရယူနေသည်…", color = MPBrand.Navy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (hasLocation) {
            SmallFloatingActionButton(
                onClick = {
                    cameraScope.launch {
                        try {
                            cameraPositionState.animate(
                                CameraUpdateFactory.newLatLngZoom(LatLng(currentLat, currentLng), 16f),
                                450
                            )
                            lastCameraTarget = LatLng(currentLat, currentLng)
                            lastCameraMoveAt = System.currentTimeMillis()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {}
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 18.dp),
                containerColor = MPBrand.Blue,
                contentColor = MPBrand.White
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = "ကိုယ့်တည်နေရာသို့ ပြန်သွားမည်")
            }
        } else if (locationWaitExpired) {
            Text(
                text = "GPS တည်နေရာ မရသေးပါ — Map ကို ဆက်သုံးနိုင်သည်",
                color = MPBrand.Navy,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
                    .background(MPBrand.Gold.copy(alpha = .94f), MPBrand.ButtonShape)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

private fun validMapCoordinate(lat: Double, lng: Double): Boolean =
    lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)
