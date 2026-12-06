package com.christayza.pickuptaxi.ui.screens.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.feature.reports.domain.ComprehensiveReport
import com.christayza.pickuptaxi.feature.reports.domain.ReportDetailCategory

@Composable
internal fun OverviewReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    ReportSectionTitle(
        "ငွေကြေးအနှစ်ချုပ်",
        "Wallet funding နှင့် လုပ်ငန်းအမြတ်ကို မရောထွေးဘဲ ခွဲပြထားသည်"
    )
    ReportMetricRow(
        "Wallet ငွေဝင်စုစုပေါင်း",
        report.walletFlow.kpayDeposits.copy(
            count = report.walletFlow.kpayDeposits.count + report.walletFlow.redeemInflow.count,
            total = report.walletFlow.totalInflow
        ),
        "Cash Wallet ထုတ်ပေးငွေ",
        report.walletFlow.cashWithdrawals,
        leftDetails = { open(ReportDetailCategory.DEPOSITS) },
        rightDetails = { open(ReportDetailCategory.WITHDRAWALS) }
    )
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportMetricCard(
            "Wallet Net Movement",
            report.walletFlow.netFundingMovement,
            modifier = Modifier.weight(1f),
            amountColor = if (report.walletFlow.netFundingMovement >= 0) Color(0xFF2E7D32) else Color.Red,
            note = "Deposit + Redeem − Cash payout"
        )
        ReportMetricCard(
            "လုပ်ငန်း App Commission ဝင်ငွေ",
            report.commissions.retainedBusinessIncome,
            modifier = Modifier.weight(1f),
            amountColor = if (report.commissions.retainedBusinessIncome >= 0) Color(0xFF1565C0) else Color.Red,
            note = "Actual App Commission debit; Admin accrual is separate"
        )
    }

    ReportSectionTitle("Commission အနှစ်ချုပ်")
    ReportMetricRow(
        "App Commission",
        com.christayza.pickuptaxi.feature.reports.domain.ReportMetric(total = report.commissions.appEarned),
        "Admin Commission Earned",
        com.christayza.pickuptaxi.feature.reports.domain.ReportMetric(total = report.commissions.adminEarned),
        leftColor = Color(0xFF1565C0),
        rightColor = Color(0xFF6A1B9A),
        leftDetails = { open(ReportDetailCategory.APP_COMMISSION) },
        rightDetails = { open(ReportDetailCategory.ADMIN_COMMISSION_EARNED) }
    )
    Spacer(Modifier.height(8.dp))
    ReportMetricRow(
        "Admin ထုတ်ပေးပြီး",
        com.christayza.pickuptaxi.feature.reports.domain.ReportMetric(total = report.commissions.adminCleared),
        "Admin လက်ရှိလက်ကျန်",
        com.christayza.pickuptaxi.feature.reports.domain.ReportMetric(total = report.commissions.adminOutstandingCurrent),
        leftColor = Color(0xFFC62828),
        rightColor = Color(0xFFEF6C00),
        leftDetails = { open(ReportDetailCategory.ADMIN_COMMISSION_CLEARED) }
    )

    AccountingNotice()
    TimelineSection(report.timeline)
}

@Composable
internal fun MoneyFlowReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    ReportSectionTitle("ငွေဝင်", "Completed/Approved ဖြစ်ပြီးသားငွေကိုသာ ငွေဝင် total ထဲထည့်ထားသည်")
    ReportMetricRow(
        "KPay / Deposit",
        report.walletFlow.kpayDeposits,
        "Redeem အသုံးပြုငွေဝင်",
        report.walletFlow.redeemInflow,
        leftDetails = { open(ReportDetailCategory.DEPOSITS) },
        rightDetails = { open(ReportDetailCategory.REDEEM_USAGE) }
    )
    Spacer(Modifier.height(8.dp))
    ReportMetricRow(
        "Deposit Pending",
        report.depositPending,
        "Deposit Rejected",
        report.depositRejected,
        leftColor = Color(0xFFEF6C00),
        rightColor = Color(0xFFC62828),
        leftDetails = { open(ReportDetailCategory.DEPOSITS) },
        rightDetails = { open(ReportDetailCategory.DEPOSITS) }
    )

    ReportSectionTitle("ငွေထွက်", "Approve ပြီး KPay ဖြင့်တကယ်ထုတ်ပေးထားသော Cash Wallet withdrawal")
    ReportMetricRow(
        "Withdrawal Approved",
        report.withdrawals.approved,
        "Withdrawal Pending",
        report.withdrawals.pending,
        leftColor = Color(0xFFC62828),
        rightColor = Color(0xFFEF6C00),
        leftDetails = { open(ReportDetailCategory.WITHDRAWALS) },
        rightDetails = { open(ReportDetailCategory.WITHDRAWALS) }
    )
    Spacer(Modifier.height(8.dp))
    ReportMetricRow(
        "Withdrawal Requested",
        report.withdrawals.requested,
        "Withdrawal Rejected",
        report.withdrawals.rejected,
        leftColor = Color(0xFF455A64),
        rightColor = Color(0xFFC62828),
        leftDetails = { open(ReportDetailCategory.WITHDRAWALS) },
        rightDetails = { open(ReportDetailCategory.WITHDRAWALS) }
    )
}

