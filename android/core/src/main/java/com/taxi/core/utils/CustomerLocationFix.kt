package com.taxi.core.utils

import android.location.Location
import android.os.SystemClock
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bounded GPS request; callbacks cannot update a dismissed picker. Never use a stale cached fix. */
object CustomerLocationFix {
    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { c ->
        addOnSuccessListener { if (c.isActive) c.resume(it) }
        addOnFailureListener { if (c.isActive) c.resumeWithException(it) }
        addOnCanceledListener { c.cancel() }
    }
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun current(client: FusedLocationProviderClient): Location? {
        val cancellation = CancellationTokenSource()
        val fresh = try {
            withTimeoutOrNull(15_000L) {
                client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancellation.token).awaitResult()
            }
        } finally { cancellation.cancel() }
        if (usable(fresh)) return fresh
        val cached = withTimeoutOrNull(2_000L) { client.lastLocation.awaitResult() }
        return cached?.takeIf { usable(it) }
    }
    private fun usable(fix: Location?): Boolean = fix != null &&
        fix.latitude.isFinite() && fix.longitude.isFinite() &&
        fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0 &&
        !(fix.latitude == 0.0 && fix.longitude == 0.0) &&
        (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) in 0..120_000_000_000L
}
