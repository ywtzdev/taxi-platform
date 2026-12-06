package com.chris.mingalarpar.ui.screens.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.launch
import org.json.JSONObject

private data class CustomerAdminRow(
    val userId: String,
    val name: String,
    val phone: String,
    val walletBalance: Int,
    val bannedUntil: Long
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerManagementScreen(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit
) {
    val role = currentUserAccount?.role.orEmpty().trim().replace(" ", "").lowercase()
    val canManage = role in setOf("superadmin", "admin", "monitor")
    val canAdmin = role in setOf("superadmin", "admin")
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var rows by remember { mutableStateOf<List<CustomerAdminRow>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var refreshError by remember { mutableStateOf("") }
    var resetTarget by remember { mutableStateOf<CustomerAdminRow?>(null) }
    var topupTarget by remember { mutableStateOf<CustomerAdminRow?>(null) }
    var deleteTarget by remember { mutableStateOf<CustomerAdminRow?>(null) }
    var input by remember { mutableStateOf("") }
    var issuedPin by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sessionEpoch by com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState()
    LaunchedEffect(sessionEpoch) { issuedPin = null; resetTarget = null }

    suspend fun reload(preserveMessage: Boolean = false) {
        loading = true
        refreshError = ""
        if (!preserveMessage) message = ""
        runCatching {
            V39BusinessApi.call(
                "CUSTOMER_ADMIN_LIST",
                JSONObject().put("search", search).put("limit", 100).put("offset", 0)
            )
        }.onSuccess { result ->
            val array = result.optJSONArray("items")
            rows = buildList {
                if (array != null) for (i in 0 until array.length()) {
                    val x = array.optJSONObject(i) ?: continue
                    add(
                        CustomerAdminRow(
                            userId = x.optString("userId"),
                            name = x.optString("name"),
                            phone = x.optString("phone"),
                            walletBalance = x.optInt("walletBalance", 0),
                            bannedUntil = x.optLong("bannedUntil", 0L)
                        )
                    )
                }
            }
        }.onFailure { refreshError = it.message ?: "Customer list မရပါ" }
        loading = false
    }

    LaunchedEffect(canManage) { if (canManage) reload() }

    fun runAction(action: String, payload: JSONObject, success: String) {
        scope.launch {
            loading = true
            runCatching {
                if (action == "CUSTOMER_ADMIN_DIRECT_TOPUP") {
                    V39BusinessApi.financial(action, payload,
                        "customer-direct-topup:${payload.getString("userId")}:${payload.getInt("amount")}")
                } else V39BusinessApi.call(action, payload)
            }
                .onSuccess { message = success; reload(preserveMessage = true) }
                .onFailure { message = it.message ?: "Operation မအောင်မြင်ပါ" }
            loading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Customer များ", fontWeight = FontWeight.Black) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = {
                    IconButton(enabled = canManage && !loading, onClick = { scope.launch { reload() } }) {
                        Icon(Icons.Default.Refresh, "Refresh")
                    }
                }
            )
        }
    ) { pad ->
        if (!canManage) {
            Box(Modifier.fillMaxSize().padding(pad).padding(24.dp)) {
                Text("Customer Management ကို SuperAdmin / Admin / Monitor သာ အသုံးပြုနိုင်ပါသည်။")
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.chris.mingalarpar.ui.screens.superadmin.PendingRegistrationSection(
                    currentReviewer = currentUserAccount,
                    customerOnly = true,
                    onApproved = { scope.launch { reload() } }
                )
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Name / Phone / Customer ID") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        IconButton(onClick = { scope.launch { reload() } }) { Icon(Icons.Default.Search, null) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
                if (refreshError.isNotBlank()) {
                    Text("စာရင်းပြန်ဖတ်ရန်လိုသည်: $refreshError", color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = !loading, onClick = { scope.launch { reload(preserveMessage = true) } }) { Text("စာရင်းပြန်ဖတ်မည်") }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(rows, key = { it.userId }) { c ->
                        ElevatedCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(c.name.ifBlank { "Customer" }, fontWeight = FontWeight.Bold)
                                Text("${c.userId} • ${c.phone}")
                                if (role == "superadmin") com.taxi.core.ui.components.PermanentPhoneBanAction(
                                    accountId = "", customerUserId = c.userId, label = "${c.userId} • ${c.phone}",
                                    onChanged = { scope.launch { reload() } }
                                )
                                Text("Wallet: ${java.text.NumberFormat.getNumberInstance().format(c.walletBalance)} Ks")
                                if (c.bannedUntil > System.currentTimeMillis()) {
                                    Text("BANNED", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                }
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AssistChip(
                                        enabled = canManage && !loading,
                                        onClick = {
                                            val active = c.bannedUntil > System.currentTimeMillis()
                                            val until = if (active) 0L else System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000
                                            runAction(
                                                "CUSTOMER_ADMIN_SET_BAN",
                                                JSONObject().put("userId", c.userId).put("bannedUntil", until),
                                                if (active) "Customer Ban ဖြုတ်ပြီးပါပြီ" else "Customer ကို 7 ရက် Ban လုပ်ပြီးပါပြီ"
                                            )
                                        },
                                        label = { Text(if (c.bannedUntil > System.currentTimeMillis()) "Unban" else "Ban 7d") },
                                        leadingIcon = { Icon(Icons.Default.Block, null) }
                                    )
                                    AssistChip(
                                        enabled = canManage && !loading,
                                        onClick = { input = ""; resetTarget = c },
                                        label = { Text("Reset Password") },
                                        leadingIcon = { Icon(Icons.Default.Lock, null) }
                                    )
                                    if (canAdmin) {
                                        AssistChip(
                                        enabled = !loading,
                                            onClick = { input = ""; topupTarget = c },
                                            label = { Text("Top-up") },
                                            leadingIcon = { Icon(Icons.Default.AccountBalanceWallet, null) }
                                        )
                                        AssistChip(
                                        enabled = !loading,
                                            onClick = { deleteTarget = c },
                                            label = { Text("Delete") },
                                            leadingIcon = { Icon(Icons.Default.Delete, null) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    resetTarget?.let { c ->
        AlertDialog(
            onDismissRequest = { resetTarget = null },
            title = { Text("Reset Customer Password") },
            text = { Text("Customer ၏ Passcode ကို default 1234 သို့ Reset ချပါမည်။ နောက် Login တွင် Passcode အသစ် (အနည်းဆုံး ၆ လုံး) ချက်ချင်းပြောင်းရပါမည်။") },
            confirmButton = {
                Button(
                    enabled = !loading && canManage,
                    onClick = {
                        resetTarget = null
                        scope.launch {
                            loading = true
                            runCatching { com.chris.mingalarpar.repository.AccountManagementRepository.resetPasscode(c.phone) }
                                .onSuccess { issuedPin = c.phone to it; reload(preserveMessage = true) }
                                .onFailure { message = it.message ?: "Passcode reset မအောင်မြင်ပါ" }
                            loading = false
                        }
                    }
                ) { Text("1234 သို့ Reset ချမည်") }
            },
            dismissButton = { TextButton(onClick = { resetTarget = null }) { Text("Cancel") } }
        )
    }

    issuedPin?.let { (phone, pin) ->
        AlertDialog(onDismissRequest = {},
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
            title = { Text("Passcode 1234 သို့ ပြောင်းပြီးပါပြီ") },
            text = { Text("$phone\nDefault Passcode: $pin\nနောက်တစ်ကြိမ် 1234 ဖြင့် Login ဝင်သည်နှင့် Passcode အသစ် (အနည်းဆုံး ၆ လုံး) ပြောင်းရန် Form ဆီ တန်းရောက်ပါမည်။") },
            confirmButton = { TextButton(onClick = { issuedPin = null }) { Text("OK") } })
    }

    topupTarget?.let { c ->
        AlertDialog(
            onDismissRequest = { topupTarget = null },
            title = { Text("Customer Wallet Top-up") },
            text = {
                OutlinedTextField(
                    value = input, onValueChange = { input = it.filter(Char::isDigit).take(9) },
                    label = { Text("Amount Ks") }, singleLine = true
                )
            },
            confirmButton = {
                Button(
                    enabled = !loading && (input.toIntOrNull() ?: 0) > 0,
                    onClick = {
                        val amount = input.toIntOrNull() ?: return@Button
                        runAction(
                            "CUSTOMER_ADMIN_DIRECT_TOPUP",
                            JSONObject()
                                .put("userId", c.userId)
                                .put("amount", amount),
                            "Customer Wallet ထဲ ငွေဖြည့်ပြီးပါပြီ"
                        )
                        topupTarget = null
                    }
                ) { Text("Top-up") }
            },
            dismissButton = { TextButton(onClick = { topupTarget = null }) { Text("Cancel") } }
        )
    }

    deleteTarget?.let { c ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Customer?") },
            text = { Text("${c.userId} • ${c.name}\nCustomer ကို အပြီးဖျက်ပါမည်။ ဒီဖုန်းနံပါတ်ဖြင့် အကောင့်အသစ် ပြန်ဖွင့်နိုင်ပါမည်။ Wallet လက်ကျန် ပြန်မရနိုင်ပါ။") },
            confirmButton = {
                Button(
                    onClick = {
                        runAction(
                            "CUSTOMER_ADMIN_DELETE",
                            JSONObject().put("userId", c.userId),
                            "Customer ဖျက်ပြီးပါပြီ"
                        )
                        deleteTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}
