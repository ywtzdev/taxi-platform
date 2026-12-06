package com.chris.mingalarpar

import com.chris.mingalarpar.utils.CommissionRules
import org.junit.Assert.assertEquals
import org.junit.Test

class CommissionRulesTest {
    @Test
    fun manualTripDeductsAppAndAdminCommission() {
        assertEquals(500, CommissionRules.slipCreatorCommission(true, true, 500, 0, 0))
        assertEquals(800, CommissionRules.driverWalletDeduction(300, true, true, 500, 0, 0))
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(true, true, 0, 0))
    }

    @Test
    fun driverPresetIsDeductedAndCreditedToCreatorCashWallet() {
        assertEquals(1_000, CommissionRules.slipCreatorCommission(false, false, 0, 1_000, 0))
        assertEquals(1_300, CommissionRules.driverWalletDeduction(300, false, false, 0, 1_000, 0))
        assertEquals(1_000, CommissionRules.cashWalletCreatorCredit(false, false, 1_000, 0))
    }

    @Test
    fun customCommissionIsShownButNeverDeductedOrCashCredited() {
        assertEquals(5_000, CommissionRules.slipCreatorCommission(false, false, 0, 0, 5_000))
        assertEquals(300, CommissionRules.driverWalletDeduction(300, false, false, 0, 0, 5_000))
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(false, false, 0, 5_000))
    }

    @Test
    fun mingalarparPresetsMatchServerSettlementRules() {
        assertEquals(1_000, CommissionRules.cashWalletCreatorCredit(false, false, 1_000, 0))
        assertEquals(2_000, CommissionRules.cashWalletCreatorCredit(false, false, 2_000, 0))
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(false, false, 500, 0))
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(false, false, 1_500, 0))
    }
}
