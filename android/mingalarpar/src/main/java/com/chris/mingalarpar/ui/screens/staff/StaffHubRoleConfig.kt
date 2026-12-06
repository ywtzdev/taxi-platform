package com.chris.mingalarpar.ui.screens.staff

internal data class StaffHubRoleConfig(
    val portalTitle: String,
    val defaultProfileName: String,
    val manageUsersRoute: String,
    val cashCreditRoute: String,
    val pricingSettingsRoute: String?,
    val showSwitchToSuperAdmin: Boolean,
    val pendingOrdersCardClickable: Boolean
) {
    companion object {
        val Admin = StaffHubRoleConfig(
            portalTitle = "Mingalar Par Taxi Admin Portal",
            defaultProfileName = "Admin",
            manageUsersRoute = "ADMIN_MANAGE_USERS",
            cashCreditRoute = "CASH_CREDIT_SCREEN",
            pricingSettingsRoute = "SUPER_ADMIN_SETTINGS",
            showSwitchToSuperAdmin = false,
            pendingOrdersCardClickable = true
        )
        val Monitor = StaffHubRoleConfig(
            portalTitle = "Mingalar Par Taxi Monitor Portal",
            defaultProfileName = "Monitor",
            manageUsersRoute = "ADMIN_MANAGE_USERS",
            cashCreditRoute = "MONITOR_CASH_CREDIT_SCREEN",
            pricingSettingsRoute = null,
            showSwitchToSuperAdmin = false,
            pendingOrdersCardClickable = true
        )
        // Compatibility alias: legacy SuperAdmin sessions use the exact Admin UI
        // and permission surface. The stored database role is not rewritten.
        val SuperAdmin = Admin
    }
}

internal object StaffReportAccessPolicy {
    private val allowedUserIds = setOf("0000", "0001")

    fun canAccess(userId: String?): Boolean = userId.orEmpty().trim() in allowedUserIds
}
