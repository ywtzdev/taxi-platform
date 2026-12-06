package com.chris.mingalarpar.ui.screens.reports
import com.chris.mingalarpar.ui.theme.MPBrand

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
import com.chris.mingalarpar.feature.reports.domain.ComprehensiveReport
import com.chris.mingalarpar.feature.reports.domain.ReportDetailCategory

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
        "Wallet ငွေထုတ်ပေးငွေ",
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
            amountColor = if (report.walletFlow.netFundingMovement >= 0) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger,
            note = "Deposit + Redeem − Cash payout"
        )
        ReportMetricCard(
            "Admin liability နုတ်ပြီးကျန်",
            report.commissions.retainedBusinessIncome,
            modifier = Modifier.weight(1f),
            amountColor = if (report.commissions.retainedBusinessIncome >= 0) MPBrand.Red else com.chris.mingalarpar.ui.theme.MPBrand.Danger,
            note = "App Commission − Admin payable allocation"
        )
    }

    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Commission Summary", "ကော်မရှင် အနှစ်ချုပ်"))
    ReportMetricRow(
        "App Commission",
        com.chris.mingalarpar.feature.reports.domain.ReportMetric(total = report.commissions.appEarned),
        "Admin Commission Earned",
        com.chris.mingalarpar.feature.reports.domain.ReportMetric(total = report.commissions.adminEarned),
        leftColor = MPBrand.Red,
        rightColor = Color(0xFF6A1B9A),
        leftDetails = { open(ReportDetailCategory.APP_COMMISSION) },
        rightDetails = { open(ReportDetailCategory.ADMIN_COMMISSION_EARNED) }
    )
    Spacer(Modifier.height(8.dp))
    ReportMetricRow(
        "Admin ထုတ်ပေးပြီး",
        com.chris.mingalarpar.feature.reports.domain.ReportMetric(total = report.commissions.adminCleared),
        "Admin လက်ရှိလက်ကျန်",
        com.chris.mingalarpar.feature.reports.domain.ReportMetric(total = report.commissions.adminOutstandingCurrent),
        leftColor = com.chris.mingalarpar.ui.theme.MPBrand.Red,
        rightColor = Color(0xFFEF6C00),
        leftDetails = { open(ReportDetailCategory.ADMIN_COMMISSION_CLEARED) }
    )

    AccountingNotice()
    TimelineSection(report.timeline)
}

@Composable
internal fun MoneyFlowReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Income", "ငွေဝင်"), com.chris.mingalarpar.utils.AppText.t("Only completed/approved amounts are included in the income total.", "ပြီးဆုံး/အတည်ပြုပြီးသော ငွေများကိုသာ ငွေဝင်စုစုပေါင်းထဲ ထည့်ထားသည်"))
    ReportMetricRow(
        "KBZ/Wave Pay / Deposit",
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
        rightColor = com.chris.mingalarpar.ui.theme.MPBrand.Red,
        leftDetails = { open(ReportDetailCategory.DEPOSITS) },
        rightDetails = { open(ReportDetailCategory.DEPOSITS) }
    )

    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Expenses", "ငွေထွက်"), com.chris.mingalarpar.utils.AppText.t("Approved Wallet withdrawals actually paid via KBZ/Wave Pay", "အတည်ပြု ပြီး KBZ/Wave Pay ဖြင့်တကယ်ထုတ်ပေးထားသော Wallet ငွေထုတ်မှု"))
    ReportMetricRow(
        "Withdrawal Approved",
        report.withdrawals.approved,
        "Withdrawal Pending",
        report.withdrawals.pending,
        leftColor = com.chris.mingalarpar.ui.theme.MPBrand.Red,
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
        rightColor = com.chris.mingalarpar.ui.theme.MPBrand.Red,
        leftDetails = { open(ReportDetailCategory.WITHDRAWALS) },
        rightDetails = { open(ReportDetailCategory.WITHDRAWALS) }
    )
}

@Composable
internal fun CommissionReportTab(report: ComprehensiveReport) {
    // Report-only view requested for operations: no drill-down/detail buttons.
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Commission Report", "ကော်မရှင် အစီရင်ခံစာ"))

    ReportMetricCard(
        "App Commission",
        report.commissions.appEarned,
        amountColor = MPBrand.Red,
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
        amountColor = com.chris.mingalarpar.ui.theme.MPBrand.Success,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun RedeemReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Redeem Code Report", "ငွေဖြည့်ကုဒ် အစီရင်ခံစာ"))
    ReportMetricRow(
        "ထုတ်ပေးထားသော Codes",
        report.redeems.generated,
        "အသုံးပြုပြီး Codes",
        report.redeems.usedCodes,
        leftColor = Color(0xFF6A1B9A),
        rightColor = com.chris.mingalarpar.ui.theme.MPBrand.Success,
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
        rightColor = com.chris.mingalarpar.ui.theme.MPBrand.Success,
        leftDetails = { open(ReportDetailCategory.REDEEM_CODES) },
        rightDetails = { open(ReportDetailCategory.REDEEM_USAGE) }
    )
}

@Composable
internal fun RankingReportTab(report: ComprehensiveReport) {
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Order / Trip Summary", "အော်ဒါ / ခရီးစဉ် အနှစ်ချုပ်"))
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
}

@Composable
internal fun DirectTransferReportTab(report: ComprehensiveReport, open: (ReportDetailCategory) -> Unit) {
    val direct = report.directTransfers
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("SuperAdmin direct transfer report", "စူပါအက်ဒမင် တိုက်ရိုက်လွှဲရန် အစီရင်ခံစာ"), com.chris.mingalarpar.utils.AppText.t("Completely separate from normal finance reports and profit calculations.", "ပုံမှန် ငွေကြေး အစီရင်ခံစာ နှင့် အမြတ် တွက်ချက်မှုမှ လုံးဝခွဲထားသည်"))
    if (direct == null) {
        Text(com.chris.mingalarpar.utils.AppText.t("SuperAdmin only.", "စူပါအက်ဒမင် သာကြည့်ရှုနိုင်ပါသည်"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger)
        return
    }
    ReportMetricRow(
        "Wallet Deposit",
        direct.deposits,
        "Wallet Withdraw",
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
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(com.chris.mingalarpar.utils.AppText.t("Accounting note", "စာရင်းကိုင် မှတ်ချက်"), fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.Blue)
            Text(
                "KBZ/Wave Pay/Deposit/Redeem သည် User Wallet funding ဖြစ်ပြီး အမြတ်မဟုတ်ပါ။ " +
                    "လက်ရှိ Production မှာ Admin Commission ကို TripRecord.appCommission မှ payable အဖြစ်ခွဲထားသဖြင့် " +
                    "App Commission နှင့် Admin Commission ကို နှစ်ခါမပေါင်းပါ။ Net retained သည် App Commission − Admin payable allocation ဖြစ်သည်။",
                fontSize = 11.sp,
                color = Color(0xFF37474F)
            )
        }
    }
}
