package com.christayza.pickuptaxi.ui.screens.customer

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
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.utils.hashPasscode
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
    var resetTarget by remember { mutableStateOf<CustomerAdminRow?>(null) }
    var deleteTarget by remember { mutableStateOf<CustomerAdminRow?>(null) }
    var input by remember { mutableStateOf("") }

    suspend fun reload() {
        loading = true
        message = ""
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
        }.onFailure { message = it.message ?: "Customer list မရပါ" }
        loading = false
    }

    LaunchedEffect(canManage) { if (canManage) reload() }

    fun runAction(action: String, payload: JSONObject, success: String) {
        scope.launch {
            loading = true
            runCatching { V39BusinessApi.call(action, payload) }
                .onSuccess { message = success; reload() }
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
                                if (c.bannedUntil > System.currentTimeMillis()) {
                                    Text("BANNED", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                }
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AssistChip(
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
                                        onClick = { input = ""; resetTarget = c },
                                        label = { Text("Reset Password") },
                                        leadingIcon = { Icon(Icons.Default.Lock, null) }
                                    )
                                    if (canAdmin) {
                                        AssistChip(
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
            text = {
                OutlinedTextField(
                    value = input, onValueChange = { input = it.filter(Char::isDigit).take(64) },
                    label = { Text("New Passcode (6+ digits)") }, singleLine = true
                )
            },
            confirmButton = {
                Button(
                    enabled = input.length >= 6,
                    onClick = {
                        runAction(
                            "CUSTOMER_ADMIN_RESET_PASSWORD",
                            JSONObject().put("userId", c.userId).put("passcodeProof", hashPasscode(input)),
                            "Password reset ပြီးပါပြီ"
                        )
                        resetTarget = null
                    }
                ) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { resetTarget = null }) { Text("Cancel") } }
        )
    }

    deleteTarget?.let { c ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Customer?") },
            text = { Text("${c.userId} • ${c.name}\nCustomer ကို ဖျက်ပါမည်။") },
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
