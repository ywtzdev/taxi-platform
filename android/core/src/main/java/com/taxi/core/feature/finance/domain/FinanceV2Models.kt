package com.taxi.core.feature.finance.domain

import com.taxi.core.brand.Brand

/**
 * App models for the V39 finance workflow (withdrawals, transfers, admin commission).
 */
enum class CashWithdrawalStatus {
    PENDING,
    APPROVED,
    REJECTED
}

data class CashWithdrawalDraft(
    val requesterName: String,
    val requesterUserId: String,
    val requesterPhone: String,
    val amountText: String,
    val kpayNumber: String
)

data class CashWithdrawalRequest(
    val id: String,
    val requesterName: String,
    val requesterUserId: String,
    val requesterPhone: String,
    val amount: Int,
    val kpayNumber: String,
    val status: CashWithdrawalStatus,
    val requestedAt: Long,
    val payoutSlipUrl: String = "",
    val processedByName: String = "",
    val processedAt: Long = 0L
)

data class FinanceValidation(
    val isValid: Boolean,
    val message: String = ""
)

object CashWithdrawalRules {
    private val kpayPattern = Regex("^09\\d{7,9}$")

    fun validateDraft(draft: CashWithdrawalDraft, cashWalletBalance: Int): FinanceValidation {
        if (draft.requesterName.isBlank()) return FinanceValidation(false, "အသုံးပြုသူအမည် မပြည့်စုံပါ")
        if (draft.requesterUserId.isBlank()) return FinanceValidation(false, "User ID မပြည့်စုံပါ")
        if (draft.requesterPhone.isBlank()) return FinanceValidation(false, "ဖုန်းနံပါတ် မပြည့်စုံပါ")

        val amount = draft.amountText.toIntOrNull()
            ?: return FinanceValidation(false, "ငွေပမာဏကို မှန်ကန်စွာထည့်ပါ")
        if (amount <= 0) return FinanceValidation(false, "ငွေပမာဏသည် 0 ထက်ကြီးရမည်")
        if (amount > cashWalletBalance) return FinanceValidation(false, Brand.config.strings.insufficientWithdrawalBalance)

        val normalizedKpay = draft.kpayNumber.filter(Char::isDigit)
        if (!kpayPattern.matches(normalizedKpay)) {
            return FinanceValidation(false, Brand.config.strings.invalidWithdrawalPhoneNumber)
        }
        return FinanceValidation(true)
    }

    fun canAttachPayout(request: CashWithdrawalRequest): Boolean =
        request.status == CashWithdrawalStatus.PENDING

    fun canApprove(request: CashWithdrawalRequest, payoutAttachment: String): Boolean =
        request.status == CashWithdrawalStatus.PENDING && payoutAttachment.isNotBlank()

    fun canReject(request: CashWithdrawalRequest): Boolean =
        request.status == CashWithdrawalStatus.PENDING
}

enum class AdminCommissionRequestStatus {
    PENDING_APPROVAL,
    COMPLETED,
    CANCELLED
}

data class AdminCommissionApprover(
    val userId: String,
    val name: String,
    val approved: Boolean
)

data class AdminCommissionAccount(
    val availableBalance: Int = 0,
    val lifetimeEarned: Int = 0,
    val lifetimeCleared: Int = 0,
    val updatedAt: Long = 0L
)

data class AdminCommissionClearRequest(
    val id: String,
    val amount: Int,
    val requestedById: String,
    val requestedByName: String,
    val requestedAt: Long,
    val status: AdminCommissionRequestStatus,
    val approvers: List<AdminCommissionApprover>,
    val completedAt: Long = 0L
)

data class AdminCommissionDashboard(
    val account: AdminCommissionAccount = AdminCommissionAccount(),
    val requests: List<AdminCommissionClearRequest> = emptyList()
)

object AdminCommissionRules {
    fun validateClearAmount(amountText: String, availableBalance: Int): FinanceValidation {
        val amount = amountText.toIntOrNull()
            ?: return FinanceValidation(false, "ထုတ်မည့်ငွေပမာဏကို မှန်ကန်စွာထည့်ပါ")
        if (amount <= 0) return FinanceValidation(false, "ငွေပမာဏသည် 0 ထက်ကြီးရမည်")
        if (amount > availableBalance) return FinanceValidation(false, "Admin Commission လက်ကျန်ထက် မကျော်ရပါ")
        return FinanceValidation(true)
    }

    fun approvalCount(request: AdminCommissionClearRequest): Int =
        request.approvers.count { it.approved }

    fun requiredApprovalCount(request: AdminCommissionClearRequest): Int =
        request.approvers.size

    fun hasApproved(request: AdminCommissionClearRequest, adminUserId: String): Boolean =
        request.approvers.any { it.userId == adminUserId && it.approved }

    fun canApprove(request: AdminCommissionClearRequest, adminUserId: String): Boolean =
        request.status == AdminCommissionRequestStatus.PENDING_APPROVAL &&
            request.approvers.any { it.userId == adminUserId && !it.approved }

    /** Pure state transition used by unit tests and later backend parity tests. */
    fun approve(
        request: AdminCommissionClearRequest,
        adminUserId: String,
        completedAt: Long
    ): AdminCommissionClearRequest {
        if (!canApprove(request, adminUserId)) return request
        val updatedApprovers = request.approvers.map { approver ->
            if (approver.userId == adminUserId) approver.copy(approved = true) else approver
        }
        val allApproved = updatedApprovers.isNotEmpty() && updatedApprovers.all { it.approved }
        return request.copy(
            approvers = updatedApprovers,
            status = if (allApproved) AdminCommissionRequestStatus.COMPLETED else request.status,
            completedAt = if (allApproved) completedAt else request.completedAt
        )
    }
}
