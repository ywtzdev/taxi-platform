package com.chris.mingalarpar.ui.screens.staff

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.taxi.core.backend.V39BackendException
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors
import com.chris.mingalarpar.ui.theme.MPBrand
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

private val YANGON: TimeZone = TimeZone.getTimeZone("Asia/Yangon")
private fun ks(v: Long) = NumberFormat.getIntegerInstance(Locale.US).format(v) + " Ks"
private fun company(t: String) = if (t == "callme") "Call Me" else if (t == "mingalarpar") "Mingalarpar" else t
private fun dateText(ms: Long): String = if (ms <= 0) "" else
    SimpleDateFormat("dd-MM-yyyy hh:mm a", Locale.US).apply { timeZone = YANGON }.format(Date(ms))
private fun dayKeyOf(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = YANGON }.format(Date(ms))
private fun displayDateOf(ms: Long): String =
    SimpleDateFormat("dd-MM-yyyy", Locale.US).apply { timeZone = YANGON }.format(Date(ms))
private fun monthKey(cal: Calendar) = "%04d-%02d".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal data class TransferDailySummary(
    val dayKey: String,
    val displayDate: String,
    val label: String,
    val count: Int,
    val receiveCount: Int,
    val receiveKs: Long,
    val payCount: Int,
    val payKs: Long,
    val openCount: Int,
    val inSettlementCount: Int,
    val settledCount: Int
) {
    val statusLabel: String
        get() = when {
            openCount == 0 && inSettlementCount == 0 && settledCount > 0 -> "ရှင်းပြီး"
            openCount == 0 && inSettlementCount > 0 -> "ရှင်းနေဆဲ"
            settledCount > 0 || inSettlementCount > 0 -> "တစ်စိတ်တစ်ပိုင်း"
            else -> "မရှင်းရသေး"
        }
}

internal data class TransferItemRecord(
    val completedAt: Long,
    val direction: String,
    val amountKs: Long,
    val settled: Boolean = false,
    val inSettlement: Boolean = false
)

internal fun groupTransferItemsByDay(
    items: List<JSONObject>,
    nowMs: Long = System.currentTimeMillis()
): List<TransferDailySummary> = groupTransferRecordsByDay(
    items.map {
        TransferItemRecord(
            completedAt = it.optLong("completedAt"),
            direction = it.optString("direction"),
            amountKs = it.optLong("amountKs"),
            settled = it.optBoolean("settled"),
            inSettlement = it.optBoolean("inSettlement")
        )
    },
    nowMs
)

internal fun groupTransferRecordsByDay(
    items: List<TransferItemRecord>,
    nowMs: Long = System.currentTimeMillis()
): List<TransferDailySummary> {
    if (items.isEmpty()) return emptyList()
    val todayCal = Calendar.getInstance(YANGON).apply { timeInMillis = nowMs }
    val todayKey = dayKeyOf(todayCal.timeInMillis)
    val yesterdayKey = dayKeyOf(todayCal.apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis)

    data class Acc(
        val dayKey: String,
        val displayDate: String,
        var count: Int = 0,
        var receiveCount: Int = 0,
        var receiveKs: Long = 0L,
        var payCount: Int = 0,
        var payKs: Long = 0L,
        var openCount: Int = 0,
        var inSettlementCount: Int = 0,
        var settledCount: Int = 0
    )

    val byDay = linkedMapOf<String, Acc>()
    for (item in items) {
        val ts = item.completedAt
        val dk = if (ts > 0) dayKeyOf(ts) else "0000-00-00"
        val dd = if (ts > 0) displayDateOf(ts) else "-"
        val acc = byDay.getOrPut(dk) { Acc(dk, dd) }
        val amount = item.amountKs
        acc.count++
        if (item.direction == "RECEIVE") {
            acc.receiveCount++
            acc.receiveKs += amount
        } else {
            acc.payCount++
            acc.payKs += amount
        }
        when {
            item.settled -> acc.settledCount++
            item.inSettlement -> acc.inSettlementCount++
            else -> acc.openCount++
        }
    }

    return byDay.values.sortedByDescending { it.dayKey }.map { acc ->
        val label = when (acc.dayKey) {
            todayKey -> "ဒီနေ့ - ${acc.displayDate}"
            yesterdayKey -> "မနေ့က - ${acc.displayDate}"
            else -> acc.displayDate
        }
        TransferDailySummary(
            dayKey = acc.dayKey,
            displayDate = acc.displayDate,
            label = label,
            count = acc.count,
            receiveCount = acc.receiveCount,
            receiveKs = acc.receiveKs,
            payCount = acc.payCount,
            payKs = acc.payKs,
            openCount = acc.openCount,
            inSettlementCount = acc.inSettlementCount,
            settledCount = acc.settledCount
        )
    }
}

