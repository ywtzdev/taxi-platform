package com.chris.mingalarpar.ui.screens.reports

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.repository.PersonalReportRange
import com.chris.mingalarpar.repository.PersonalReportRepository
import com.chris.mingalarpar.repository.PersonalReportSummary
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import java.text.NumberFormat
import java.util.Locale

@Composable
fun PersonalReportScreen(
    phone: String,
    userId: String,
    onBack: () -> Unit,
    reportTitle: String = "Personal Report",
    reportSubtitle: String = "ကိုယ်ပိုင် ခရီးစဉ်နှင့် ဝင်ငွေ အစီရင်ခံစာ"
) {
    var selectedRange by remember { mutableStateOf(PersonalReportRange.TODAY) }
    var refreshToken by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var summary by remember { mutableStateOf<PersonalReportSummary?>(null) }

    LaunchedEffect(phone, userId, selectedRange, refreshToken) {
        loading = true
        errorText = null

        PersonalReportRepository.load(
            phone = phone,
            userId = userId,
            range = selectedRange,
            force = refreshToken > 0
        )
            .onSuccess { summary = it }
            .onFailure {
                summary = null
                errorText = it.message ?: "Personal Report ကို ရယူ၍မရပါ။"
            }

        loading = false
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        containerColor = BackgroundColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { ReportHeader(onBack, reportTitle, reportSubtitle) }
    ) { innerPadding ->
        when {
            loading -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(34.dp),
                    color = PrimaryColor
                )
            }

            errorText != null -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "Report မဖွင့်နိုင်ပါ",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            errorText.orEmpty(),
                            color = TextPrimary.copy(alpha = 0.68f),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                        TextButton(onClick = { refreshToken++ }) {
                            Text(
                                "ပြန်စမ်းမည်",
                                color = PrimaryColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            summary != null -> ReportBody(
                summary = summary!!,
                selectedRange = selectedRange,
                onRangeSelected = { selectedRange = it },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            )
        }
    }
}

