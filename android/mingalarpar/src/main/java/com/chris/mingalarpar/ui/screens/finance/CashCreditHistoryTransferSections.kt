package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.taxi.core.models.TopUpRecord
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun FinanceHistorySection(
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
        if (combined.isEmpty()) item(key = "empty") { Text(com.chris.mingalarpar.utils.AppText.t("No records yet.", "မှတ်တမ်းမရှိသေးပါ"), color = Color.Gray) }
        itemsIndexed(
            items = combined,
            key = { index, item ->
                when (item) {
                    is TopUpRecord -> "topup_${item.id.ifBlank { "${item.userId}_${item.timestamp}_$index" }}"
                    is Map<*, *> -> {
                        val docId = (item["\$id"] as? String)?.takeIf { it.isNotBlank() }
                            ?: (item["id"] as? String)?.takeIf { it.isNotBlank() }
                            ?: (item["code"] as? String)?.takeIf { it.isNotBlank() }
                        if (docId != null) "redeem_${docId}_$index"
                        else "redeem_${item["userId"]}_${item["timestamp"]}_$index"
                    }
                    else -> "item_$index"
                }
            }
        ) { _, item ->
            when (item) {
                is TopUpRecord -> FinanceRecordCard(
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
    val isCustomerDeposit = record.type.equals("customer_deposit", ignoreCase = true)
    val isDirectDeposit = record.type.equals("direct_deposit", ignoreCase = true)
    val isDirectWithdrawal = record.type.equals("direct_withdrawal", ignoreCase = true) || record.type.equals("withdraw", ignoreCase = true) && record.paymentMethod.contains("Direct", ignoreCase = true)
    val isDirectAdjustment = isDirectDeposit || isDirectWithdrawal
    val isDeposit = isCustomerDeposit || record.type.equals("deposit", ignoreCase = true) || isDirectDeposit
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = if (isCustomerDeposit) Color(0xFFFFEBEE) else SurfaceColor),
        border = androidx.compose.foundation.BorderStroke(if (isCustomerDeposit) 2.dp else 1.dp, if (isCustomerDeposit) Color(0xFFB71C1C) else com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (isCustomerDeposit) {
                Text("CUSTOMER · TRIP WALLET", color = Color(0xFFB71C1C), fontWeight = FontWeight.Black)
                Text("ခရီးသည် ငွေဖြည့်လွှာ • Driver Wallet မဟုတ်ပါ", color = Color(0xFFB71C1C), fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
            }
            if (isDirectAdjustment) {
                Text("Target: ${record.targetName.ifBlank { "အမည်မသိ" }} (ID ${record.userId})", fontWeight = FontWeight.Bold, color = PrimaryColor)
                Text("လုပ်ဆောင်သူ: ${record.processedByName.ifBlank { "အမည်မသိ" }} (ID ${record.processedById.ifBlank { "Legacy" }})", fontSize = 12.sp, color = Color.DarkGray)
                if (record.walletType.isNotBlank()) {
                    Text("Wallet: ${if (record.walletType == "CUSTOMER_TRIP_WALLET") "Customer Trip Wallet" else "Wallet"}", fontSize = 12.sp, color = Color.DarkGray)
                }
                Spacer(Modifier.height(4.dp))
            } else if (displayName.isNotBlank()) {
                Text(com.chris.mingalarpar.utils.AppText.t("Name: $displayName", "အမည်: $displayName"), fontWeight = FontWeight.Bold, color = Color.DarkGray)
                Spacer(Modifier.height(2.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(com.chris.mingalarpar.utils.AppText.t("User ID: ${record.userId}", "အသုံးပြုသူ ID: ${record.userId}"), fontWeight = FontWeight.Bold, color = PrimaryColor)
                val statusColor = when (record.status.lowercase()) {
                    "completed" -> com.chris.mingalarpar.ui.theme.MPBrand.Success
                    "rejected" -> com.chris.mingalarpar.ui.theme.MPBrand.Danger
                    else -> Color.Gray
                }
                Text(record.status.uppercase(Locale.ROOT), color = statusColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            if (showProcessedById && !isDirectAdjustment) {
                val processedLabel = when {
                    record.paymentMethod.contains("Direct Withdrawal", ignoreCase = true) -> "Processed User ID"
                    record.status.equals("rejected", ignoreCase = true) -> "Reject User ID"
                    else -> "Approve User ID"
                }
                Text(
                    "$processedLabel: ${record.processedById.ifBlank { "မသိရှိနိုင်ပါ (Legacy)" }}",
                    fontSize = 11.sp,
                    color = Color.DarkGray
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isDeposit) "+ ${record.amount} Ks (${record.paymentMethod})" else "- ${abs(record.amount)} Ks (${record.paymentMethod})",
                color = if (isDeposit) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp
            )
            val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }
            val formattedTimestamp = remember(record.timestamp, dateFormat) {
                dateFormat.format(Date(record.timestamp))
            }
            Text(
                "အချိန်: $formattedTimestamp",
                fontSize = 12.sp,
                color = Color.Gray
            )
            if (record.slipUrl.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                if (isDeposit) {
                    val depositStatusRaw = record.status.trim()
                    val depositStatusLabel = when (depositStatusRaw.lowercase()) {
                        "pending" -> "PENDING"
                        "completed", "approved" -> "APPROVED"
                        "rejected" -> "REJECTED"
                        else -> depositStatusRaw.ifBlank { "UNKNOWN" }.uppercase()
                    }
                    Text(
                        "Deposit Status: $depositStatusLabel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = when (depositStatusLabel) {
                            "APPROVED" -> Color(0xFF2E7D32)
                            "REJECTED" -> Color.Red
                            else -> Color(0xFFEF6C00)
                        }
                    )
                }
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
            contentDescription = com.chris.mingalarpar.utils.AppText.t("Slip", "ပြေစာ"),
            modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).clickable { onOpenImage(slipUrl) },
            contentScale = ContentScale.Crop
        )
    } else {
        // Base64 decode runs off the main thread with an in-memory LRU cache.
        val decodedBitmap = rememberBase64ImageBitmap(slipUrl, maxEdge = 1200)
        decodedBitmap?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = com.chris.mingalarpar.utils.AppText.t("Slip", "ပြေစာ"),
                modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).clickable { onOpenImage(slipUrl) },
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
    val formattedTimestamp = remember(timestamp, dateFormat) { dateFormat.format(Date(timestamp)) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(com.chris.mingalarpar.utils.AppText.t("User ID: $userId", "အသုံးပြုသူ ID: $userId"), fontWeight = FontWeight.Bold, color = PrimaryColor)
                Text("COMPLETED", color = com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text(com.chris.mingalarpar.utils.AppText.t("+ $amount Ks (Redeem Code)", "+ $amount ကျပ် (ငွေဖြည့်ကုဒ်)"), color = com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.ExtraBold)
            Text(description, fontSize = 13.sp, color = Color.DarkGray)
            Text(
                formattedTimestamp,
                fontSize = 12.sp,
                color = Color.Gray
            )
        }
    }
}

@Composable
internal fun DirectWalletAdjustmentSection(
    isLoading: Boolean,
    onTransfer: (String, Int, Boolean) -> Unit
) {
    var targetUserId by remember { mutableStateOf("") }
    var targetAmount by remember { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf<Triple<String, Int, Boolean>?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("တိုက်ရိုက် ငွေဖြည့် / ငွေနှုတ်", color = PrimaryColor, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = targetUserId,
            onValueChange = { targetUserId = it },
            label = { Text(com.chris.mingalarpar.utils.AppText.t("User ID", "အသုံးပြုသူ ID")) },
            modifier = Modifier.fillMaxWidth(),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = targetAmount,
            onValueChange = { value -> targetAmount = value.filter(Char::isDigit) },
            label = { Text(com.chris.mingalarpar.utils.AppText.t("amount", "ငွေပမာဏ")) },
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
            singleLine = true
        )
        Spacer(Modifier.height(24.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    val amount = targetAmount.toIntOrNull() ?: 0
                    pendingAction = Triple(targetUserId.trim(), amount, true)
                },
                modifier = Modifier.weight(1f).height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
                enabled = !isLoading && targetUserId.isNotBlank() && (targetAmount.toIntOrNull() ?: 0) > 0,
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) { Text(if (isLoading) "..." else "တိုက်ရိုက် ဖြည့်မည်", color = Color.White, fontWeight = FontWeight.Bold) }
            Button(
                onClick = {
                    val amount = targetAmount.toIntOrNull() ?: 0
                    pendingAction = Triple(targetUserId.trim(), amount, false)
                },
                modifier = Modifier.weight(1f).height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
                enabled = !isLoading && targetUserId.isNotBlank() && (targetAmount.toIntOrNull() ?: 0) > 0,
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) { Text(if (isLoading) "..." else "တိုက်ရိုက် နှုတ်မည်", color = Color.White, fontWeight = FontWeight.Bold) }
        }

        pendingAction?.let { (userId, amount, deposit) ->
            val actionText = if (deposit) "ငွေဖြည့်" else "ငွေနှုတ်"
            AlertDialog(
                onDismissRequest = { pendingAction = null },
                title = { Text("တိုက်ရိုက် $actionText ရန် အတည်ပြုပါ") },
                text = { Text("User ID $userId ၏ သက်ဆိုင်ရာ Wallet ကို $amount Ks တိုက်ရိုက် $actionText မည်။ လုပ်ဆောင်သူ/Target/ပမာဏ/အချိန်ကို History တွင် အမြဲသိမ်းထားမည်။") },
                confirmButton = {
                    Button(
                        onClick = { pendingAction = null; onTransfer(userId, amount, deposit) },
                        colors = ButtonDefaults.buttonColors(containerColor = if (deposit) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger)
                    ) { Text("$actionText မည်", color = Color.White) }
                },
                dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("မလုပ်တော့ပါ") } }
            )
        }
    }
}