internal object TransferRecordsApi {
    suspend fun list(kind: String, month: String) = V39BusinessApi.call("TRANSFER_COMMISSION_LIST",
        JSONObject().put("kind", kind).apply { if (month.isNotBlank()) put("month", month) })
    suspend fun preview() = V39BusinessApi.call("TRANSFER_SETTLEMENT_PREVIEW")
    suspend fun settlements() = V39BusinessApi.call("TRANSFER_SETTLEMENT_LIST")
    suspend fun detail(id: String) = V39BusinessApi.call("TRANSFER_SETTLEMENT_DETAIL", JSONObject().put("settlementId", id))
    suspend fun create(note: String) = V39BusinessApi.call("TRANSFER_SETTLEMENT_CREATE",
        JSONObject().put("note", note).put("operationKey", "settle-" + UUID.randomUUID()))
    suspend fun approve(id: String) = V39BusinessApi.call("TRANSFER_SETTLEMENT_APPROVE",
        JSONObject().put("settlementId", id).put("operationKey", "settle-approve-$id"))
    suspend fun reject(id: String, reason: String) = V39BusinessApi.call("TRANSFER_SETTLEMENT_REJECT",
        JSONObject().put("settlementId", id).put("reason", reason).put("operationKey", "settle-reject-$id-" + UUID.randomUUID()))

    fun message(e: Throwable): String = when ((e as? V39BackendException)?.code) {
        "TRANSFER_RECORDS_DENIED" -> "ကြည့်ရှုခွင့် မရှိပါ။"
        "TRANSFER_SETTLEMENT_ADMIN_ONLY" -> "Admin သာ လုပ်ဆောင်နိုင်ပါသည်။"
        "TRANSFER_SETTLEMENT_PENDING" -> "Approve မပြီးသေးသော Request တစ်ခု ရှိနေပါသည်။"
        "TRANSFER_SETTLEMENT_EMPTY" -> "ရှင်းရန် စာရင်း မရှိပါ။"
        "TRANSFER_SETTLEMENT_WAITING_PEER" -> "အခြားကုမ္ပဏီ၏ Approve ကို စောင့်နေပါသည်။"
        "TRANSFER_SETTLEMENT_REJECT_PEER_ONLY" -> "အခြားကုမ္ပဏီကသာ ပယ်နိုင်ပါသည်။"
        "TRANSFER_SETTLEMENT_CLOSED" -> "ပြီးဆုံး (သို့) ပယ်ပြီး ဖြစ်ပါသည်။"
        "TRANSFER_NOT_CONFIGURED" -> "Order လွှဲပြောင်းခြင်း ဖွင့်ထားခြင်း မရှိပါ။"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "လုပ်ဆောင်၍ မရပါ။ ပြန်ကြိုးစားပါ။"
    }
    fun rejectReason(code: String) = when (code) {
        "TRANSFER_SETTLEMENT_OUT_OF_SYNC" -> "စာရင်း နှစ်ဖက် မကိုက်သေးပါ။ ခဏနေ ပြန်တင်ပါ။"
        "TRANSFER_SETTLEMENT_PENDING" -> "ဟိုဘက်တွင် အခြား request တစ်ခု စောင့်နေပါသည်။"
        else -> code
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferRecordsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").replace("-", "").lowercase()
    val canView = role in setOf("admin", "superadmin", "adminrole", "superadminrole")
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        containerColor = MPBrand.Background,
        topBar = {
            TopAppBar(
                title = { Text("လွှဲပြောင်းစာရင်း", fontWeight = FontWeight.Bold, color = MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MPBrand.White) } },
                colors = mpPremiumTopAppBarColors()
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!canView) {
                Text("ကြည့်ရှုခွင့် မရှိပါ။", color = MPBrand.Danger, modifier = Modifier.padding(16.dp))
                return@Column
            }
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp, containerColor = MPBrand.White) {
                listOf("Admin Commission", "Driver Commission", "ဒါဏ်ကြေး", "စာရင်းရှင်း").forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title, maxLines = 1) })
                }
            }
            when (tab) {
                0 -> CommissionList("ADMIN")
                1 -> CommissionList("DRIVER")
                2 -> CommissionList("PENALTY")
                else -> SettlementTab()
            }
        }
    }
}

