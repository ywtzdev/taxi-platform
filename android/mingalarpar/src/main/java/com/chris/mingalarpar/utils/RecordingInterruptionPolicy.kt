package com.chris.mingalarpar.utils

/** No stale lifecycle/polling callback may stop another recording owner. */
object RecordingInterruptionPolicy {
    fun mayStop(active: Boolean, ownedLease: Long?, currentLease: Long?): Boolean =
        active && ownedLease != null && (currentLease == null || currentLease == ownedLease)
}
