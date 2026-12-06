package com.christayza.pickuptaxi.ui.screens.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.feature.finance.domain.FinanceSection

internal fun sectionLabel(section: FinanceSection): String = when (section) {
    FinanceSection.APPROVALS -> "အတည်ပြုရန်"
    FinanceSection.HISTORY -> "မှတ်တမ်း"
    FinanceSection.DIRECT_TRANSFER -> "တိုက်ရိုက်လွှဲရန်"
    FinanceSection.REDEEM_CODES -> "Redeem ကုတ်များ"
    FinanceSection.ADMIN_COMMISSION -> "Admin Commission"
}

@Composable
internal fun AccessDeniedContent() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Access Denied", color = Color.Red, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(8.dp))
        Text("Cash Credit ကို SuperAdmin, Admin နှင့် Monitor သာ အသုံးပြုနိုင်ပါသည်။", color = Color.Gray)
    }
}
