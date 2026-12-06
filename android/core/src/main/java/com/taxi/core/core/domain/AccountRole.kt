package com.taxi.core.core.domain

import com.taxi.core.brand.Brand

/**
 * Typed boundary for the legacy Appwrite `role` String.
 *
 * The database wire value intentionally remains a String so existing production
 * documents, queries and permissions are not changed during the Android refactor.
 */
enum class AccountRole(
    val wireValue: String,
    private val defaultHomeRoute: String,
    private val defaultManageUsersRoute: String?,
    val canCreateStaffOrder: Boolean,
    val receivesStaffNotifications: Boolean
) {
    SUPER_ADMIN(
        wireValue = "SuperAdmin",
        defaultHomeRoute = "SUPER_ADMIN_HUB",
        defaultManageUsersRoute = "SUPER_ADMIN_MANAGE_USERS",
        canCreateStaffOrder = true,
        receivesStaffNotifications = true
    ),
    ADMIN(
        wireValue = "Admin",
        defaultHomeRoute = "ADMIN_HUB",
        defaultManageUsersRoute = "ADMIN_MANAGE_USERS",
        canCreateStaffOrder = true,
        receivesStaffNotifications = true
    ),
    MONITOR(
        wireValue = "Monitor",
        defaultHomeRoute = "MONITOR_HUB",
        defaultManageUsersRoute = "ADMIN_MANAGE_USERS",
        canCreateStaffOrder = true,
        receivesStaffNotifications = true
    ),
    MODERATOR(
        wireValue = "Moderator",
        defaultHomeRoute = "ADMIN_HUB",
        defaultManageUsersRoute = "ADMIN_MANAGE_USERS",
        canCreateStaffOrder = false,
        receivesStaffNotifications = true
    ),
    FINANCE(
        wireValue = "Finance",
        defaultHomeRoute = "DRIVER_DASHBOARD",
        defaultManageUsersRoute = null,
        canCreateStaffOrder = false,
        receivesStaffNotifications = true
    ),
    DRIVER(
        wireValue = "Driver",
        defaultHomeRoute = "DRIVER_DASHBOARD",
        defaultManageUsersRoute = null,
        canCreateStaffOrder = false,
        receivesStaffNotifications = false
    ),
    CUSTOMER(
        wireValue = "Customer",
        defaultHomeRoute = "CUSTOMER_HOME",
        defaultManageUsersRoute = null,
        canCreateStaffOrder = false,
        receivesStaffNotifications = false
    ),
    USER(
        wireValue = "User",
        defaultHomeRoute = "DRIVER_DASHBOARD",
        defaultManageUsersRoute = null,
        canCreateStaffOrder = false,
        receivesStaffNotifications = false
    ),
    UNKNOWN(
        wireValue = "",
        defaultHomeRoute = "DRIVER_DASHBOARD",
        defaultManageUsersRoute = null,
        canCreateStaffOrder = false,
        receivesStaffNotifications = false
    );

    val homeRoute: String
        get() = if (this == SUPER_ADMIN && Brand.config.superAdminActsAsAdmin) {
            "ADMIN_HUB"
        } else {
            defaultHomeRoute
        }

    val manageUsersRoute: String?
        get() = if (this == SUPER_ADMIN && Brand.config.superAdminActsAsAdmin) {
            "ADMIN_MANAGE_USERS"
        } else {
            defaultManageUsersRoute
        }

    companion object {
        fun fromWire(value: String?): AccountRole {
            val normalized = normalize(value)
            val cfg = Brand.config
            return when (normalized) {
                "superadmin", "superadministrator" ->
                    if (cfg.superAdminActsAsAdmin) ADMIN else SUPER_ADMIN
                "superadminrole" ->
                    if (!cfg.acceptRoleSuffixAliases) UNKNOWN
                    else if (cfg.superAdminActsAsAdmin) ADMIN else SUPER_ADMIN
                "admin", "administrator" -> ADMIN
                "adminrole" -> if (cfg.acceptRoleSuffixAliases) ADMIN else UNKNOWN
                "monitor" -> MONITOR
                "monitorrole" -> if (cfg.acceptRoleSuffixAliases) MONITOR else UNKNOWN
                "moderator" -> MODERATOR
                "finance", "financial" -> FINANCE
                "driver" -> DRIVER
                "driverrole" -> if (cfg.acceptRoleSuffixAliases) DRIVER else UNKNOWN
                "customer", "passenger" -> CUSTOMER
                "user" -> USER
                else -> UNKNOWN
            }
        }

        private fun normalize(value: String?): String = value.orEmpty()
            .trim()
            .replace(" ", "")
            .replace("_", "")
            .replace("-", "")
            .lowercase()
    }
}
