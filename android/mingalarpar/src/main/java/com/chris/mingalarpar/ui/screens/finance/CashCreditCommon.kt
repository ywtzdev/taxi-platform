package com.chris.mingalarpar.ui.screens.finance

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
import com.chris.mingalarpar.feature.finance.domain.FinanceSection

internal fun sectionLabel(section: FinanceSection): String = when (section) {
    FinanceSection.APPROVALS -> "အတည်ပြုရန်"
    FinanceSection.HISTORY -> "မှတ်တမ်း"
    FinanceSection.DIRECT_TRANSFER -> "တိုက်ရိုက် ငွေဖြည့်/နှုတ်"
    FinanceSection.REDEEM_CODES -> "Redeem ကုတ်များ"
    FinanceSection.COIN_REDEEMABLE -> "Coin Redeem"
    FinanceSection.ADMIN_COMMISSION -> "Admin Commission"
}

@Composable
internal fun AccessDeniedContent() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(com.chris.mingalarpar.utils.AppText.t("Access Denied", "ဝင်ရောက်ခွင့် မရှိပါ"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(8.dp))
        Text(com.chris.mingalarpar.utils.AppText.t("Wallet Management is available only to SuperAdmin, Admin, and Monitor.", "Wallet စီမံခန့်ခွဲမှုကို စူပါအက်ဒမင်၊ အက်ဒမင်နှင့် စောင့်ကြည့်သူသာ အသုံးပြုနိုင်ပါသည်။"), color = Color.Gray)
    }
}
