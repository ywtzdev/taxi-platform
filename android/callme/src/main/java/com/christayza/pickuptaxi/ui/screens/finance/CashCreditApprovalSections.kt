package com.christayza.pickuptaxi.ui.screens.finance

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
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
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
            containerColor = SurfaceColor,
            contentColor = PrimaryColor
        ) {
            Tab(
                selected = selectedQueue == ApprovalQueue.DRIVER_WALLET_DEPOSIT,
                onClick = { onQueueSelected(ApprovalQueue.DRIVER_WALLET_DEPOSIT) },
                text = { Text("ငွေသွင်း\n(Driver Wallet)", fontWeight = FontWeight.Bold) }
            )
            Tab(
                selected = selectedQueue == ApprovalQueue.CASH_WALLET_WITHDRAWAL,
                onClick = { onQueueSelected(ApprovalQueue.CASH_WALLET_WITHDRAWAL) },
                text = { Text("ငွေထုတ်\n(Cash Wallet)", fontWeight = FontWeight.Bold) }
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
            item { Text("စောင့်ဆိုင်းနေသော Driver Wallet ငွေသွင်းလွှာ မရှိသေးပါ", color = Color.Gray) }
        }
        items(
            records.sortedByDescending { it.timestamp },
            key = { it.id }
        ) { record ->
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
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                        enabled = !isLoading
                    ) { Text("ငြင်းပယ်မည်", color = Color.White) }
                    Button(
                        onClick = { onReview(record, true) },
                        modifier = Modifier.weight(1f).height(44.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        enabled = !isLoading
                    ) { Text("အတည်ပြုမည်", color = Color.White) }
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
                )
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("Cash Wallet ငွေထုတ် Request", fontWeight = FontWeight.Bold, color = PrimaryColor)
                    Text(
                        if (backendEnabled) {
                            "KPay ငွေလွှဲပြီး payout screenshot တင်မှ Approve လုပ်နိုင်သည်။ Reject ဖြစ်ပါက reserve လုပ်ထားသောငွေကို ပြန်ထည့်မည်။"
                        } else {
                            "App UI/state machine အဆင်သင့်ဖြစ်ပြီး secure Database/Function phase မဖွင့်ရသေးပါ။ လက်ရှိ wallet data ကို မပြောင်းပါ။"
                        },
                        color = if (backendEnabled) Color.DarkGray else Color(0xFFEF6C00),
                        fontSize = 12.sp
                    )
                    if (reviewerUserId.isBlank() || reviewerName.isBlank()) {
                        Text("Reviewer account identity မပြည့်စုံပါ", color = Color.Red, fontSize = 11.sp)
                    }
                }
            }
        }
        val pending = requests.filter { it.status == CashWithdrawalStatus.PENDING }
        if (pending.isEmpty()) {
            item { Text("စောင့်ဆိုင်းနေသော Cash Wallet ငွေထုတ် Request မရှိသေးပါ", color = Color.Gray) }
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
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(request.requesterName, fontWeight = FontWeight.Bold, color = PrimaryColor)
            Text("User ID: ${request.requesterUserId}", fontSize = 12.sp, color = Color.DarkGray)
            Text("ဖုန်း: ${request.requesterPhone}", fontSize = 12.sp, color = Color.DarkGray)
            Spacer(Modifier.height(6.dp))
            Text("${request.amount} Ks", fontWeight = FontWeight.ExtraBold, color = Color.Red, fontSize = 18.sp)
            Text("KPay: ${request.kpayNumber}", fontWeight = FontWeight.Bold)
            Text(
                SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()).format(Date(request.requestedAt)),
                color = Color.Gray,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { picker.launch("image/*") },
                enabled = backendEnabled && CashWithdrawalRules.canAttachPayout(request) && !isLoading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (payoutAttachment.isBlank()) "ငွေလွှဲ Screenshot တင်မည်" else "Screenshot ရွေးပြီးပါပြီ")
            }
            if (payoutAttachment.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                AsyncImage(
                    model = payoutAttachment,
                    contentDescription = "Payout screenshot",
                    modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onReview(request, false, "") },
                    modifier = Modifier.weight(1f),
                    enabled = backendEnabled && CashWithdrawalRules.canReject(request) && !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                ) { Text("Reject", color = Color.White) }
                Button(
                    onClick = { onReview(request, true, payoutAttachment) },
                    modifier = Modifier.weight(1f),
                    enabled = backendEnabled && CashWithdrawalRules.canApprove(request, payoutAttachment) && !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) { Text("Approve", color = Color.White) }
            }
            if (payoutAttachment.isBlank()) {
                Text("Approve မလုပ်မီ payout screenshot မဖြစ်မနေတင်ရမည်။", color = Color.Red, fontSize = 11.sp)
            }
        }
    }
}
