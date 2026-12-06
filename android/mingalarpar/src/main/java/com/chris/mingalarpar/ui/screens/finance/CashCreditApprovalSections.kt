package com.chris.mingalarpar.ui.screens.finance

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.taxi.core.feature.finance.domain.CashWithdrawalRequest
import com.taxi.core.feature.finance.domain.CashWithdrawalRules
import com.taxi.core.feature.finance.domain.CashWithdrawalStatus
import com.taxi.core.models.TopUpRecord
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class ApprovalQueue {
    DRIVER_WALLET_DEPOSIT,
    CASH_WALLET_WITHDRAWAL
}

@Composable
internal fun ApprovalSection(
    identityNames: FinanceIdentityNames,
    selectedQueue: ApprovalQueue,
    onQueueSelected: (ApprovalQueue) -> Unit,
    pendingDeposits: List<TopUpRecord>,
    cashWithdrawals: List<CashWithdrawalRequest>,
    cashWithdrawalBackendEnabled: Boolean,
    isLoading: Boolean,
    reviewerUserId: String,
    reviewerName: String,
    onReviewDeposit: (TopUpRecord, Boolean) -> Unit,
    onReviewCashWithdrawal: (CashWithdrawalRequest, Boolean, String) -> Unit,
    onOpenImage: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(
            selectedTabIndex = if (selectedQueue == ApprovalQueue.DRIVER_WALLET_DEPOSIT) 0 else 1,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.RedMist,
            contentColor = com.chris.mingalarpar.ui.theme.MPBrand.Red
        ) {
            Tab(
                selected = selectedQueue == ApprovalQueue.DRIVER_WALLET_DEPOSIT,
                onClick = { onQueueSelected(ApprovalQueue.DRIVER_WALLET_DEPOSIT) },
                text = { Text(com.chris.mingalarpar.utils.AppText.t("Top Up\n(Wallet)", "ငွေဖြည့်\n(Wallet)"), fontWeight = FontWeight.Bold) }
            )
            Tab(
                selected = selectedQueue == ApprovalQueue.CASH_WALLET_WITHDRAWAL,
                onClick = { onQueueSelected(ApprovalQueue.CASH_WALLET_WITHDRAWAL) },
                text = { Text(com.chris.mingalarpar.utils.AppText.t("Withdraw\n(Wallet)", "ငွေထုတ်\n(Wallet)"), fontWeight = FontWeight.Bold) }
            )
        }

        when (selectedQueue) {
            ApprovalQueue.DRIVER_WALLET_DEPOSIT -> DepositApprovalList(
                identityNames = identityNames,
                records = pendingDeposits,
                isLoading = isLoading,
                onReview = onReviewDeposit,
                onOpenImage = onOpenImage
            )

            ApprovalQueue.CASH_WALLET_WITHDRAWAL -> CashWithdrawalApprovalList(
                requests = cashWithdrawals,
                backendEnabled = cashWithdrawalBackendEnabled,
                isLoading = isLoading,
                reviewerUserId = reviewerUserId,
                reviewerName = reviewerName,
                onReview = onReviewCashWithdrawal
            )
        }
    }
}

@Composable
internal fun DepositApprovalList(
    identityNames: FinanceIdentityNames,
    records: List<TopUpRecord>,
    isLoading: Boolean,
    onReview: (TopUpRecord, Boolean) -> Unit,
    onOpenImage: (String) -> Unit
) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        if (records.isEmpty()) {
            item { Text(com.chris.mingalarpar.utils.AppText.t("No pending Wallet top-up requests.", "စောင့်ဆိုင်းနေသော Wallet ငွေသွင်းလွှာ မရှိသေးပါ"), color = Color.Gray) }
        }
        items(records, key = { it.id }) { record ->
            FinanceRecordCard(
                record = record,
                onOpenImage = onOpenImage,
                displayName = identityNames.resolveName(record.userId, record.driverPhone)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onReview(record, false) },
                        modifier = Modifier.weight(1f).height(44.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
                        enabled = !isLoading,
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                    ) { Text("ငြင်းပယ်မည်", color = Color.White) }
                    Button(
                        onClick = { onReview(record, true) },
                        modifier = Modifier.weight(1f).height(44.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
                        enabled = !isLoading,
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                    ) { Text(com.chris.mingalarpar.utils.AppText.t("Confirm", "အတည်ပြုမည်"), color = Color.White) }
                }
            }
        }
    }
}

