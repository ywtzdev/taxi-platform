package com.chris.mingalarpar.utils

import kotlin.math.max

/**
 * Pure trip-GPS policy. The active trip service is the single producer and
 * MeterViewModel is the single distance/route consumer.
 */
object GpsTripPolicy {
    const val MAX_ACCURACY_METERS = 35f
    const val MAX_DELIVERED_SAMPLE_AGE_MS = 120_000L
    const val NORMAL_MAX_GAP_SECONDS = 15.0
    const val MIN_SEGMENT_SECONDS = 0.2
    const val MAX_TAXI_SPEED_METERS_PER_SECOND = 55.0

    enum class Kind { NORMAL, GAP_DISPLACEMENT, OUT_OF_ORDER, IMPOSSIBLE_JUMP }

    data class SegmentDecision(
        val kind: Kind,
        val distanceMeters: Double,
        val breakRouteBeforeCurrent: Boolean,
        val advanceAnchor: Boolean
    )

    fun validCoordinate(latitude: Double, longitude: Double): Boolean =
        latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            !(latitude == 0.0 && longitude == 0.0)

    fun usableDeliveredFix(
        latitude: Double,
        longitude: Double,
        hasAccuracy: Boolean,
        accuracyMeters: Float,
        sampleWallTimeMs: Long,
        nowWallTimeMs: Long
    ): Boolean {
        if (!validCoordinate(latitude, longitude)) return false
        if (!hasAccuracy || !accuracyMeters.isFinite() || accuracyMeters > MAX_ACCURACY_METERS) return false
        if (sampleWallTimeMs > 0L) {
            val age = nowWallTimeMs - sampleWallTimeMs
            if (age < -5_000L || age > MAX_DELIVERED_SAMPLE_AGE_MS) return false
        }
        return true
    }

    fun classifySegment(
        distanceMeters: Double,
        elapsedSeconds: Double,
        lastAccuracyMeters: Float,
        currentAccuracyMeters: Float
    ): SegmentDecision {
        if (!distanceMeters.isFinite() || distanceMeters < 0.0 || !elapsedSeconds.isFinite() || elapsedSeconds <= 0.0) {
            return SegmentDecision(Kind.OUT_OF_ORDER, 0.0, false, false)
        }
        if (elapsedSeconds < MIN_SEGMENT_SECONDS) {
            return SegmentDecision(Kind.OUT_OF_ORDER, 0.0, false, false)
        }

        val uncertainty = lastAccuracyMeters.coerceAtLeast(0f).toDouble() +
            currentAccuracyMeters.coerceAtLeast(0f).toDouble()

        if (elapsedSeconds > NORMAL_MAX_GAP_SECONDS) {
            // We cannot invent the missing road shape without a routing authority. Keep the
            // observed endpoint displacement (never an inferred curved road) when it exceeds
            // the accuracy/jitter floor, and mark the route as discontinuous for rendering.
            val jitterFloor = max(20.0, uncertainty * 0.5)
            val observedDisplacement = if (distanceMeters >= jitterFloor) distanceMeters else 0.0
            val impliedSpeed = if (elapsedSeconds > 0.0) observedDisplacement / elapsedSeconds else Double.POSITIVE_INFINITY
            if (impliedSpeed > MAX_TAXI_SPEED_METERS_PER_SECOND) {
                return SegmentDecision(Kind.IMPOSSIBLE_JUMP, 0.0, true, false)
            }
            return SegmentDecision(Kind.GAP_DISPLACEMENT, observedDisplacement, true, true)
        }

        val speed = distanceMeters / elapsedSeconds
        if (speed > MAX_TAXI_SPEED_METERS_PER_SECOND) {
            return SegmentDecision(Kind.IMPOSSIBLE_JUMP, 0.0, false, false)
        }
        return SegmentDecision(Kind.NORMAL, distanceMeters, false, true)
    }
}
