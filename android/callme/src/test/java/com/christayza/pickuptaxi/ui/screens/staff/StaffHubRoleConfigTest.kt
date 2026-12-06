package com.christayza.pickuptaxi.ui.screens.staff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class StaffHubRoleConfigTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    @Test
    fun roleRoutesRemainProductionCompatible() {
        assertEquals("MONITOR_CASH_CREDIT_SCREEN", StaffHubRoleConfig.Monitor.cashCreditRoute)
        assertEquals("SUPER_ADMIN_MANAGE_USERS", StaffHubRoleConfig.SuperAdmin.manageUsersRoute)
        assertEquals("SUPER_ADMIN_SETTINGS", StaffHubRoleConfig.SuperAdmin.pricingSettingsRoute)
        assertNull(StaffHubRoleConfig.Admin.pricingSettingsRoute)
    }

    @Test
    fun roleOnlyBehaviorFlagsRemainLocked() {
        assertTrue(StaffHubRoleConfig.Admin.showSwitchToSuperAdmin)
        assertTrue(StaffHubRoleConfig.Monitor.showSwitchToSuperAdmin)
        assertFalse(StaffHubRoleConfig.SuperAdmin.showSwitchToSuperAdmin)
        assertTrue(StaffHubRoleConfig.Admin.pendingOrdersCardClickable)
        assertFalse(StaffHubRoleConfig.SuperAdmin.pendingOrdersCardClickable)
    }
}
