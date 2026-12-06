package com.christayza.pickuptaxi.ui.screens.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.christayza.pickuptaxi.ui.theme.PrimaryColor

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
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1))
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Payments, "Cash withdrawal", tint = PrimaryColor)
                Spacer(Modifier.width(8.dp))
                Text("ငွေထုတ်ရန် (Cash Wallet)", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp)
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
                label = { Text("နာမည်") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = requesterUserId,
                onValueChange = {},
                readOnly = true,
                label = { Text("User ID") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = amount,
                onValueChange = onAmountChange,
                label = { Text("ငွေပမာဏ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = kpayNumber,
                onValueChange = onKpayNumberChange,
                label = { Text("KPay Number") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (amount.isNotBlank() || kpayNumber.isNotBlank()) {
                Text(
                    if (canSubmit) "အချက်အလက်ပြည့်စုံပါသည်" else validationMessage,
                    color = if (canSubmit) Color(0xFF2E7D32) else Color.Red,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onSubmit,
                enabled = backendEnabled && canSubmit && !isLoading,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text(if (backendEnabled) "ငွေထုတ် Request တင်မည်" else "Backend Phase ပြီးမှ ဖွင့်မည်")
            }
        }
    }
}
