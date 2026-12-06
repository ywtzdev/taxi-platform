package com.taxi.core.utils

import android.location.Location
import android.os.SystemClock

/**
 * How old a GPS fix is, measured on the phone's monotonic clock. Location.time comes from the satellites or the
 * network while System.currentTimeMillis() follows the phone's date/time setting, so on a phone whose clock is
 * set wrong every fix looked stale (or from the future) and was refused ("Enable GPS/Location and retry").
 */
object LocationAge {
    fun ageMs(location: Location): Long {
        val nanos = location.elapsedRealtimeNanos
        if (nanos > 0L) return (SystemClock.elapsedRealtimeNanos() - nanos) / 1_000_000L
        return System.currentTimeMillis() - location.time
    }

    /** The fix time on this phone's clock (consistent with the other times the app writes). */
    fun fixTimeMs(location: Location): Long = System.currentTimeMillis() - ageMs(location).coerceAtLeast(0L)
}
