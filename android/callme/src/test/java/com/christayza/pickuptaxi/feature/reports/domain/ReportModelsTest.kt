package com.christayza.pickuptaxi.feature.reports.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ReportModelsTest {
    @Test
    fun walletFlowSeparatesFundingFromCommissionIncome() {
        val flow = WalletFlowMetrics(
            kpayDeposits = ReportMetric(2, 10_000),
            redeemInflow = ReportMetric(1, 3_000),
            cashWithdrawals = ReportMetric(1, 4_000)
        )
        assertEquals(13_000, flow.totalInflow)
        assertEquals(4_000, flow.totalOutflow)
        assertEquals(9_000, flow.netFundingMovement)
    }

    @Test
    fun adminCommissionRemainsPayableWhileAppCommissionIsRetained() {
        val metrics = CommissionReportMetrics(
            appEarned = 1_200,
            adminEarned = 600,
            adminCleared = 500,
            adminPendingClear = 250,
            adminOutstandingCurrent = 700
        )
        assertEquals(1_800, metrics.grossGenerated)
        assertEquals(1_200, metrics.retainedBusinessIncome)
        assertEquals(100, metrics.periodAdminMovement)
        assertEquals(450, metrics.adminAfterPendingPayout)
    }
}