@Composable
private fun CommissionList(kind: String) {
    val cal = remember(kind) { Calendar.getInstance(YANGON) }
    var month by remember(kind) { mutableStateOf(monthKey(cal)) }
    var allMonths by remember(kind) { mutableStateOf(false) }
    var data by remember(kind) { mutableStateOf<JSONObject?>(null) }
    var error by remember(kind) { mutableStateOf("") }
    var reload by remember(kind) { mutableIntStateOf(0) }
    LaunchedEffect(kind, month, allMonths, reload) {
        error = ""; data = null
        runCatching { TransferRecordsApi.list(kind, if (allMonths) "" else month) }
            .onSuccess { data = it }.onFailure { error = TransferRecordsApi.message(it) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !allMonths, onClick = { cal.add(Calendar.MONTH, -1); month = monthKey(cal) }) { Text("◀") }
            Text(if (allMonths) "လအားလုံး" else month, fontWeight = FontWeight.Bold)
            TextButton(enabled = !allMonths, onClick = { cal.add(Calendar.MONTH, 1); month = monthKey(cal) }) { Text("▶") }
            Spacer(Modifier.weight(1f))
            FilterChip(selected = allMonths, onClick = { allMonths = !allMonths }, label = { Text("အားလုံး") })
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, "Refresh") }
        }
        val d = data
        when {
            error.isNotBlank() -> Text(error, color = MPBrand.Danger)
            d == null -> CircularProgressIndicator(Modifier.padding(16.dp), color = MPBrand.Navy)
            else -> {
                val s = d.optJSONObject("summary") ?: JSONObject()
                val us = company(d.optString("company"))
                Card(
                    Modifier.fillMaxWidth(),
                    shape = MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = MPBrand.White)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("$us ရရန် (မရှင်းရသေး): ${ks(s.optLong("receiveOpen"))}", fontWeight = FontWeight.Bold, color = MPBrand.Success)
                        Text("$us ပေးရန် (မရှင်းရသေး): ${ks(s.optLong("payOpen"))}", fontWeight = FontWeight.Bold, color = MPBrand.Danger)
                        Text("စုစုပေါင်း ရရန် ${ks(s.optLong("receiveTotal"))} • ပေးရန် ${ks(s.optLong("payTotal"))}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                val days = remember(d) { groupTransferItemsByDay(d.optJSONArray("items").objects()) }
                if (days.isEmpty()) Text("စာရင်း မရှိပါ။", modifier = Modifier.padding(16.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    items(days, key = { it.dayKey }) { DailySummaryCard(it) }
                }
            }
        }
    }
}

@Composable
private fun DailySummaryCard(day: TransferDailySummary) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = MPBrand.White)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(day.label, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${day.statusLabel} • ${day.count} ခု", style = MaterialTheme.typography.bodySmall)
            }
            if (day.receiveKs > 0) {
                Text(
                    "ရရန်: ${ks(day.receiveKs)} (${day.receiveCount} ခု)",
                    fontWeight = FontWeight.SemiBold,
                    color = MPBrand.Success
                )
            }
            if (day.payKs > 0) {
                Text(
                    "ပေးရန်: ${ks(day.payKs)} (${day.payCount} ခု)",
                    fontWeight = FontWeight.SemiBold,
                    color = MPBrand.Danger
                )
            }
        }
    }
}

