package com.taxi.core.ui.components.dialog

import kotlin.math.abs

data class MapLatLngPoint(
    val lat: Double,
    val lng: Double
)

sealed interface ReceiptMapCameraTarget {
    data class SinglePoint(val point: MapLatLngPoint, val zoom: Float) : ReceiptMapCameraTarget
    data class Bounds(
        val minLat: Double,
        val minLng: Double,
        val maxLat: Double,
        val maxLng: Double
    ) : ReceiptMapCameraTarget
}

/**
 * Pure camera-fit and zoom-clamping rules for Slip / Receipt route maps.
 * Guarantees safe bounds calculation (even for 0 km or invalid GPS trips)
 * and predictable zoom-in / zoom-out steps.
 */
object TripReceiptMapPolicy {
    const val MIN_ZOOM = 3f
    const val MAX_ZOOM = 20f
    const val SINGLE_POINT_ZOOM = 16f
    const val FALLBACK_YANGON_LAT = 16.8409
    const val FALLBACK_YANGON_LNG = 96.1735
    const val FALLBACK_YANGON_ZOOM = 12f
    const val ZOOM_STEP = 1.25f
    private const val MIN_BOUNDS_SPAN_DEG = 0.0001

    fun isValidCoordinate(lat: Double, lng: Double): Boolean =
        lat.isFinite() &&
            lng.isFinite() &&
            lat in -90.0..90.0 &&
            lng in -180.0..180.0 &&
            (lat != 0.0 || lng != 0.0)

    fun resolveCameraTarget(
        routePoints: List<MapLatLngPoint>,
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double
    ): ReceiptMapCameraTarget {
        val validPoints = buildList {
            routePoints.forEach { pt ->
                if (isValidCoordinate(pt.lat, pt.lng)) add(pt)
            }
            if (isEmpty()) {
                if (isValidCoordinate(startLat, startLng)) add(MapLatLngPoint(startLat, startLng))
                if (isValidCoordinate(endLat, endLng)) add(MapLatLngPoint(endLat, endLng))
            }
        }
        if (validPoints.isEmpty()) {
            return ReceiptMapCameraTarget.SinglePoint(
                MapLatLngPoint(FALLBACK_YANGON_LAT, FALLBACK_YANGON_LNG),
                FALLBACK_YANGON_ZOOM
            )
        }
        var minLat = validPoints[0].lat
        var maxLat = validPoints[0].lat
        var minLng = validPoints[0].lng
        var maxLng = validPoints[0].lng
        for (index in 1 until validPoints.size) {
            val pt = validPoints[index]
            if (pt.lat < minLat) minLat = pt.lat
            if (pt.lat > maxLat) maxLat = pt.lat
            if (pt.lng < minLng) minLng = pt.lng
            if (pt.lng > maxLng) maxLng = pt.lng
        }
        val latSpan = abs(maxLat - minLat)
        val lngSpan = abs(maxLng - minLng)
        if (latSpan < MIN_BOUNDS_SPAN_DEG && lngSpan < MIN_BOUNDS_SPAN_DEG) {
            return ReceiptMapCameraTarget.SinglePoint(validPoints.first(), SINGLE_POINT_ZOOM)
        }
        return ReceiptMapCameraTarget.Bounds(
            minLat = minLat,
            minLng = minLng,
            maxLat = maxLat,
            maxLng = maxLng
        )
    }

    fun nextZoomIn(currentZoom: Float): Float {
        val safe = if (currentZoom.isFinite() && currentZoom > 0f) currentZoom else SINGLE_POINT_ZOOM
        return (safe + ZOOM_STEP).coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    fun nextZoomOut(currentZoom: Float): Float {
        val safe = if (currentZoom.isFinite() && currentZoom > 0f) currentZoom else SINGLE_POINT_ZOOM
        return (safe - ZOOM_STEP).coerceIn(MIN_ZOOM, MAX_ZOOM)
    }
}