@Composable
internal fun CommissionReportTab(report: ComprehensiveReport) {
    // Report-only view requested for operations: no drill-down/detail buttons.
    ReportSectionTitle("Commission Report")

    ReportMetricCard(
        "App Commission",
        report.commissions.appEarned,
        amountColor = Color(0xFF1565C0),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))

    ReportMetricCard(
        "Admin Commission",
        report.commissions.adminEarned,
        amountColor = Color(0xFF6A1B9A),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))

    ReportMetricCard(
        "Admin Commission ထုတ်ရန် Pending",
        report.commissions.adminPendingClear,
        amountColor = Color(0xFFEF6C00),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))

    ReportMetricCard(
        "Pending ထုတ်ပြီးနောက် Admin Commission လက်ကျန်",
        report.commissions.adminAfterPendingPayout,
        amountColor = Color(0xFF2E7D32),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun RedeemReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    ReportSectionTitle("Redeem Code Report")
    ReportMetricRow(
        "ထုတ်ပေးထားသော Codes",
        report.redeems.generated,
        "အသုံးပြုပြီး Codes",
        report.redeems.usedCodes,
        leftColor = Color(0xFF6A1B9A),
        rightColor = Color(0xFF2E7D32),
        leftDetails = { open(ReportDetailCategory.REDEEM_CODES) },
        rightDetails = { open(ReportDetailCategory.REDEEM_CODES) }
    )
    Spacer(Modifier.height(8.dp))
    ReportMetricRow(
        "မသုံးရသေးသော Codes",
        report.redeems.unusedCodes,
        "တကယ် Wallet ထဲဝင်ငွေ",
        report.redeems.actualWalletInflow,
        leftColor = Color(0xFFEF6C00),
        rightColor = Color(0xFF2E7D32),
        leftDetails = { open(ReportDetailCategory.REDEEM_CODES) },
        rightDetails = { open(ReportDetailCategory.REDEEM_USAGE) }
    )
}

@Composable
internal fun RankingReportTab(report: ComprehensiveReport) {
    ReportSectionTitle("Order / Trip အနှစ်ချုပ်")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportCountCard("Order တင်ထားမှု", report.orders.createdOrders, Modifier.weight(1f), note = "App orders")
        ReportCountCard("ပြီးဆုံး Trips", report.orders.completedTrips, Modifier.weight(1f), note = "App + Manual")
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportCountCard("App Trips", report.orders.appTrips, Modifier.weight(1f))
        ReportCountCard("Manual Trips", report.orders.manualTrips, Modifier.weight(1f))
    }
    RankingSection("Order အများဆုံးတင်သူ ၅ ယောက်", report.topOrderCreators, "CREATORS")
    RankingSection("App ဖြင့် မောင်းနှင်မှုအများဆုံး ၅ ယောက် (App + Manual)", report.topAllTripDrivers, "ALL_TRIPS")
    RankingSection("App Order အများဆုံးယူသူ ၅ ယောက်", report.topAppOrderDrivers, "APP_ORDERS")
    RankingSection(
        "ယာဉ်မောင်းတစ်ဦးချင်း App Order ကြောင်းရေ",
        report.appOrderDrivers,
        "APP_ORDERS_ALL"
    )
}

@Composable
internal fun DirectTransferReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    val direct = report.directTransfers
    ReportSectionTitle("SuperAdmin တိုက်ရိုက်လွှဲရန် Report", "ပုံမှန် Finance Report နှင့် Profit တွက်ချက်မှုမှ လုံးဝခွဲထားသည်")
    if (direct == null) {
        Text("SuperAdmin သာကြည့်ရှုနိုင်ပါသည်", color = Color.Red)
        return
    }
    ReportMetricRow(
        "Driver Wallet Deposit",
        direct.deposits,
        "Driver Wallet Withdraw",
        direct.withdrawals,
        leftDetails = { open(ReportDetailCategory.DIRECT_TRANSFERS) },
        rightDetails = { open(ReportDetailCategory.DIRECT_TRANSFERS) }
    )
}

@Composable
private fun AccountingNotice() {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("Accounting မှတ်ချက်", fontWeight = FontWeight.Bold, color = Color(0xFF0D47A1))
            Text(
                "KPay/Deposit/Redeem သည် User Wallet funding ဖြစ်ပြီး အမြတ်မဟုတ်ပါ။ " +
                    "လက်ရှိ Production မှာ Admin Commission ကို TripRecord.appCommission မှ payable အဖြစ်ခွဲထားသဖြင့် " +
                    "App Commission နှင့် Admin Commission ကို နှစ်ခါမပေါင်းပါ။ Net retained သည် Actual App Commission debit; Admin accrual is separate ဖြစ်သည်။",
                fontSize = 11.sp,
                color = Color(0xFF37474F)
            )
        }
    }
}
