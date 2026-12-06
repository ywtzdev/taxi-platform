package com.chris.mingalarpar.ui.screens.customer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.ui.screens.finance.CoinRedemptionHistoryCard
import com.chris.mingalarpar.ui.screens.finance.CoinRedemptionHistoryItem
import com.chris.mingalarpar.ui.screens.finance.coinRedemptionHistoryItems
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppText
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val COIN_REDEEM_THRESHOLD = 10_000

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoinRedeemScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboardManager = remember {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var coin by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var generatedCode by remember { mutableStateOf("") }
    var history by remember { mutableStateOf<List<CoinRedemptionHistoryItem>>(emptyList()) }

    fun applyStatus(result: JSONObject) {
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

    fun refresh() {
        scope.launch {
            loading = true
            runCatching { V39BusinessApi.call("COIN_STATUS") }
                .onSuccess(::applyStatus)
                .onFailure { message = it.message ?: "Coin မှတ်တမ်း ရယူမရပါ" }
            loading = false
        }
    }

    fun redeem(mode: String) {
        busy = true
        message = ""
        scope.launch {
            runCatching {
                V39BusinessApi.financial(
                    "COIN_REDEEM", JSONObject().put("mode", mode), "coin-redeem:$mode"
                )
            }.onSuccess { result ->
                applyStatus(result)
                if (mode == "CODE") {
                    generatedCode = result.optString("code").trim().uppercase(Locale.ROOT)
                    copyCode(generatedCode, announce = false)
                    message = "✓ Redeem Code ထုတ်ပြီး Clipboard ထဲသို့ ကူးယူပြီးပါပြီ"
                } else {
                    generatedCode = ""
                    message = "✓ Wallet ထဲသို့ ${NumberFormat.getNumberInstance().format(COIN_REDEEM_THRESHOLD)} Ks ထည့်ပြီးပါပြီ"
                }
            }.onFailure {
                message = it.message ?: "Redeem မအောင်မြင်ပါ"
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Coin", fontWeight = FontWeight.Black) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        containerColor = MPBrand.Background
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MPBrand.Navy)
                ) {
                    Column(Modifier.padding(22.dp)) {
                        Text(
                            "🪙 ${NumberFormat.getNumberInstance().format(coin)} Coin",
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Black,
                            color = MPBrand.Gold
                        )
                        Text(
                            "1 Coin = 1 Ks",
                            color = Color.White.copy(alpha = 0.82f),
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { coin.coerceAtMost(COIN_REDEEM_THRESHOLD) / COIN_REDEEM_THRESHOLD.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                            color = MPBrand.Gold,
                            trackColor = Color.White.copy(alpha = 0.15f)
                        )
                    }
                }
            }

            item {
                Text(
                    "Order ပြီးဆုံးတိုင်း 100 Coin ရရှိပါသည်။ 10,000 Coin ပြည့်မှ Redeem လုပ်နိုင်ပါသည်။",
                    color = MPBrand.Muted,
                    fontSize = 13.sp
                )
            }

            item {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { redeem("WALLET") },
                        enabled = !busy && coin >= COIN_REDEEM_THRESHOLD,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red)
                    ) {
                        Text("To Wallet")
                    }
                    Button(
                        onClick = { redeem("CODE") },
                        enabled = !busy && coin >= COIN_REDEEM_THRESHOLD,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Navy)
                    ) {
                        Text("Redeem Code")
                    }
                }
            }

            if (busy) {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), color = MPBrand.Red)
                    }
                }
            }

            if (generatedCode.isNotBlank()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MPBrand.Gold.copy(alpha = 0.22f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("နောက်ဆုံးထုတ်ထားသော Redeem Code", fontSize = 12.sp, color = MPBrand.Muted)
                                Text(
                                    generatedCode,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Black,
                                    color = MPBrand.Navy
                                )
                            }
                            IconButton(onClick = { copyCode(generatedCode) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy code", tint = MPBrand.Navy)
                            }
                        }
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

            item {
                HorizontalDivider(color = MPBrand.Muted.copy(alpha = 0.25f))
                Spacer(Modifier.height(4.dp))
                Text(
                    AppText.t("History", "မှတ်တမ်း"),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = MPBrand.Navy
                )
            }

            if (loading) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp), color = MPBrand.Red)
                    }
                }
            } else if (history.isEmpty()) {
                item {
                    Text(
                        AppText.t(
                            "No Coin usage history yet.",
                            "Coin အသုံးပြုထားသော မှတ်တမ်း မရှိသေးပါ။"
                        ),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        color = MPBrand.Muted
                    )
                }
            } else {
                items(history, key = { it.id }) { item ->
                    CoinRedemptionHistoryCard(item = item, onCopyCode = { code -> copyCode(code) })
                }
            }
        }
    }
}
