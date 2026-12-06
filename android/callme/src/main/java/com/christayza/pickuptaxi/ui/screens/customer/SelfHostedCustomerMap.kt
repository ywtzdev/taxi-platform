package com.christayza.pickuptaxi.ui.screens.customer

import android.graphics.BitmapFactory
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.christayza.pickuptaxi.BuildConfig
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng as MapPoint
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.expressions.Expression.get

/**
 * Home-style destination marker drawn in-process.
 * No extra map/routing request and no downloaded asset, so showing it costs nothing.
 */
private fun destinationHomePinBitmap(density: Float, heightDp: Float = 46f): android.graphics.Bitmap {
    val h = (heightDp * density).toInt().coerceIn(64, 384)
    val w = h
    val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val cx = w / 2f
    val radius = w * 0.31f
    val cy = radius + h * 0.07f
    val tip = h * 0.97f
    fun pin(scale: Float): android.graphics.Path {
        val body = android.graphics.Path().apply { addCircle(cx, cy, radius * scale, android.graphics.Path.Direction.CW) }
        val tail = android.graphics.Path().apply {
            moveTo(cx - radius * 0.62f * scale, cy + radius * 0.52f * scale)
            lineTo(cx + radius * 0.62f * scale, cy + radius * 0.52f * scale)
            lineTo(cx, if (scale > 1f) tip + w * 0.02f else tip)
            close()
        }
        return body.apply { op(tail, android.graphics.Path.Op.UNION) }
    }
    paint.color = android.graphics.Color.WHITE
    canvas.drawPath(pin(1.09f), paint)
    paint.color = android.graphics.Color.parseColor("#0B8F55")
    canvas.drawPath(pin(1f), paint)
    val glyph = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    val half = radius * 0.60f
    canvas.drawRect(cx - half, cy - half * 0.22f, cx + half, cy + half * 0.92f, glyph)
    val roof = android.graphics.Path().apply {
        moveTo(cx - half * 1.18f, cy - half * 0.12f)
        lineTo(cx, cy - half)
        lineTo(cx + half * 1.18f, cy - half * 0.12f)
        close()
    }
    canvas.drawPath(roof, glyph)
    return bitmap
}

enum class MetroMoveReason { GESTURE, API }
sealed class MetroCameraUpdate {
    data class PointZoom(val point: LatLng, val zoom: Float) : MetroCameraUpdate()
    data class Bounds(val bounds: LatLngBounds, val padding: Int) : MetroCameraUpdate()
}
object MetroCameraUpdateFactory {
    fun newLatLngZoom(point: LatLng, zoom: Float) = MetroCameraUpdate.PointZoom(point, zoom)
    fun newLatLngBounds(bounds: LatLngBounds, padding: Int) = MetroCameraUpdate.Bounds(bounds, padding)
}
@Stable
class MetroCameraState {
    private var value by mutableStateOf(CameraPosition.fromLatLngZoom(LatLng(16.8053, 96.1561), 13f))
    internal var map: MapLibreMap? = null
    var isMoving by mutableStateOf(false); internal set
    var cameraMoveStartedReason by mutableStateOf(MetroMoveReason.API); internal set
    var position: CameraPosition
        get() = value
        set(p) {
            // Show the real selected/GPS point even outside our regional tile coverage.
            value = p
            map?.moveCamera(CameraUpdateFactory.newLatLngZoom(MapPoint(p.target.latitude, p.target.longitude), p.zoom.toDouble()))
        }
    internal fun idle() {
        map?.cameraPosition?.let { p -> p.target?.let { value = CameraPosition.fromLatLngZoom(LatLng(it.latitude, it.longitude), p.zoom.toFloat()) } }
        isMoving = false
    }
    fun animate(update: MetroCameraUpdate, durationMs: Int = 500) {
        val m = map
        val command = when(update) {
            is MetroCameraUpdate.PointZoom -> {
                val point = update.point
                val zoom = update.zoom
                if (m == null) value = CameraPosition.fromLatLngZoom(point, zoom)
                CameraUpdateFactory.newLatLngZoom(MapPoint(point.latitude, point.longitude), zoom.toDouble())
            }
            is MetroCameraUpdate.Bounds -> CameraUpdateFactory.newLatLngBounds(org.maplibre.android.geometry.LatLngBounds.Builder()
                .include(MapPoint(update.bounds.southwest.latitude, update.bounds.southwest.longitude))
                .include(MapPoint(update.bounds.northeast.latitude, update.bounds.northeast.longitude)).build(), update.padding)
        }
        m?.animateCamera(command, durationMs.coerceIn(100, 1500))
    }
}
@Composable fun rememberMetroCameraState(init: MetroCameraState.() -> Unit = {}): MetroCameraState = remember { MetroCameraState().apply(init) }

