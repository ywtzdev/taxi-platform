package com.chris.mingalarpar.utils

import java.util.Locale

/** V140: assigned-trip identity, never account role, controls the two custom trip sounds. */
object TripLifecycleAudioPolicy {
    const val NORMAL_NOTIFICATION = "__normal_notification_v140__"
    fun baseType(type: String): String {
        val t = type.trim().lowercase(Locale.ROOT)
        return when (t) {
            "trip_departed_driver_v140", "trip_departed_notice_v140" -> "trip_departed"
            "trip_completed_driver_v140", "trip_completed_notice_v140" -> "trip_completed"
            else -> t
        }
    }
    fun forRecipient(type: String, userId: String, phone: String, driverId: String, driverPhone: String): String {
        val t = type.trim().lowercase(Locale.ROOT)
        val base = baseType(t)
        if (base != "trip_departed" && base != "trip_completed") return t
        // An explicitly ordinary notice is never upgraded by a later local profile/role change.
        if (t.endsWith("_notice_v140")) return t
        val me = userId.trim(); val assigned = driverId.trim()
        val isAssigned = if (me.isNotEmpty() && assigned.isNotEmpty()) me == assigned
            else phone.trim().isNotEmpty() && driverPhone.trim().isNotEmpty() && phone.trim() == driverPhone.trim()
        return base + if (isAssigned) "_driver_v140" else "_notice_v140"
    }
}
