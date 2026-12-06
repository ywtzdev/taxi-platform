package com.chris.mingalarpar.ui.screens.reports

import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.feature.finance.domain.FinanceAccessPolicy
import com.chris.mingalarpar.feature.reports.domain.ComprehensiveReport
import com.chris.mingalarpar.feature.reports.domain.ReportDetailCategory
import com.chris.mingalarpar.feature.reports.domain.ReportDetailRow
import com.chris.mingalarpar.feature.reports.domain.ReportRangePreset
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.repository.ComprehensiveReportRepository
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private data class ReportTab(val key: String, val title: String)
private const val MAX_REPORT_RANGE_MS = 370L * 24L * 60L * 60L * 1000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("UNUSED_PARAMETER")
fun ComprehensiveReportsScreen(
    allOrders: List<RideOrder>,
    allTrips: List<TripRecord>,
    onBack: () -> Unit,
    currentUserRole: String? = null,
    onRefresh: () -> Unit = {}
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val view = LocalView.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val prefs = remember { context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE) }
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value
    val role = currentUserRole ?: prefs.getString("USER_ROLE", "Admin").orEmpty()
    val isSuperAdmin = remember(role) { FinanceAccessPolicy.forRole(role).canViewDirectTransferReports }
    val reportTimeZone = remember { TimeZone.getTimeZone("Asia/Yangon") }
    val displayDate = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).apply { timeZone = reportTimeZone } }

    var preset by remember { mutableStateOf(ReportRangePreset.DAY) }
    var startAt by remember { mutableStateOf(0L) }
    var endAt by remember { mutableStateOf(0L) }
    var report by remember { mutableStateOf<ComprehensiveReport?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var tabIndex by remember { mutableIntStateOf(0) }
    var selectedDriverReportTarget by remember { mutableStateOf<com.chris.mingalarpar.repository.ManageUserSearchEntry?>(null) }

    selectedDriverReportTarget?.let { target ->
        PersonalReportScreen(
            phone = target.phone,
            userId = target.userId,
            onBack = { selectedDriverReportTarget = null },
            reportTitle = "Driver Report • ${target.userId.ifBlank { target.name }}",
            reportSubtitle = "${target.name.ifBlank { "Driver" }} • ${target.phone}"
        )
        return
    }

    var detailCategory by remember { mutableStateOf<ReportDetailCategory?>(null) }
    var detailRows by remember { mutableStateOf<List<ReportDetailRow>>(emptyList()) }
    var detailCursor by remember { mutableStateOf("") }
    var detailHasMore by remember { mutableStateOf(false) }
    var detailTotal by remember { mutableIntStateOf(0) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }

    fun applyPreset(next: ReportRangePreset) {
        val end = Calendar.getInstance(reportTimeZone).apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        val start = (end.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            when (next) {
                ReportRangePreset.DAY -> Unit
                ReportRangePreset.WEEK -> add(Calendar.DAY_OF_YEAR, -6)
                ReportRangePreset.MONTH -> add(Calendar.MONTH, -1)
                ReportRangePreset.THREE_MONTHS -> add(Calendar.MONTH, -3)
                ReportRangePreset.SIX_MONTHS -> add(Calendar.MONTH, -6)
                ReportRangePreset.YEAR -> add(Calendar.YEAR, -1)
                ReportRangePreset.CUSTOM -> Unit
            }
        }
        preset = next
        startAt = start.timeInMillis
        endAt = end.timeInMillis
        tabIndex = 0
    }

    fun loadDetail(category: ReportDetailCategory, append: Boolean) {
        if (detailLoading) return
        scope.launch {
            detailLoading = true
            detailError = ""
            val cursor = if (append) detailCursor else ""
            ComprehensiveReportRepository.loadDetails(category, startAt, endAt, cursor).fold(
                onSuccess = { page ->
                    detailCategory = category
                    detailRows = if (append) detailRows + page.rows else page.rows
                    detailCursor = page.nextCursor
                    detailHasMore = page.hasMore
                    detailTotal = page.totalCount
                },
                onFailure = { detailError = "Report အသေးစိတ်ကို ခဏအကြာ ပြန်ကြိုးစားပါ။" }
            )
            detailLoading = false
        }
    }

    fun openDetail(category: ReportDetailCategory) {
        detailCategory = category
        detailRows = emptyList()
        detailCursor = ""
        detailHasMore = false
        detailTotal = 0
        detailError = ""
        loadDetail(category, append = false)
    }

    LaunchedEffect(Unit) { applyPreset(ReportRangePreset.DAY) }
    LaunchedEffect(startAt, endAt, refreshKey) {
        if (startAt <= 0L || endAt <= 0L) return@LaunchedEffect
        loading = true
        loadError = ""
        ComprehensiveReportRepository.loadSummary(startAt, endAt).fold(
            onSuccess = { report = it },
            onFailure = {
                // Never surface coroutine/lifecycle internals to operators.
                loadError = "Report data မရသေးပါ"
            }
        )
        loading = false
    }

    val tabs = remember(isSuperAdmin, isEnglishMode) {
        buildList {
            add(ReportTab("OVERVIEW", if (isEnglishMode) "Overview" else "အနှစ်ချုပ်"))
            add(ReportTab("TRIPS", if (isEnglishMode) "Trips / Orders" else "ခရီး / Order"))
            add(ReportTab("DRIVERS", "Driver Reports"))
            add(ReportTab("MONEY", if (isEnglishMode) "Money Flow" else "ငွေဝင်/ထွက်"))
            add(ReportTab("COMMISSION", if (isEnglishMode) "Commission" else "ကော်မရှင်"))
            add(ReportTab("REDEEM", "Redeem"))
            add(ReportTab("RANKING", if (isEnglishMode) "Rankings" else "ထိပ်တန်းစာရင်း"))
            if (isSuperAdmin) add(ReportTab("DIRECT", if (isEnglishMode) "Direct Transfers" else "တိုက်ရိုက်လွှဲရန်"))
        }
    }
    LaunchedEffect(tabs.size) {
        if (tabIndex !in tabs.indices) tabIndex = 0
    }

    val customStartPicker = remember(startAt, endAt) {
        datePicker(context, reportTimeZone, startAt.takeIf { it > 0L } ?: System.currentTimeMillis()) { picked ->
            val start = startOfDay(picked, reportTimeZone)
            when {
                endAt > 0L && start > endAt ->
                    Toast.makeText(context, "Start Date သည် End Date ထက်နောက်ကျ၍မရပါ", Toast.LENGTH_SHORT).show()
                endAt > 0L && endAt - start > MAX_REPORT_RANGE_MS ->
                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Report period cannot exceed one year.", "အစီရင်ခံစာကာလသည် ၁ နှစ်ထက် မကျော်ရပါ"), Toast.LENGTH_SHORT).show()
                else -> {
                    preset = ReportRangePreset.CUSTOM
                    startAt = start
                }
            }
        }
    }
    val customEndPicker = remember(startAt, endAt) {
        datePicker(context, reportTimeZone, endAt.takeIf { it > 0L } ?: System.currentTimeMillis()) { picked ->
            val end = endOfDay(picked, reportTimeZone)
            when {
                end < startAt ->
                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("End date cannot be earlier than start date.", "ပြီးဆုံးရက် သည် စတင်ရက် ထက်စော၍မရပါ"), Toast.LENGTH_SHORT).show()
                startAt > 0L && end - startAt > MAX_REPORT_RANGE_MS ->
                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Report period cannot exceed one year.", "အစီရင်ခံစာကာလသည် ၁ နှစ်ထက် မကျော်ရပါ"), Toast.LENGTH_SHORT).show()
                else -> {
                    preset = ReportRangePreset.CUSTOM
                    endAt = end
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (isEnglishMode) "Comprehensive Reports" else "အစီရင်ခံစာများ",
                        fontWeight = FontWeight.Bold,
                        color = com.chris.mingalarpar.ui.theme.MPBrand.White,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = com.chris.mingalarpar.ui.theme.MPBrand.White)
                    }
                },
                actions = {
                    IconButton(onClick = { captureReportScreenshot(context, view, scope) }) {
                        Icon(Icons.Default.CameraAlt, contentDescription = "Screenshot", tint = com.chris.mingalarpar.ui.theme.MPBrand.White)
                    }
                    IconButton(onClick = {
                        onRefresh()
                        refreshKey++
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = com.chris.mingalarpar.utils.AppText.t("Refresh", "ပြန်လည်ရယူမည်"), tint = if (loading) Color.Gray else com.chris.mingalarpar.ui.theme.MPBrand.White)
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(
            Modifier.fillMaxSize().background(BackgroundColor).padding(padding)
        ) {
            val rangePresets = remember {
                listOf(
                    ReportRangePreset.DAY to "၁ ရက်",
                    ReportRangePreset.WEEK to "၁ ပတ်",
                    ReportRangePreset.MONTH to "၁ လ",
                    ReportRangePreset.THREE_MONTHS to "၃ လ",
                    ReportRangePreset.SIX_MONTHS to "၆ လ",
                    ReportRangePreset.YEAR to "၁ နှစ်"
                )
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(end = 8.dp)
            ) {
                items(rangePresets, key = { it.first.name }) { (item, label) ->
                    OutlinedButton(
                        onClick = { applyPreset(item) },
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (preset == item) PrimaryColor else Color.Transparent,
                            contentColor = if (preset == item) Color.White else PrimaryColor
                        ),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) { Text(label, fontSize = 12.sp) }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { customStartPicker.show() }, modifier = Modifier.weight(1f),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) {
                    Text(com.chris.mingalarpar.utils.AppText.t("From ${if (startAt > 0) displayDate.format(Date(startAt)) else "-"}", "မှ ${if (startAt > 0) displayDate.format(Date(startAt)) else "-"}"), fontSize = 11.sp)
                }
                OutlinedButton(onClick = { customEndPicker.show() }, modifier = Modifier.weight(1f),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) {
                    Text(com.chris.mingalarpar.utils.AppText.t("To ${if (endAt > 0) displayDate.format(Date(endAt)) else "-"}", "အထိ ${if (endAt > 0) displayDate.format(Date(endAt)) else "-"}"), fontSize = 11.sp)
                }
            }

            PrimaryScrollableTabRow(selectedTabIndex = tabIndex, containerColor = Color.White) {
                tabs.forEachIndexed { index, tab ->
                    Tab(
                        selected = tabIndex == index,
                        onClick = { tabIndex = index },
                        text = { Text(tab.title, fontSize = 12.sp, fontWeight = if (tabIndex == index) FontWeight.Bold else FontWeight.Normal) }
                    )
                }
            }

            when {
                loading && report == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                loadError.isNotBlank() && report == null -> Column(
                    Modifier.fillMaxSize().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(color = PrimaryColor)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "အစီရင်ခံစာ ပြင်ဆင်နေပါသည်...",
                        color = PrimaryColor,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Network / server ခဏနှေးနေနိုင်ပါသည်။",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { refreshKey++ },
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Try again", "ပြန်ကြိုးစားမည်")) }
                }
                report != null -> LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp)
                ) {
                    item {
                        when (tabs[tabIndex].key) {
                            "OVERVIEW" -> OverviewReportTab(report!!, ::openDetail)
                            "TRIPS" -> TripAnalyticsReportTab(startAt = startAt, endAt = endAt, refreshKey = refreshKey)
                            "DRIVERS" -> DriverReportsTab(currentRole = role, onSelect = { selectedDriverReportTarget = it })
                            "MONEY" -> MoneyFlowReportTab(report!!, ::openDetail)
                            "COMMISSION" -> CommissionReportTab(report!!)
                            "REDEEM" -> RedeemReportTab(report!!, ::openDetail)
                            "RANKING" -> RankingReportTab(report!!)
                            "DIRECT" -> DirectTransferReportTab(report!!, ::openDetail)
                        }
                    }
                }
            }
        }
    }

    detailCategory?.let { category ->
        ReportDetailDialog(
            category = category,
            rows = detailRows,
            totalCount = detailTotal,
            isLoading = detailLoading,
            hasMore = detailHasMore,
            error = detailError,
            onLoadMore = { loadDetail(category, append = true) },
            onDismiss = { detailCategory = null }
        )
    }
}

