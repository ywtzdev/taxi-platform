package com.christayza.pickuptaxi.ui.screens.finance

import androidx.compose.runtime.Composable
import com.taxi.core.models.UserAccount

@Composable
fun MonitorCashCreditScreen(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit
) {
    CashCreditScreenV39(currentUserAccount = currentUserAccount, onBack = onBack)
}
