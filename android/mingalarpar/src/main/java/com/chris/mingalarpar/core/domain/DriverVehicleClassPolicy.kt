package com.chris.mingalarpar.core.domain

object DriverVehicleClassPolicy {
    private val allowed = setOf("EV", "FIELDER")

    fun normalize(value: String?): String? = value
        ?.trim()
        ?.uppercase()
        ?.takeIf(allowed::contains)

    fun resolve(accountValue: String?, profileValue: String?): String? =
        normalize(accountValue) ?: normalize(profileValue)

    fun requiresSelection(accountValue: String?, profileValue: String?): Boolean =
        resolve(accountValue, profileValue) == null
}
