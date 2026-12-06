package com.chris.mingalarpar.ui.screens.sharedscreen

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.content.ClipData
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import com.chris.mingalarpar.feature.chat.*
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.flow.collect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.repository.OrderDetailsRepository
import com.chris.mingalarpar.ui.components.audio.AudioPlayerRow
import com.taxi.core.ui.components.chat.LinkifiedText
import com.chris.mingalarpar.ui.components.orders.OrderInformationCard
import com.chris.mingalarpar.ui.screens.chat.UniversalFullScreenImage
import com.chris.mingalarpar.ui.screens.chat.UniversalImage
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatTimelinePolicy
import com.taxi.core.feature.chat.ObserveChatViewport

/** Read-only private-chat history with the original immutable Order information. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryChatViewerScreen(
    orderId: String,
    allOrders: List<RideOrder>,
    currentRole: String = "",
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    val listState = rememberLazyListState()
    val streamOrder = allOrders.find { it.id == orderId }
    var archivedOrder by remember(orderId) { mutableStateOf<RideOrder?>(null) }
    val order = streamOrder ?: archivedOrder
    val titleText = order?.let { "Chat History - ${OrderDisplayId.tokenForOrder(it)}" } ?: "Chat History"

    val chatEpoch by SessionEventGate.sessionEpoch.collectAsState()
    var messages by remember(orderId, chatEpoch) { mutableStateOf(emptyList<ChatMessage>()) }
    var loading by remember(orderId, chatEpoch) { mutableStateOf(true) }
    var loadFailed by remember(orderId, chatEpoch) { mutableStateOf(false) }
    var expandedImage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(orderId, streamOrder) {
        if (streamOrder != null) {
            OrderDetailsRepository.remember(streamOrder)
            archivedOrder = null
        } else {
            archivedOrder = OrderDetailsRepository.getOrder(orderId)
        }
    }

    LaunchedEffect(orderId, chatEpoch) {
        ChatStreams.watch("private_messages", orderId, details = true).collect { state ->
            if (state.sessionEpoch != chatEpoch || !SessionEventGate.isCurrent(chatEpoch)) return@collect
            messages = state.rows.filter { it.channel == orderId }.map { it.message }.filterNot { it.type.equals("chat_bell", ignoreCase = true) }
            loading = state.loading
            loadFailed = state.error != null
        }
    }
    ObserveChatViewport(
        category = "private_messages",
        channel = orderId,
        messages = messages,
        staff = ChatReadPolicy.isStaff(currentRole),
        listState = listState,
        ready = !loading && !loadFailed && SessionEventGate.isCurrent(chatEpoch),
        epoch = chatEpoch,
        markRead = !com.chris.mingalarpar.ui.screens.chat.isPrivateChatStaffRole(currentRole)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(titleText, fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White, fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = com.chris.mingalarpar.utils.AppText.t("Back", "နောက်သို့"), tint = com.chris.mingalarpar.ui.theme.MPBrand.White)
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).background(BackgroundColor)) {
            order?.let { currentOrder ->
                OrderInformationCard(order = currentOrder, modifier = Modifier.padding(16.dp), compact = true)
            }

            when {
                loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = PrimaryColor)
                }
                loadFailed -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = Color.Gray)
                        Spacer(Modifier.height(8.dp))
                        Text(com.chris.mingalarpar.utils.AppText.t("Unable to load chat history.", "စကားဝိုင်းမှတ်တမ်း ကို ရယူ၍မရပါ"), color = Color.Gray)
                    }
                }
                messages.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(com.chris.mingalarpar.utils.AppText.t("There is no chat for this trip.", "ဤခရီးစဉ်တွင် စကားဝိုင်း မရှိပါ"), color = Color.Gray, textAlign = TextAlign.Center)
                }
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages, key = { ChatTimelinePolicy.key(it) }) { message ->
                        HistoryMessageCard(
                            message = message,
                            canonicalOrderId = order?.let(OrderDisplayId::forOrder).orEmpty(),
                            context = context,
                            clipboard = clipboard,
                            onImageClick = { expandedImage = it }
                        )
                    }
                }
            }
        }
    }

    expandedImage?.let { source ->
        Dialog(
            onDismissRequest = { expandedImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color.Black.copy(alpha = 0.9f)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    UniversalFullScreenImage(source)
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { expandedImage = null }) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryMessageCard(
    message: ChatMessage,
    canonicalOrderId: String,
    context: Context,
    clipboard: android.content.ClipboardManager,
    onImageClick: (String) -> Unit
) {
    val isAdminConnectRequest = message.type.trim().equals("admin_connect_request", ignoreCase = true)
    val isSystem = isAdminConnectRequest || message.senderId == "system" || message.senderRole == "System" ||
        message.type in setOf("order_accepted", "driver_arrived", "trip_departed", "trip_completed")
    val isStaffMessage = !isSystem && com.chris.mingalarpar.ui.screens.chat.isPrivateChatStaffSenderRole(message.senderRole)
    val isMonitorMessage = isStaffMessage && message.senderRole.trim().lowercase().replace(" ", "") == "monitor"
    val container = when {
        isAdminConnectRequest -> Color(0xFFFFECB3)
        isSystem -> Color(0xFFFFF8E1)
        isMonitorMessage -> Color(0xFFF3E5F5)
        isStaffMessage -> Color(0xFFE3F2FD)
        else -> Color.White
    }
    val cardBorder = when {
        isAdminConnectRequest -> BorderStroke(1.5.dp, Color(0xFFFFA000))
        isMonitorMessage -> BorderStroke(1.dp, Color(0xFF7B1FA2).copy(alpha = 0.4f))
        isStaffMessage -> BorderStroke(1.dp, Color(0xFF1976D2).copy(alpha = 0.4f))
        else -> null
    }
    val headerText = when {
        isAdminConnectRequest -> "🔔 ADMIN ချိတ်ဆက်မှု"
        isSystem -> "SYSTEM"
        isStaffMessage -> com.chris.mingalarpar.ui.screens.chat.privateChatStaffBadge(message.senderRole, message.senderId)
        else -> "ID: ${message.senderId}"
    }
    val headerColor = when {
        isAdminConnectRequest -> Color(0xFFB25E00)
        isSystem -> Color(0xFFE65100)
        isMonitorMessage -> Color(0xFF6A1B9A)
        isStaffMessage -> Color(0xFF0D47A1)
        else -> PrimaryColor
    }
    val rawDisplayText = message.text.ifBlank { message.message }
    val displayText = if (isSystem && canonicalOrderId.isNotBlank()) {
        OrderDisplayId.rewriteLegacySystemText(rawDisplayText, canonicalOrderId)
    } else {
        rawDisplayText
    }

    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = if (isSystem) Alignment.CenterHorizontally else Alignment.Start) {
        Card(
            modifier = if (isSystem) Modifier.fillMaxWidth(if (isAdminConnectRequest) 0.96f else 0.94f) else Modifier.fillMaxWidth(0.85f),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(containerColor = container)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    headerText,
                    fontSize = if (isAdminConnectRequest || isStaffMessage) 12.sp else 11.sp,
                    fontWeight = if (isAdminConnectRequest) FontWeight.ExtraBold else FontWeight.Bold,
                    color = headerColor
                )
                if (displayText.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Box(modifier = Modifier.clickable {
                        clipboard.setPrimaryClip(ClipData.newPlainText("MingalarParTaxi", displayText))
                        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Copied", "ကူးယူပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
                    }) {
                        LinkifiedText(text = displayText, textColor = TextPrimary)
                    }
                }
                if (message.imageBase64.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    UniversalImage(source = message.imageBase64, onClick = { onImageClick(message.imageBase64) })
                }
                if (message.audioBase64.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    AudioPlayerRow(audioBase64 = message.audioBase64, context = context)
                }
            }
        }
        Text(
            SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(message.timestamp)),
            fontSize = 10.sp,
            color = Color.Gray,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

