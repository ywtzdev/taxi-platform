package com.chris.mingalarpar.utils

import java.util.Locale

/** MINGALARPAR_ALL_USERS_VEHICLE_CLASS_REQUIRED_V1
 * Every UserAccount must resolve to exactly EV / FIELDER / OTHERS.
 * Role is retained in forRole() for call-site compatibility; it no longer exempts Customers.
 * This is input validation only; V39 remains the server authority for one-time locking.
 */
object VehicleChoicePolicy {
    val choices: List<String> = listOf("EV", "FIELDER", "OTHERS")
    fun normalize(value: String?): String? = when (value?.trim()?.uppercase(Locale.ROOT)) {
        "EV" -> "EV"
        "FIELDER" -> "FIELDER"
        "OTHER", "OTHERS" -> "OTHERS"
        else -> null
    }
    fun forRole(role: String, value: String?): String? {
        @Suppress("UNUSED_VARIABLE") val retainedRole = role.trim()
        return normalize(value)
    }
    fun label(value: String): String = when (normalize(value)) {
        "EV" -> "EV"
        "FIELDER" -> "Fielder"
        "OTHERS" -> "Others"
        else -> "Select vehicle class"
    }
}
