package com.chris.mingalarpar.ui.screens.staff

import com.chris.mingalarpar.repository.ManageUsersSearchRepository
import com.chris.mingalarpar.ui.screens.admin.ManageAccountActionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class StaffHubRoleConfigTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun roleRoutesRemainProductionCompatible() {
        assertEquals("MONITOR_CASH_CREDIT_SCREEN", StaffHubRoleConfig.Monitor.cashCreditRoute)
        assertEquals("ADMIN_MANAGE_USERS", StaffHubRoleConfig.Admin.manageUsersRoute)
        assertEquals("ADMIN_MANAGE_USERS", StaffHubRoleConfig.SuperAdmin.manageUsersRoute)
        assertEquals("SUPER_ADMIN_SETTINGS", StaffHubRoleConfig.SuperAdmin.pricingSettingsRoute)
        assertEquals("SUPER_ADMIN_SETTINGS", StaffHubRoleConfig.Admin.pricingSettingsRoute)
        assertEquals(StaffHubRoleConfig.Admin, StaffHubRoleConfig.SuperAdmin)
    }

    @Test
    fun roleOnlyBehaviorFlagsRemainLocked() {
        assertFalse(StaffHubRoleConfig.Admin.showSwitchToSuperAdmin)
        assertFalse(StaffHubRoleConfig.Monitor.showSwitchToSuperAdmin)
        assertFalse(StaffHubRoleConfig.SuperAdmin.showSwitchToSuperAdmin)
        assertTrue(StaffHubRoleConfig.Admin.pendingOrdersCardClickable)
        assertTrue(StaffHubRoleConfig.SuperAdmin.pendingOrdersCardClickable)
    }

    @Test
    fun reportsUseTheExactTwoAccountAllowlist() {
        assertTrue(StaffReportAccessPolicy.canAccess("0000"))
        assertTrue(StaffReportAccessPolicy.canAccess("0001"))
        assertFalse(StaffReportAccessPolicy.canAccess("0002"))
        assertFalse(StaffReportAccessPolicy.canAccess(""))
        assertFalse(StaffReportAccessPolicy.canAccess(null))
    }

    @Test
    fun manageAccountsMatchesServerManagerAndLimitedMonitorMatrix() {
        listOf("Admin", "AdminRole", "SuperAdmin", "SuperAdminRole").forEach { role ->
            val actions = ManageAccountActionPolicy.actionsFor(role, "Driver")
            assertTrue("$role must view personal information", actions.canViewProfile)
            assertTrue("$role must reset passcodes", actions.canResetPasscode)
            assertTrue("$role must ban accounts", actions.canBan)
            assertTrue("$role must delete accounts", actions.canDeleteAccount)
            assertTrue("$role must assign roles", actions.canChangeRole)
            assertTrue("$role must reset a Driver vehicle class", actions.canResetVehicleClass)
        }

        val monitor = ManageAccountActionPolicy.actionsFor("MonitorRole", "Driver")
        assertTrue(monitor.canViewProfile)
        assertTrue(monitor.canResetPasscode)
        assertTrue(monitor.canBan)
        assertFalse(monitor.canDeleteAccount)
        assertFalse(monitor.canChangeRole)
        assertFalse(monitor.canResetVehicleClass)
        val customer = ManageAccountActionPolicy.actionsFor("Monitor", "Customer")
        assertTrue(customer.canResetPasscode)
        assertTrue(customer.canBan)
        listOf("Monitor", "Admin", "Finance", "Moderator").forEach { target ->
            val staff = ManageAccountActionPolicy.actionsFor("Monitor", target)
            assertFalse(staff.canResetPasscode)
            assertFalse(staff.canBan)
        }
    }

    @Test
    fun adminCannotMutatePeerAdminButSuperAdminCan() {
        val peer = ManageAccountActionPolicy.actionsFor("Admin", "Admin")
        assertTrue(peer.canViewProfile)
        assertFalse(peer.canResetPasscode)
        assertFalse(peer.canBan)
        assertFalse(peer.canDeleteAccount)
        assertFalse(peer.canChangeRole)
        assertFalse(peer.canResetVehicleClass)
        assertTrue(ManageAccountActionPolicy.actionsFor("SuperAdmin", "Admin").canBan)
    }

    @Test
    fun shadowSuperAdminTargetsRemainInvisibleAndImmutable() {
        listOf("SuperAdmin", "Super Administrator", "SuperAdminRole").forEach { role ->
            assertTrue(ManageUsersSearchRepository.isShadowSuperAdminRole(role))
            val actions = ManageAccountActionPolicy.actionsFor("Admin", role)
            assertFalse(actions.canViewProfile)
            assertFalse(actions.canResetPasscode)
            assertFalse(actions.canBan)
            assertFalse(actions.canDeleteAccount)
            assertFalse(actions.canChangeRole)
            assertFalse(actions.canResetVehicleClass)
        }
    }
}
