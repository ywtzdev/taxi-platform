package com.chris.mingalarpar.ui.screens.reports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.chris.mingalarpar.feature.reports.domain.ReportDetailCategory
import com.chris.mingalarpar.feature.reports.domain.ReportDetailRow
import com.chris.mingalarpar.feature.reports.domain.ReportMetric
import com.chris.mingalarpar.feature.reports.domain.ReportRankRow
import com.chris.mingalarpar.feature.reports.domain.ReportTimelineRow
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun money(value: Long): String = "${NumberFormat.getNumberInstance(Locale.US).format(value)} Ks"

@Composable
internal fun ReportMetricCard(
    title: String,
    amount: Long,
    count: Int? = null,
    modifier: Modifier = Modifier,
    amountColor: Color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
    note: String = "",
    onDetails: (() -> Unit)? = null
) {
    Card(
        modifier = modifier,
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontSize = 12.sp, color = Color.DarkGray, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(money(amount), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = amountColor)
            if (count != null) Text("$count ခု", fontSize = 11.sp, color = Color.Gray)
            if (note.isNotBlank()) Text(note, fontSize = 10.sp, color = Color.Gray)
            if (onDetails != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "အသေးစိတ်ကြည့်ရန်",
                    color = PrimaryColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(onClick = onDetails)
                )
            }
        }
    }
}

@Composable
internal fun ReportCountCard(
    title: String,
    count: Int,
    modifier: Modifier = Modifier,
    note: String = ""
) {
    Card(
        modifier = modifier,
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontSize = 12.sp, color = Color.DarkGray, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("$count ကြိမ်", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
            if (note.isNotBlank()) Text(note, fontSize = 10.sp, color = Color.Gray)
        }
    }
}

@Composable
internal fun ReportMetricRow(
    leftTitle: String,
    left: ReportMetric,
    rightTitle: String,
    right: ReportMetric,
    leftColor: Color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
    rightColor: Color = com.chris.mingalarpar.ui.theme.MPBrand.Red,
    leftDetails: (() -> Unit)? = null,
    rightDetails: (() -> Unit)? = null
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportMetricCard(leftTitle, left.total, left.count, Modifier.weight(1f), leftColor, onDetails = leftDetails)
        ReportMetricCard(rightTitle, right.total, right.count, Modifier.weight(1f), rightColor, onDetails = rightDetails)
    }
}

@Composable
internal fun ReportSectionTitle(title: String, subtitle: String = "") {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 10.sp, color = Color.Gray)
    }
}

@Composable
internal fun RankingSection(title: String, rows: List<ReportRankRow>, mode: String) {
    ReportSectionTitle(title)
    if (rows.isEmpty()) {
        Text(com.chris.mingalarpar.utils.AppText.t("No records.", "မှတ်တမ်းမရှိပါ"), color = Color.Gray, modifier = Modifier.padding(8.dp))
        return
    }
    rows.forEachIndexed { index, row ->
        Card(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceColor),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        Modifier.size(30.dp).background(rankColor(index), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${index + 1}", fontWeight = FontWeight.Bold, color = if (index < 3) Color.Black else Color.White)
                    }
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(row.name.ifBlank { row.key }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (row.secondary.isNotBlank()) Text(row.secondary, fontSize = 11.sp, color = Color.Gray)
                        if (mode == "ALL_TRIPS") {
                            Text(com.chris.mingalarpar.utils.AppText.t("App ${row.appCount} • Manual ${row.manualCount}", "အက်ပ် ${row.appCount} • လက်တား ${row.manualCount}"), fontSize = 11.sp, color = Color.Gray)
                        }
                    }
                }
                Text("${row.total} ကြိမ်", fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
            }
        }
    }
}

@Composable
internal fun TimelineSection(rows: List<ReportTimelineRow>) {
    ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Activity by Period", "ကာလအလိုက် လှုပ်ရှားမှု"))
    if (rows.isEmpty()) {
        Text(com.chris.mingalarpar.utils.AppText.t("No records.", "မှတ်တမ်းမရှိပါ"), color = Color.Gray)
        return
    }
    rows.forEach { row ->
        Card(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceColor),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(10.dp)) {
                Text(row.label, fontWeight = FontWeight.Bold)
                Text(com.chris.mingalarpar.utils.AppText.t("Wallet in ${money(row.walletIn)} • out ${money(row.walletOut)}", "Wallet ဝင် ${money(row.walletIn)} • ထွက် ${money(row.walletOut)}"), fontSize = 11.sp, color = Color.Gray)
                Text(com.chris.mingalarpar.utils.AppText.t("App Comm ${money(row.appCommission)} • Admin Comm ${money(row.adminCommission)}", "အက်ပ် ကော်မရှင် ${money(row.appCommission)} • အက်ဒမင် ကော်မရှင် ${money(row.adminCommission)}"), fontSize = 11.sp, color = Color.Gray)
                Text(com.chris.mingalarpar.utils.AppText.t("Orders ${row.orders} • Trips ${row.trips}", "အော်ဒါများ ${row.orders} • ခရီးစဉ်များ ${row.trips}"), fontSize = 11.sp, color = Color.Gray)
            }
        }
    }
}