@Composable
private fun ReportHeader(onBack: () -> Unit, title: String, subtitle: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = com.chris.mingalarpar.ui.theme.MPBrand.RedDark,
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = com.chris.mingalarpar.utils.AppText.t("Back", "နောက်သို့"),
                    tint = com.chris.mingalarpar.ui.theme.MPBrand.White
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = com.chris.mingalarpar.ui.theme.MPBrand.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    subtitle,
                    color = com.chris.mingalarpar.ui.theme.MPBrand.White.copy(alpha = 0.76f),
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun ReportBody(
    summary: PersonalReportSummary,
    selectedRange: PersonalReportRange,
    onRangeSelected: (PersonalReportRange) -> Unit,
    modifier: Modifier
) {
    val nf = remember { NumberFormat.getNumberInstance(Locale.US) }
    fun money(v: Long) = "${nf.format(v)} Ks"

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(10.dp, 10.dp, 10.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            RangeSelector(selectedRange, onRangeSelected)
        }

        item {
            NetFareHero(
                net = money(summary.netFareAfterDeductions),
                gross = money(summary.totalFare),
                deducted = money(summary.totalDeductions)
            )
        }

        item {
            SectionTitle("Trip Overview")
            Spacer(Modifier.height(5.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MiniMetric("Trips", nf.format(summary.totalTrips), Modifier.weight(1f))
                MiniMetric(
                    "Distance",
                    String.format(Locale.US, "%.2f km", summary.totalKilometers),
                    Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MiniMetric("App", summary.appTrips.toString(), Modifier.weight(1f))
                MiniMetric("လက်တား", summary.manualTrips.toString(), Modifier.weight(1f))
                MiniMetric("Meter", summary.meterTrips.toString(), Modifier.weight(1f))
                MiniMetric("Dong", summary.dongTrips.toString(), Modifier.weight(1f))
            }
        }

        item {
            SectionTitle("Fare Breakdown")
            Spacer(Modifier.height(5.dp))
            FinanceTable(
                listOf(
                    FinanceRow("Gross Total Fare", money(summary.totalFare), true),
                    FinanceRow("App Order Fare", money(summary.appOrderFare)),
                    FinanceRow("လက်တား Fare", money(summary.manualFare))
                )
            )
        }

        item {
            SectionTitle("Commission & Fees")
            Spacer(Modifier.height(5.dp))
            FinanceTable(
                listOf(
                    FinanceRow("App Commission", money(summary.appCommissionPaid)),
                    FinanceRow("Admin Commission", money(summary.adminCommissionPaid)),
                    FinanceRow("Driver Commission", money(summary.driverCommissionPaid)),
                    FinanceRow("Dong / Dome Fee", money(summary.domeFeePaid)),
                    FinanceRow("App Order Deduction", money(summary.appOrderDeductions)),
                    FinanceRow("လက်တား Deduction", money(summary.manualDeductions)),
                    FinanceRow("Total Deducted", money(summary.totalDeductions), true)
                )
            )
        }

        item {
            SectionTitle("Net Fare")
            Spacer(Modifier.height(5.dp))
            FinanceTable(
                listOf(
                    FinanceRow("App Net Fare", money(summary.appOrderNetFare)),
                    FinanceRow("လက်တား Net Fare", money(summary.manualNetFare)),
                    FinanceRow(
                        "Net Fare After Commission",
                        money(summary.netFareAfterDeductions),
                        true
                    )
                )
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(11.dp)) {
                    Text(
                        "Accounting Check",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Gross Fare − Total Deducted = Net Fare",
                        color = TextPrimary.copy(alpha = 0.76f),
                        fontSize = 10.sp
                    )
                    Text(
                        "App Fare + လက်တား Fare = Gross Fare",
                        color = TextPrimary.copy(alpha = 0.62f),
                        fontSize = 9.sp
                    )
                    Text(
                        "Custom Commission: ${money(summary.customCommissionReceiptOnly)} (Receipt Only)",
                        color = TextPrimary.copy(alpha = 0.62f),
                        fontSize = 9.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Historical values ကို TripRecord settlement data အတိုင်းသာ ပြသပြီး " +
                            "လက်ရှိ Pricing Settings ဖြင့် အဟောင်းခရီးများကို ပြန်မတွက်ပါ။",
                        color = TextPrimary.copy(alpha = 0.52f),
                        fontSize = 8.sp,
                        lineHeight = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun RangeSelector(
    selectedRange: PersonalReportRange,
    onSelected: (PersonalReportRange) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            PersonalReportRange.values().forEach { range ->
                val selected = range == selectedRange
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clickable { onSelected(range) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) PrimaryColor else BackgroundColor
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            range.displayLabel,
                            color = if (selected) Color.White else TextPrimary.copy(alpha = 0.72f),
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NetFareHero(
    net: String,
    gross: String,
    deducted: String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 12.dp)) {
            Text(
                "NET FARE",
                color = TextPrimary.copy(alpha = 0.56f),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                net,
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = TextPrimary.copy(alpha = 0.08f))
            Spacer(Modifier.height(7.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Gross", "စုစုပေါင်းဝင်ငွေ"), color = TextPrimary.copy(alpha = 0.48f), fontSize = 8.sp)
                    Text(gross, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.End
                ) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Deducted", "ဖြတ်တောက်ငွေ"), color = TextPrimary.copy(alpha = 0.48f), fontSize = 8.sp)
                    Text("- $deducted", color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private data class FinanceRow(
    val label: String,
    val value: String,
    val strong: Boolean = false
)

@Composable
private fun FinanceTable(rows: List<FinanceRow>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            rows.forEachIndexed { index, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        row.label,
                        modifier = Modifier.weight(1f),
                        color = TextPrimary.copy(alpha = if (row.strong) 1f else 0.70f),
                        fontSize = if (row.strong) 11.sp else 10.sp,
                        fontWeight = if (row.strong) FontWeight.Bold else FontWeight.Medium
                    )
                    Text(
                        row.value,
                        modifier = Modifier.weight(1f),
                        color = TextPrimary,
                        fontSize = if (row.strong) 12.sp else 11.sp,
                        fontWeight = if (row.strong) FontWeight.ExtraBold else FontWeight.SemiBold,
                        textAlign = TextAlign.End,
                        maxLines = 1
                    )
                }
                if (index != rows.lastIndex) {
                    HorizontalDivider(color = TextPrimary.copy(alpha = 0.07f))
                }
            }
        }
    }
}

@Composable
private fun MiniMetric(
    label: String,
    value: String,
    modifier: Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            Text(label, color = TextPrimary.copy(alpha = 0.50f), fontSize = 8.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                value,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        color = TextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.ExtraBold
    )
}
