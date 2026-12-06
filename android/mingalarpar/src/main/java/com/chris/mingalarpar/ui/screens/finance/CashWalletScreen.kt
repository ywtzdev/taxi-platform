package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.PrimaryColor

@Composable
internal fun CashWithdrawalRequestSection(
    requesterName: String,
    requesterUserId: String,
    amount: String,
    onAmountChange: (String) -> Unit,
    kpayNumber: String,
    onKpayNumberChange: (String) -> Unit,
    backendEnabled: Boolean,
    isLoading: Boolean,
    validationMessage: String,
    canSubmit: Boolean,
    onSubmit: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1))
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Payments, "Cash withdrawal", tint = PrimaryColor)
                Spacer(Modifier.width(8.dp))
                Text(com.chris.mingalarpar.utils.AppText.t("Withdraw from Wallet", "Wallet မှ ငွေထုတ်ရန်"), fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (backendEnabled) {
                    "Request တင်ချိန်တွင် ငွေကို reserve လုပ်ပြီး Reject ဖြစ်ပါက ပြန်ထည့်မည်။"
                } else {
                    "App UI အဆင်သင့်ဖြစ်ပြီး Database/secure transaction phase မဖွင့်ရသေးပါ။ လက်ရှိ wallet ကို မပြောင်းပါ။"
                },
                color = if (backendEnabled) Color.DarkGray else Color(0xFFEF6C00),
                fontSize = 12.sp
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = requesterName,
                onValueChange = {},
                readOnly = true,
                label = { Text(com.chris.mingalarpar.utils.AppText.t("name", "နာမည်")) },
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = requesterUserId,
                onValueChange = {},
                readOnly = true,
                label = { Text(com.chris.mingalarpar.utils.AppText.t("User ID", "အသုံးပြုသူ ID")) },
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = amount,
                onValueChange = onAmountChange,
                label = { Text(com.chris.mingalarpar.utils.AppText.t("amount", "ငွေပမာဏ")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = kpayNumber,
                onValueChange = onKpayNumberChange,
                label = { Text(com.chris.mingalarpar.utils.AppText.t("KBZ / Wave Pay Number", "KBZ / Wave Pay ဖုန်းနံပါတ်")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            if (amount.isNotBlank() || kpayNumber.isNotBlank()) {
                Text(
                    if (canSubmit) "အချက်အလက်ပြည့်စုံပါသည်" else validationMessage,
                    color = if (canSubmit) com.chris.mingalarpar.ui.theme.MPBrand.Success else com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onSubmit,
                enabled = backendEnabled && canSubmit && !isLoading,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Success),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                Text(if (backendEnabled) com.chris.mingalarpar.utils.AppText.t("Submit withdrawal request", "ငွေထုတ် တောင်းဆိုချက် တင်မည်") else com.chris.mingalarpar.utils.AppText.t("Available after the backend phase is complete", "နောက်ခံစနစ်အဆင့် ပြီးမှ ဖွင့်မည်"))
            }
        }
    }
}
