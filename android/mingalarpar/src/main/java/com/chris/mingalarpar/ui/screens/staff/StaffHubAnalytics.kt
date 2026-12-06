package com.chris.mingalarpar.ui.screens.staff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.PrimaryColor

@Composable
internal fun TopRankingCard(title: String, data: List<Triple<String, Int, Int>>, isCustomer: Boolean) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(2.dp),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 16.sp)
            Spacer(Modifier.height(12.dp))
            if (data.isEmpty()) Text(com.chris.mingalarpar.utils.AppText.t("No data", "အချက်အလက် မရှိပါ"), color = Color.Gray, fontSize = 14.sp)
            val format = java.text.NumberFormat.getNumberInstance(java.util.Locale.US)
            data.forEachIndexed { index, triple ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("${index + 1}. ${triple.first}", fontWeight = FontWeight.SemiBold, color = Color.DarkGray)
                        Text(if(isCustomer) "${triple.second} Trips Created" else "${triple.second} Trips Completed", fontSize = 11.sp, color = Color.Gray)
                    }
                    Text("${format.format(triple.third)} Ks", fontWeight = FontWeight.Bold, color = PrimaryColor)
                }
                if (index < data.size - 1) HorizontalDivider(color = Color(0xFFEEEEEE))
            }
        }
    }
}
