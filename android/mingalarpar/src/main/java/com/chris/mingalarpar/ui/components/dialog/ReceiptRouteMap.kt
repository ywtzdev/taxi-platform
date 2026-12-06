package com.chris.mingalarpar.ui.components.dialog

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary as PrimaryColor
import com.chris.mingalarpar.utils.AppText
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.RoundCap
import com.google.maps.android.compose.CameraMoveStartedReason
import com.google.maps.android.compose.CameraPositionState
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.taxi.core.ui.components.dialog.MapLatLngPoint
import com.taxi.core.ui.components.dialog.ReceiptMapCameraTarget
import com.taxi.core.ui.components.dialog.TripReceiptMapPolicy

/**
 * Interactive Slip route map with reliable pinch-zoom, pan, +/- zoom buttons,
 * fit-route button, and full-screen expand dialog. Blocks parent verticalScroll
 * while the user is touching or gesturing on the map.
 */
@Composable
internal fun InteractiveReceiptRouteMap(
    detailedTrip: TripRecord,
    routeSegments: List<List<LatLng>>,
    routePoints: List<LatLng>,
    startPos: LatLng,
    endPos: LatLng,
    onMapInteractionChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberGuardedCoroutineScope()
    val latestOnInteraction by rememberUpdatedState(onMapInteractionChanged)
    var showFullScreenMap by remember(detailedTrip.id) { mutableStateOf(false) }
    var isTouchingMap by remember { mutableStateOf(false) }
    var mapLoaded by remember { mutableStateOf(false) }
    var lastFittedKey by remember { mutableStateOf<String?>(null) }

    val cameraPositionState = rememberCameraPositionState()

    val isCameraGestureMoving =
        cameraPositionState.isMoving && cameraPositionState.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE
    LaunchedEffect(isTouchingMap, isCameraGestureMoving) {
        latestOnInteraction(isTouchingMap || isCameraGestureMoving)
    }
    DisposableEffect(Unit) {
        onDispose { latestOnInteraction(false) }
    }

    val routeFitKey = remember(detailedTrip.id, routePoints.size, startPos, endPos) {
        "${detailedTrip.id}:${routePoints.size}:${startPos.latitude}:${startPos.longitude}:${endPos.latitude}:${endPos.longitude}"
    }
    val cameraTarget = remember(routePoints, detailedTrip.startLat, detailedTrip.startLng, detailedTrip.endLat, detailedTrip.endLng) {
        TripReceiptMapPolicy.resolveCameraTarget(
            routePoints = routePoints.map { MapLatLngPoint(it.latitude, it.longitude) },
            startLat = detailedTrip.startLat,
            startLng = detailedTrip.startLng,
            endLat = detailedTrip.endLat,
            endLng = detailedTrip.endLng
        )
    }

    suspend fun fitRoute(animate: Boolean) {
        applyReceiptCameraTarget(cameraPositionState, cameraTarget, paddingPx = 72, animate = animate)
    }

    LaunchedEffect(mapLoaded, routeFitKey) {
        if (!mapLoaded || lastFittedKey == routeFitKey) return@LaunchedEffect
        lastFittedKey = routeFitKey
        fitRoute(animate = false)
    }

    val nestedScrollBlocker = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = available
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
        }
    }

    Box(
        modifier = modifier
            .nestedScroll(nestedScrollBlocker)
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
        ReceiptGoogleMapCanvas(
            cameraPositionState = cameraPositionState,
            routeSegments = routeSegments,
            startPos = startPos,
            endPos = endPos,
            onMapLoaded = { mapLoaded = true }
        )

        // Top-right: Full-screen expand button
        ReceiptMapControlButton(
            icon = Icons.Default.Fullscreen,
            contentDescription = AppText.t("Full screen map", "မြေပုံအပြည့်ချဲ့ကြည့်မည်"),
            onClick = { showFullScreenMap = true },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
        )

        // Bottom-right: Zoom In, Zoom Out, Fit Route controls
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
                    val target = TripReceiptMapPolicy.nextZoomIn(cameraPositionState.position.zoom)
                    scope.launch {
                        runCatching {
                            cameraPositionState.animate(CameraUpdateFactory.zoomTo(target), 200)
                        }
                    }
                }
            )
            ReceiptMapControlButton(
                icon = Icons.Default.Remove,
                contentDescription = "Zoom Out",
                onClick = {
                    val target = TripReceiptMapPolicy.nextZoomOut(cameraPositionState.position.zoom)
                    scope.launch {
                        runCatching {
                            cameraPositionState.animate(CameraUpdateFactory.zoomTo(target), 200)
                        }
                    }
                }
            )
            ReceiptMapControlButton(
                icon = Icons.Default.CenterFocusStrong,
                contentDescription = AppText.t("Fit route", "လမ်းကြောင်းပြန်ချိန်မည်"),
                onClick = {
                    scope.launch { fitRoute(animate = true) }
                }
            )
        }
    }

    if (showFullScreenMap) {
        FullScreenReceiptRouteDialog(
            initialPosition = cameraPositionState.position,
            cameraTarget = cameraTarget,
            routeSegments = routeSegments,
            startPos = startPos,
            endPos = endPos,
            onDismiss = { showFullScreenMap = false }
        )
    }
}

