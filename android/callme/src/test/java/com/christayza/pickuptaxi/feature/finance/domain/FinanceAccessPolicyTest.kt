package com.christayza.pickuptaxi.feature.finance.domain

import com.taxi.core.models.TopUpRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class FinanceAccessPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    @Test
    fun `super admin gets all finance sections`() {
        val access = FinanceAccessPolicy.forRole("Super Admin")
        assertTrue(access.canUseDirectTransfer)
        assertTrue(access.canManageRedeemCodes)
        assertTrue(access.canViewDirectTransferReports)
        assertFalse(access.canAccessAdminCommission)
        assertEquals(
            listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.DIRECT_TRANSFER,
                FinanceSection.REDEEM_CODES
            ),
            access.sections
        )
    }

    @Test
    fun `admin gets approvals history and redeem only`() {
        val access = FinanceAccessPolicy.forRole("Admin")
        assertFalse(access.canUseDirectTransfer)
        assertTrue(access.canManageRedeemCodes)
        assertFalse(access.canViewDirectTransferReports)
        assertTrue(access.canAccessAdminCommission)
        assertEquals(
            listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.REDEEM_CODES,
                FinanceSection.ADMIN_COMMISSION
            ),
            access.sections
        )
    }

    @Test
    fun `monitor gets approvals and history only`() {
        val access = FinanceAccessPolicy.forRole("Monitor")
        assertTrue(access.canReviewDeposits)
        assertTrue(access.canReviewCashWithdrawals)
        assertFalse(access.canUseDirectTransfer)
        assertFalse(access.canManageRedeemCodes)
        assertFalse(access.canAccessAdminCommission)
        assertEquals(
            listOf(FinanceSection.APPROVALS, FinanceSection.HISTORY),
            access.sections
        )
    }

    @Test
    fun `normal history always excludes direct transfers`() {
        val normal = TopUpRecord(id = "normal", paymentMethod = "KBZPay", status = "completed")
        val legacyDirect = TopUpRecord(id = "legacy", paymentMethod = "SuperAdmin - KBZPay (Driver Deposit)", status = "completed")
        val namedDirect = TopUpRecord(id = "named", paymentMethod = "Direct Transfer", status = "completed")

        assertEquals(listOf(normal), FinanceRecordClassifier.normalHistory(listOf(normal, legacyDirect, namedDirect)))
        assertEquals(
            setOf("legacy", "named"),
            FinanceRecordClassifier.directTransferHistory(listOf(normal, legacyDirect, namedDirect)).map { it.id }.toSet()
        )
    }
}
