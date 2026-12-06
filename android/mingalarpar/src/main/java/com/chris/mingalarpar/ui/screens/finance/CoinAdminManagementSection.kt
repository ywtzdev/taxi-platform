package com.chris.mingalarpar.ui.screens.finance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppText
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val ADMIN_COIN_REDEEM_THRESHOLD = 10_000

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun CoinAdminManagementSection(currentAdmin: UserAccount?) {
    val context = LocalContext.current
    val clipboardManager = remember {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var userId by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var coin by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var latestCode by remember { mutableStateOf("") }
    var history by remember { mutableStateOf<List<CoinRedemptionHistoryItem>>(emptyList()) }

    fun applyStatus(result: JSONObject) {
        name = result.optString("name")
        coin = result.optInt("coinBalance", coin)
        history = result.coinRedemptionHistoryItems()
    }

    fun copyCode(code: String, announce: Boolean = true) {
        if (code.isBlank()) return
        clipboardManager.setPrimaryClip(ClipData.newPlainText("MingalarParTaxi Redeem Code", code))
        if (announce) {
            Toast.makeText(context, "Redeem Code ကူးယူပြီးပါပြီ", Toast.LENGTH_SHORT).show()
        }
    }

    fun load() {
        if (userId.isBlank()) return
        busy = true
        message = ""
        scope.launch {
            runCatching {
                V39BusinessApi.call(
                    "COIN_ADMIN_STATUS",
                    JSONObject().put("userId", userId.trim())
                )
            }.onSuccess(::applyStatus)
                .onFailure {
                    name = ""
                    coin = 0
                    history = emptyList()
                    message = it.message ?: "Coin load မအောင်မြင်ပါ"
                }
            busy = false
        }
    }

    fun redeem(mode: String) {
        if (userId.isBlank()) return
        busy = true
        message = ""
        scope.launch {
            runCatching {
                V39BusinessApi.financial(
                    "COIN_ADMIN_REDEEM", JSONObject().put("userId", userId.trim()).put("mode", mode), "coin-admin-redeem:${userId.trim()}:$mode"
                )
            }.onSuccess { result ->
                applyStatus(result)
                if (mode == "CODE") {
                    latestCode = result.optString("code").trim().uppercase(Locale.ROOT)
                    copyCode(latestCode, announce = false)
                    message = "✓ Redeem Code ထုတ်ပြီး Clipboard ထဲသို့ ကူးယူပြီးပါပြီ"
                } else {
                    latestCode = ""
                    message = "✓ Wallet သို့ ပြောင်းလဲပြီးပါပြီ"
                }
            }.onFailure {
                message = it.message ?: "Coin Redeem မအောင်မြင်ပါ"
            }
            busy = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Coin Redeemable", fontWeight = FontWeight.Black, color = MPBrand.Navy)
            Text("1 Coin = 1 Ks", color = MPBrand.Muted, fontWeight = FontWeight.SemiBold)
        }
        item {
            OutlinedTextField(
                value = userId,
                onValueChange = { userId = it.take(32) },
                label = { Text("User ID") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        item {
            Button(
                onClick = ::load,
                enabled = !busy && userId.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red)
            ) {
                Text("Load Coin")
            }
        }
        if (busy) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), color = MPBrand.Red)
                }
            }
        }
        if (name.isNotBlank()) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(name, fontWeight = FontWeight.Bold)
                        Text(
                            "🪙 ${NumberFormat.getNumberInstance().format(coin)} Coin",
                            fontWeight = FontWeight.Black,
                            fontSize = 22.sp,
                            color = MPBrand.Navy
                        )
                    }
                }
            }
            if (coin >= ADMIN_COIN_REDEEM_THRESHOLD) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { redeem("WALLET") },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red)
                        ) {
                            Text("To Wallet")
                        }
                        Button(
                            onClick = { redeem("CODE") },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Navy)
                        ) {
                            Text("Redeem Code")
                        }
                    }
                }
            }
            if (latestCode.isNotBlank()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MPBrand.Gold.copy(alpha = 0.22f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                latestCode,
                                modifier = Modifier.weight(1f),
                                fontWeight = FontWeight.Black,
                                fontSize = 18.sp,
                                color = MPBrand.Navy
                            )
                            IconButton(onClick = { copyCode(latestCode) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy code")
                            }
                        }
                    }
                }
            }
            item {
                Text(
                    AppText.t("History", "မှတ်တမ်း"),
                    fontWeight = FontWeight.Black,
                    color = MPBrand.Navy,
                    fontSize = 18.sp
                )
            }
            if (history.isEmpty()) {
                item {
                    Text(
                        AppText.t(
                            "No Coin usage history yet.",
                            "Coin အသုံးပြုထားသော မှတ်တမ်း မရှိသေးပါ။"
                        ),
                        color = MPBrand.Muted
                    )
                }
            } else {
                items(history, key = { it.id }) { item ->
                    CoinRedemptionHistoryCard(item = item, onCopyCode = { code -> copyCode(code) })
                }
            }
        }
        if (message.isNotBlank()) {
            item {
                Text(
                    message,
                    color = if (message.startsWith("✓")) MPBrand.Success else MPBrand.Danger
                )
            }
        }
    }
}
