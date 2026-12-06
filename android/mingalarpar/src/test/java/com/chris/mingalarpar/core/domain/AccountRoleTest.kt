package com.chris.mingalarpar.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.domain.AccountRole
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class AccountRoleTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun legacyAliasesResolveToTheSameRole() {
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("Super Admin"))
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("super_admin"))
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("ADMIN"))
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("AdminRole"))
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("SuperAdminRole"))
        assertEquals(AccountRole.MONITOR, AccountRole.fromWire("MonitorRole"))
    }

    @Test
    fun productionRoleCapabilitiesRemainLocked() {
        assertTrue(AccountRole.SUPER_ADMIN.canCreateStaffOrder)
        assertTrue(AccountRole.ADMIN.canCreateStaffOrder)
        assertEquals(AccountRole.ADMIN.homeRoute, AccountRole.SUPER_ADMIN.homeRoute)
        assertEquals(AccountRole.ADMIN.manageUsersRoute, AccountRole.SUPER_ADMIN.manageUsersRoute)
        assertTrue(AccountRole.MONITOR.canCreateStaffOrder)
        assertFalse(AccountRole.FINANCE.canCreateStaffOrder)
        assertTrue(AccountRole.FINANCE.receivesStaffNotifications)
        assertEquals("MONITOR_HUB", AccountRole.MONITOR.homeRoute)
    }
}
