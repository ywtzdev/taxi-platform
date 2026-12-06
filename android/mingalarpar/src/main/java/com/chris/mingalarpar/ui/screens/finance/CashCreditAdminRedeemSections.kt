package com.chris.mingalarpar.ui.screens.finance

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
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor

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
                },
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Submit request", "တောင်းဆိုချက် တင်မည်")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAmount = null }) { Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ")) }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Admin Commission", "အက်ဒမင် ကော်မရှင်"), color = com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.Bold)
                    Text(
                        "${dashboard.account.availableBalance} Ks",
                        color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 32.sp
                    )
                    Text(com.chris.mingalarpar.utils.AppText.t("Total app commission from each order's price settings", "အော်ဒါတိုင်း၏ ဈေးနှုန်းသတ်မှတ်ချက် → အက်ပ်ကော်မရှင် စုစုပေါင်း"), color = Color.DarkGray, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = if (backendEnabled) SurfaceColor else Color(0xFFFFF8E1)),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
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
                label = { Text(com.chris.mingalarpar.utils.AppText.t("Withdrawal amount", "ထုတ်မည့်ငွေပမာဏ")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            if (amountText.isNotBlank()) {
                Text(
                    if (validation.isValid) "ထုတ်ယူနိုင်ပါသည်" else validation.message,
                    color = if (validation.isValid) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { confirmAmount = amountText.toIntOrNull() },
                enabled = backendEnabled && validation.isValid && !isLoading && currentAdminUserId.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                Text(if (backendEnabled) com.chris.mingalarpar.utils.AppText.t("Admin commission withdrawal request", "အက်ဒမင် ကော်မရှင် ငွေထုတ် တောင်းဆိုချက်") else com.chris.mingalarpar.utils.AppText.t("Available after the backend phase is complete", "နောက်ခံစနစ်အဆင့် ပြီးမှ ဖွင့်မည်"))
            }
            Spacer(Modifier.height(16.dp))
            Text(com.chris.mingalarpar.utils.AppText.t("Request / approval history", "တောင်းဆိုချက် / အတည်ပြုချက် မှတ်တမ်း"), fontWeight = FontWeight.Bold, color = PrimaryColor)
            Spacer(Modifier.height(8.dp))
        }

        if (dashboard.requests.isEmpty()) {
            item { Text(com.chris.mingalarpar.utils.AppText.t("No admin commission requests yet.", "အက်ဒမင် ကော်မရှင် တောင်းဆိုချက် မရှိသေးပါ"), color = Color.Gray) }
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
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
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
                        AdminCommissionRequestStatus.COMPLETED -> com.chris.mingalarpar.ui.theme.MPBrand.Success
                        AdminCommissionRequestStatus.CANCELLED -> com.chris.mingalarpar.ui.theme.MPBrand.Danger
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Text(com.chris.mingalarpar.utils.AppText.t("requester: ${request.requestedByName}", "တောင်းဆိုသူ: ${request.requestedByName}"), fontSize = 12.sp, color = Color.DarkGray)
            Text(com.chris.mingalarpar.utils.AppText.t("Approvals: $approvedCount / $requiredCount", "အတည်ပြုချက်များ: $approvedCount / $requiredCount"), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            request.approvers.forEach { approver ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Card(
                        modifier = Modifier.size(14.dp),
                        shape = RoundedCornerShape(7.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (approver.approved) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger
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
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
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
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) { Text("ထုတ်မည်", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAmount = null }) { Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ"), color = PrimaryColor) }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Redeem Code အသစ်ထုတ်ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor)
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(3_000, 5_000, 10_000, 20_000).forEach { amount ->
                Button(
                    onClick = { confirmAmount = amount },
                    modifier = Modifier.weight(1f).height(48.dp),
                    enabled = !isLoading,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) { Text("${amount / 1000}K", fontWeight = FontWeight.Bold) }
            }
        }
        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text(com.chris.mingalarpar.utils.AppText.t("Issued code history", "ထုတ်ထားသော ကုတ်မှတ်တမ်းများ"), fontWeight = FontWeight.Bold, color = Color.Gray, fontSize = 14.sp)
        LazyColumn(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
            items(redeemCodes, key = { "${it.code}-${it.timestamp}" }) { code ->
                val used = code.status.equals("used", ignoreCase = true)
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = if (used) Color(0xFFF5F5F5) else SurfaceColor),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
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
                                        contentDescription = com.chris.mingalarpar.utils.AppText.t("Copy", "ကူးယူမည်"),
                                        tint = PrimaryColor,
                                        modifier = Modifier.size(18.dp).clickable {
                                            clipboardManager.setPrimaryClip(ClipData.newPlainText("MingalarParTaxi", code.code))
                                            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Code copied", "ကုဒ် ကူးယူပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            }
                            Text("${code.amount} Ks", color = if (used) Color.Gray else com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.ExtraBold)
                            Text(com.chris.mingalarpar.utils.AppText.t("Issued by: ${code.createdByName.ifBlank { "Unknown" }}", "ထုတ်ပေးသူ: ${code.createdByName.ifBlank { "အမည်မသိ" }}"), fontSize = 12.sp, color = Color.DarkGray)
                            if (used) Text(
                                "အသုံးပြုသူ: ${identityNames.resolveName(phone = code.usedBy)}",
                                fontSize = 12.sp,
                                color = com.chris.mingalarpar.ui.theme.MPBrand.Danger
                            )
                        }
                        Text(if (used) com.chris.mingalarpar.utils.AppText.t("Used", "အသုံးပြုပြီး") else com.chris.mingalarpar.utils.AppText.t("Active", "အသုံးပြုနိုင်"), color = if (used) com.chris.mingalarpar.ui.theme.MPBrand.Danger else com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
