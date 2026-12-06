package com.christayza.pickuptaxi.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.domain.AccountRole
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class AccountRoleTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    @Test
    fun legacyAliasesResolveToTheSameRole() {
        assertEquals(AccountRole.SUPER_ADMIN, AccountRole.fromWire("Super Admin"))
        assertEquals(AccountRole.SUPER_ADMIN, AccountRole.fromWire("super_admin"))
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire("ADMIN"))
    }

    @Test
    fun productionRoleCapabilitiesRemainLocked() {
        assertTrue(AccountRole.SUPER_ADMIN.canCreateStaffOrder)
        assertTrue(AccountRole.ADMIN.canCreateStaffOrder)
        assertTrue(AccountRole.MONITOR.canCreateStaffOrder)
        assertFalse(AccountRole.FINANCE.canCreateStaffOrder)
        assertTrue(AccountRole.FINANCE.receivesStaffNotifications)
        assertEquals("MONITOR_HUB", AccountRole.MONITOR.homeRoute)
    }
}
