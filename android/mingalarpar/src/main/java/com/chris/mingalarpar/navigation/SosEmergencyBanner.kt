package com.chris.mingalarpar.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.MPBrand

@Composable
internal fun SosEmergencyBanner(message: String?, warning: String? = null,
    onAcknowledge: () -> Unit = {}, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        modifier = modifier.zIndex(1000f).fillMaxWidth()
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().shadow(14.dp, RoundedCornerShape(18.dp)),
            colors = CardDefaults.cardColors(containerColor = MPBrand.Danger),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(2.dp, MPBrand.White)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.WarningAmber, "SOS", tint = MPBrand.White)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(text = message.orEmpty(), color = MPBrand.White,
                        fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    if (!warning.isNullOrBlank()) Text(warning, color = MPBrand.White, fontSize = 11.sp)
                }
                TextButton(onClick = onAcknowledge) { Text("သိပြီ", color = MPBrand.White) }
            }
        }
    }
}
