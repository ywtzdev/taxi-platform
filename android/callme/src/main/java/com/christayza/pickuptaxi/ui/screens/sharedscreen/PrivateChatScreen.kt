package com.christayza.pickuptaxi.ui.screens.chat

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId


import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.christayza.pickuptaxi.utils.LocationTracker
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.AlertDialog
import com.christayza.pickuptaxi.feature.chat.*
import com.christayza.pickuptaxi.utils.SessionEventGate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.feature.locations.SavedLocation
import com.christayza.pickuptaxi.feature.locations.SavedLocationRepository
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.repository.OrderDetailsRepository
import com.christayza.pickuptaxi.ui.components.orders.OrderInformationCard
import com.christayza.pickuptaxi.ui.components.audio.AudioPlayerRow
import com.christayza.pickuptaxi.ui.components.chat.ChatInputArea
import com.taxi.core.ui.components.chat.LinkifiedText
import com.christayza.pickuptaxi.ui.components.media.BitmapMemoryCache
import com.christayza.pickuptaxi.ui.components.media.decodeBase64ToImageBitmap
import com.christayza.pickuptaxi.ui.components.media.decodeBytesToImageBitmap
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.utils.openDialerApp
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
import org.json.JSONObject
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ObserveChatViewport

private suspend fun loadCachedUniversalImage(
    context: Context,
    source: String,
    maxEdge: Int
): ImageBitmap? {
    val cacheKey = BitmapMemoryCache.remoteKey(source, maxEdge)
    BitmapMemoryCache.getRemote(cacheKey)?.let { return it }
    val decoded: ImageBitmap? = withContext(Dispatchers.IO) {
        if (com.christayza.pickuptaxi.core.backend.BackendMedia.isFederated(source)) {
            val file = com.christayza.pickuptaxi.core.backend.BackendMedia.download(context, source)
            try {
                com.christayza.pickuptaxi.core.backend.BackendMedia.decodeImage(file)?.asImageBitmap()
            } finally {
                file.delete()
            }
        } else if (source.startsWith("http://") || source.startsWith("https://")) {
            val bytes = java.net.URL(source).openStream().use { it.readBytes() }
            decodeBytesToImageBitmap(bytes, maxEdge)
        } else {
            decodeBase64ToImageBitmap(source, maxEdge)
        }
    }
    if (decoded != null) {
        BitmapMemoryCache.putRemote(cacheKey, decoded)
    }
    return decoded
}