private fun datePicker(
    context: Context,
    timeZone: TimeZone,
    initial: Long,
    onPicked: (Long) -> Unit
): DatePickerDialog {
    val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = initial }
    return DatePickerDialog(
        context,
        { _, year, month, day ->
            val picked = Calendar.getInstance(timeZone).apply {
                clear()
                set(year, month, day, 12, 0, 0)
            }.timeInMillis
            onPicked(picked)
        },
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH),
        calendar.get(Calendar.DAY_OF_MONTH)
    )
}

private fun startOfDay(value: Long, timeZone: TimeZone): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = value
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun endOfDay(value: Long, timeZone: TimeZone): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = value
    set(Calendar.HOUR_OF_DAY, 23)
    set(Calendar.MINUTE, 59)
    set(Calendar.SECOND, 59)
    set(Calendar.MILLISECOND, 999)
}.timeInMillis

private fun captureReportScreenshot(context: Context, view: android.view.View, scope: CoroutineScope) {
    if (view.width <= 0 || view.height <= 0) {
        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Unable to save screenshot", "ပုံရိပ် မသိမ်းနိုင်ပါ"), Toast.LENGTH_SHORT).show()
        return
    }
    val bitmap = try {
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = android.graphics.Canvas(bmp)
            view.background?.draw(canvas) ?: canvas.drawColor(android.graphics.Color.WHITE)
            view.draw(canvas)
        }
    } catch (error: Throwable) {
        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Unable to save screenshot: ${error.message}", "ပုံရိပ် မသိမ်းနိုင်ပါ: ${error.message}"), Toast.LENGTH_SHORT).show()
        return
    }
    val appContext = context.applicationContext
    scope.launch(Dispatchers.IO) {
        val result = try {
            runCatching {
                val filename = "MingalarParTaxi_Report_${System.currentTimeMillis()}.png"
                val output: OutputStream? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES)
                    }
                    val uri = appContext.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    uri?.let(appContext.contentResolver::openOutputStream)
                } else {
                    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                    java.io.FileOutputStream(java.io.File(directory, filename))
                }
                val stream = output ?: error("Cannot open output stream")
                stream.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally {
            bitmap.recycle()
        }
        withContext(Dispatchers.Main) {
            result.onSuccess {
                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("report screenshot saved.", "အစီရင်ခံစာ ပုံရိပ် သိမ်းပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Unable to save screenshot: ${it.message}", "ပုံရိပ် မသိမ်းနိုင်ပါ: ${it.message}"), Toast.LENGTH_SHORT).show()
            }
        }
    }
}
