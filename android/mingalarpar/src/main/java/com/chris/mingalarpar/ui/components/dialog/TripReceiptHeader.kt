package com.chris.mingalarpar.ui.components.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.utils.AppText

/** Saved wallet text only. Does not observe any wallet, account or network state. */
@Composable
fun TripReceiptHeader(walletWatermark: String?) {
    Column(modifier = Modifier.fillMaxWidth().background(PrimaryColor).padding(6.dp)) {
        if (walletWatermark != null) {
            Text(text = walletWatermark,
                modifier = Modifier.align(Alignment.Start).testTag("receipt_wallet_watermark"),
                color = SecondaryColor.copy(alpha = 0.62f), fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(text = AppText.t("MINGALAR PAR TAXI RECEIPT", "MINGALAR PAR TAXI ဘောင်ချာ"),
            modifier = Modifier.align(Alignment.CenterHorizontally).testTag("receipt_header_title"),
            color = SecondaryColor, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
}