@Composable
fun UniversalImage(source: String, onClick: () -> Unit) {
    val mediaContext = androidx.compose.ui.platform.LocalContext.current
    val cacheKey = remember(source) { BitmapMemoryCache.remoteKey(source, 600) }
    var bitmap by remember(source) { mutableStateOf(BitmapMemoryCache.getRemote(cacheKey)) }
    var isError by remember(source) { mutableStateOf(false) }

    LaunchedEffect(source) {
        if (bitmap != null) return@LaunchedEffect
        isError = false
        try {
            val decoded = loadCachedUniversalImage(mediaContext, source, maxEdge = 600)
            if (decoded != null) {
                bitmap = decoded
            } else {
                isError = true
            }
        } catch (e: Exception) {
            com.taxi.core.core.logging.AppLog.w("PrivateChatScreen", "Handled exception: " + e.javaClass.simpleName, e)
            isError = true
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            modifier = Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFEEEEEE)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (isError) Icon(Icons.Default.Warning, contentDescription = "Error", tint = Color.Gray)
            else CircularProgressIndicator(color = PrimaryColor, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
fun UniversalFullScreenImage(source: String) {
    val mediaContext = androidx.compose.ui.platform.LocalContext.current
    val cacheKey = remember(source) { BitmapMemoryCache.remoteKey(source, 1920) }
    var bitmap by remember(source) { mutableStateOf(BitmapMemoryCache.getRemote(cacheKey)) }
    var isError by remember(source) { mutableStateOf(false) }
    var retryKey by remember(source) { mutableIntStateOf(0) }

    LaunchedEffect(source, retryKey) {
        if (bitmap != null) return@LaunchedEffect
        isError = false
        try {
            val decoded = loadCachedUniversalImage(mediaContext, source, maxEdge = 1920)
            if (decoded != null) {
                bitmap = decoded
            } else {
                isError = true
            }
        } catch (e: Exception) {
            com.taxi.core.core.logging.AppLog.w("PrivateChatScreen", "Handled exception: " + e.javaClass.simpleName, e)
            isError = true
        }
    }
    if (bitmap != null) {
        Image(bitmap = bitmap!!, contentDescription = "Full Image", modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentScale = ContentScale.Fit)
    } else {
        Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentAlignment = Alignment.Center) {
            if (isError) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = "Error", tint = Color.White, modifier = Modifier.size(40.dp))
                    Text("ပုံဖွင့်၍မရပါ။ အင်တာနက်စစ်ပြီး ထပ်ကြိုးစားပါ။", color = Color.White, textAlign = TextAlign.Center)
                    Button(onClick = { retryKey++ }) {
                        Text("ထပ်ကြိုးစားမည်")
                    }
                }
            } else {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

@Composable
internal fun SavedLocationChatContent(
    rawText: String,
    textColor: Color,
    context: Context
) {
    val lines = rawText.lines().map { it.trim() }.filter { it.isNotBlank() }
    val mapLink = lines.firstOrNull { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }.orEmpty()
    val locationName = lines
        .filterNot { it == mapLink }
        .joinToString(" ")
        .removePrefix("📍")
        .trim()
        .ifBlank { "Saved Location" }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFFE8F5E9)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Default.LocationOn,
                    contentDescription = "Saved Location",
                    tint = Color(0xFF2E7D32),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = locationName,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1B5E20),
                    fontSize = 14.sp
                )
            }
            if (mapLink.isNotBlank()) {
                Text(
                    text = "Google Maps ဖွင့်ရန်",
                    color = Color(0xFF1565C0),
                    textDecoration = TextDecoration.Underline,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(mapLink)))
                        }.onFailure {
                            Toast.makeText(context, "Google Maps ဖွင့်မရပါ။", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            } else if (rawText.isNotBlank()) {
                LinkifiedText(text = rawText, textColor = textColor)
            }
        }
    }
}

