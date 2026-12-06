package com.christayza.pickuptaxi.ui.screens.staff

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
            portalTitle = "Call Me Taxi Admin Portal",
            defaultProfileName = "Admin",
            manageUsersRoute = "ADMIN_MANAGE_USERS",
            cashCreditRoute = "CASH_CREDIT_SCREEN",
            pricingSettingsRoute = null,
            showSwitchToSuperAdmin = true,
            pendingOrdersCardClickable = true
        )
        val Monitor = StaffHubRoleConfig(
            portalTitle = "PickUp Monitor Portal",
            defaultProfileName = "Monitor",
            manageUsersRoute = "ADMIN_MANAGE_USERS",
            cashCreditRoute = "MONITOR_CASH_CREDIT_SCREEN",
            pricingSettingsRoute = null,
            showSwitchToSuperAdmin = true,
            pendingOrdersCardClickable = true
        )
        val SuperAdmin = StaffHubRoleConfig(
            portalTitle = "CallMe Super Admin Portal",
            defaultProfileName = "SuperAdmin",
            manageUsersRoute = "SUPER_ADMIN_MANAGE_USERS",
            cashCreditRoute = "CASH_CREDIT_SCREEN",
            pricingSettingsRoute = "SUPER_ADMIN_SETTINGS",
            showSwitchToSuperAdmin = false,
            pendingOrdersCardClickable = false
        )
    }
}