@Composable
internal fun CashWithdrawalApprovalList(
    requests: List<CashWithdrawalRequest>,
    backendEnabled: Boolean,
    isLoading: Boolean,
    reviewerUserId: String,
    reviewerName: String,
    onReview: (CashWithdrawalRequest, Boolean, String) -> Unit
) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (backendEnabled) Color(0xFFE8F5E9) else Color(0xFFFFF8E1)
                ),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Wallet withdrawal request", "Wallet ငွေထုတ် တောင်းဆိုချက်"), fontWeight = FontWeight.Bold, color = PrimaryColor)
                    Text(
                        if (backendEnabled) {
                            "KBZ/Wave Pay ငွေလွှဲပြီး payout screenshot တင်မှ Approve လုပ်နိုင်သည်။ Reject ဖြစ်ပါက reserve လုပ်ထားသောငွေကို ပြန်ထည့်မည်။"
                        } else {
                            "App UI/state machine အဆင်သင့်ဖြစ်ပြီး secure Database/Function phase မဖွင့်ရသေးပါ။ လက်ရှိ wallet data ကို မပြောင်းပါ။"
                        },
                        color = if (backendEnabled) Color.DarkGray else Color(0xFFEF6C00),
                        fontSize = 12.sp
                    )
                    if (reviewerUserId.isBlank() || reviewerName.isBlank()) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Reviewer account identity is incomplete.", "စစ်ဆေးသူအကောင့် အချက်အလက် မပြည့်စုံပါ"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 11.sp)
                    }
                }
            }
        }
        val pending = requests.filter { it.status == CashWithdrawalStatus.PENDING }
        if (pending.isEmpty()) {
            item { Text(com.chris.mingalarpar.utils.AppText.t("No pending Wallet withdrawal requests.", "စောင့်ဆိုင်းနေသော Wallet ငွေထုတ် တောင်းဆိုချက် မရှိသေးပါ"), color = Color.Gray) }
        }
        items(pending, key = { it.id }) { request ->
            CashWithdrawalApprovalCard(
                request = request,
                backendEnabled = backendEnabled,
                isLoading = isLoading,
                onReview = onReview
            )
        }
    }
}

@Composable
internal fun CashWithdrawalApprovalCard(
    request: CashWithdrawalRequest,
    backendEnabled: Boolean,
    isLoading: Boolean,
    onReview: (CashWithdrawalRequest, Boolean, String) -> Unit
) {
    var payoutAttachment by remember(request.id) { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        payoutAttachment = uri?.toString().orEmpty()
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(request.requesterName, fontWeight = FontWeight.Bold, color = PrimaryColor)
            Text(com.chris.mingalarpar.utils.AppText.t("User ID: ${request.requesterUserId}", "အသုံးပြုသူ ID: ${request.requesterUserId}"), fontSize = 12.sp, color = Color.DarkGray)
            Text(com.chris.mingalarpar.utils.AppText.t("phone: ${request.requesterPhone}", "ဖုန်း: ${request.requesterPhone}"), fontSize = 12.sp, color = Color.DarkGray)
            Spacer(Modifier.height(6.dp))
            Text("${request.amount} Ks", fontWeight = FontWeight.ExtraBold, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 18.sp)
            Text(com.chris.mingalarpar.utils.AppText.t("KBZ/Wave Pay: ${request.kpayNumber}", "KBZ/Wave Pay: ${request.kpayNumber}"), fontWeight = FontWeight.Bold)
            Text(
                SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()).format(Date(request.requestedAt)),
                color = Color.Gray,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { picker.launch("image/*") },
                enabled = backendEnabled && CashWithdrawalRules.canAttachPayout(request) && !isLoading,
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (payoutAttachment.isBlank()) com.chris.mingalarpar.utils.AppText.t("Upload transfer screenshot", "ငွေလွှဲ ပုံရိပ် တင်မည်") else com.chris.mingalarpar.utils.AppText.t("screenshot selected", "ပုံရိပ် ရွေးပြီးပါပြီ"))
            }
            if (payoutAttachment.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                AsyncImage(
                    model = payoutAttachment,
                    contentDescription = com.chris.mingalarpar.utils.AppText.t("Payout screenshot", "ငွေထုတ်ပေးမှု ပုံရိပ်"),
                    modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onReview(request, false, "") },
                    modifier = Modifier.weight(1f),
                    enabled = backendEnabled && CashWithdrawalRules.canReject(request) && !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) { Text(com.chris.mingalarpar.utils.AppText.t("Reject", "ငြင်းပယ်မည်"), color = Color.White) }
                Button(
                    onClick = { onReview(request, true, payoutAttachment) },
                    modifier = Modifier.weight(1f),
                    enabled = backendEnabled && CashWithdrawalRules.canApprove(request, payoutAttachment) && !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) { Text(com.chris.mingalarpar.utils.AppText.t("Approve", "အတည်ပြုမည်"), color = Color.White) }
            }
            if (payoutAttachment.isBlank()) {
                Text("Approve မလုပ်မီ payout screenshot မဖြစ်မနေတင်ရမည်။", color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 11.sp)
            }
        }
    }
}
