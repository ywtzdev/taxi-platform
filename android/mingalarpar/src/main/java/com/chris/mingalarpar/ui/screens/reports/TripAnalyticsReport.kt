package com.chris.mingalarpar.ui.screens.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

data class TripAnalyticsRank(
    val key: String,
    val name: String,
    val secondary: String,
    val total: Int,
    val appCount: Int,
    val manualCount: Int
)

data class TripAnalyticsSummary(
    val createdOrders: Int,
    val completedAppOrders: Int,
    val cancelledOrders: Int,
    val pendingOrders: Int,
    val acceptedOrders: Int,
    val inProgressOrders: Int,
    val totalTrips: Int,
    val appTrips: Int,
    val manualTrips: Int,
    val meterTrips: Int,
    val dongTrips: Int,
    val totalDistanceKm: Double,
    val appDistanceKm: Double,
    val manualDistanceKm: Double,
    val totalFare: Long,
    val appFare: Long,
    val manualFare: Long,
    val averageDistanceKm: Double,
    val averageFare: Long,
    val topOrderCreators: List<TripAnalyticsRank>,
    val topAllDrivers: List<TripAnalyticsRank>,
    val topAppDrivers: List<TripAnalyticsRank>,
    val topManualDrivers: List<TripAnalyticsRank>
)

object TripAnalyticsReportRepository {
    suspend fun load(startAt: Long, endAt: Long): Result<TripAnalyticsSummary> = try {
        val result = V39BusinessApi.call(
            action = "REPORT_TRIP_ANALYTICS",
            payload = JSONObject().put("startAt", startAt).put("endAt", endAt)
        )
        Result.success(parse(result))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun parse(result: JSONObject): TripAnalyticsSummary {
        val orders = result.optJSONObject("orders") ?: JSONObject()
        val trips = result.optJSONObject("trips") ?: JSONObject()
        return TripAnalyticsSummary(
            createdOrders = orders.optInt("created"),
            completedAppOrders = orders.optInt("completed"),
            cancelledOrders = orders.optInt("cancelled"),
            pendingOrders = orders.optInt("pending"),
            acceptedOrders = orders.optInt("accepted"),
            inProgressOrders = orders.optInt("inProgress"),
            totalTrips = trips.optInt("total"),
            appTrips = trips.optInt("app"),
            manualTrips = trips.optInt("manual"),
            meterTrips = trips.optInt("meter"),
            dongTrips = trips.optInt("dong"),
            totalDistanceKm = trips.optDouble("totalDistanceKm"),
            appDistanceKm = trips.optDouble("appDistanceKm"),
            manualDistanceKm = trips.optDouble("manualDistanceKm"),
            totalFare = trips.optLong("totalFare"),
            appFare = trips.optLong("appFare"),
            manualFare = trips.optLong("manualFare"),
            averageDistanceKm = trips.optDouble("averageDistanceKm"),
            averageFare = trips.optLong("averageFare"),
            topOrderCreators = result.optJSONArray("topOrderCreators").ranks(),
            topAllDrivers = result.optJSONArray("topAllDrivers").ranks(),
            topAppDrivers = result.optJSONArray("topAppDrivers").ranks(),
            topManualDrivers = result.optJSONArray("topManualDrivers").ranks()
        )
    }

    private fun JSONArray?.ranks(): List<TripAnalyticsRank> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) {
                val row = optJSONObject(i) ?: continue
                add(
                    TripAnalyticsRank(
                        key = row.optString("key"),
                        name = row.optString("name").ifBlank { row.optString("key") },
                        secondary = row.optString("secondary"),
                        total = row.optInt("total"),
                        appCount = row.optInt("appCount"),
                        manualCount = row.optInt("manualCount")
                    )
                )
            }
        }
    }
}

