package com.chris.mingalarpar.ui.screens.customer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.repository.CustomerJourneyRepository
import com.chris.mingalarpar.ui.theme.MPBrand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerWalletLegacyScreen(onBack: () -> Unit, currentUserId: String = "", currentPhone: String = "") {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var balance by remember(currentUserId) { mutableIntStateOf(0) }
    var amount by rememberSaveable(currentUserId) { mutableStateOf("") }
    var method by rememberSaveable(currentUserId) { mutableStateOf("KBZPay") }
    var uriText by rememberSaveable(currentUserId) { mutableStateOf("") }
    var code by rememberSaveable(currentUserId) { mutableStateOf("") }
    var operationKey by rememberSaveable(currentUserId) { mutableStateOf("") }
    var fileId by rememberSaveable(currentUserId) { mutableStateOf("") }
    var uploaded by rememberSaveable(currentUserId) { mutableStateOf(false) }
    var draftLocked by rememberSaveable(currentUserId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var deposits by remember(currentUserId) { mutableStateOf(emptyList<JSONObject>()) }
    var ledger by remember(currentUserId) { mutableStateOf(emptyList<JSONObject>()) }
    var depositCursor by remember { mutableStateOf("") }
    var ledgerCursor by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }

    suspend fun refresh() {
        if (loading) return
        loading = true
        try {
            val dep = CustomerJourneyRepository.walletHistory("deposits")
            val hist = CustomerJourneyRepository.walletHistory("ledger")
            balance = dep.optInt("customerTripBalance")
            deposits = CustomerJourneyRepository.rows(dep)
            ledger = CustomerJourneyRepository.rows(hist)
            depositCursor = dep.optString("nextCursor")
            ledgerCursor = hist.optString("nextCursor")
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { message = error.message ?: "Wallet ဖတ်မရပါ။ Refresh ပြန်လုပ်ပါ။" }
        finally { loading = false }
    }
    CustomerJourneyUpdates(currentUserId, currentPhone, repairActive = deposits.any { it.optString("status") == "pending" }, onRefresh = { refresh() })
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (!draftLocked && uri != null) { uriText = uri.toString(); uploaded = false; fileId = ""; operationKey = "" }
    }
    fun sendDeposit() {
        if (busy) return
        val value = amount.toIntOrNull() ?: 0
        if (value !in 5000..100_000_000 || uriText.isBlank()) { message = "အနည်းဆုံး ၅၀၀၀ Ks နှင့် ငွေလွှဲပြေစာ လိုအပ်ပါသည်။"; return }
        if (operationKey.isBlank()) operationKey = "customer-deposit:" + UUID.randomUUID()
        if (fileId.isBlank()) fileId = "cw_" + UUID.randomUUID().toString().replace("-", "")
        busy = true
        draftLocked = true
        message = ""
        scope.launch {
            try {
                if (!uploaded) { CustomerJourneyRepository.uploadReceipt(context, Uri.parse(uriText), fileId); uploaded = true }
                val result = CustomerJourneyRepository.submitDeposit(value, method, fileId, operationKey)
                message = "✓ ငွေသွင်းလွှာ ${result.optString("requestId")} တင်ပြီးပါပြီ။ Staff အတည်ပြုချက် စောင့်နေပါသည်။"
                amount = ""; uriText = ""; operationKey = ""; fileId = ""; uploaded = false; draftLocked = false
                refresh()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (!uploaded) draftLocked = false; message = (error.message ?: "ငွေသွင်းလွှာ တင်မရပါ။") + "\nပြန်တင်ရာတွင် တူညီသည့် Request ကိုပဲ ပြန်စစ်ပေးမည်။" }
            finally { busy = false }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Customer Trip Wallet ငွေဖြည့်ရန်") },
        text = { Text("$method မှ $amount Ks ငွေလွှဲပြေစာကို တင်မည်။ Approve ပြီးမှ Wallet ထဲဝင်မည်။") },
        confirmButton = { TextButton(onClick = { confirm = false; sendDeposit() }) { Text("တင်မည်") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("မလုပ်တော့ပါ") } })

    Scaffold(topBar = { TopAppBar(title = { Text("Customer · Trip Wallet") },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        actions = { TextButton(onClick = { scope.launch { refresh() } }, enabled = !loading) { Text("Refresh") } }) },
        containerColor = MPBrand.Background) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MPBrand.Red), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Icon(Icons.Default.AccountBalanceWallet, null, tint = Color.White)
                        Text("${java.text.NumberFormat.getNumberInstance().format(balance)} Ks", fontSize = 30.sp, fontWeight = FontWeight.Black, color = Color.White)
                        Text("ခရီးစဉ်ကျသင့်ငွေအတွက်သာ • Driver Wallet နှင့် သီးခြား", color = Color.White)
                    }
                }
            }
            if (message.isNotBlank()) item { Text(message, color = if (message.startsWith("✓")) MPBrand.Success else MPBrand.Danger) }
            item {
                Text("KPay / Wave Pay ငွေဖြည့်ရန်", fontWeight = FontWeight.Bold)
                // Matches the existing Mingalarpar bank top-up destination in TopUpScreen.
                Text("KBZ Pay / Wave Pay • Nyein Chan")
                TextButton(onClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Mingalarpar top up", "09000000102"))
                }) { Text("09000000102  •  Copy") }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(selected = method == "KBZPay", onClick = { method = "KBZPay" }, enabled = !busy && !draftLocked, label = { Text("KPay") })
                    FilterChip(selected = method == "WavePay", onClick = { method = "WavePay" }, enabled = !busy && !draftLocked, label = { Text("Wave Pay") })
                }
                OutlinedTextField(amount, { amount = it.filter(Char::isDigit).take(9) }, label = { Text("ငွေပမာဏ (အနည်းဆုံး 5000 Ks)") },
                    enabled = !busy && !draftLocked, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                if (uriText.isNotBlank()) AsyncImage(model = Uri.parse(uriText), contentDescription = "Receipt", modifier = Modifier.fillMaxWidth().height(160.dp))
                TextButton(onClick = { picker.launch("image/*") }, enabled = !busy && !draftLocked) { Text("ငွေလွှဲပြေစာ ရွေးမည်") }
                Button(onClick = { confirm = true }, enabled = !busy && uriText.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "တင်နေသည်…" else if (draftLocked) "တူညီသော Request ပြန်တင် / စစ်မည်" else "ငွေသွင်းလွှာ တင်မည်")
                }
            }
            item {
                HorizontalDivider()
                Text("Redeem Code", fontWeight = FontWeight.Bold)
                OutlinedTextField(code, { code = it.trim().uppercase(Locale.ROOT).take(32) }, label = { Text("Code") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    if (busy || code.isBlank()) return@Button
                    busy = true
                    scope.launch {
                        try {
                            val out = V39BusinessApi.call("CUSTOMER_WALLET_REDEEM_CODE", JSONObject().put("code", code)
                                .put("operationKey", "customer-code:${currentUserId}:${code}"))
                            balance = out.optInt("customerTripBalance", balance)
                            message = "✓ ${out.optInt("amount")} Ks ဖြည့်ပြီးပါပြီ။"; code = ""; refresh()
                        } catch (error: CancellationException) { throw error }
                        catch (error: Exception) { message = error.message ?: "Code ဖြည့်မရပါ။" }
                        finally { busy = false }
                    }
                }, enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Trip Wallet ထဲ ဖြည့်မည်") }
            }
            item { Text("ငွေသွင်းလွှာ မှတ်တမ်း", fontWeight = FontWeight.Bold) }
            items(deposits, key = { "deposit:" + it.optString("\$id") }) { row -> CustomerWalletHistoryRow(row, true) }
            if (depositCursor.isNotBlank()) item { TextButton(onClick = { scope.launch {
                try { val out = CustomerJourneyRepository.walletHistory("deposits", depositCursor); deposits = (deposits + CustomerJourneyRepository.rows(out)).distinctBy { it.optString("\$id") }; depositCursor = out.optString("nextCursor") }
                catch (error: CancellationException) { throw error } catch (error: Exception) { message = error.message.orEmpty() }
            } }) { Text("နောက်ထပ် ငွေသွင်းလွှာများ") } }
            item { Text("Wallet အသုံးပြုမှု မှတ်တမ်း", fontWeight = FontWeight.Bold) }
            items(ledger, key = { "ledger:" + it.optString("\$id") }) { row -> CustomerWalletHistoryRow(row, false) }
            if (ledgerCursor.isNotBlank()) item { TextButton(onClick = { scope.launch {
                try { val out = CustomerJourneyRepository.walletHistory("ledger", ledgerCursor); ledger = (ledger + CustomerJourneyRepository.rows(out)).distinctBy { it.optString("\$id") }; ledgerCursor = out.optString("nextCursor") }
                catch (error: CancellationException) { throw error } catch (error: Exception) { message = error.message.orEmpty() }
            } }) { Text("နောက်ထပ် Wallet မှတ်တမ်းများ") } }
        }
    }
}

@Composable
private fun CustomerWalletHistoryRow(row: JSONObject, deposit: Boolean) {
    val timestamp = row.optLong("timestamp")
    val formatted = remember(timestamp) { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(timestamp)) }
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MPBrand.White), border = BorderStroke(1.dp, MPBrand.Divider)) {
        Column(Modifier.padding(14.dp)) {
            Text("${row.optInt("amount")} Ks • ${if (deposit) row.optString("paymentMethod") else row.optString("type")}", fontWeight = FontWeight.Bold)
            if (deposit) Text(when (row.optString("status")) { "pending" -> "စစ်ဆေးရန် စောင့်ဆိုင်းဆဲ"; "completed" -> "အတည်ပြုပြီး / Wallet ထဲဝင်ပြီး"; "rejected" -> "ငြင်းပယ်ထားသည်"; else -> row.optString("status") })
            else Text(row.optString("description"))
            Text(formatted, fontSize = 12.sp, color = MPBrand.Muted)
        }
    }
}
