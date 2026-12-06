package com.christayza.pickuptaxi.utils

import com.taxi.core.core.domain.AccountRole

import kotlin.math.max

object CommissionRules {
    const val CUSTOM_COMMISSION_MIN_EXCLUSIVE = 2_000
    const val DEFAULT_DRIVER_COMMISSION = 500
    /** CALLMETAXI_HIDDEN_DEFAULT_DRIVER_COMMISSION_500_V1_2_1: first 500 Ks remains finance-only for normal Driver-created orders. */
    private val CASH_WALLET_CREDIT_PRESETS = setOf(500, 1_000, 1_500)

    fun isStaffCreator(role: String?): Boolean =
        AccountRole.fromWire(role).canCreateStaffOrder

    fun slipCreatorCommission(
        isManualTrip: Boolean,
        isAdminOrder: Boolean,
        adminOrderCommission: Int,
        driverCommission: Int,
        customCommission: Int,
        isCustomerOrder: Boolean = false
    ): Int {
        if (isCustomerOrder) return max(0, adminOrderCommission)
        if (isManualTrip) return max(0, adminOrderCommission)
        if (isAdminOrder) return max(0, adminOrderCommission)
        return if (customCommission > 0) {
            max(0, customCommission)
        } else {
            max(0, driverCommission - DEFAULT_DRIVER_COMMISSION)
        }
    }

    fun walletCreatorDeduction(
        isManualTrip: Boolean,
        isAdminOrder: Boolean,
        adminOrderCommission: Int,
        driverCommission: Int,
        customCommission: Int,
        isCustomerOrder: Boolean = false
    ): Int {
        if (isCustomerOrder) return max(0, adminOrderCommission)
        if (isManualTrip) return max(0, adminOrderCommission)
        if (isAdminOrder) return max(0, adminOrderCommission)

        // A custom commission is collected/displayed on the receipt only.
        // It must never be deducted from the driving driver's wallet.
        if (customCommission > 0) return 0
        return max(0, driverCommission)
    }

    fun driverWalletDeduction(
        appCommission: Int,
        isManualTrip: Boolean,
        isAdminOrder: Boolean,
        adminOrderCommission: Int,
        driverCommission: Int,
        customCommission: Int
    ): Int = max(0, appCommission) + walletCreatorDeduction(
        isManualTrip = isManualTrip,
        isAdminOrder = isAdminOrder,
        adminOrderCommission = adminOrderCommission,
        driverCommission = driverCommission,
        customCommission = customCommission
    )

    /**
     * Only a Driver-created preset commission is credited to the creator's
     * Cash Wallet. Manual trips, staff-created orders and custom commissions
     * are intentionally excluded.
     */
    fun cashWalletCreatorCredit(
        isManualTrip: Boolean,
        isAdminOrder: Boolean,
        driverCommission: Int,
        customCommission: Int,
        isCustomerOrder: Boolean = false
    ): Int {
        if (isCustomerOrder || isManualTrip || isAdminOrder || customCommission > 0) return 0
        return driverCommission.takeIf {
            it in CASH_WALLET_CREDIT_PRESETS
        } ?: 0
    }

    fun receiptCommissionLabel(
        isAdminOrder: Boolean,
        customCommission: Int,
        isCustomerOrder: Boolean = false
    ): String = when {
        isCustomerOrder -> "Admin Commission"
        isAdminOrder -> "Admin Order Commission"
        customCommission > 0 -> "Driver Commission (Custom)"
        else -> "Driver Commission"
    }
}
