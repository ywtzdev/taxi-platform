package com.chris.mingalarpar.ui.screens.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerWalletScreen(onBack: () -> Unit, onTopUp: () -> Unit) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var balance by remember(sessionEpoch) { mutableStateOf<Int?>(null) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    suspend fun refresh() {
        if (busy || sessionEpoch.isBlank()) return
        val expectedEpoch = sessionEpoch
        busy = true
        try {
            val result = V39BusinessApi.call("CUSTOMER_WALLET_STATUS", expectedSessionEpoch = expectedEpoch)
            val value = if (result.has("walletBalance")) result.getInt("walletBalance") else result.getInt("customerTripBalance")
            require(value >= 0) { "Invalid Customer wallet balance" }
            SessionEventGate.runIfCurrent(expectedEpoch) { balance = value; message = "" }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SessionEventGate.runIfCurrent(expectedEpoch) {
                balance = null
                message = error.message ?: "Wallet မရပါ"
            }
        } finally {
            busy = false
        }
    }

    LaunchedEffect(sessionEpoch) { refresh() }
    DisposableEffect(lifecycleOwner, sessionEpoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { refresh() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        topBar = { MingalarCustomerTopBar("Wallet", onBack) {
            IconButton(enabled = !busy, onClick = { scope.launch { refresh() } }) { Icon(Icons.Default.Refresh, "Refresh") }
        } }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)) {
                Column(Modifier.fillMaxWidth().padding(22.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MingalarCustomerEmblem()
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Default.AccountBalanceWallet, null)
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("လက်ကျန်ငွေ", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        balance?.let { "${java.text.NumberFormat.getNumberInstance().format(it)} Ks" } ?: "— Ks",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Black
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }

            Button(
                onClick = onTopUp,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("ငွေသွင်း / Top Up") }

            Text("Redeem Code", fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.trim().uppercase().take(64) },
                label = { Text("Code") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Button(
                enabled = !busy && code.isNotBlank(),
                onClick = {
                    val use = code
                    scope.launch {
                        busy = true
                        message = ""
                        val expectedEpoch = sessionEpoch
                        try {
                            SessionEventGate.requireCurrent(expectedEpoch)
                            val result = V39BusinessApi.financial(
                                "CUSTOMER_WALLET_REDEEM_CODE",
                                JSONObject().put("code", use),
                                "customer-wallet-redeem:${com.chris.mingalarpar.core.backend.PendingCommandKeys.digest(use.toByteArray())}"
                            )
                            val value = result.getInt("walletBalance")
                            require(value >= 0) { "Invalid Customer wallet balance" }
                            SessionEventGate.runIfCurrent(expectedEpoch) {
                                balance = value
                                code = ""
                                message = "Wallet ထဲ ငွေဖြည့်ပြီးပါပြီ"
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            SessionEventGate.runIfCurrent(expectedEpoch) {
                                message = error.message ?: "Redeem မအောင်မြင်ပါ"
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Redeem → Wallet") }

            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Text(message)

        }
    }
}
