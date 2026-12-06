package com.christayza.pickuptaxi.ui.screens.finance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.feature.finance.domain.AdminCommissionClearRequest
import com.taxi.core.feature.finance.domain.AdminCommissionRequestStatus
import com.taxi.core.feature.finance.domain.AdminCommissionRules
import com.taxi.core.models.RedeemCodeModel
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor

@Composable
internal fun AdminCommissionSection(
    backendEnabled: Boolean,
    isLoading: Boolean,
    currentAdminUserId: String,
    currentAdminName: String,
    dashboard: com.taxi.core.feature.finance.domain.AdminCommissionDashboard,
    onRequestClear: (Int) -> Unit,
    onApprove: (String) -> Unit
) {
    var amountText by remember { mutableStateOf("") }
    var confirmAmount by remember { mutableStateOf<Int?>(null) }
    val validation = AdminCommissionRules.validateClearAmount(
        amountText = amountText,
        availableBalance = dashboard.account.availableBalance
    )

    confirmAmount?.let { amount ->
        AlertDialog(
            onDismissRequest = { confirmAmount = null },
            title = { Text("Admin Commission ထုတ်ရန်", fontWeight = FontWeight.Bold) },
            text = { Text("$amount Ks clear request တင်မည်။ လက်ရှိ Admin အားလုံး approve ပြည့်မှ balance မှနှုတ်မည်။") },
            confirmButton = {
                Button(onClick = {
                    confirmAmount = null
                    onRequestClear(amount)
                    amountText = ""
                }) { Text("Request တင်မည်") }
            },
            dismissButton = {
                TextButton(onClick = { confirmAmount = null }) { Text("မလုပ်တော့ပါ") }
            }
        )
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Admin Commission", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                    Text(
                        "${dashboard.account.availableBalance} Ks",
                        color = Color(0xFF2E7D32),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 32.sp
                    )
                    Text("Order တိုင်း၏ Price Setting → App Commission စုစုပေါင်း", color = Color.DarkGray, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = if (backendEnabled) SurfaceColor else Color(0xFFFFF8E1))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        if (backendEnabled) "Partial / Full clear request" else "Database/Function phase မဖွင့်ရသေးပါ",
                        fontWeight = FontWeight.Bold,
                        color = if (backendEnabled) PrimaryColor else Color(0xFFEF6C00)
                    )
                    Text(
                        "Request ဖန်တီးချိန်ရှိ Admin အားလုံး approve ပြည့်မှသာ amount ကို balance မှနှုတ်မည်။",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it.filter(Char::isDigit) },
                label = { Text("ထုတ်မည့်ငွေပမာဏ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            if (amountText.isNotBlank()) {
                Text(
                    if (validation.isValid) "ထုတ်ယူနိုင်ပါသည်" else validation.message,
                    color = if (validation.isValid) Color(0xFF2E7D32) else Color.Red,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { confirmAmount = amountText.toIntOrNull() },
                enabled = backendEnabled && validation.isValid && !isLoading && currentAdminUserId.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text(if (backendEnabled) "Admin Commission ငွေထုတ် Request" else "Backend Phase ပြီးမှ ဖွင့်မည်")
            }
            Spacer(Modifier.height(16.dp))
            Text("Request / Approval မှတ်တမ်း", fontWeight = FontWeight.Bold, color = PrimaryColor)
            Spacer(Modifier.height(8.dp))
        }

        if (dashboard.requests.isEmpty()) {
            item { Text("Admin Commission request မရှိသေးပါ", color = Color.Gray) }
        }
        items(dashboard.requests, key = { it.id }) { request ->
            AdminCommissionRequestCard(
                request = request,
                currentAdminUserId = currentAdminUserId,
                currentAdminName = currentAdminName,
                backendEnabled = backendEnabled,
                isLoading = isLoading,
                onApprove = onApprove
            )
        }
    }
}