internal fun multiStopOrdinal(stop: Int): String = when (stop) {
    1 -> "ပထမ"
    2 -> "ဒုတိယ"
    3 -> "တတိယ"
    4 -> "စတုတ္ထ"
    5 -> "ပဉ္စမ"
    6 -> "ဆဋ္ဌမ"
    else -> stop.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateChatScreen(
    orderId: String,
    currentPhone: String,
    currentUserId: String,
    allOrders: List<RideOrder>,
    currentRole: String = "",
    currentLat: Double = 0.0,
    currentLng: Double = 0.0,
    meterViewModel: MeterViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    // Administrative unlock is intentionally NOT exposed in the participant chat.

    // A connected App Order owns App-Order Private Chat access until START.
    val accessEpoch by SessionEventGate.sessionEpoch.collectAsState()
    var connectedOrderChatAccess by remember(orderId, currentUserId, currentPhone, currentRole, accessEpoch) {
        mutableStateOf<Boolean?>(null)
    }
    var customerChatReadOnly by remember(orderId, accessEpoch) { mutableStateOf(true) }
    var chatAccessError by remember(orderId, accessEpoch) { mutableStateOf<String?>(null) }
    var chatAccessAttempt by remember(orderId, accessEpoch) { mutableStateOf(0) }
    LaunchedEffect(orderId, currentUserId, currentPhone, currentRole, accessEpoch, chatAccessAttempt) {
        connectedOrderChatAccess = null
        chatAccessError = null
        customerChatReadOnly = true
        val expectedEpoch = accessEpoch
        try {
            val isCustomer = currentRole.equals("Customer", ignoreCase = true)
            val state = V39BusinessApi.call(
                action = if (isCustomer) "CUSTOMER_PRIVATE_CHAT_ACCESS" else "GET_CONNECTED_ORDER_STATE",
                payload = if (isCustomer) JSONObject().put("orderId", orderId) else JSONObject(),
                expectedSessionEpoch = expectedEpoch
            )
            SessionEventGate.runIfCurrent(expectedEpoch) {
                val allowed = if (isCustomer) state.optBoolean("allowed") && state.optString("orderId") == orderId
                    else state.optString("connectedOrderId").trim().let { it.isBlank() || it == orderId.trim() }
                customerChatReadOnly = isCustomer && state.optBoolean("readOnly", true)
                connectedOrderChatAccess = allowed
                if (!allowed) chatAccessError = "ဒီ Order ရဲ့ Private Chat ဝင်ခွင့်မရှိပါ။"
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val backendCode = (error as? com.taxi.core.backend.V39BackendException)?.code
                ?.takeIf { it.matches(Regex("[A-Z0-9_]{1,80}")) } ?: "REQUEST_FAILED"
            SessionEventGate.runIfCurrent(expectedEpoch) {
                connectedOrderChatAccess = false
                chatAccessError = "Private Chat စစ်ဆေးမရပါ ($backendCode)။ ပြန်စမ်းပါ။"
                android.util.Log.w("CustomerPrivateChat", "Access check failed code=$backendCode")
            }
        }
    }
    if (connectedOrderChatAccess != true) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (connectedOrderChatAccess == null) {
                CircularProgressIndicator()
                Text("Private Chat စစ်ဆေးနေပါသည်")
            } else {
                Text(chatAccessError.orEmpty(), textAlign = TextAlign.Center)
                Button(onClick = { chatAccessAttempt++ }) { Text("ပြန်စမ်းမယ်") }
            }
            TextButton(onClick = onBack) { Text("နောက်သို့") }
        }
        return
    }
    val listState = rememberLazyListState()
    var archivedOrder by remember(orderId) { mutableStateOf<RideOrder?>(null) }
    val streamOrder = remember(allOrders, orderId) { allOrders.find { it.id == orderId } }
    val order = streamOrder ?: archivedOrder

    LaunchedEffect(orderId, streamOrder) {
        if (streamOrder != null) {
            OrderDetailsRepository.remember(streamOrder)
            archivedOrder = null
        } else {
            archivedOrder = OrderDetailsRepository.getOrder(orderId)
        }
    }

    val chatEpoch by SessionEventGate.sessionEpoch.collectAsState()
    val receivedState by remember(orderId, chatEpoch) { ChatStreams.watch("private_messages", orderId, details = true) }
        .collectAsState(initial = ChatStreamState())
    val chatState = receivedState.takeIf { it.sessionEpoch == chatEpoch && SessionEventGate.isCurrent(chatEpoch) }
        ?: ChatStreamState()
    val messages = remember(chatState.rows, orderId) {
        chatState.rows
            .filter { it.channel == orderId }
            .map { it.message }
            .filterNot { it.type.equals("chat_bell", ignoreCase = true) }
    }
    LaunchedEffect(orderId, chatEpoch, chatState.rows.size) {
        if (orderId.isNotBlank() && SessionEventGate.isCurrent(chatEpoch)) {
            com.christayza.pickuptaxi.utils.AppNotificationCenter.markChatChannelOpened("private_messages", orderId)
        }
    }
    val isCurrentUserStaff = isPrivateChatStaffRole(currentRole)
    val isOrderParticipant = remember(order, currentUserId, currentPhone) {
        isPrivateChatOrderParticipant(order, currentUserId, currentPhone)
    }
    val shouldMarkRead = !isCurrentUserStaff || isOrderParticipant
    ObserveChatViewport(
        category = "private_messages",
        channel = orderId,
        messages = messages,
        staff = ChatReadPolicy.isStaff(currentRole),
        listState = listState,
        ready = !chatState.loading && chatState.error == null && chatState.sessionEpoch == chatEpoch,
        epoch = chatEpoch,
        markRead = shouldMarkRead
    )

    PrivateChatScreenContent(
        orderId = orderId,
        currentPhone = currentPhone,
        currentUserId = currentUserId,
        meterViewModel = meterViewModel,
        onBack = onBack,
        order = order,
        messages = messages,
        listState = listState,
        activeLat = currentLat,
        activeLng = currentLng,
        currentLocationState = null,
        forceReadOnly = customerChatReadOnly,
        currentRole = currentRole
    )
}
