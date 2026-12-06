package com.christayza.pickuptaxi.ui.screens.chat

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import com.christayza.pickuptaxi.feature.chat.*
import com.christayza.pickuptaxi.utils.SessionEventGate
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.christayza.pickuptaxi.ui.components.audio.AudioPlayerRow
import com.christayza.pickuptaxi.ui.components.chat.ChatInputArea
import com.taxi.core.ui.components.chat.LinkifiedText
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatTimelinePolicy
import com.taxi.core.feature.chat.ChatStatusBar
import com.taxi.core.feature.chat.ObserveChatViewport

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminSupportChatScreen(
    driverPhone: String,
    currentUserId: String,
    currentUserName: String,
    currentUserPhone: String,
    currentUserRole: String,
    onBack: () -> Unit
) {
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberGuardedCoroutineScope()
    val clipboardManager = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    val timeFormat = remember { SimpleDateFormat("dd/MM/yyyy • hh:mm a", Locale.getDefault()) }

    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val receivedState by remember(driverPhone, epoch) { ChatStreams.watch("support_chats", driverPhone, details = true) }
        .collectAsState(initial = ChatStreamState(loading = false, sessionEpoch = epoch))
    val chatState = receivedState.takeIf { it.sessionEpoch == epoch && SessionEventGate.isCurrent(epoch) }
        ?: ChatStreamState(loading = false, sessionEpoch = epoch)
    val messages = remember(chatState.rows, driverPhone) { chatState.rows.filter { it.channel == driverPhone }.map { it.message }.filterNot { it.type.equals("chat_bell", ignoreCase = true) } }
    LaunchedEffect(driverPhone, epoch, chatState.rows.size) {
        if (driverPhone.isNotBlank() && SessionEventGate.isCurrent(epoch)) {
            com.christayza.pickuptaxi.utils.AppNotificationCenter.markChatChannelOpened("support_chats", driverPhone)
        }
    }
    ObserveChatViewport("support_chats", driverPhone, messages, staff = true, listState = listState,
        ready = !chatState.loading && chatState.error == null && chatState.sessionEpoch == epoch, epoch = epoch)
    var expandedImageUrl by remember { mutableStateOf<String?>(null) }
    var isSending by remember { mutableStateOf(false) }
    var failedDraft by remember { mutableStateOf<Pair<String, String>?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(driverPhone, fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                actions = { ChatBellButton("support_chats", driverPhone) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        },
        bottomBar = {
            Surface(shadowElevation = 8.dp) {
                ChatInputArea(
                    context = context,
                    isSending = isSending,
                    failedDraft = failedDraft,
                    onFailedDraftConsumed = { failedDraft = null }
                ) { text, imageBase64, audioBase64 ->
                    if (text.isNotEmpty() || imageBase64.isNotEmpty() || audioBase64.isNotEmpty()) {
                        isSending = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    var imgUrl = ""
                                    if (imageBase64.isNotEmpty()) {
                                        val bytes = android.util.Base64.decode(imageBase64, android.util.Base64.DEFAULT)
                                        val tempFile = File.createTempFile("img_${System.currentTimeMillis()}", ".jpg", context.cacheDir)
                                        try {
                                            FileOutputStream(tempFile).use { it.write(bytes) }
                                            val file = AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, ID.unique(), InputFile.fromFile(tempFile))
                                            imgUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${file.id}/view?project=${AppwriteClient.PROJECT_ID}"
                                        } finally {
                                            tempFile.delete()
                                        }
                                    }

                                    var audUrl = ""
                                    if (audioBase64.isNotEmpty()) {
                                        val bytes = android.util.Base64.decode(audioBase64, android.util.Base64.DEFAULT)
                                        val tempFile = File.createTempFile("audio_${System.currentTimeMillis()}", ".m4a", context.cacheDir)
                                        try {
                                            FileOutputStream(tempFile).use { it.write(bytes) }
                                            val file = AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, ID.unique(), InputFile.fromFile(tempFile))
                                            audUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${file.id}/view?project=${AppwriteClient.PROJECT_ID}"
                                        } finally {
                                            tempFile.delete()
                                        }
                                    }

                                    AppwriteClient.databases.createDocument(
                                        AppwriteClient.DATABASE_ID, AppwriteClient.COL_CHATS, ID.unique(),
                                        mapOf(
                                            "customId" to UUID.randomUUID().toString(),
                                            "chatCategory" to "support_chats",
                                            "channelId" to driverPhone,
                                            "senderId" to currentUserId,
                                            "senderName" to com.taxi.core.utils.ChatSenderNamePolicy.normalize(
                                                currentUserName,
                                                currentUserRole.ifBlank { "Admin" }
                                            ),
                                            "senderPhone" to currentUserPhone.ifBlank { "Admin" },
                                            "senderRole" to currentUserRole.ifBlank { "Admin" },
                                            "text" to text,
                                            "message" to text,
                                            "imageBase64" to imgUrl,
                                            "audioBase64" to audUrl,
                                            "timestamp" to System.currentTimeMillis(),
                                            "type" to "text",
                                            "isRead" to false
                                        )
                                    )
                                }
                            } catch (e: Exception) {
                                com.taxi.core.core.logging.AppLog.w("AdminSupportChatScreen", "Handled exception: " + e.javaClass.simpleName, e)
                                if (text.isNotEmpty() || imageBase64.isNotEmpty()) {
                                    failedDraft = text to imageBase64
                                }
                                Toast.makeText(context, "မက်ဆေ့ချ် ပို့မရပါ။ အင်တာနက်စစ်ပြီး ထပ်ကြိုးစားပါ။", Toast.LENGTH_SHORT).show()
                            } finally {
                                isSending = false
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).background(BackgroundColor)) {
            ChatStatusBar(chatState.loading, chatState.error, onRetry = { SupportCachedChats.refresh() })
            LazyColumn(state = listState, modifier = Modifier.weight(1f).padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(messages, key = { ChatTimelinePolicy.key(it) }) { msg ->
                    val senderIsStaff = ChatReadPolicy.isStaffSender(msg)
                    val isMe =
                        (currentUserId.isNotBlank() && msg.senderId == currentUserId) ||
                            (currentUserPhone.isNotBlank() && msg.senderPhone == currentUserPhone)
                    val displayMsg = if (msg.text.isNotEmpty()) msg.text else msg.message
                    val senderLabel = when {
                        isMe -> "You (${currentUserRole.ifBlank { "Staff" }})"
                        senderIsStaff -> msg.senderName.ifEmpty { msg.senderRole.ifEmpty { "Support" } }
                        else -> msg.senderName.ifEmpty { "Driver" }
                    }

                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = if (senderIsStaff) Alignment.End else Alignment.Start) {
                        Card(shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = if (senderIsStaff) 12.dp else 0.dp, bottomEnd = if (senderIsStaff) 0.dp else 12.dp), colors = CardDefaults.cardColors(containerColor = if (senderIsStaff) PrimaryColor else Color.White)) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(senderLabel, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = if(senderIsStaff) SecondaryColor else PrimaryColor)
                                Spacer(modifier = Modifier.height(6.dp))
                                if (displayMsg.isNotEmpty()) {
                                    Box(modifier = Modifier.clickable { clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("CallMeTaxi", displayMsg)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }) {
                                        LinkifiedText(text = displayMsg, textColor = if (senderIsStaff) Color.White else TextPrimary)
                                    }
                                }
                                if (msg.imageBase64.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    if (msg.imageBase64.startsWith("http://") || msg.imageBase64.startsWith("https://")) {
                                        AsyncImage(model = msg.imageBase64, contentDescription = "Image", modifier = Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)).clickable { expandedImageUrl = msg.imageBase64 }, contentScale = ContentScale.Crop)
                                    } else {
                                        val bmp = rememberBase64ImageBitmap(msg.imageBase64, maxEdge = 600)
                                        if (bmp != null) { Image(bitmap = bmp, contentDescription = "", modifier = Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)).clickable { expandedImageUrl = msg.imageBase64 }, contentScale = ContentScale.Crop) }
                                    }
                                }
                                if (msg.audioBase64.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    AudioPlayerRow(audioBase64 = msg.audioBase64, context = context)
                                }
                            }
                        }
                        Text(timeFormat.format(Date(msg.timestamp)) + if (isMe) (if (msg.isRead) "  ✓ Read" else "  • Unread") else "", fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }

            if (expandedImageUrl != null) {
                Dialog(
                    onDismissRequest = { expandedImageUrl = null },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black.copy(alpha = 0.9f)) {
                        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            if (expandedImageUrl!!.startsWith("http://") || expandedImageUrl!!.startsWith("https://")) {
                                AsyncImage(model = expandedImageUrl, contentDescription = "Full Image", modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentScale = ContentScale.Fit)
                            } else {
                                val bmp = rememberBase64ImageBitmap(expandedImageUrl!!, maxEdge = 1920)
                                if (bmp != null) Image(bitmap = bmp, contentDescription = "Full Image", modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentScale = ContentScale.Fit)
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            TextButton(onClick = { expandedImageUrl = null }) { Text("ပိတ်မည် (Close)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}