@Composable
internal fun AdminCommissionRequestCard(
    request: AdminCommissionClearRequest,
    currentAdminUserId: String,
    currentAdminName: String,
    backendEnabled: Boolean,
    isLoading: Boolean,
    onApprove: (String) -> Unit
) {
    val approvedCount = AdminCommissionRules.approvalCount(request)
    val requiredCount = AdminCommissionRules.requiredApprovalCount(request)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${request.amount} Ks", fontWeight = FontWeight.ExtraBold, color = PrimaryColor, fontSize = 18.sp)
                Text(
                    when (request.status) {
                        AdminCommissionRequestStatus.PENDING_APPROVAL -> "PENDING"
                        AdminCommissionRequestStatus.COMPLETED -> "COMPLETED"
                        AdminCommissionRequestStatus.CANCELLED -> "CANCELLED"
                    },
                    color = when (request.status) {
                        AdminCommissionRequestStatus.PENDING_APPROVAL -> Color(0xFFEF6C00)
                        AdminCommissionRequestStatus.COMPLETED -> Color(0xFF2E7D32)
                        AdminCommissionRequestStatus.CANCELLED -> Color.Red
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Text("တောင်းဆိုသူ: ${request.requestedByName}", fontSize = 12.sp, color = Color.DarkGray)
            Text("Approvals: $approvedCount / $requiredCount", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            request.approvers.forEach { approver ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Card(
                        modifier = Modifier.size(14.dp),
                        shape = RoundedCornerShape(7.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (approver.approved) Color(0xFF2E7D32) else Color.Red
                        )
                    ) {}
                    Spacer(Modifier.width(8.dp))
                    Text(
                        approver.name.ifBlank { approver.userId },
                        fontSize = 12.sp,
                        fontWeight = if (approver.userId == currentAdminUserId) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { onApprove(request.id) },
                enabled = backendEnabled &&
                    AdminCommissionRules.canApprove(request, currentAdminUserId) &&
                    !isLoading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (AdminCommissionRules.hasApproved(request, currentAdminUserId)) {
                        "$currentAdminName မှ Approve ပြီး"
                    } else {
                        "Approve ပေးမည်"
                    }
                )
            }
        }
    }
}

@Composable
internal fun RedeemCodeSection(
    identityNames: FinanceIdentityNames,
    isLoading: Boolean,
    redeemCodes: List<RedeemCodeModel>,
    clipboardManager: ClipboardManager,
    context: Context,
    onGenerate: (Int) -> Unit
) {
    var confirmAmount by remember { mutableStateOf<Int?>(null) }
    confirmAmount?.let { amount ->
        AlertDialog(
            onDismissRequest = { confirmAmount = null },
            title = { Text("အတည်ပြုရန်", fontWeight = FontWeight.Bold) },
            text = { Text("$amount Ks တန်ဖိုးရှိ Redeem Code ကို ထုတ်လုပ်မည်လား?") },
            confirmButton = {
                Button(
                    onClick = { onGenerate(amount); confirmAmount = null },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                ) { Text("ထုတ်မည်", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAmount = null }) { Text("မလုပ်တော့ပါ", color = PrimaryColor) }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Redeem Code အသစ်ထုတ်ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor)
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5_000, 10_000, 20_000).forEach { amount ->
                Button(
                    onClick = { confirmAmount = amount },
                    modifier = Modifier.weight(1f).height(48.dp),
                    enabled = !isLoading
                ) { Text("${amount / 1000}K", fontWeight = FontWeight.Bold) }
            }
        }
        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text("ထုတ်ထားသော ကုတ်မှတ်တမ်းများ", fontWeight = FontWeight.Bold, color = Color.Gray, fontSize = 14.sp)
        LazyColumn(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
            items(redeemCodes, key = { "${it.code}-${it.timestamp}" }) { code ->
                val used = code.status.equals("used", ignoreCase = true)
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = if (used) Color(0xFFF5F5F5) else SurfaceColor)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(code.code, fontWeight = FontWeight.Bold, color = if (used) Color.Gray else PrimaryColor)
                                if (!used) {
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Copy",
                                        tint = PrimaryColor,
                                        modifier = Modifier.size(18.dp).clickable {
                                            clipboardManager.setPrimaryClip(ClipData.newPlainText("CallMeTaxi", code.code))
                                            Toast.makeText(context, "Code Copy ကူးပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            }
                            Text("${code.amount} Ks", color = if (used) Color.Gray else Color(0xFF2E7D32), fontWeight = FontWeight.ExtraBold)
                            Text("ထုတ်ပေးသူ: ${code.createdByName.ifBlank { "အမည်မသိ" }}", fontSize = 12.sp, color = Color.DarkGray)
                            if (used) Text(
                                "အသုံးပြုသူ: ${identityNames.resolveName(phone = code.usedBy)}",
                                fontSize = 12.sp,
                                color = Color.Red
                            )
                        }
                        Text(if (used) "Used" else "Active", color = if (used) Color.Red else Color(0xFF388E3C), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
