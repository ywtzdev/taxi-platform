package com.christayza.pickuptaxi.feature.reports.domain

enum class ReportRangePreset {
    DAY,
    WEEK,
    MONTH,
    THREE_MONTHS,
    SIX_MONTHS,
    YEAR,
    ALL_TIME,
    CUSTOM
}

data class ReportMetric(
    val count: Int = 0,
    val total: Long = 0L
)

data class WithdrawalReportMetrics(
    val requested: ReportMetric = ReportMetric(),
    val approved: ReportMetric = ReportMetric(),
    val pending: ReportMetric = ReportMetric(),
    val rejected: ReportMetric = ReportMetric()
)

data class RedeemReportMetrics(
    val generated: ReportMetric = ReportMetric(),
    val usedCodes: ReportMetric = ReportMetric(),
    val unusedCodes: ReportMetric = ReportMetric(),
    val actualWalletInflow: ReportMetric = ReportMetric()
)

data class CommissionReportMetrics(
    val appEarned: Long = 0L,
    val adminEarned: Long = 0L,
    val adminCleared: Long = 0L,
    val adminPendingClear: Long = 0L,
    val adminOutstandingCurrent: Long = 0L
) {
    /** Combined App debit and Admin accrual in the selected report period. */
    val grossGenerated: Long get() = appEarned + adminEarned

    /**
     * Backend reportAccounting treats App debit and Admin accrual separately.
     * Keep retained income aligned with that existing server report contract.
     * This presentation change does not mutate any wallet or settlement.
     */
    val retainedBusinessIncome: Long get() = appEarned
    val periodAdminMovement: Long get() = adminEarned - adminCleared
    val adminAfterPendingPayout: Long get() =
        (adminOutstandingCurrent - adminPendingClear).coerceAtLeast(0L)
}

data class WalletFlowMetrics(
    val kpayDeposits: ReportMetric = ReportMetric(),
    val redeemInflow: ReportMetric = ReportMetric(),
    val cashWithdrawals: ReportMetric = ReportMetric()
) {
    val totalInflow: Long get() = kpayDeposits.total + redeemInflow.total
    val totalOutflow: Long get() = cashWithdrawals.total
    val netFundingMovement: Long get() = totalInflow - totalOutflow
}

data class OrderReportMetrics(
    val createdOrders: Int = 0,
    val cancelledOrders: Int = 0,
    val completedTrips: Int = 0,
    val appTrips: Int = 0,
    val manualTrips: Int = 0
)

data class ReportRankRow(
    val key: String,
    val name: String,
    val secondary: String = "",
    val total: Int = 0,
    val appCount: Int = 0,
    val manualCount: Int = 0,
    val amount: Long = 0L
)

data class ReportTimelineRow(
    val key: String,
    val label: String,
    val walletIn: Long = 0L,
    val walletOut: Long = 0L,
    val appCommission: Long = 0L,
    val adminCommission: Long = 0L,
    val orders: Int = 0,
    val trips: Int = 0
)

data class DirectTransferReportMetrics(
    val deposits: ReportMetric = ReportMetric(),
    val withdrawals: ReportMetric = ReportMetric()
)

data class ComprehensiveReport(
    val startAt: Long = 0L,
    val endAt: Long = 0L,
    val generatedAt: Long = 0L,
    val walletFlow: WalletFlowMetrics = WalletFlowMetrics(),
    val depositPending: ReportMetric = ReportMetric(),
    val depositRejected: ReportMetric = ReportMetric(),
    val withdrawals: WithdrawalReportMetrics = WithdrawalReportMetrics(),
    val redeems: RedeemReportMetrics = RedeemReportMetrics(),
    val commissions: CommissionReportMetrics = CommissionReportMetrics(),
    val orders: OrderReportMetrics = OrderReportMetrics(),
    val topOrderCreators: List<ReportRankRow> = emptyList(),
    val topAllTripDrivers: List<ReportRankRow> = emptyList(),
    val topAppOrderDrivers: List<ReportRankRow> = emptyList(),
    val appOrderDrivers: List<ReportRankRow> = emptyList(),
    val timeline: List<ReportTimelineRow> = emptyList(),
    val directTransfers: DirectTransferReportMetrics? = null
)

enum class ReportDetailCategory(val wireName: String) {
    DEPOSITS("DEPOSITS"),
    WITHDRAWALS("WITHDRAWALS"),
    REDEEM_CODES("REDEEM_CODES"),
    REDEEM_USAGE("REDEEM_USAGE"),
    APP_COMMISSION("APP_COMMISSION"),
    ADMIN_COMMISSION_EARNED("ADMIN_COMMISSION_EARNED"),
    ADMIN_COMMISSION_CLEARED("ADMIN_COMMISSION_CLEARED"),
    DIRECT_TRANSFERS("DIRECT_TRANSFERS")
}

data class ReportDetailRow(
    val id: String,
    val title: String,
    val subtitle: String,
    val amount: Long,
    val direction: String,
    val status: String,
    val timestamp: Long,
    val imageUrl: String = "",
    val note: String = ""
)

data class ReportDetailPage(
    val rows: List<ReportDetailRow> = emptyList(),
    val nextCursor: String = "",
    val hasMore: Boolean = false,
    val totalCount: Int = 0
)
