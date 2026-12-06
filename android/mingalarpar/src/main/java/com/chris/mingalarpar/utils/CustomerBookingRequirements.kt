package com.chris.mingalarpar.utils
object CustomerBookingRequirements {
    fun hasDetails(destinationPresent: Boolean, note: String, hasAudio: Boolean): Boolean =
        destinationPresent || note.isNotBlank() || hasAudio
}
