package com.chris.mingalarpar.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.utils.AppNotificationCenter

@Composable
fun NotificationBellButton(
    onClick: () -> Unit,
    tint: Color = SecondaryColor
) {
    val unreadCount by AppNotificationCenter.unreadCount.collectAsState()
    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Default.Notifications,
                contentDescription = com.chris.mingalarpar.utils.AppText.t("Notifications", "အသိပေးချက်များ"),
                tint = tint,
                modifier = Modifier.size(25.dp)
            )
        }
        if (unreadCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(if (unreadCount > 9) 20.dp else 18.dp)
                    .background(com.chris.mingalarpar.ui.theme.MPBrand.Danger, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                    color = Color.White,
                    fontSize = if (unreadCount > 9) 8.sp else 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}
