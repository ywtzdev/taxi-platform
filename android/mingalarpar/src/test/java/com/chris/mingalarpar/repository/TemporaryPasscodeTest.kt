package com.chris.mingalarpar.repository

import com.chris.mingalarpar.ui.screens.customer.isWithinYangonCoverage
import com.chris.mingalarpar.ui.screens.superadmin.allowedApprovalRoles
import com.chris.mingalarpar.ui.screens.superadmin.canReviewPendingRegistrations
import com.chris.mingalarpar.ui.screens.superadmin.canSetInitialWalletOnApproval
import com.google.android.gms.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporaryPasscodeTest {
    @Test
    fun resetPasscodeUsesDefault1234() {
        assertEquals("1234", AccountManagementRepository.DEFAULT_RESET_PASSCODE)
        assertEquals("1234", AccountManagementRepository.temporaryPasscode())
    }

    @Test
    fun monitorMayReviewAllUserRegistrationsWithoutTopUpOrRoleEscalation() {
        assertTrue(canReviewPendingRegistrations("Monitor", customerOnly = true))
        assertTrue(canReviewPendingRegistrations("Monitor", customerOnly = false))
        assertTrue(canReviewPendingRegistrations("Admin", customerOnly = true))
        assertTrue(canReviewPendingRegistrations("Admin", customerOnly = false))
        assertTrue(canReviewPendingRegistrations("Super Admin", customerOnly = false))
        assertFalse(canReviewPendingRegistrations("Driver", customerOnly = true))
        assertFalse(canReviewPendingRegistrations("Customer", customerOnly = true))

        // Monitor cannot top-up initial wallet; Admin/SuperAdmin can.
        assertFalse(canSetInitialWalletOnApproval("Monitor"))
        assertTrue(canSetInitialWalletOnApproval("Admin"))
        assertTrue(canSetInitialWalletOnApproval("Super Admin"))
        assertFalse(canSetInitialWalletOnApproval("Driver"))

        // Monitor can only approve Driver/Customer user roles (no Admin/Monitor promotion).
        assertEquals(listOf("Driver"), allowedApprovalRoles("Monitor", "Driver", customerOnly = false))
        assertEquals(listOf("Customer"), allowedApprovalRoles("Monitor", "Customer", customerOnly = false))
        assertEquals(listOf("Customer"), allowedApprovalRoles("Monitor", "Customer", customerOnly = true))
        assertEquals(listOf("Driver", "Admin", "Monitor"), allowedApprovalRoles("Admin", "Driver", customerOnly = false))
    }

    @Test
    fun yangonCoverageMatchesSelfHostedBounds() {
        assertTrue(isWithinYangonCoverage(LatLng(16.8053, 96.1561)))
        assertTrue(isWithinYangonCoverage(LatLng(16.8409, 96.1735)))
        assertFalse(isWithinYangonCoverage(LatLng(13.7563, 100.5018)))
        assertFalse(isWithinYangonCoverage(LatLng(21.9588, 96.0891)))
    }
}
