package com.taxi.core.core.compat

import com.taxi.core.models.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Additive backend capability flags.
 *
 * All flags default to false so this app remains compatible with the current
 * production schema. Later backend phases may add optional AppSettings fields
 * and enable one capability at a time. Older app versions ignore those fields.
 */
data class BackendCapabilities(
    val orderIdV2Enabled: Boolean = false,
    val financeV2Enabled: Boolean = false,
    val cashWithdrawalEnabled: Boolean = false,
    val adminCommissionEnabled: Boolean = false
)

object BackendCapabilityRegistry {
    private val mutableState = MutableStateFlow(BackendCapabilities())
    val state: StateFlow<BackendCapabilities> = mutableState.asStateFlow()

    fun current(): BackendCapabilities = mutableState.value

    fun updateFrom(settings: AppSettings) {
        mutableState.value = BackendCapabilities(
            orderIdV2Enabled = settings.orderIdV2Enabled,
            financeV2Enabled = settings.financeV2Enabled,
            cashWithdrawalEnabled = settings.cashWithdrawalEnabled,
            adminCommissionEnabled = settings.adminCommissionEnabled
        )
    }

    fun reset() {
        mutableState.value = BackendCapabilities()
    }
}
