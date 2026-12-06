package com.christayza.pickuptaxi.ui.screens.sharedscreen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.AppNotificationCenter
import com.christayza.pickuptaxi.utils.AppNotificationItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationCenterScreen(
    onBack: () -> Unit,
    onOpenNotification: (AppNotificationItem) -> Unit
) {
    val notifications by AppNotificationCenter.items.collectAsState()
    // Refresh derived read flags when exact-message receipts change.
    val chatReadRevision by com.taxi.core.feature.chat.ChatReadState.changes.collectAsState()
    androidx.compose.runtime.LaunchedEffect(chatReadRevision) {
        AppNotificationCenter.refreshChatReadState()
    }

    val visibleNotifications = notifications.filterNot(AppNotificationCenter::isHiddenLifecyclePush)
    val unreadCount = visibleNotifications.count { !it.isRead }

    Scaffold(
        containerColor = BackgroundColor,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("အသိပေးချက်များ", fontWeight = FontWeight.Bold, color = PrimaryColor)
                        Text(
                            if (unreadCount > 0) "မဖတ်ရသေး $unreadCount ခု" else "အားလုံးဖတ်ပြီးပါပြီ",
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = PrimaryColor)
                    }
                },
                actions = {
                    IconButton(onClick = { AppNotificationCenter.refresh() }) {
                        Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor)
                    }
                    if (unreadCount > 0) {
                        TextButton(onClick = { AppNotificationCenter.markAllRead() }) {
                            Icon(Icons.Default.DoneAll, "Read all", tint = PrimaryColor, modifier = Modifier.size(18.dp))
                            Text("အားလုံးဖတ်ပြီး", color = PrimaryColor, fontSize = 11.sp)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { paddingValues ->
        if (visibleNotifications.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.Notifications,
                        "No notifications",
                        modifier = Modifier.size(64.dp),
                        tint = Color.LightGray
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("အသိပေးချက် မရှိသေးပါ", color = Color.Gray, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(visibleNotifications, key = { it.id }) { notification ->
                    NotificationRow(
                        notification = notification,
                        onClick = {
                            AppNotificationCenter.markRead(notification.id)
                            onOpenNotification(notification)
                        }
                    )
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }
}

private fun canonicalNotificationCenterTitle(rawTitle: String): String {
    var title = rawTitle.trim()
    if (title.isEmpty()) return title

    listOf(
        "Mingalar Par Taxi" to "Call Me Taxi",
        "Mingalarpar Taxi" to "Call Me Taxi",
        "CallMeTaxi" to "Call Me Taxi",
        "CallMe Taxi" to "Call Me Taxi"
    ).forEach { (legacy, canonical) ->
        title = title.replace(
            oldValue = legacy,
            newValue = canonical,
            ignoreCase = true
        )
    }
    return title
}

@Composable
private fun NotificationRow(
    notification: AppNotificationItem,
    onClick: () -> Unit
) {
    val background = if (notification.isRead) Color.White else SecondaryColor.copy(alpha = 0.18f)
    val icon = notificationIcon(notification)
    val displayTitle = canonicalNotificationCenterTitle(notification.title)
    Row(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .background(background, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(PrimaryColor.copy(alpha = 0.10f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, displayTitle, tint = PrimaryColor, modifier = Modifier.size(23.dp))
            if (!notification.isRead) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(10.dp)
                        .background(Color.Red, CircleShape)
                )
            }
        }
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    displayTitle,
                    modifier = Modifier.weight(1f),
                    fontWeight = if (notification.isRead) FontWeight.SemiBold else FontWeight.ExtraBold,
                    color = PrimaryColor,
                    fontSize = 14.sp
                )
                Text(formatNotificationTime(notification.timestamp), color = Color.Gray, fontSize = 10.sp)
            }
            Spacer(Modifier.height(4.dp))
            if (notification.body.isNotBlank()) {
                Text(
                    notification.body,
                    color = Color(0xFF333333),
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
            if (notification.driverLocationUrl.isNotBlank()) {
                val driverLocationContext = androidx.compose.ui.platform.LocalContext.current
                androidx.compose.material3.TextButton(
                    onClick = {
                        val uri = android.net.Uri.parse(notification.driverLocationUrl)
                        val googleMaps = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            uri
                        ).apply {
                            setPackage("com.google.android.apps.maps")
                        }
                        val fallback = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            uri
                        )
                        runCatching { driverLocationContext.startActivity(googleMaps) }
                            .recoverCatching { driverLocationContext.startActivity(fallback) }
                        AppNotificationCenter.markRead(notification.id)
                    }
                ) {
                    Text("📍 Location ကြည့်ရန်", fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(7.dp))
            Text(
                if (notification.isRead) "ဖတ်ပြီး" else "မဖတ်ရသေး • နှိပ်၍ဖွင့်ပါ",
                color = if (notification.isRead) Color.Gray else Color(0xFFD32F2F),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun notificationIcon(item: AppNotificationItem): ImageVector = when {
    item.groupKey.startsWith("admin_chat_req:") || item.chatMessageType.equals("admin_connect_request", ignoreCase = true) ->
        Icons.Default.SupportAgent
    item.route.contains("CHAT") -> Icons.AutoMirrored.Filled.Chat
    item.route.contains("WALLET") || item.route.contains("CASH") -> Icons.Default.AccountBalanceWallet
    item.orderId.isNotBlank() || item.route.contains("ORDER") -> Icons.Default.DirectionsCar
    else -> Icons.Default.Notifications
}

private fun formatNotificationTime(timestamp: Long): String = runCatching {
    SimpleDateFormat("dd MMM • hh:mm a", Locale.getDefault()).format(Date(timestamp))
}.getOrDefault("")

