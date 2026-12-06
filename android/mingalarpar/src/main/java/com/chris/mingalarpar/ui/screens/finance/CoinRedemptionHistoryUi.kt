package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppText
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

internal data class CoinRedemptionHistoryItem(
    val id: String,
    val amountCoin: Int,
    val amountKs: Int,
    val mode: String,
    val code: String,
    val status: String,
    val usedBy: String,
    val timestamp: Long
)

internal fun JSONObject.coinRedemptionHistoryItems(): List<CoinRedemptionHistoryItem> {
    val source = optJSONArray("history") ?: return emptyList()
    return buildList {
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: continue
            add(
                CoinRedemptionHistoryItem(
                    id = row.optString("id").ifBlank { "coin-history-$index-${row.optLong("timestamp")}" },
                    amountCoin = row.optInt("amountCoin"),
                    amountKs = row.optInt("amountKs"),
                    mode = row.optString("mode").uppercase(Locale.ROOT),
                    code = row.optString("code").trim().uppercase(Locale.ROOT),
                    status = row.optString("status").uppercase(Locale.ROOT),
                    usedBy = row.optString("usedBy").trim(),
                    timestamp = row.optLong("timestamp")
                )
            )
        }
    }
}

@Composable
internal fun CoinRedemptionHistoryCard(
    item: CoinRedemptionHistoryItem,
    onCopyCode: (String) -> Unit
) {
    val number = remember { NumberFormat.getNumberInstance() }
    val dateText = remember(item.timestamp) {
        SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()).format(Date(item.timestamp))
    }
    val isCode = item.mode == "CODE"
    val isUsed = isCode && item.status == "USED"
    val contentColor = if (isUsed) Color.Gray else MPBrand.Navy
    val statusText = when {
        isUsed -> AppText.t("Used", "အသုံးပြုပြီး")
        isCode && item.status == "ACTIVE" -> AppText.t("Active", "အသုံးပြုနိုင်")
        isCode -> AppText.t("Issued", "ထုတ်ပြီး")
        else -> AppText.t("Completed", "ပြီးစီး")
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MPBrand.CardShape,
        colors = CardDefaults.cardColors(
            containerColor = if (isUsed) Color(0xFFF5F5F5) else Color.White
        ),
        elevation = CardDefaults.cardElevation(if (isUsed) 0.dp else 2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isCode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            item.code.ifBlank { AppText.t("Code unavailable", "ကုဒ်မရှိပါ") },
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = if (isUsed) Color.Gray else MPBrand.Red
                        )
                        if (item.code.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = AppText.t("Copy", "ကူးယူမည်"),
                                tint = if (isUsed) Color.Gray else MPBrand.Red,
                                modifier = Modifier.size(18.dp).clickable { onCopyCode(item.code) }
                            )
                        }
                    }
                    Text(
                        "${number.format(item.amountKs)} Ks",
                        color = if (isUsed) Color.Gray else MPBrand.Success,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        AppText.t(
                            "Coin used: ${number.format(item.amountCoin)}",
                            "Coin အသုံး: ${number.format(item.amountCoin)}"
                        ),
                        color = Color.DarkGray,
                        fontSize = 12.sp
                    )
                    if (isUsed && item.usedBy.isNotBlank()) {
                        Text(
                            AppText.t(
                                "Used by: ${item.usedBy}",
                                "အသုံးပြုသူ: ${item.usedBy}"
                            ),
                            color = MPBrand.Danger,
                            fontSize = 12.sp
                        )
                    }
                } else {
                    Text(
                        "To Wallet",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MPBrand.Navy
                    )
                    Text(
                        "+${number.format(item.amountKs)} Ks",
                        color = MPBrand.Success,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        AppText.t(
                            "Coin used: ${number.format(item.amountCoin)}",
                            "Coin အသုံး: ${number.format(item.amountCoin)}"
                        ),
                        color = Color.DarkGray,
                        fontSize = 12.sp
                    )
                }
                Text(dateText, color = Color.Gray, fontSize = 11.sp)
            }
            Text(
                statusText,
                color = when {
                    isUsed -> MPBrand.Danger
                    isCode && item.status == "ACTIVE" -> MPBrand.Success
                    else -> contentColor
                },
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }
    }
}