@Composable
private fun SettlementTab() {
    val scope = rememberGuardedCoroutineScope()
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var list by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var messageIsError by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var askNote by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf("") }
    LaunchedEffect(reload) {
        error = ""
        runCatching { TransferRecordsApi.preview() to TransferRecordsApi.settlements() }
            .onSuccess { preview = it.first; list = it.second }.onFailure { error = TransferRecordsApi.message(it) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("မရှင်းရသေးသော စာရင်း", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, "Refresh") }
        }
        if (error.isNotBlank()) Text(error, color = MPBrand.Danger)
        val p = preview
        if (p == null && error.isBlank()) CircularProgressIndicator(color = MPBrand.Navy)
        if (p != null) {
            TotalsCard(p)
            if (p.optInt("itemCount") > 0) {
                Text("Admin: Call Me ${ks(p.optJSONObject("admin")?.optLong("callmeOwes") ?: 0)} • Mingalarpar ${ks(p.optJSONObject("admin")?.optLong("mingalarparOwes") ?: 0)}", style = MaterialTheme.typography.bodySmall)
                Text("Driver: Call Me ${ks(p.optJSONObject("driver")?.optLong("callmeOwes") ?: 0)} • Mingalarpar ${ks(p.optJSONObject("driver")?.optLong("mingalarparOwes") ?: 0)}", style = MaterialTheme.typography.bodySmall)
                Text("ဒါဏ်ကြေး: Call Me ${ks(p.optJSONObject("penalty")?.optLong("callmeOwes") ?: 0)} • Mingalarpar ${ks(p.optJSONObject("penalty")?.optLong("mingalarparOwes") ?: 0)}", style = MaterialTheme.typography.bodySmall)
            }
            if (p.optBoolean("canRequest")) {
                Button(
                    enabled = !busy,
                    onClick = { askNote = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MPBrand.ButtonShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Navy, contentColor = MPBrand.White)
                ) { Text("စာရင်းရှင်း Request တင်မည်") }
            }
        }
        if (message.isNotBlank()) Text(message, color = if (messageIsError) MPBrand.Danger else MPBrand.Success, fontWeight = FontWeight.SemiBold)
        HorizontalDivider()
        Text("စာရင်းရှင်း မှတ်တမ်း", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        val rows = list?.optJSONArray("settlements").objects()
        if (list != null && rows.isEmpty()) Text("မှတ်တမ်း မရှိသေးပါ။")
        rows.forEach { s -> SettlementRow(s) { openId = s.optString("settlementId") } }
    }
    if (askNote) {
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!busy) askNote = false },
            shape = MPBrand.CardShape,
            containerColor = MPBrand.SurfaceSoft,
            title = { Text("စာရင်းရှင်း Request", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(300) },
                    enabled = !busy,
                    label = { Text("မှတ်ချက် (Optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MPBrand.FieldShape
                )
            },
            confirmButton = {
                Button(
                    enabled = !busy,
                    shape = MPBrand.ButtonShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Navy, contentColor = MPBrand.White),
                    onClick = {
                        busy = true; message = ""; messageIsError = false
                        scope.launch {
                            runCatching { TransferRecordsApi.create(note.trim()) }
                                .onSuccess { message = "Request တင်ပြီးပါပြီ။"; messageIsError = false; askNote = false; reload++ }
                                .onFailure { message = TransferRecordsApi.message(it); messageIsError = true; askNote = false }
                            busy = false
                        }
                    }
                ) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MPBrand.White)
                    else Text("တင်မည်")
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { askNote = false }) { Text("ပိတ်မည်") } }
        )
    }
    if (openId.isNotBlank()) SettlementDetailDialog(openId, onClose = { openId = "" }, onChanged = { reload++ })
}

