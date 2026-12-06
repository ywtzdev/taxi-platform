package com.chris.mingalarpar.ui.components.orders

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.taxi.core.backend.V39BackendException
import com.chris.mingalarpar.feature.orders.domain.OrderCancellationPolicy
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.repository.OrderRepository
import com.chris.mingalarpar.repository.StaffCancellationFinanceChoice
import com.chris.mingalarpar.repository.StaffCancellationFinancePreview
import com.chris.mingalarpar.repository.StaffOrderCancellationRepository
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.launch

/**
 * Unified cancellation UI shared by Order Creators (Drivers) and Staff (Admin/Monitor/SuperAdmin)
 * for BOTH in-app and transferred orders before arrival/departure.
 * Accepted orders always require choosing one of the 3 finance options plus a final confirmation.
 */
@Composable
fun StaffOrderCancellationFlow(
    order: RideOrder?,
    staffRole: String = "",
    isEnglishMode: Boolean = false,
    onDismiss: () -> Unit,
    onCompleted: () -> Unit = {}
) {
    if (order == null) return

    val sessionEpoch = SessionEventGate.snapshot()?.epoch
    if (sessionEpoch == null) {
        LaunchedEffect(order.id) { onDismiss() }
        return
    }
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val displayId = OrderDisplayId.forOrder(order)
    val useFinanceFlow = OrderCancellationPolicy.requiresFinanceChoice(order)

    var preview by remember(order.id) { mutableStateOf<StaffCancellationFinancePreview?>(null) }
    var previewLoading by remember(order.id) { mutableStateOf(useFinanceFlow) }
    var selectedChoice by remember(order.id) { mutableStateOf<StaffCancellationFinanceChoice?>(null) }
    var submitting by remember(order.id) { mutableStateOf(false) }
    var errorMessage by remember(order.id) { mutableStateOf<String?>(null) }
    var previewReload by remember(order.id) { mutableStateOf(0) }

    LaunchedEffect(order.id, useFinanceFlow, previewReload) {
        if (!useFinanceFlow) return@LaunchedEffect
        previewLoading = true
        runCatching { StaffOrderCancellationRepository.preview(order.id) }
            .onSuccess {
                preview = it
                errorMessage = null
            }
            .onFailure {
                preview = null
                errorMessage = it.message?.takeIf { message -> message.isNotBlank() }
                    ?: if (isEnglishMode) "Unable to load current Price Settings." else "လက်ရှိ Price Settings ကို မရနိုင်သေးပါ။"
            }
        previewLoading = false
    }

    fun closeWithoutMutation() {
        if (!submitting) onDismiss()
    }

    if (!useFinanceFlow) {
        AlertDialog(
            onDismissRequest = ::closeWithoutMutation,
            shape = MPBrand.CardShape,
            containerColor = MPBrand.SurfaceSoft,
            title = {
                Text(
                    if (isEnglishMode) "Cancel Order" else "Order ဖျက်သိမ်းရန်",
                    fontWeight = FontWeight.Bold,
                    color = MPBrand.Danger
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (isEnglishMode) "Are you sure you want to cancel $displayId?"
                        else "$displayId ကို ဖျက်သိမ်းရန် သေချာပါသလား?"
                    )
                    errorMessage?.let { Text(it, color = MPBrand.Danger) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !submitting,
                    onClick = {
                        if (submitting) return@Button
                        submitting = true
                        errorMessage = null
                        scope.launch {
                            val success = OrderRepository().cancelWithFees(order.id)
                            submitting = false
                            if (success) {
                                Toast.makeText(context, "Order Cancelled", Toast.LENGTH_SHORT).show()
                                onCompleted()
                                onDismiss()
                            } else {
                                errorMessage = if (isEnglishMode) "Cancellation failed. Please retry." else "Order ဖျက်သိမ်းမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Danger),
                    shape = MPBrand.ButtonShape
                ) {
                    if (submitting) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    else Text(if (isEnglishMode) "Cancel" else "ဖျက်မည်", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(enabled = !submitting, onClick = ::closeWithoutMutation) {
                    Text(if (isEnglishMode) "Close" else "ပိတ်မည်")
                }
            }
        )
        return
    }

    if (selectedChoice == null) {
        val current = preview
        AlertDialog(
            onDismissRequest = ::closeWithoutMutation,
            shape = MPBrand.CardShape,
            containerColor = MPBrand.SurfaceSoft,
            title = {
                Text(
                    if (isEnglishMode) "Cancel accepted App Order" else "လက်ခံပြီး App Order ဖျက်သိမ်းရန်",
                    fontWeight = FontWeight.Bold,
                    color = MPBrand.Danger
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (isEnglishMode) "$displayId • Choose the accepted driver's wallet action."
                        else "$displayId • လက်ခံထားသော Driver အတွက် Wallet လုပ်ဆောင်ချက်ရွေးပါ။"
                    )
                    if (previewLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(if (isEnglishMode) "Checking live Price Settings…" else "လက်ရှိ Price Settings ကို စစ်နေသည်…")
                        }
                    } else if (current != null) {
                        Text(
                            if (isEnglishMode) "Current deduction: ${current.deductionAmount} Ks (App ${current.appCommission} + Admin ${current.adminCommission})"
                            else "လက်ရှိနှုတ်ငွေ: ${current.deductionAmount} Ks (App ${current.appCommission} + Admin ${current.adminCommission})"
                        )
                    }
                    errorMessage?.let {
                        Text(it, color = MPBrand.Danger)
                        if (!previewLoading && current == null) {
                            OutlinedButton(
                                onClick = { previewReload += 1 },
                                shape = MPBrand.ButtonShape
                            ) {
                                Text(if (isEnglishMode) "Retry" else "ထပ်ကြိုးစားမည်")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = current != null && !previewLoading,
                        onClick = { selectedChoice = StaffCancellationFinanceChoice.COMPENSATE_2000 },
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Success),
                        shape = MPBrand.ButtonShape
                    ) {
                        Text(
                            if (isEnglishMode) "Give driver 2,000 Ks" else "Driver ကို ၂၀၀၀ Ks ပေးမည်",
                            color = Color.White
                        )
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = current != null && !previewLoading,
                        onClick = { selectedChoice = StaffCancellationFinanceChoice.DEDUCT_COMMISSIONS },
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Danger),
                        shape = MPBrand.ButtonShape
                    ) {
                        Text(
                            if (isEnglishMode) "Deduct ${current?.deductionAmount ?: 0} Ks commissions"
                            else "Commission ${current?.deductionAmount ?: 0} Ks နှုတ်မည်",
                            color = Color.White
                        )
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = current != null && !previewLoading && !submitting,
                        onClick = { selectedChoice = StaffCancellationFinanceChoice.NO_FEE },
                        shape = MPBrand.ButtonShape
                    ) {
                        Text(if (isEnglishMode) "Cancel (No Fee)" else "ပယ်ဖျက်မယ် (No Fee)")
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = ::closeWithoutMutation,
                        shape = MPBrand.ButtonShape
                    ) {
                        Text(if (isEnglishMode) "Close — keep order" else "ပိတ်မည် — Order မပြောင်းပါ")
                    }
                }
            },
            dismissButton = {}
        )
        return
    }

    val choice = requireNotNull(selectedChoice)
    val isNoFee = choice == StaffCancellationFinanceChoice.NO_FEE
    val current = preview
    if (!isNoFee && current == null) return
    val chosenAmount = when (choice) {
        StaffCancellationFinanceChoice.NO_FEE -> 0
        StaffCancellationFinanceChoice.COMPENSATE_2000 -> current?.compensationAmount ?: 2000
        StaffCancellationFinanceChoice.DEDUCT_COMMISSIONS -> current?.deductionAmount ?: 0
    }
    val isCompensation = choice == StaffCancellationFinanceChoice.COMPENSATE_2000

    AlertDialog(
        onDismissRequest = { if (!submitting) selectedChoice = null },
        shape = MPBrand.CardShape,
        containerColor = MPBrand.SurfaceSoft,
        title = {
            Text(
                if (isEnglishMode) "Final confirmation" else "နောက်ဆုံးအတည်ပြုရန်",
                fontWeight = FontWeight.Bold,
                color = if (isCompensation) MPBrand.Success else MPBrand.Danger
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isNoFee) {
                        if (isEnglishMode) "Cancel $displayId without crediting or deducting money? A system message and cancellation banner will be shown."
                        else "$displayId ကို ငွေမပေါင်း၊ မဖြတ်ဘဲ ပယ်ဖျက်ရန် သေချာပါသလား? System Message နှင့် ပယ်ဖျက်ကြောင်း banner ပြမည်။"
                    } else if (isCompensation) {
                        if (isEnglishMode) "Cancel $displayId, deduct $chosenAmount Ks from the order creator's wallet, and add $chosenAmount Ks to the accepted driver's wallet. Are you sure?"
                        else "$displayId ကိုဖျက်ပြီး Order ပိုင်ရှင် Wallet မှ $chosenAmount Ks နှုတ်ကာ လက်ခံထားသော Driver Wallet ထဲ $chosenAmount Ks ပေါင်းရန် သေချာပါသလား?"
                    } else {
                        if (isEnglishMode) "Cancel $displayId and deduct $chosenAmount Ks (App ${current?.appCommission ?: 0} + Admin ${current?.adminCommission ?: 0}) from the accepted driver's wallet. Are you sure?"
                        else "$displayId ကိုဖျက်ပြီး Driver Wallet မှ $chosenAmount Ks (App ${current?.appCommission ?: 0} + Admin ${current?.adminCommission ?: 0}) နှုတ်ရန် သေချာပါသလား?"
                    }
                )
                errorMessage?.let { Text(it, color = MPBrand.Danger) }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                onClick = {
                    if (submitting) return@Button
                    submitting = true
                    errorMessage = null
                    scope.launch {
                        runCatching {
                            SessionEventGate.requireCurrent(sessionEpoch)
                            StaffOrderCancellationRepository.cancel(order.id, choice, current)
                        }.onSuccess { result ->
                            submitting = false
                            if (!SessionEventGate.isCurrent(sessionEpoch)) return@onSuccess
                            val message = when (result.choice) {
                                StaffCancellationFinanceChoice.NO_FEE ->
                                    if (isEnglishMode) "Order cancelled (No Fee). No money was credited or deducted."
                                    else "Order ကို ပယ်ဖျက်ပြီးပါပြီ။ ငွေပေါင်းခြင်း၊ ဖြတ်ခြင်း မရှိပါ။"
                                StaffCancellationFinanceChoice.COMPENSATE_2000 ->
                                    if (isEnglishMode) "Order cancelled. ${result.amount} Ks added to the driver's wallet."
                                    else "Order ဖျက်ပြီး Driver Wallet ထဲ ${result.amount} Ks ပေါင်းပြီးပါပြီ။"
                                StaffCancellationFinanceChoice.DEDUCT_COMMISSIONS ->
                                    if (isEnglishMode) "Order cancelled. ${result.amount} Ks deducted from the driver's wallet."
                                    else "Order ဖျက်ပြီး Driver Wallet မှ ${result.amount} Ks နှုတ်ပြီးပါပြီ။"
                            }
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            onCompleted()
                            onDismiss()
                        }.onFailure { error ->
                            submitting = false
                            if (error is V39BackendException && error.code == "STAFF_CANCEL_SETTINGS_CHANGED") {
                                Toast.makeText(context, error.message.orEmpty(), Toast.LENGTH_LONG).show()
                                selectedChoice = null
                                preview = null
                                previewReload += 1
                            } else {
                                errorMessage = error.message?.takeIf { message -> message.isNotBlank() }
                                    ?: if (isEnglishMode) "Cancellation failed. Nothing was changed."
                                    else "ဖျက်သိမ်းမှု မအောင်မြင်ပါ။ ဘာမှမပြောင်းထားပါ။"
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isCompensation) MPBrand.Success else MPBrand.Danger
                ),
                shape = MPBrand.ButtonShape
            ) {
                if (submitting) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                else Text(if (isEnglishMode) "Confirm" else "သေချာသည်", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = { selectedChoice = null }) {
                Text(if (isEnglishMode) "Back" else "နောက်သို့")
            }
        }
    )
}
