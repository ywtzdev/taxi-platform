package com.chris.mingalarpar.utils

/** Locked policy values for the Mingalarpar Subagent GO lifecycle/UI batch. */
object SubagentGoPolicy {
    const val WAITING_MOVEMENT_WARNING_METERS = 100.0
    const val APP_DEPARTURE_DISTANCE_KM = 0.1
    const val FREEZE_BANNER_DEDUPE_MS = 10_000L

    fun tripDeparted(status: String): Boolean = when (status.trim().lowercase()) {
        "in_progress", "driving", "started" -> true
        else -> false
    }

    fun isFrozen(status: String, iceOrder: Boolean): Boolean =
        iceOrder || status.trim().lowercase() in setOf("frozen", "ice", "iced")

    fun isPriorityStaff(role: String): Boolean =
        role.trim().lowercase().replace(" ", "") in setOf("superadmin", "admin", "monitor")

    /**
     * UI visibility for Current Orders must use the durable per-user DispatchOffer
     * already used by popup/audio. RideOrder is fleet-wide realtime and is NOT an
     * authorization/visibility grant for Smart dispatch.
     */
    fun smartCurrentOrderVisible(
        dispatchRevision: Int,
        ownOrder: Boolean,
        isOffline: Boolean,
        hasDurableOffer: Boolean
    ): Boolean {
        if (dispatchRevision != 1) return true
        if (ownOrder) return true
        if (isOffline) return false
        return hasDurableOffer
    }

    /**
     * Current Orders visibility for Smart GLOBAL orders.
     *
     * Staff-created Global:
     *   - blank/unknown wave: fail closed (creator only) to avoid a create->STAFF race leak
     *   - STAFF: creator + priority Staff only
     *   - GLOBAL_READY/GLOBAL: all otherwise-eligible users
     *
     * Non-staff-created Global retains the legacy immediate-global behavior.
     */
    fun globalCurrentOrderVisible(
        isStaffCreated: Boolean,
        dispatchWave: String,
        ownOrder: Boolean,
        viewerIsStaff: Boolean
    ): Boolean {
        if (!isStaffCreated) return true
        if (ownOrder) return true

        return when (dispatchWave.trim().uppercase()) {
            "STAFF" -> viewerIsStaff
            "GLOBAL_READY", "GLOBAL" -> true
            else -> false
        }
    }
}