@Composable
private fun FullScreenReceiptRouteDialog(
    initialPosition: CameraPosition,
    cameraTarget: ReceiptMapCameraTarget,
    routeSegments: List<List<LatLng>>,
    startPos: LatLng,
    endPos: LatLng,
    onDismiss: () -> Unit
) {
    val scope = rememberGuardedCoroutineScope()
    val fullCamera = rememberCameraPositionState {
        position = initialPosition
    }
    var fullMapLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(fullMapLoaded) {
        if (!fullMapLoaded) return@LaunchedEffect
        val validInitial = TripReceiptMapPolicy.isValidCoordinate(
            initialPosition.target.latitude,
            initialPosition.target.longitude
        ) && initialPosition.zoom >= TripReceiptMapPolicy.MIN_ZOOM
        if (!validInitial) {
            applyReceiptCameraTarget(fullCamera, cameraTarget, paddingPx = 96, animate = false)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        BackHandler { onDismiss() }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            color = Color.White
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                ReceiptGoogleMapCanvas(
                    cameraPositionState = fullCamera,
                    routeSegments = routeSegments,
                    startPos = startPos,
                    endPos = endPos,
                    onMapLoaded = { fullMapLoaded = true }
                )

                ReceiptMapControlButton(
                    icon = Icons.Default.Close,
                    contentDescription = AppText.t("Close map", "မြေပုံပိတ်မည်"),
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(14.dp),
                    sizeDp = 44
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReceiptMapControlButton(
                        icon = Icons.Default.Add,
                        contentDescription = "Zoom In",
                        onClick = {
                            val target = TripReceiptMapPolicy.nextZoomIn(fullCamera.position.zoom)
                            scope.launch {
                                runCatching { fullCamera.animate(CameraUpdateFactory.zoomTo(target), 200) }
                            }
                        },
                        sizeDp = 44
                    )
                    ReceiptMapControlButton(
                        icon = Icons.Default.Remove,
                        contentDescription = "Zoom Out",
                        onClick = {
                            val target = TripReceiptMapPolicy.nextZoomOut(fullCamera.position.zoom)
                            scope.launch {
                                runCatching { fullCamera.animate(CameraUpdateFactory.zoomTo(target), 200) }
                            }
                        },
                        sizeDp = 44
                    )
                    ReceiptMapControlButton(
                        icon = Icons.Default.CenterFocusStrong,
                        contentDescription = AppText.t("Fit route", "လမ်းကြောင်းပြန်ချိန်မည်"),
                        onClick = {
                            scope.launch {
                                applyReceiptCameraTarget(fullCamera, cameraTarget, paddingPx = 96, animate = true)
                            }
                        },
                        sizeDp = 44
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiptGoogleMapCanvas(
    cameraPositionState: CameraPositionState,
    routeSegments: List<List<LatLng>>,
    startPos: LatLng,
    endPos: LatLng,
    onMapLoaded: () -> Unit
) {
    val mapProperties = remember {
        MapProperties(
            minZoomPreference = TripReceiptMapPolicy.MIN_ZOOM,
            maxZoomPreference = TripReceiptMapPolicy.MAX_ZOOM
        )
    }
    val mapUiSettings = remember {
        MapUiSettings(
            zoomControlsEnabled = false,
            zoomGesturesEnabled = true,
            scrollGesturesEnabled = true,
            scrollGesturesEnabledDuringRotateOrZoom = true,
            tiltGesturesEnabled = false,
            rotationGesturesEnabled = false,
            compassEnabled = false,
            mapToolbarEnabled = false
        )
    }
    val roundCap = remember { RoundCap() }
    val redMarkerIcon = remember {
        runCatching { BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED) }.getOrNull()
    }
    val startValid = TripReceiptMapPolicy.isValidCoordinate(startPos.latitude, startPos.longitude)
    val endValid = TripReceiptMapPolicy.isValidCoordinate(endPos.latitude, endPos.longitude)
    val startMarkerState = remember(startPos) { MarkerState(position = startPos) }
    val endMarkerState = remember(endPos) { MarkerState(position = endPos) }

    GoogleMap(
        modifier = Modifier.fillMaxSize(),
        cameraPositionState = cameraPositionState,
        properties = mapProperties,
        uiSettings = mapUiSettings,
        onMapLoaded = onMapLoaded
    ) {
        // Historical fallback: old TripRecord
        // rows do not carry segment IDs, so never bridge a >250m unsupported chord.
        routeSegments.forEach { segment ->
            if (segment.size >= 2) {
                Polyline(
                    points = segment,
                    color = Color.Black,
                    width = 10f,
                    jointType = JointType.ROUND,
                    startCap = roundCap,
                    endCap = roundCap,
                    geodesic = true
                )
            }
        }
        if (startValid) {
            Marker(
                state = startMarkerState,
                title = AppText.t("Pickup", "စမှတ်"),
                icon = redMarkerIcon
            )
        }
        if (endValid) {
            Marker(
                state = endMarkerState,
                title = AppText.t("Dropoff", "ဆုံးမှတ်"),
                icon = redMarkerIcon
            )
        }
    }
}

@Composable
internal fun ReceiptMapControlButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sizeDp: Int = 38
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(sizeDp.dp),
        shape = if (sizeDp >= 44) CircleShape else RoundedCornerShape(10.dp),
        color = Color.White.copy(alpha = 0.94f),
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, Color(0xFFDDE3EA))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = PrimaryColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private suspend fun applyReceiptCameraTarget(
    cameraPositionState: CameraPositionState,
    target: ReceiptMapCameraTarget,
    paddingPx: Int,
    animate: Boolean
) {
    try {
        val update = when (target) {
            is ReceiptMapCameraTarget.SinglePoint ->
                CameraUpdateFactory.newLatLngZoom(LatLng(target.point.lat, target.point.lng), target.zoom)
            is ReceiptMapCameraTarget.Bounds ->
                CameraUpdateFactory.newLatLngBounds(
                    LatLngBounds(
                        LatLng(target.minLat, target.minLng),
                        LatLng(target.maxLat, target.maxLng)
                    ),
                    paddingPx
                )
        }
        if (animate) cameraPositionState.animate(update, 280)
        else cameraPositionState.move(update)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        val fallback = when (target) {
            is ReceiptMapCameraTarget.SinglePoint -> LatLng(target.point.lat, target.point.lng) to target.zoom
            is ReceiptMapCameraTarget.Bounds -> LatLng(
                (target.minLat + target.maxLat) / 2.0,
                (target.minLng + target.maxLng) / 2.0
            ) to 14f
        }
        runCatching {
            cameraPositionState.position = CameraPosition.fromLatLngZoom(fallback.first, fallback.second)
        }
    }
}
