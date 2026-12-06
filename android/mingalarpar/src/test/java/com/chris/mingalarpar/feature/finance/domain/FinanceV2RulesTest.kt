package com.chris.mingalarpar.feature.finance.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.feature.finance.domain.AdminCommissionApprover
import com.taxi.core.feature.finance.domain.AdminCommissionClearRequest
import com.taxi.core.feature.finance.domain.AdminCommissionRequestStatus
import com.taxi.core.feature.finance.domain.AdminCommissionRules
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRequest
import com.taxi.core.feature.finance.domain.CashWithdrawalRules
import com.taxi.core.feature.finance.domain.CashWithdrawalStatus
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class FinanceV2RulesTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun `cash withdrawal requires valid balance amount and kpay number`() {
        val valid = CashWithdrawalDraft(
            requesterName = "Driver One",
            requesterUserId = "U001",
            requesterPhone = "09123456789",
            amountText = "150000",
            kpayNumber = "09123456789"
        )
        assertTrue(CashWithdrawalRules.validateDraft(valid, cashWalletBalance = 300000).isValid)
        assertFalse(CashWithdrawalRules.validateDraft(valid.copy(amountText = "300001"), 300000).isValid)
        assertFalse(CashWithdrawalRules.validateDraft(valid.copy(kpayNumber = "12345"), 300000).isValid)
    }

    @Test
    fun `cash withdrawal approve requires payout attachment`() {
        val request = CashWithdrawalRequest(
            id = "withdraw-1",
            requesterName = "Driver One",
            requesterUserId = "U001",
            requesterPhone = "09123456789",
            amount = 10000,
            kpayNumber = "09123456789",
            status = CashWithdrawalStatus.PENDING,
            requestedAt = 1L
        )
        assertFalse(CashWithdrawalRules.canApprove(request, ""))
        assertTrue(CashWithdrawalRules.canApprove(request, "content://payout.jpg"))
        assertTrue(CashWithdrawalRules.canReject(request))
        assertFalse(CashWithdrawalRules.canApprove(request.copy(status = CashWithdrawalStatus.APPROVED), "content://payout.jpg"))
    }

    @Test
    fun `admin commission completes only after every snapshotted admin approves`() {
        val request = AdminCommissionClearRequest(
            id = "clear-1",
            amount = 150000,
            requestedById = "A1",
            requestedByName = "Admin One",
            requestedAt = 1L,
            status = AdminCommissionRequestStatus.PENDING_APPROVAL,
            approvers = listOf(
                AdminCommissionApprover("A1", "Admin One", false),
                AdminCommissionApprover("A2", "Admin Two", false),
                AdminCommissionApprover("A3", "Admin Three", false),
                AdminCommissionApprover("A4", "Admin Four", false)
            )
        )

        val afterOne = AdminCommissionRules.approve(request, "A1", completedAt = 10L)
        assertEquals(AdminCommissionRequestStatus.PENDING_APPROVAL, afterOne.status)
        assertEquals(1, AdminCommissionRules.approvalCount(afterOne))

        val afterTwo = AdminCommissionRules.approve(afterOne, "A2", completedAt = 20L)
        val afterThree = AdminCommissionRules.approve(afterTwo, "A3", completedAt = 30L)
        val afterFour = AdminCommissionRules.approve(afterThree, "A4", completedAt = 40L)
        assertEquals(AdminCommissionRequestStatus.COMPLETED, afterFour.status)
        assertEquals(40L, afterFour.completedAt)
        assertEquals(4, AdminCommissionRules.approvalCount(afterFour))
    }

    @Test
    fun `admin commission supports partial clear amount`() {
        assertTrue(AdminCommissionRules.validateClearAmount("150000", availableBalance = 300000).isValid)
        assertFalse(AdminCommissionRules.validateClearAmount("300001", availableBalance = 300000).isValid)
        assertFalse(AdminCommissionRules.validateClearAmount("0", availableBalance = 300000).isValid)
    }
}
