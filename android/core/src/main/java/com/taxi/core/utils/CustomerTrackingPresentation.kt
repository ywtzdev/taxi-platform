package com.taxi.core.utils

import com.taxi.core.brand.Brand
import kotlin.math.*

/** Presentation estimates only; cancellation eligibility and money remain server-owned. */
object CustomerTrackingPresentation {
    data class Point(val latitude: Double, val longitude: Double)

    fun normalizedDegrees(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f

    fun nextCourse(previous: Float, movementMeters: Float, measuredCourse: Float): Float =
        if (movementMeters.isFinite() && movementMeters > 3f && measuredCourse.isFinite())
            normalizedDegrees(measuredCourse) else previous

    fun markerRotation(course: Float): Float =
        normalizedDegrees(course + Brand.config.customerCarMarkerRotationOffsetDeg)

    fun approximateEtaMinutes(meters: Double): Int? =
        if (!meters.isFinite() || meters < 0.0) null
        else ceil(meters / (20_000.0 / 60.0)).coerceIn(1.0, Int.MAX_VALUE.toDouble()).toInt()

    fun canCancel(accepted: Boolean, arrived: Boolean, departed: Boolean): Boolean =
        (!accepted || Brand.config.customerCanCancelAfterAccept) && !arrived && !departed

    private fun distance(a: Point, b: Point): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
        return 6_371_000.0 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Snap to the nearest route segment and sum its remaining length and later segments. */
    fun remainingRouteMeters(current: Point, route: List<Point>): Double? {
        val points = route + current
        if (route.size < 2 || points.any { !it.latitude.isFinite() || !it.longitude.isFinite() ||
                it.latitude !in -90.0..90.0 || it.longitude !in -180.0..180.0 }) return null
        val longitudeScale = cos(Math.toRadians(current.latitude)).coerceAtLeast(0.000001)
        var closestSquared = Double.POSITIVE_INFINITY
        var closestSegment = 0
        var closestFraction = 0.0
        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            val ax = (a.longitude - current.longitude) * longitudeScale
            val ay = a.latitude - current.latitude
            val dx = (b.longitude - a.longitude) * longitudeScale
            val dy = b.latitude - a.latitude
            val lengthSquared = dx * dx + dy * dy
            val fraction = if (lengthSquared > 0.0) (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0) else 0.0
            val squared = (ax + fraction * dx).pow(2) + (ay + fraction * dy).pow(2)
            if (squared < closestSquared) {
                closestSquared = squared
                closestSegment = i
                closestFraction = fraction
            }
        }
        val a = route[closestSegment]
        val b = route[closestSegment + 1]
        val projected = Point(a.latitude + (b.latitude - a.latitude) * closestFraction,
            a.longitude + (b.longitude - a.longitude) * closestFraction)
        var remaining = distance(current, projected) + distance(projected, b)
        for (i in closestSegment + 1 until route.lastIndex) remaining += distance(route[i], route[i + 1])
        return remaining
    }
}
