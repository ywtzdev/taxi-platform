package com.christayza.pickuptaxi

import com.christayza.pickuptaxi.utils.CommissionRules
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
        assertEquals(500, CommissionRules.slipCreatorCommission(false, false, 0, 1_000, 0))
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
    fun twoThousandIsNotACashWalletPreset() {
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(false, false, 2_000, 0))
    }

    @Test
    fun hiddenDefault500FinanceAndSlipMatrix() {
        val appCommission = 500

        assertEquals(0, CommissionRules.slipCreatorCommission(false, false, 0, 500, 0))
        assertEquals(1_000, CommissionRules.driverWalletDeduction(appCommission, false, false, 0, 500, 0))
        assertEquals(500, CommissionRules.cashWalletCreatorCredit(false, false, 500, 0))

        assertEquals(500, CommissionRules.slipCreatorCommission(false, false, 0, 1_000, 0))
        assertEquals(1_500, CommissionRules.driverWalletDeduction(appCommission, false, false, 0, 1_000, 0))
        assertEquals(1_000, CommissionRules.cashWalletCreatorCredit(false, false, 1_000, 0))

        assertEquals(1_000, CommissionRules.slipCreatorCommission(false, false, 0, 1_500, 0))
        assertEquals(2_000, CommissionRules.driverWalletDeduction(appCommission, false, false, 0, 1_500, 0))
        assertEquals(1_500, CommissionRules.cashWalletCreatorCredit(false, false, 1_500, 0))
    }

}