@Composable
private fun TotalsCard(t: JSONObject) {
    val netPayer = t.optString("netPayer")
    val payee = if (netPayer == "callme") "mingalarpar" else "callme"
    Card(
        Modifier.fillMaxWidth(),
        shape = MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = MPBrand.White)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Call Me ပေးရန်: ${ks(t.optLong("callmeOwes"))}")
            Text("Mingalarpar ပေးရန်: ${ks(t.optLong("mingalarparOwes"))}")
            HorizontalDivider()
            Text(
                if (netPayer.isBlank()) "အသားတင်: 0 Ks" else "အသားတင်: ${company(netPayer)} → ${company(payee)} ${ks(t.optLong("netAmount"))}",
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun statusText(s: JSONObject): String = when (s.optString("status")) {
    "completed" -> "ပြီးဆုံး"
    "rejected" -> "ပယ်ပြီး"
    else -> if (s.optString("waitingFor").isNotBlank()) "${company(s.optString("waitingFor"))} Approve စောင့်နေ" else "စောင့်နေ"
}

@Composable
private fun SettlementRow(s: JSONObject, onOpen: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = MPBrand.White)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(dateText(s.optLong("createdAt")), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(statusText(s), fontWeight = FontWeight.Bold)
            }
            val net = s.optString("netPayer")
            Text("Call Me ${ks(s.optLong("callmeOwes"))} • Mingalarpar ${ks(s.optLong("mingalarparOwes"))}", style = MaterialTheme.typography.bodySmall)
            Text(if (net.isBlank()) "အသားတင်: 0 Ks" else "အသားတင်: ${company(net)} ပေးရန် ${ks(s.optLong("netAmount"))}", style = MaterialTheme.typography.bodySmall)
            Text("${s.optJSONObject("createdBy")?.optString("name").orEmpty()} (${company(s.optString("createdCompany"))}) • ${s.optInt("itemCount")} ခု", style = MaterialTheme.typography.bodySmall)
            if (s.optBoolean("syncing")) Text("ပို့နေဆဲ…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

@Composable
private fun SettlementDetailDialog(id: String, onClose: () -> Unit, onChanged: () -> Unit) {
    val scope = rememberGuardedCoroutineScope()
    var data by remember(id) { mutableStateOf<JSONObject?>(null) }
    var error by remember(id) { mutableStateOf("") }
    var busy by remember(id) { mutableStateOf(false) }
    var rejecting by remember(id) { mutableStateOf(false) }
    var reason by remember(id) { mutableStateOf("") }
    var reload by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, reload) {
        runCatching { TransferRecordsApi.detail(id) }.onSuccess { data = it; error = "" }.onFailure { error = TransferRecordsApi.message(it) }
    }
    fun act(block: suspend () -> Unit) {
        busy = true; error = ""
        scope.launch {
            runCatching { block() }.onSuccess { onChanged(); reload++; rejecting = false }.onFailure { error = TransferRecordsApi.message(it) }
            busy = false
        }
    }
    val d = data
    val s = d?.optJSONObject("settlement")
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        shape = MPBrand.CardShape,
        containerColor = MPBrand.SurfaceSoft,
        title = { Text("စာရင်းရှင်း အသေးစိတ်", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (d == null || s == null) { if (error.isBlank()) CircularProgressIndicator(color = MPBrand.Navy) } else {
                    Text(statusText(s), fontWeight = FontWeight.Bold)
                    TotalsCard(s)
                    if (s.optString("note").isNotBlank()) Text("မှတ်ချက်: ${s.optString("note")}")
                    val approvals = s.optJSONArray("approvals").objects()
                    if (approvals.isNotEmpty()) {
                        Text("Approve", fontWeight = FontWeight.Bold)
                        approvals.forEach { a ->
                            Text("✓ ${a.optString("name")} (${company(a.optString("tenant"))}) • ${dateText(a.optLong("at"))}", style = MaterialTheme.typography.bodySmall, color = MPBrand.Success)
                        }
                    }
                    s.optJSONObject("rejection")?.let { r ->
                        Text("✗ ${r.optString("name")} (${company(r.optString("tenant"))}) • ${TransferRecordsApi.rejectReason(r.optString("reason"))}", color = MPBrand.Danger)
                    }
                    val daily = remember(d) { groupTransferItemsByDay(d.optJSONArray("items").objects()) }
                    if (daily.isNotEmpty()) {
                        HorizontalDivider()
                        Text("နေ့အလိုက် (${s.optInt("itemCount")} ခု)", fontWeight = FontWeight.Bold)
                        daily.forEach { day ->
                            val parts = buildList {
                                if (day.receiveKs > 0) add("ရရန် ${ks(day.receiveKs)}")
                                if (day.payKs > 0) add("ပေးရန် ${ks(day.payKs)}")
                            }.joinToString(" • ")
                            Text("${day.label} • $parts (${day.count} ခု)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (rejecting) OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it.take(300) },
                        enabled = !busy,
                        label = { Text("ပယ်ရသည့် အကြောင်းရင်း") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MPBrand.FieldShape
                    )
                }
                if (error.isNotBlank()) Text(error, color = MPBrand.Danger)
            }
        },
        confirmButton = {
            Row {
                if (d?.optBoolean("canReject") == true) {
                    OutlinedButton(
                        enabled = !busy,
                        shape = MPBrand.ButtonShape,
                        onClick = {
                            if (!rejecting) {
                                error = ""
                                rejecting = true
                            } else {
                                val trimmedReason = reason.trim()
                                if (trimmedReason.isBlank()) {
                                    error = "ပယ်ရသည့် အကြောင်းရင်း ရေးပါ။"
                                } else {
                                    act { TransferRecordsApi.reject(id, trimmedReason) }
                                }
                            }
                        }
                    ) {
                        if (busy && rejecting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MPBrand.Danger)
                        } else {
                            Text(if (rejecting) "ပယ်မည် (အတည်ပြု)" else "ပယ်မည်", color = MPBrand.Danger)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                if (d?.optBoolean("canApprove") == true && !rejecting) {
                    Button(
                        enabled = !busy,
                        shape = MPBrand.ButtonShape,
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Success, contentColor = MPBrand.White),
                        onClick = { act { TransferRecordsApi.approve(id) } }
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MPBrand.White)
                        } else {
                            Text("Approve")
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("ပိတ်မည်") } }
    )
}
