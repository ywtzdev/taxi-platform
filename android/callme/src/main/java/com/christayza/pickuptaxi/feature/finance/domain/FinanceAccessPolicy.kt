package com.christayza.pickuptaxi.feature.finance.domain

import com.taxi.core.core.domain.AccountRole

/**
 * Single source of truth for Cash Credit visibility and role permissions.
 * Backend authorization is added in a later additive phase; this policy keeps
 * all current app navigation and UI consistent in the meantime.
 */
enum class FinanceSection {
    APPROVALS,
    HISTORY,
    DIRECT_TRANSFER,
    REDEEM_CODES,
    ADMIN_COMMISSION
}

data class FinanceRoleAccess(
    val canOpenCashCredit: Boolean,
    val canReviewDeposits: Boolean,
    val canReviewCashWithdrawals: Boolean,
    val canViewHistory: Boolean,
    val canUseDirectTransfer: Boolean,
    val canManageRedeemCodes: Boolean,
    val canViewDirectTransferReports: Boolean,
    val canAccessAdminCommission: Boolean,
    val sections: List<FinanceSection>
)

object FinanceAccessPolicy {
    fun forRole(rawRole: String?): FinanceRoleAccess = when (AccountRole.fromWire(rawRole)) {
        AccountRole.SUPER_ADMIN -> FinanceRoleAccess(
            canOpenCashCredit = true,
            canReviewDeposits = true,
            canReviewCashWithdrawals = true,
            canViewHistory = true,
            canUseDirectTransfer = true,
            canManageRedeemCodes = true,
            canViewDirectTransferReports = true,
            canAccessAdminCommission = false,
            sections = listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.DIRECT_TRANSFER,
                FinanceSection.REDEEM_CODES
            )
        )

        AccountRole.ADMIN -> FinanceRoleAccess(
            canOpenCashCredit = true,
            canReviewDeposits = true,
            canReviewCashWithdrawals = true,
            canViewHistory = true,
            canUseDirectTransfer = false,
            canManageRedeemCodes = true,
            canViewDirectTransferReports = false,
            canAccessAdminCommission = true,
            sections = listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.REDEEM_CODES,
                FinanceSection.ADMIN_COMMISSION
            )
        )

        AccountRole.MONITOR -> FinanceRoleAccess(
            canOpenCashCredit = true,
            canReviewDeposits = true,
            canReviewCashWithdrawals = true,
            canViewHistory = true,
            canUseDirectTransfer = false,
            canManageRedeemCodes = false,
            canViewDirectTransferReports = false,
            canAccessAdminCommission = false,
            sections = listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY
            )
        )

        else -> FinanceRoleAccess(
            canOpenCashCredit = false,
            canReviewDeposits = false,
            canReviewCashWithdrawals = false,
            canViewHistory = false,
            canUseDirectTransfer = false,
            canManageRedeemCodes = false,
            canViewDirectTransferReports = false,
            canAccessAdminCommission = false,
            sections = emptyList()
        )
    }
}
