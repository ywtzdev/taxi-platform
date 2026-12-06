package com.christayza.pickuptaxi

import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.AppSettings
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendCapabilityRegistryTest {
    @After
    fun cleanup() {
        BackendCapabilityRegistry.reset()
    }

    @Test
    fun activatedFinanceFlagsArePublishedToReactiveState() {
        BackendCapabilityRegistry.updateFrom(
            AppSettings(
                orderIdV2Enabled = true,
                financeV2Enabled = true,
                cashWithdrawalEnabled = true,
                adminCommissionEnabled = true
            )
        )

        assertTrue(BackendCapabilityRegistry.current().cashWithdrawalEnabled)
        assertTrue(BackendCapabilityRegistry.state.value.financeV2Enabled)
        assertTrue(BackendCapabilityRegistry.state.value.adminCommissionEnabled)
    }

    @Test
    fun resetReturnsAllCapabilitiesToSafeDefaults() {
        BackendCapabilityRegistry.updateFrom(AppSettings(cashWithdrawalEnabled = true))
        BackendCapabilityRegistry.reset()

        assertFalse(BackendCapabilityRegistry.current().orderIdV2Enabled)
        assertFalse(BackendCapabilityRegistry.current().financeV2Enabled)
        assertFalse(BackendCapabilityRegistry.current().cashWithdrawalEnabled)
        assertFalse(BackendCapabilityRegistry.current().adminCommissionEnabled)
    }
}