@Composable
internal fun ReportDetailDialog(
    category: ReportDetailCategory,
    rows: List<ReportDetailRow>,
    totalCount: Int,
    isLoading: Boolean,
    hasMore: Boolean,
    error: String,
    onLoadMore: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(PrimaryColor).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(categoryTitle(category), color = Color.White, fontWeight = FontWeight.Bold)
                        Text(com.chris.mingalarpar.utils.AppText.t("Total $totalCount records", "စုစုပေါင်း $totalCount မှတ်တမ်း"), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = Color.White) }
                }
                if (error.isNotBlank()) {
                    Text(error, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, modifier = Modifier.padding(12.dp))
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(10.dp)) {
                    items(rows, key = { "${it.id}-${it.timestamp}-${it.status}" }) { row ->
                        ReportDetailCard(row)
                    }
                    if (isLoading) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    } else if (hasMore) {
                        item {
                            Button(onClick = onLoadMore, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) {
                                Text(com.chris.mingalarpar.utils.AppText.t("More records", "နောက်ထပ်မှတ်တမ်းများ"))
                            }
                        }
                    } else if (rows.isEmpty()) {
                        item { Text(com.chris.mingalarpar.utils.AppText.t("No records in the selected period.", "ရွေးထားသောကာလအတွင်း မှတ်တမ်းမရှိပါ"), color = Color.Gray, modifier = Modifier.padding(16.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportDetailCard(row: ReportDetailRow) {
    val amountColor = when (row.direction.uppercase()) {
        "OUT", "EXPENSE", "WITHDRAW" -> com.chris.mingalarpar.ui.theme.MPBrand.Red
        else -> com.chris.mingalarpar.ui.theme.MPBrand.Success
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(row.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (row.subtitle.isNotBlank()) Text(row.subtitle, fontSize = 11.sp, color = Color.Gray)
                }
                Text(money(row.amount), fontWeight = FontWeight.ExtraBold, color = amountColor)
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(row.timestamp), fontSize = 11.sp, color = Color.Gray)
                Text(row.status, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = statusColor(row.status))
            }
            if (row.note.isNotBlank()) Text(row.note, fontSize = 11.sp, color = Color.DarkGray, modifier = Modifier.padding(top = 4.dp))
            if (row.imageUrl.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    Icon(Icons.Default.Image, null, tint = PrimaryColor, modifier = Modifier.size(16.dp))
                    Text(com.chris.mingalarpar.utils.AppText.t(" Attachment available", " ပူးတွဲပုံရှိသည်"), fontSize = 11.sp, color = PrimaryColor)
                }
                AsyncImage(
                    model = row.imageUrl,
                    contentDescription = com.chris.mingalarpar.utils.AppText.t("Report attachment", "အစီရင်ခံစာ ပူးတွဲဖိုင်"),
                    modifier = Modifier.fillMaxWidth().height(140.dp).padding(top = 6.dp)
                )
            }
        }
    }
}

private fun categoryTitle(category: ReportDetailCategory): String = when (category) {
    ReportDetailCategory.DEPOSITS -> "ငွေသွင်း Report"
    ReportDetailCategory.WITHDRAWALS -> "Wallet ငွေထုတ် Report"
    ReportDetailCategory.REDEEM_CODES -> "Redeem Code ထုတ်ပေးမှု Report"
    ReportDetailCategory.REDEEM_USAGE -> "Redeem အသုံးပြု ငွေဝင် Report"
    ReportDetailCategory.APP_COMMISSION -> "App Commission Report"
    ReportDetailCategory.ADMIN_COMMISSION_EARNED -> "Admin Commission ရရှိမှု Report"
    ReportDetailCategory.ADMIN_COMMISSION_CLEARED -> "Admin Commission ထုတ်ပေးမှု Report"
    ReportDetailCategory.DIRECT_TRANSFERS -> "တိုက်ရိုက်ငွေလွှဲ Report"
}

private fun formatTime(timestamp: Long): String = if (timestamp <= 0L) {
    "-"
} else {
    SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone("Asia/Yangon")
    }.format(Date(timestamp))
}

private fun statusColor(status: String): Color = when (status.trim().uppercase()) {
    "COMPLETED", "APPROVED", "USED", "ACTIVE" -> com.chris.mingalarpar.ui.theme.MPBrand.Success
    "REJECTED", "CANCELLED", "FAILED" -> com.chris.mingalarpar.ui.theme.MPBrand.Red
    else -> Color(0xFFEF6C00)
}

private fun rankColor(index: Int): Color = when (index) {
    0 -> Color(0xFFFFD700)
    1 -> Color(0xFFC0C0C0)
    2 -> Color(0xFFCD7F32)
    else -> PrimaryColor
}
