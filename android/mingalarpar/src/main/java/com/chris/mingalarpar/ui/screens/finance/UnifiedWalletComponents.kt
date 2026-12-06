package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.R
import com.chris.mingalarpar.ui.theme.MPBrand
import java.text.NumberFormat

/** One canonical visible Wallet balance. No secondary Wallet is rendered. */
@Composable
internal fun UnifiedWalletBalanceCard(balance: Int) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MPBrand.HeroShape,
        colors = CardDefaults.cardColors(containerColor = MPBrand.RedDeep),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Wallet",
                color = MPBrand.White.copy(alpha = .88f),
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = "${NumberFormat.getNumberInstance().format(balance)} Ks",
                color = MPBrand.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                maxLines = 1
            )
        }
    }
}

/** Real payment-provider artwork only; never QR / scan-to-pay. */
@Composable
internal fun WalletPaymentProviderLogos() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.weight(1f).height(88.dp),
            shape = MPBrand.CardShape,
            color = MPBrand.White,
            shadowElevation = 2.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.kpaylogo),
                    contentDescription = "KBZ Pay",
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    contentScale = ContentScale.Fit
                )
                Spacer(Modifier.height(4.dp))
                Text("KBZ Pay", color = MPBrand.Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        Surface(
            modifier = Modifier.weight(1f).height(88.dp),
            shape = MPBrand.CardShape,
            color = MPBrand.White,
            shadowElevation = 2.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.wave),
                    contentDescription = "Wave Pay",
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    contentScale = ContentScale.Fit
                )
                Spacer(Modifier.height(4.dp))
                Text("Wave Pay", color = MPBrand.Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}
