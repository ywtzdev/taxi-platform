package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

/** Payout proof returned by staff after a Wallet withdrawal is approved. */
@Composable
fun WithdrawalPayoutSlip(
    payoutSlipUrl: String,
    modifier: Modifier = Modifier
) {
    val url = payoutSlipUrl.trim()
    if (url.isEmpty()) return

    var showFullScreen by remember(url) { mutableStateOf(false) }
    Spacer(Modifier.height(8.dp))
    Text(
        text = "ငွေလွှဲ Screenshot",
        color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
        fontWeight = FontWeight.Bold
    )
    AsyncImage(
        model = url,
        contentDescription = com.chris.mingalarpar.utils.AppText.t("Withdrawal confirmation screenshot", "ငွေထုတ်အတည်ပြု ပုံရိပ်"),
        modifier = modifier
            .fillMaxWidth()
            .height(150.dp)
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { showFullScreen = true },
        contentScale = ContentScale.Crop
    )
    if (showFullScreen) {
        FullScreenImageDialog(
            imageUrl = url,
            onDismiss = { showFullScreen = false }
        )
    }
}