@Composable
internal fun TripAnalyticsReportTab(startAt: Long, endAt: Long, refreshKey: Int) {
    var report by remember { mutableStateOf<TripAnalyticsSummary?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var retryKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(startAt, endAt, refreshKey, retryKey) {
        if (startAt <= 0L || endAt <= 0L) return@LaunchedEffect
        loading = true
        error = ""
        TripAnalyticsReportRepository.load(startAt, endAt).fold(
            onSuccess = { report = it },
            onFailure = { error = it.message ?: "Trip report load မရပါ" }
        )
        loading = false
    }

    when {
        loading && report == null -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator()
        }
        report == null -> Column(Modifier.fillMaxWidth()) {
            Text(error.ifBlank { com.chris.mingalarpar.utils.AppText.t("No trip report data.", "ခရီးစဉ်အစီရင်ခံစာ အချက်အလက် မရှိပါ") }, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger)
            OutlinedButton(onClick = { retryKey++ },
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Retry", "ပြန်စမ်းမည်")) }
        }
        else -> TripAnalyticsContent(report!!)
    }
}

@Composable
private fun TripAnalyticsContent(report: TripAnalyticsSummary) {
    val nf = remember { NumberFormat.getNumberInstance(Locale.US) }
    Column(Modifier.fillMaxWidth()) {
        ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Order Status", "အော်ဒါ အခြေအနေ"), com.chris.mingalarpar.utils.AppText.t("App Order lifecycle + completed TripRecord", "အက်ပ်အော်ဒါ အဆင့်ဆင့်အခြေအနေ + ပြီးဆုံးခရီးမှတ်တမ်း"))
        AnalyticsCountPair("App Orders တင်ထား", report.createdOrders, "Completed", report.completedAppOrders)
        Spacer(Modifier.height(7.dp))
        AnalyticsCountPair("Cancelled", report.cancelledOrders, "Pending", report.pendingOrders)
        Spacer(Modifier.height(7.dp))
        AnalyticsCountPair("Accepted / Waiting", report.acceptedOrders, "In Progress", report.inProgressOrders)

        ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Trip Summary", "ခရီးစဉ် အနှစ်ချုပ်"))
        AnalyticsCountPair("Completed Trips", report.totalTrips, "App Orders", report.appTrips)
        Spacer(Modifier.height(7.dp))
        AnalyticsCountPair("လက်တား", report.manualTrips, "Meter", report.meterTrips)
        Spacer(Modifier.height(7.dp))
        AnalyticsCountPair("Dong", report.dongTrips, "Cancelled App", report.cancelledOrders)

        ReportSectionTitle(com.chris.mingalarpar.utils.AppText.t("Distance / Fare", "အကွာအဝေး / ခရီးခ"))
        AnalyticsValuePair("Total Distance", String.format(Locale.US, "%.2f km", report.totalDistanceKm), "Total Fare", money(report.totalFare))
        Spacer(Modifier.height(7.dp))
        AnalyticsValuePair("App Distance", String.format(Locale.US, "%.2f km", report.appDistanceKm), "လက်တား Distance", String.format(Locale.US, "%.2f km", report.manualDistanceKm))
        Spacer(Modifier.height(7.dp))
        AnalyticsValuePair("App Fare", money(report.appFare), "လက်တား Fare", money(report.manualFare))
        Spacer(Modifier.height(7.dp))
        AnalyticsValuePair("Avg km / Trip", String.format(Locale.US, "%.2f km", report.averageDistanceKm), "Avg Fare / Trip", "${nf.format(report.averageFare)} Ks")

        AnalyticsRanking("Order အများဆုံးတင်သူ", report.topOrderCreators, false)
        AnalyticsRanking("App Order အများဆုံးဆွဲသူ", report.topAppDrivers, false)
        AnalyticsRanking("လက်တား အများဆုံးမောင်းသူ", report.topManualDrivers, false)
        AnalyticsRanking("Trip အများဆုံးမောင်းသူ", report.topAllDrivers, true)
    }
}

@Composable
private fun AnalyticsCountPair(leftTitle: String, left: Int, rightTitle: String, right: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportCountCard(leftTitle, left, Modifier.weight(1f))
        ReportCountCard(rightTitle, right, Modifier.weight(1f))
    }
}

@Composable
private fun AnalyticsValuePair(leftTitle: String, left: String, rightTitle: String, right: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AnalyticsValueCard(leftTitle, left, Modifier.weight(1f))
        AnalyticsValueCard(rightTitle, right, Modifier.weight(1f))
    }
}

@Composable
private fun AnalyticsValueCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = SurfaceColor),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontSize = 11.sp, color = Color.DarkGray, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 17.sp, color = PrimaryColor, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun AnalyticsRanking(title: String, rows: List<TripAnalyticsRank>, showSplit: Boolean) {
    ReportSectionTitle(title)
    if (rows.isEmpty()) {
        Text(com.chris.mingalarpar.utils.AppText.t("No records.", "မှတ်တမ်းမရှိပါ"), color = Color.Gray, modifier = Modifier.padding(8.dp))
        return
    }
    rows.forEachIndexed { index, row ->
        Card(
            modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceColor),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${index + 1}.", color = PrimaryColor, fontWeight = FontWeight.ExtraBold)
                Column(Modifier.weight(1f).padding(start = 9.dp)) {
                    Text(row.name.ifBlank { row.key }, fontWeight = FontWeight.Bold)
                    if (row.secondary.isNotBlank()) Text(row.secondary, fontSize = 10.sp, color = Color.Gray)
                    if (showSplit) Text(com.chris.mingalarpar.utils.AppText.t("App ${row.appCount} • Manual ${row.manualCount}", "အက်ပ် ${row.appCount} • လက်တား ${row.manualCount}"), fontSize = 10.sp, color = Color.Gray)
                }
                Text("${row.total} ကြိမ်", color = PrimaryColor, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}
