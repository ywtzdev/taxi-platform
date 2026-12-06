package com.chris.mingalarpar.feature.finance.domain

import com.taxi.core.models.TopUpRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class FinanceAccessPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    @Test
    fun `legacy super admin gets exactly the admin permission surface`() {
        assertEquals(
            FinanceAccessPolicy.forRole("Admin"),
            FinanceAccessPolicy.forRole("Super Admin")
        )
    }

    @Test
    fun `admin gets approvals history and redeem only`() {
        val access = FinanceAccessPolicy.forRole("Admin")
        assertFalse(access.canUseDirectTransfer)
        assertTrue(access.canManageRedeemCodes)
        assertTrue(access.canViewDirectTransferReports)
        assertTrue(access.canAccessAdminCommission)
        assertEquals(
            listOf(
                FinanceSection.APPROVALS,
                FinanceSection.HISTORY,
                FinanceSection.REDEEM_CODES,
                FinanceSection.COIN_REDEEMABLE,
                FinanceSection.ADMIN_COMMISSION
            ),
            access.sections
        )
    }

    @Test
    fun `super admin admin and monitor accounts can use direct wallet adjustment`() {
        val shadow = FinanceAccessPolicy.forAccount("AdminRole", "0000")
        val ordinaryAdmin = FinanceAccessPolicy.forAccount("Admin", "0001")
        val monitor = FinanceAccessPolicy.forAccount("Monitor", "0144")

        assertTrue(shadow.canUseDirectTransfer)
        assertTrue(ordinaryAdmin.canUseDirectTransfer)
        assertTrue(monitor.canUseDirectTransfer)
        assertTrue(shadow.sections.contains(FinanceSection.DIRECT_TRANSFER))
        assertTrue(ordinaryAdmin.sections.contains(FinanceSection.DIRECT_TRANSFER))
        assertTrue(monitor.sections.contains(FinanceSection.DIRECT_TRANSFER))
        // Direct reports were not requested to broaden.
        assertTrue(shadow.canViewDirectTransferReports)
        assertFalse(ordinaryAdmin.canViewDirectTransferReports)
        assertFalse(monitor.canViewDirectTransferReports)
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
    fun `normal history includes both direct deposit and direct withdrawal`() {
        val normal = TopUpRecord(id = "normal", paymentMethod = "KBZPay", status = "completed")
        val legacyDirect = TopUpRecord(id = "legacy", paymentMethod = "SuperAdmin - KBZPay (Driver Deposit)", status = "completed", type = "direct_deposit")
        val namedDirect = TopUpRecord(id = "named", paymentMethod = "Direct Transfer • Withdraw", status = "completed", type = "direct_withdrawal")

        assertEquals(listOf(normal, legacyDirect, namedDirect), FinanceRecordClassifier.normalHistory(listOf(normal, legacyDirect, namedDirect)))
        assertEquals(
            setOf("legacy", "named"),
            FinanceRecordClassifier.directTransferHistory(listOf(normal, legacyDirect, namedDirect)).map { it.id }.toSet()
        )
    }
}