/** All style/tiles/glyph requests stay on this app's own Testing HTTPS endpoint. */
@Composable
fun SelfHostedCustomerMap(
    modifier: Modifier = Modifier,
    camera: MetroCameraState,
    pins: List<LatLng> = emptyList(),
    driver: LatLng? = null,
    driverBearing: Float = 0f,
    roadRoute: List<LatLng> = emptyList(),
    // Home-style drop-off pin, drawn locally so it is free to show.
    destination: LatLng? = null,
    onLoaded: () -> Unit = {},
    onClick: (LatLng) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestClick by rememberUpdatedState(onClick)
    val latestLoaded by rememberUpdatedState(onLoaded)
    val view = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var style by remember(view) { mutableStateOf<Style?>(null) }
    var disposed by remember { mutableStateOf(false) }
    DisposableEffect(view, lifecycle) {
        var started = false; var resumed = false
        fun sync() {
            val state = lifecycle.currentState
            if(state.isAtLeast(Lifecycle.State.STARTED) && !started) { runCatching { view.onStart() }; started = true }
            if(state.isAtLeast(Lifecycle.State.RESUMED) && !resumed) { runCatching { view.onResume() }; resumed = true }
            if(!state.isAtLeast(Lifecycle.State.RESUMED) && resumed) { runCatching { view.onPause() }; resumed = false }
            if(!state.isAtLeast(Lifecycle.State.STARTED) && started) { runCatching { view.onStop() }; started = false }
        }
        val observer = LifecycleEventObserver { _, _ -> sync() }
        val memoryCallback = object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() { runCatching { view.onLowMemory() } }
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                    runCatching { view.onLowMemory() }
                }
            }
        }
        context.applicationContext.registerComponentCallbacks(memoryCallback)
        lifecycle.addObserver(observer); sync()
        onDispose {
            disposed = true
            style = null
            runCatching { context.applicationContext.unregisterComponentCallbacks(memoryCallback) }
            lifecycle.removeObserver(observer)
            if(resumed) runCatching { view.onPause() }
            if(started) runCatching { view.onStop() }
            camera.map = null; runCatching { view.onDestroy() }
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
    LaunchedEffect(view) {
        view.getMapAsync { map ->
            if (disposed) return@getMapAsync
            camera.map = map
            map.setMinZoomPreference(7.0); map.setMaxZoomPreference(19.0)
            map.uiSettings.isLogoEnabled = false
            // Keep visible, clickable OSM attribution; no Mapbox provider/token.
            map.uiSettings.isAttributionEnabled = true
            map.addOnCameraMoveStartedListener { reason -> camera.cameraMoveStartedReason = if(reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) MetroMoveReason.GESTURE else MetroMoveReason.API; camera.isMoving = true }
            map.addOnCameraIdleListener { camera.idle() }
            map.addOnMapClickListener { latestClick(LatLng(it.latitude, it.longitude)); true }
            camera.position = camera.position
            val tenant = "callme"
            val url = BuildConfig.APPWRITE_ENDPOINT.trimEnd('/') + "/geo/v1/style.json?app=" + tenant + "&render=myanmar-shaping-v1"
            map.setStyle(Style.Builder().fromUri(url)) { loaded ->
                if (disposed) return@setStyle
                loaded.addSource(GeoJsonSource("taxi-pins", FeatureCollection.fromFeatures(emptyArray<Feature>())))
                loaded.addSource(GeoJsonSource("taxi-driver", FeatureCollection.fromFeatures(emptyArray<Feature>())))
                loaded.addSource(GeoJsonSource("taxi-route", FeatureCollection.fromFeatures(emptyArray<Feature>())))
                loaded.addSource(GeoJsonSource("taxi-destination", FeatureCollection.fromFeatures(emptyArray<Feature>())))
                loaded.addLayer(LineLayer("taxi-road-route", "taxi-route").withProperties(lineColor("#0B8F55"), lineWidth(5f), lineOpacity(0.9f)))
                loaded.addLayer(CircleLayer("taxi-location-pins", "taxi-pins").withProperties(circleColor("#e44848"), circleRadius(7f), circleStrokeColor("#ffffff"), circleStrokeWidth(2f)))
                // Home pin is an app-generated bitmap, no style fetch/quota.
                loaded.addImage("destination-home", destinationHomePinBitmap(context.resources.displayMetrics.density))
                loaded.addLayer(SymbolLayer("taxi-destination-pin", "taxi-destination").withProperties(
                    iconImage("destination-home"), iconAllowOverlap(true), iconIgnorePlacement(true),
                    iconAnchor(org.maplibre.android.style.layers.Property.ICON_ANCHOR_BOTTOM), iconSize(1.0f)))
                val atlas = runCatching { context.assets.open("callme_taxi_variants_v1.png").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 }) } }.getOrNull()
                val bitmap = atlas ?: context.resources.getIdentifier("reference_live_taxi_v26", "drawable", context.packageName).takeIf { it != 0 }?.let { BitmapFactory.decodeResource(context.resources, it) }
                if(bitmap != null) {
                    val car = android.graphics.Bitmap.createBitmap(bitmap, 0, 0, if(atlas != null) bitmap.width / 2 else bitmap.width, bitmap.height)
                    loaded.addImage("own-taxi", car)
                    // IconSize is a physical-pixel
                    // multiplier, so a fixed 0.18 shrank the taxi to a dot on high-density
                    // handsets. Size the marker in dp instead so it stays readable everywhere.
                    val markerHeightDp = 62f
                    val iconScale = (markerHeightDp * context.resources.displayMetrics.density / car.height)
                        .coerceIn(0.15f, 1.6f)
                    loaded.addLayer(SymbolLayer("taxi-moving-driver", "taxi-driver").withProperties(iconImage("own-taxi"), iconSize(iconScale), iconRotate(get("bearing")), iconAllowOverlap(true), iconIgnorePlacement(true), iconRotationAlignment("map")))
                    if(car !== bitmap) car.recycle()
                    bitmap.recycle()
                } else loaded.addLayer(CircleLayer("taxi-moving-driver", "taxi-driver").withProperties(circleColor("#0B8F55"), circleRadius(8f), circleStrokeColor("#ffffff"), circleStrokeWidth(2f)))
                style = loaded; latestLoaded()
            }
        }
    }
    LaunchedEffect(style, pins) {
        val loaded = style ?: return@LaunchedEffect
        fun point(p: LatLng) = Point.fromLngLat(p.longitude, p.latitude)
        loaded.getSourceAs<GeoJsonSource>("taxi-pins")?.setGeoJson(FeatureCollection.fromFeatures(pins.map { Feature.fromGeometry(point(it)) }))
    }
    // Driver interpolation must not rebuild thousands of route vertices on
    // every animation frame. Only this single point changes while moving.
    LaunchedEffect(style, driver, driverBearing) {
        val loaded = style ?: return@LaunchedEffect
        fun point(p: LatLng) = Point.fromLngLat(p.longitude, p.latitude)
        loaded.getSourceAs<GeoJsonSource>("taxi-driver")?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(driver?.let { Feature.fromGeometry(point(it)).apply { addNumberProperty("bearing", driverBearing) } })))
    }
    LaunchedEffect(style, roadRoute) {
        val loaded = style ?: return@LaunchedEffect
        fun point(p: LatLng) = Point.fromLngLat(p.longitude, p.latitude)
        loaded.getSourceAs<GeoJsonSource>("taxi-route")?.setGeoJson(FeatureCollection.fromFeatures(if(roadRoute.size >= 2) listOf(Feature.fromGeometry(LineString.fromLngLats(roadRoute.map(::point)))) else emptyList()))
    }
    LaunchedEffect(style, destination) {
        val loaded = style ?: return@LaunchedEffect
        loaded.getSourceAs<GeoJsonSource>("taxi-destination")?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(destination?.let { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }))
        )
    }
}
