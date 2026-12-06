package com.christayza.pickuptaxi.ui.screens.finance

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.taxi.core.models.TopUpRecord
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.formatKs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private fun financeStatusLabel(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
    "completed", "approved" -> "ပြီးဆုံး (Completed)"
    "rejected" -> "ငြင်းပယ်ပြီး (Rejected)"
    "pending" -> "စောင့်ဆိုင်းဆဲ (Pending)"
    else -> raw.trim().replaceFirstChar { it.uppercase() }
}

@Composable
internal fun FinanceHistorySection(
    identityNames: FinanceIdentityNames,
    records: List<TopUpRecord>,
    redeemHistory: List<Map<String, Any>>,
    onOpenImage: (String) -> Unit
) {
    val combined = remember(records, redeemHistory) {
        buildList<Any> {
            addAll(records)
            addAll(redeemHistory)
        }.sortedByDescending { item ->
            when (item) {
                is TopUpRecord -> item.timestamp
                is Map<*, *> -> (item["timestamp"] as? Number)?.toLong() ?: 0L
                else -> 0L
            }
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        if (combined.isEmpty()) item(key = "empty") { Text("မှတ်တမ်းမရှိသေးပါ", color = Color.Gray) }
        items(
            items = combined,
            key = { item ->
                when (item) {
                    is TopUpRecord -> "topup:${item.id.ifBlank { "${item.userId}:${item.timestamp}:${item.amount}" }}"
                    is Map<*, *> -> "redeem:${item["\$id"] ?: item["id"] ?: item["code"] ?: "${item["userId"]}:${item["timestamp"]}:${item["amount"]}"}"
                    else -> item.hashCode()
                }
            }
        ) { item ->
            when (item) {
                is TopUpRecord -> FinanceRecordCard(
                    displayName = identityNames.resolveName(item.userId, item.driverPhone),
                    record = item,
                    onOpenImage = onOpenImage,
                    showProcessedById = true
                )
                is Map<*, *> -> RedeemWalletHistoryCard(item)
            }
        }
    }
}

@Composable
internal fun FinanceRecordCard(
    record: TopUpRecord,
    onOpenImage: (String) -> Unit,
    displayName: String = "",
    showProcessedById: Boolean = false,
    footer: @Composable () -> Unit = {}
) {
    val isDeposit = record.type.equals("deposit", ignoreCase = true)
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (displayName.isNotBlank()) {
                Text("Name: $displayName", fontWeight = FontWeight.Bold, color = Color.DarkGray)
                Spacer(Modifier.height(2.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("User ID: ${record.userId}", fontWeight = FontWeight.Bold, color = PrimaryColor)
                val statusColor = when (record.status.lowercase(Locale.ROOT)) {
                    "completed", "approved" -> Color(0xFF2E7D32)
                    "rejected" -> Color.Red
                    "pending" -> Color(0xFFEF6C00)
                    else -> Color.Gray
                }
                Text(financeStatusLabel(record.status), color = statusColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            if (showProcessedById) {
                val processedLabel = if (record.status.equals("rejected", ignoreCase = true)) {
                    "Reject User ID"
                } else {
                    "Approve User ID"
                }
                Text(
                    "$processedLabel: ${record.processedById.ifBlank { "မသိရှိနိုင်ပါ (Legacy)" }}",
                    fontSize = 11.sp,
                    color = Color.DarkGray
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isDeposit) "+ ${formatKs(record.amount)} (${record.paymentMethod})" else "- ${formatKs(abs(record.amount))} (${record.paymentMethod})",
                color = if (isDeposit) Color(0xFF2E7D32) else Color.Red,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp
            )
            Text(
                "အချိန်: ${dateFormat.format(Date(record.timestamp))}",
                fontSize = 12.sp,
                color = Color.Gray
            )
            if (record.slipUrl.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FinanceSlip(record.slipUrl, onOpenImage)
            }
            Spacer(Modifier.height(10.dp))
            footer()
        }
    }
}

@Composable
internal fun FinanceSlip(slipUrl: String, onOpenImage: (String) -> Unit) {
    if (slipUrl.startsWith("http", ignoreCase = true)) {
        AsyncImage(
            model = slipUrl,
            contentDescription = "Slip",
            modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(8.dp)).clickable { onOpenImage(slipUrl) },
            contentScale = ContentScale.Crop
        )
    } else {
        rememberBase64ImageBitmap(slipUrl, maxEdge = 1080)?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = "Slip",
                modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(8.dp)).clickable { onOpenImage(slipUrl) },
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
internal fun RedeemWalletHistoryCard(item: Map<*, *>) {
    val amount = (item["amount"] as? Number)?.toInt() ?: 0
    val userId = item["userId"] as? String ?: ""
    val description = item["description"] as? String ?: "Redeem Code အသုံးပြုခြင်း"
    val timestamp = (item["timestamp"] as? Number)?.toLong() ?: 0L
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("User ID: $userId", fontWeight = FontWeight.Bold, color = PrimaryColor)
                Text(financeStatusLabel("completed"), color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text("+ ${formatKs(amount)} (Redeem Code)", color = Color(0xFF2E7D32), fontWeight = FontWeight.ExtraBold)
            Text(description, fontSize = 13.sp, color = Color.DarkGray)
            Text(
                dateFormat.format(Date(timestamp)),
                fontSize = 12.sp,
                color = Color.Gray
            )
        }
    }
}

@Composable
internal fun DirectDriverWalletTransferSection(
    isLoading: Boolean,
    onTransfer: (String, Int, Boolean) -> Unit
) {
    var targetUserId by remember { mutableStateOf("") }
    var targetAmount by remember { mutableStateOf("") }
    var pendingConfirm by remember { mutableStateOf<Triple<String, Int, Boolean>?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Driver Wallet Only", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = targetUserId,
            onValueChange = { targetUserId = it },
            label = { Text("User ID") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = targetAmount,
            onValueChange = { value -> targetAmount = value.filter(Char::isDigit) },
            label = { Text("ငွေပမာဏ") },
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
        )
        Spacer(Modifier.height(24.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    val userId = targetUserId.trim()
                    val amount = targetAmount.toIntOrNull() ?: 0
                    if (userId.isNotBlank() && amount > 0) {
                        pendingConfirm = Triple(userId, amount, true)
                    } else {
                        onTransfer(userId, amount, true)
                    }
                },
                modifier = Modifier.weight(1f).height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                enabled = !isLoading
            ) { Text(if (isLoading) "..." else "ငွေသွင်းမည်", color = Color.White, fontWeight = FontWeight.Bold) }
            Button(
                onClick = {
                    val userId = targetUserId.trim()
                    val amount = targetAmount.toIntOrNull() ?: 0
                    if (userId.isNotBlank() && amount > 0) {
                        pendingConfirm = Triple(userId, amount, false)
                    } else {
                        onTransfer(userId, amount, false)
                    }
                },
                modifier = Modifier.weight(1f).height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                enabled = !isLoading
            ) { Text(if (isLoading) "..." else "ငွေနှုတ်မည်", color = Color.White, fontWeight = FontWeight.Bold) }
        }
    }

    pendingConfirm?.let { (uid, amt, isDeposit) ->
        AlertDialog(
            onDismissRequest = { if (!isLoading) pendingConfirm = null },
            title = {
                Text(
                    if (isDeposit) "Driver Wallet ငွေသွင်းရန် အတည်ပြုပါ" else "Driver Wallet ငွေနှုတ်ရန် အတည်ပြုပါ",
                    fontWeight = FontWeight.Bold,
                    color = if (isDeposit) Color(0xFF2E7D32) else Color.Red
                )
            },
            text = {
                Text(
                    if (isDeposit) "User ID: $uid ၏ Driver Wallet သို့ ${formatKs(amt)} ထည့်သွင်းရန် သေချာပါသလား?"
                    else "User ID: $uid ၏ Driver Wallet မှ ${formatKs(amt)} နှုတ်ယူရန် သေချာပါသလား?"
                )
            },
            confirmButton = {
                Button(
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isDeposit) Color(0xFF2E7D32) else Color.Red
                    ),
                    onClick = {
                        pendingConfirm = null
                        onTransfer(uid, amt, isDeposit)
                    }
                ) {
                    Text(if (isDeposit) "ငွေသွင်းမည်" else "ငွေနှုတ်မည်", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(enabled = !isLoading, onClick = { pendingConfirm = null }) {
                    Text("မလုပ်တော့ပါ")
                }
            }
        )
    }
}
