package com.taxi.core.utils

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

/** Android providers remain available on phones where Google location services cannot get a fix. */
object PlatformDriverLocation {
    @SuppressLint("MissingPermission")
    fun subscribe(context: Context, intervalMs: Long, onLocation: (Location) -> Unit): () -> Unit {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return {}
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER.takeIf { fine },
            LocationManager.NETWORK_PROVIDER.takeIf { fine || coarse }
        )
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) { onLocation(Location(location)) }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Legacy Android callback")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        providers.forEach { provider ->
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    manager.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
                    manager.getLastKnownLocation(provider)?.let { onLocation(Location(it)) }
                }
            }
        }
        return { runCatching { manager.removeUpdates(listener) }; Unit }
    }
}
