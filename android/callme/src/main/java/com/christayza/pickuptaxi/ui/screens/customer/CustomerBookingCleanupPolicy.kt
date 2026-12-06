package com.christayza.pickuptaxi.ui.screens.customer

internal object CustomerBookingCleanupPolicy {
    fun hasBookingDetails(hasDestination: Boolean, note: String, hasAudio: Boolean): Boolean =
        hasDestination || note.isNotBlank() || hasAudio
    fun ownsPermission(owner: String?, currentEpoch: String): Boolean =
        !owner.isNullOrBlank() && owner == currentEpoch
    fun usableFix(lat: Double, lng: Double, ageMs: Long): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 &&
            (lat != 0.0 || lng != 0.0) && ageMs in 0L..60_000L
    fun validAudio(stopped: Boolean, durationMs: Long, bytes: Long): Boolean =
        stopped && durationMs >= 350L && bytes >= 512L
}
