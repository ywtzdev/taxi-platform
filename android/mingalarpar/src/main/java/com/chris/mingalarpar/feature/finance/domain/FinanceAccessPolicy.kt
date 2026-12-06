package com.chris.mingalarpar.feature.finance.domain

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
    COIN_REDEEMABLE,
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
    /**
     * Identity-aware finance access. Legacy SuperAdmin has the exact Admin role,
     * so the shadow capability must be bound to its non-visible user ID (0000)
     * rather than to a distinguishable UI role.
     */
    fun forAccount(rawRole: String?, rawUserId: String?): FinanceRoleAccess {
        val base = forRole(rawRole)
        // Operational direct wallet adjustment is intentionally available to
        // SuperAdmin/Admin/Monitor. Report access remains on the pre-existing
        // shadow-SuperAdmin boundary and is not broadened by this feature.
        val role = AccountRole.fromWire(rawRole)
        val directAdjustmentAllowed = role == AccountRole.SUPER_ADMIN ||
            role == AccountRole.ADMIN || role == AccountRole.MONITOR
        val directReportAllowed = role == AccountRole.ADMIN && rawUserId.orEmpty().trim() == "0000"
        val withoutDirect = base.sections.filterNot { it == FinanceSection.DIRECT_TRANSFER }
        val sections = if (directAdjustmentAllowed) {
            val historyIndex = withoutDirect.indexOf(FinanceSection.HISTORY)
            withoutDirect.toMutableList().apply {
                add((historyIndex + 1).coerceAtLeast(0), FinanceSection.DIRECT_TRANSFER)
            }
        } else {
            withoutDirect
        }
        return base.copy(
            canUseDirectTransfer = directAdjustmentAllowed,
            canViewDirectTransferReports = directReportAllowed,
            sections = sections
        )
    }

    fun forRole(rawRole: String?): FinanceRoleAccess = when (AccountRole.fromWire(rawRole)) {
        AccountRole.SUPER_ADMIN -> FinanceRoleAccess(
            canOpenCashCredit = true,
            canReviewDeposits = true,
            canReviewCashWithdrawals = true,
            canViewHistory = true,
            canUseDirectTransfer = false,
            canManageRedeemCodes = true,
            canViewDirectTransferReports = true,
            canAccessAdminCommission = false,
            sections = listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.REDEEM_CODES,
                FinanceSection.COIN_REDEEMABLE
            )
        )

        AccountRole.ADMIN -> FinanceRoleAccess(
            canOpenCashCredit = true,
            canReviewDeposits = true,
            canReviewCashWithdrawals = true,
            canViewHistory = true,
            canUseDirectTransfer = false,
            canManageRedeemCodes = true,
            canViewDirectTransferReports = true,
            canAccessAdminCommission = true,
            sections = listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.REDEEM_CODES,
                FinanceSection.COIN_REDEEMABLE,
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
