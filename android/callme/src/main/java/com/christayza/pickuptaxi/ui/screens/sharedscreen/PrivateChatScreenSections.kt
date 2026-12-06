package com.christayza.pickuptaxi.ui.screens.chat

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId


import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SupportAgent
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.CoroutineScope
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
import com.taxi.core.feature.chat.ChatTimelinePolicy

internal fun isPrivateChatStaffRole(role: String): Boolean =
    role.trim().lowercase().replace(" ", "") in setOf("admin", "superadmin", "monitor")

internal fun isPrivateChatOrderParticipant(
    order: RideOrder?,
    currentUserId: String,
    currentPhone: String
): Boolean {
    if (order == null) return false
    fun stripTenant(value: String): String =
        com.taxi.core.ui.components.orders.TransferOrderUiPolicy.stripTenant(value)
    val myUid = stripTenant(currentUserId)
    val myPhone = stripTenant(currentPhone)
    val ids = listOf(order.creatorId, order.acceptedById).map(::stripTenant).filter { it.isNotBlank() }
    val phones = listOf(
        order.createdBy,
        order.acceptedBy,
        order.customerPhone,
        order.transferCreatorPhone,
        order.transferDriverPhone
    ).map(::stripTenant).filter { it.isNotBlank() }
    return (myUid.isNotBlank() && myUid in ids) || (myPhone.isNotBlank() && myPhone in phones)
}

internal fun privateChatSenderName(
    currentRole: String,
    currentUserId: String,
    order: RideOrder?
): String = when (currentRole.trim().lowercase().replace(" ", "")) {
    "monitor" -> "Monitor"
    "superadmin" -> "Staff"
    "admin" -> "Admin"
    else -> com.taxi.core.utils.ChatSenderNamePolicy.forOrderParticipant(
        currentUserId, order?.creatorId, order?.creatorName, order?.acceptedById, order?.acceptedByName
    )
}

internal fun isPrivateChatStaffSenderRole(senderRole: String): Boolean =
    senderRole.trim().lowercase().replace(" ", "") in setOf("admin", "superadmin", "monitor", "staff")

internal fun privateChatStaffBadge(senderRole: String, senderId: String): String {
    val cleanId = senderId.trim().ifBlank { "—" }
    return when (senderRole.trim().lowercase().replace(" ", "")) {
        "monitor" -> "👁️ Monitor • ID: $cleanId"
        "admin" -> "🛡️ Admin • ID: $cleanId"
        else -> "🛡️ Staff • ID: $cleanId"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrivateChatScreenContent(
    orderId: String,
    currentPhone: String,
    currentUserId: String,
    meterViewModel: MeterViewModel,
    onBack: () -> Unit,
    order: RideOrder?,
    messages: List<ChatMessage>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    activeLat: Double,
    activeLng: Double,
    currentLocationState: android.location.Location?,
    forceReadOnly: Boolean = false,
    currentRole: String = ""
) {
    // Presentation-only extraction: the original UI tail below is byte-preserved.
    // Production access gate, recovery, Realtime, LAST_SEEN and auto-scroll effects
    // remain in PrivateChatScreen. Tests may call this real content without network.
    val context = LocalContext.current
    val clipboardManager = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    val timeFormat = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val canSendSavedLocation = true
    val isCurrentUserStaff = isPrivateChatStaffRole(currentRole)
    val titleText = order?.let(OrderDisplayId::forOrder) ?: "Private Chat"
    val terminalOrderStatus = order?.let { com.taxi.core.ui.components.orders.TransferOrderUiPolicy.chatClosed(it) } == true
    val completionMessageSeen = messages.any { it.type == "trip_completed" }
    val isChatClosed = forceReadOnly || terminalOrderStatus || completionMessageSeen
    val locationChat = com.christayza.pickuptaxi.feature.ridelocation.rememberDriverLocationChat(order, currentUserId, currentPhone, isChatClosed)
    val displayedMessages = remember(messages, locationChat.messages) {
        (messages + locationChat.messages).distinctBy { ChatTimelinePolicy.key(it) }.sortedBy { it.timestamp }
    }
    LaunchedEffect(locationChat.messages.lastOrNull()?.id) {
        if (locationChat.messages.isNotEmpty() && displayedMessages.isNotEmpty()) listState.animateScrollToItem(displayedMessages.lastIndex)
    }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var expandedImageUrl by remember { mutableStateOf<String?>(null) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var pendingSendLat by remember { mutableStateOf(activeLat) }
    var pendingSendLng by remember { mutableStateOf(activeLng) }
    var locationOptionalName by remember { mutableStateOf("") }
    var isSendingLocation by remember { mutableStateOf(false) }
    var isSendingChat by remember { mutableStateOf(false) }
    var failedDraft by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showSavedLocationDialog by remember { mutableStateOf(false) }
    var savedLocations by remember { mutableStateOf<List<SavedLocation>>(emptyList()) }
    var savedLocationSearch by remember { mutableStateOf("") }
    var selectedSavedLocation by remember { mutableStateOf<SavedLocation?>(null) }
    var savedLocationLoading by remember { mutableStateOf(false) }
    var savedLocationSending by remember { mutableStateOf(false) }
    var savedLocationError by remember { mutableStateOf<String?>(null) }
    var multiStopBusy by remember(orderId) { mutableStateOf(false) }
    var showRequestAdminDialog by remember(orderId) { mutableStateOf(false) }
    var requestingAdmin by remember(orderId) { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(titleText, fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                actions = { if (!isChatClosed) ChatBellButton("private_messages", orderId) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        },
        bottomBar = {
            if (!isChatClosed) {
                Surface(shadowElevation = 8.dp) {
                    Column {
                        com.christayza.pickuptaxi.feature.ridelocation.DriverLocationRequestButton(locationChat)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(end = 16.dp, top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (canSendSavedLocation) {
                                if (savedLocationLoading || savedLocationSending) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp), color = PrimaryColor)
                                } else {
                                    IconButton(
                                        onClick = {
                                            showSavedLocationDialog = true
                                            savedLocationSearch = ""
                                            selectedSavedLocation = null
                                            savedLocationError = null
                                            scope.launch {
                                                savedLocationLoading = true
                                                SavedLocationRepository.list()
                                                    .onSuccess { savedLocations = it }
                                                    .onFailure {
                                                        savedLocations = emptyList()
                                                        savedLocationError = it.message ?: "Saved Locations load မရပါ။"
                                                    }
                                                savedLocationLoading = false
                                            }
                                        },
                                        modifier = Modifier.background(Color(0xFFFFF3E0), CircleShape).size(40.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Bookmark,
                                            contentDescription = "Send Saved Location",
                                            tint = Color(0xFFE65100)
                                        )
                                    }
                                }
                            }

                            if (isSendingLocation) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), color = PrimaryColor)
                            } else {
                                IconButton(
                                    onClick = {
                                        val liveLoc = currentLocationState ?: LocationTracker.currentLocation.value
                                        val lat = liveLoc?.latitude ?: activeLat
                                        val lng = liveLoc?.longitude ?: activeLng
                                        if (lat == 0.0 || lng == 0.0) {
                                            Toast.makeText(context, "Location မရသေးပါ။ GPS ဖွင့်ထားရန် သေချာစေပါ။", Toast.LENGTH_SHORT).show()
                                        } else {
                                            pendingSendLat = lat
                                            pendingSendLng = lng
                                            showLocationDialog = true
                                        }
                                    },
                                    modifier = Modifier.background(Color(0xFFE8F5E9), CircleShape).size(40.dp)
                                ) {
                                    Icon(Icons.Default.LocationOn, "Send Location", tint = Color(0xFF2E7D32))
                                }
                            }
                        }

                        ChatInputArea(
                            context = context,
                            isSending = isSendingChat,
                            failedDraft = failedDraft,
                            onFailedDraftConsumed = { failedDraft = null }
                        ) { text, imageBase64, audioBase64 ->
                            if (text.isNotEmpty() || imageBase64.isNotEmpty() || audioBase64.isNotEmpty()) {
                                isSendingChat = true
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
                                                    "chatCategory" to "private_messages",
                                                    "channelId" to orderId,
                                                    "senderId" to currentUserId,
                                                    "senderName" to privateChatSenderName(currentRole, currentUserId, order),
                                                    "senderPhone" to currentPhone,
                                                    "senderRole" to currentRole,
                                                    "text" to text,
                                                    "message" to text,
                                                    "imageBase64" to imgUrl,
                                                    "audioBase64" to audUrl,
                                                    "timestamp" to System.currentTimeMillis(),
                                                    "isRead" to false,
                                                    "type" to "text"
                                                )
                                            )
                                        }
                                    } catch (e: Exception) {
                                        com.taxi.core.core.logging.AppLog.w("PrivateChatScreenSectio", "Handled exception: " + e.javaClass.simpleName, e)
                                        if (text.isNotEmpty() || imageBase64.isNotEmpty()) {
                                            failedDraft = text to imageBase64
                                        }
                                        Toast.makeText(context, "မက်ဆေ့ချ် ပို့မရပါ။ အင်တာနက်စစ်ပြီး ထပ်ကြိုးစားပါ။", Toast.LENGTH_SHORT).show()
                                    } finally {
                                        isSendingChat = false
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFEEEEEE))
                        .navigationBarsPadding()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("ဤခရီးစဉ်မှာ ပြီးဆုံး/ပယ်ဖျက် သွားပါသဖြင့် စာပို့၍ မရတော့ပါ။", color = Color.Gray, textAlign = TextAlign.Center, fontSize = 13.sp)
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).background(BackgroundColor)) {

            if (!isChatClosed && !isCurrentUserStaff) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .clickable(enabled = !requestingAdmin) { showRequestAdminDialog = true },
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFFF8E1),
                    border = BorderStroke(1.dp, Color(0xFFFFB300))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SupportAgent,
                            contentDescription = "Admin နှင့်ချိတ်ဆက်ရန်",
                            tint = Color(0xFFE65100),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (requestingAdmin) "Admin များထံ ချိတ်ဆက်နေပါသည်..." else "Admin နှင့်ချိတ်ဆက်ရန်",
                            color = Color(0xFFB25E00),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            if (order != null) {
                OrderInformationCard(
                    order = order,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    compact = true,
                    onCustomerPhoneClick = {
                        val customerPhone = order.customerPhone.trim()
                        if (customerPhone.isNotEmpty()) {
                            if (currentPhone.trim() == order.acceptedBy.trim()) {
                                com.christayza.pickuptaxi.utils.ConnectedOrderCustomerCoordinator.connectAndDial(
                                    context = context,
                                    orderId = order.id,
                                    customerPhone = customerPhone,
                                    driverUserId = currentUserId,
                                    driverPhone = currentPhone,
                                    driverName = order.acceptedByName.ifBlank { "Driver" }
                                )
                            } else {
                                com.christayza.pickuptaxi.utils.CustomerContactReminderState.markContacted(context, order.id)
                                openDialerApp(context, customerPhone)
                            }
                        }
                    }
                )

                // Admin Unlock Order moved to Admin Portal -> History Orders -> Private Chat.

                // Role never grants this permission. Exact accepted-order ownership does.
                // Non-empty checks prevent blank == blank from authorizing an action.
                val currentPhoneKey = currentPhone.trim()
                val currentUserIdKey = currentUserId.trim()
                val acceptedPhoneKey = order.acceptedBy.trim()
                val acceptedUserIdKey = order.acceptedById.trim()
                val isAcceptedOperator =
                    (currentPhoneKey.isNotEmpty() &&
                        acceptedPhoneKey.isNotEmpty() &&
                        currentPhoneKey == acceptedPhoneKey) ||
                        (currentUserIdKey.isNotEmpty() &&
                            acceptedUserIdKey.isNotEmpty() &&
                            currentUserIdKey == acceptedUserIdKey)
                val normalizedOrderStatus = order.status.trim().lowercase(Locale.ROOT)
                // Manual/hand-hail only is excluded. Dong/Fixed is included.
                val isEligibleMultiStopOrder = !order.isManualTrip
                val isRunningMeterOrder = normalizedOrderStatus == "in_progress" && isEligibleMultiStopOrder
                val isAcceptedWaitingToStart =
                    normalizedOrderStatus in setOf("accepted", "assigned", "active") && isEligibleMultiStopOrder

                // The customer-contacting system message is durable order-scoped audit truth.
                // Accepting the order alone must NOT reveal ၃ ပင်ထောက်.
                // Canonical type stays primary; exact durable system text is compatibility fallback.
                // `messages` is already scoped to this Private Chat order.
                val hasCustomerContacting = messages.any { message ->
                    val customerContactType =
                        message.type.trim().equals("customer_contacting", ignoreCase = true)
                    val customerContactText =
                        message.text.ifBlank { message.message }
                            .contains("Customer နှင့် ချိတ်ဆက်နေပါသည်", ignoreCase = true)
                    customerContactType || customerContactText
                }

                if (hasCustomerContacting && isAcceptedOperator && isAcceptedWaitingToStart) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF3F6F4)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("၃ ပင်ထောက်", fontWeight = FontWeight.Bold, color = Color(0xFF1B5E20))
                            Text(
                                "ကားစမောင်းမည် စတင်ပြီးမှ ၃ ပင်ထောက် အသုံးပြုနိုင်ပါမည်။",
                                fontSize = 12.sp,
                                color = Color.DarkGray
                            )
                            Button(
                                enabled = false,
                                onClick = {},
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                            ) {
                                Text("၃ ပင်ထောက် စတင်မည်", color = SecondaryColor)
                            }
                        }
                    }
                }

                if (hasCustomerContacting && isAcceptedOperator && isRunningMeterOrder) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("၃ ပင်ထောက်", fontWeight = FontWeight.Bold, color = Color(0xFF1B5E20))
                            Text(
                                "ပြီးဆုံး ${order.multiStopCompletedStops.coerceIn(0, 6)}/6  •  အပိုကြေး x${order.multiStopChargeUnits.coerceIn(0, 2)}",
                                fontSize = 12.sp, color = Color.DarkGray
                            )
                            when {
                                !order.multiStopArmed -> Button(
                                    enabled = !multiStopBusy,
                                    onClick = {
                                        multiStopBusy = true
                                        scope.launch {
                                            runCatching {
                                                V39BusinessApi.call(
                                                    action = "MULTI_STOP_ARM",
                                                    payload = JSONObject().put("orderId", order.id)
                                                )
                                            }.onSuccess {
                                                Toast.makeText(context, "၃ ပင်ထောက် စတင်ထားပါပြီ။", Toast.LENGTH_SHORT).show()
                                            }.onFailure {
                                                Toast.makeText(context, it.message ?: "၃ ပင်ထောက် စတင်မရပါ။", Toast.LENGTH_LONG).show()
                                            }
                                            multiStopBusy = false
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                                ) { Text("၃ ပင်ထောက် စတင်မည်", color = SecondaryColor) }

                                order.multiStopActiveStop in 1..6 -> {
                                    Text(
                                        "${multiStopOrdinal(order.multiStopActiveStop)}အပင် စောင့်ဆိုင်းနေသည်",
                                        fontWeight = FontWeight.Bold, color = Color(0xFFE65100)
                                    )
                                    Text(
                                        "100m ကျော်ထွက်လျှင် အလိုအလျောက် ထွက်ခွာမည်။ ကားပြန်ထွက်ချိန် ထွက်ခွာမည် ခလုတ်ကိုနှိပ်လည်း ရပါသည်။",
                                        fontSize = 12.sp, color = Color.Gray
                                    )
                                    Button(
                                        enabled = !multiStopBusy,
                                        onClick = {
                                            multiStopBusy = true
                                            scope.launch {
                                                runCatching {
                                                    V39BusinessApi.call(
                                                        action = "MULTI_STOP_DEPART",
                                                        payload = JSONObject()
                                                            .put("orderId", order.id)
                                                            .put("manualDeparture", true)
                                                    )
                                                }.onSuccess { result ->
                                                    meterViewModel.completeMultiStopDepartureFromButton(
                                                        orderId = order.id,
                                                        chargeUnits = result.optInt("chargeUnits", order.multiStopChargeUnits),
                                                        unitRate = result.optInt("unitRate", order.multiStopUnitRate)
                                                    )
                                                    Toast.makeText(context, "${multiStopOrdinal(order.multiStopActiveStop)}အပင်မှ ထွက်ခွာပြီးပါပြီ။", Toast.LENGTH_SHORT).show()
                                                }.onFailure {
                                                    Toast.makeText(context, it.message ?: "ထွက်ခွာမှု မှတ်တမ်းတင်မရပါ။", Toast.LENGTH_LONG).show()
                                                }
                                                multiStopBusy = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                                    ) { Text("ထွက်ခွာမည်", color = Color.White) }
                                }

                                order.multiStopCompletedStops < 6 -> {
                                    val nextStop = order.multiStopCompletedStops + 1
                                    Button(
                                        enabled = !multiStopBusy,
                                        onClick = {
                                            val location = currentLocationState ?: LocationTracker.currentLocation.value
                                            if (location == null || !location.hasAccuracy() || location.accuracy > 50f) {
                                                Toast.makeText(context, "GPS တည်နေရာတိကျမှု မလုံလောက်သေးပါ။ ခဏစောင့်ပြီး ထပ်နှိပ်ပါ။", Toast.LENGTH_LONG).show()
                                            } else {
                                                multiStopBusy = true
                                                scope.launch {
                                                    runCatching {
                                                        V39BusinessApi.call(
                                                            action = "MULTI_STOP_ARRIVE",
                                                            payload = JSONObject()
                                                                .put("orderId", order.id)
                                                                .put("latitude", location.latitude)
                                                                .put("longitude", location.longitude)
                                                                .put("accuracyMeters", location.accuracy.toDouble())
                                                        )
                                                    }.onSuccess { result ->
                                                        meterViewModel.beginMultiStopWaiting(
                                                            orderId = order.id,
                                                            stopNumber = result.optInt("activeStop", nextStop),
                                                            lat = result.optDouble("anchorLat", location.latitude),
                                                            lng = result.optDouble("anchorLng", location.longitude),
                                                            unitRate = result.optInt("unitRate", order.multiStopUnitRate).coerceAtLeast(0)
                                                        )
                                                    }.onFailure {
                                                        Toast.makeText(context, it.message ?: "အပင်ရောက်ရှိမှု မှတ်တမ်းတင်မရပါ။", Toast.LENGTH_LONG).show()
                                                    }
                                                    multiStopBusy = false
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                                    ) { Text("${multiStopOrdinal(nextStop)}အပင် ရောက်ရှိ", color = Color.White) }
                                }

                                else -> Text("၆ ပင်ထောက် ပြီးဆုံးပါပြီ။", fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                            }
                        }
                    }
                }

            }

            LazyColumn(state = listState, modifier = Modifier.weight(1f).padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(displayedMessages, key = { ChatTimelinePolicy.key(it) }) { msg ->
                    val isAdminConnectRequest = msg.type.trim().equals("admin_connect_request", ignoreCase = true)
                    val isSystem = isAdminConnectRequest || msg.senderId == "system" || msg.senderRole == "System" ||
                        msg.type in setOf("order_accepted", "driver_arrived", "trip_departed", "trip_completed")
                    val isMe = !isSystem && (msg.senderPhone == currentPhone || msg.senderId == currentUserId)
                    val isStaffMessage = !isSystem && isPrivateChatStaffSenderRole(msg.senderRole)
                    val isMonitorMessage = isStaffMessage && msg.senderRole.trim().lowercase().replace(" ", "") == "monitor"
                    val rawDisplayMsg = if (msg.text.isNotEmpty()) msg.text else msg.message
                    val displayMsg = if (isSystem && order != null) {
                        OrderDisplayId.rewriteLegacySystemText(rawDisplayMsg, OrderDisplayId.forOrder(order))
                    } else {
                        rawDisplayMsg
                    }
                    val alignment = when {
                        isSystem -> Alignment.CenterHorizontally
                        isMe -> Alignment.End
                        else -> Alignment.Start
                    }
                    val cardColor = when {
                        isAdminConnectRequest -> Color(0xFFFFECB3)
                        isSystem -> Color(0xFFFFF8E1)
                        isMe && isMonitorMessage -> Color(0xFF6A1B9A)
                        isMe && isStaffMessage -> Color(0xFF1565C0)
                        isMe -> PrimaryColor
                        isMonitorMessage -> Color(0xFFF3E5F5)
                        isStaffMessage -> Color(0xFFE3F2FD)
                        else -> Color.White
                    }
                    val cardBorder = when {
                        isAdminConnectRequest -> BorderStroke(1.5.dp, Color(0xFFFFA000))
                        !isMe && isMonitorMessage -> BorderStroke(1.dp, Color(0xFF7B1FA2).copy(alpha = 0.4f))
                        !isMe && isStaffMessage -> BorderStroke(1.dp, Color(0xFF1976D2).copy(alpha = 0.4f))
                        else -> null
                    }
                    val textColor = when {
                        isSystem -> TextPrimary
                        isMe -> Color.White
                        else -> TextPrimary
                    }
                    val headerText = when {
                        isAdminConnectRequest -> "🔔 ADMIN ချိတ်ဆက်မှု"
                        isSystem -> "SYSTEM"
                        isStaffMessage -> privateChatStaffBadge(msg.senderRole, msg.senderId)
                        else -> "ID: ${msg.senderId}"
                    }
                    val headerColor = when {
                        isAdminConnectRequest -> Color(0xFFB25E00)
                        isSystem -> Color(0xFFE65100)
                        isMe && isStaffMessage -> Color(0xFFFFE082)
                        isMe -> SecondaryColor
                        isMonitorMessage -> Color(0xFF6A1B9A)
                        isStaffMessage -> Color(0xFF0D47A1)
                        else -> PrimaryColor
                    }

                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
                        Card(
                            modifier = if (isSystem) Modifier.fillMaxWidth(if (isAdminConnectRequest) 0.96f else 0.94f) else Modifier,
                            shape = RoundedCornerShape(12.dp),
                            border = cardBorder,
                            colors = CardDefaults.cardColors(containerColor = cardColor)
                        ) {
                            Column(
                                modifier = (if (isSystem) Modifier.fillMaxWidth() else Modifier.widthIn(max = 280.dp))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = headerText,
                                    fontSize = if (isAdminConnectRequest || isStaffMessage) 12.sp else 11.sp,
                                    fontWeight = if (isAdminConnectRequest) FontWeight.ExtraBold else FontWeight.Bold,
                                    color = headerColor
                                )
                                Spacer(modifier = Modifier.height(4.dp))

                                if (displayMsg.isNotEmpty()) {
                                    if (msg.type == "saved_location") {
                                        SavedLocationChatContent(
                                            rawText = displayMsg,
                                            textColor = textColor,
                                            context = context
                                        )
                                    } else {
                                        Box(modifier = Modifier.clickable {
                                            clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("CallMeTaxi", displayMsg))
                                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                        }) {
                                            LinkifiedText(text = displayMsg, textColor = textColor)
                                        }
                                    }
                                }

                                if (msg.imageBase64.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    UniversalImage(source = msg.imageBase64, onClick = { expandedImageUrl = msg.imageBase64 })
                                }

                                if (msg.audioBase64.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    AudioPlayerRow(audioBase64 = msg.audioBase64, context = context)
                                }
                            }
                        }
                        Text(
                            timeFormat.format(Date(msg.timestamp)),
                            fontSize = 10.sp,
                            color = Color.Gray,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
        }

        if (showSavedLocationDialog && !isChatClosed) {
            val filteredSavedLocations = remember(savedLocations, savedLocationSearch) {
                val needle = savedLocationSearch.trim()
                if (needle.isBlank()) savedLocations
                else savedLocations.filter { it.name.contains(needle, ignoreCase = true) }
            }

            AlertDialog(
                onDismissRequest = {
                    if (!savedLocationSending) {
                        showSavedLocationDialog = false
                        selectedSavedLocation = null
                    }
                },
                title = {
                    Text(
                        "Saved Location ပို့ရန်",
                        fontWeight = FontWeight.Bold,
                        color = PrimaryColor
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Private Chat ဝင်ခွင့်ရှိသူများ Saved Location ပို့နိုင်ပါသည်။",
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                        OutlinedTextField(
                            value = savedLocationSearch,
                            onValueChange = { savedLocationSearch = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = "Search Saved Location")
                            },
                            placeholder = { Text("Saved Location ရှာရန်") }
                        )

                        savedLocationError?.let {
                            Text(it, color = Color(0xFFC62828), fontSize = 12.sp)
                        }

                        when {
                            savedLocationLoading -> {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(120.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(color = PrimaryColor)
                                }
                            }
                            filteredSavedLocations.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(100.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Saved Location မရှိပါ။", color = Color.Gray)
                                }
                            }
                            else -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(filteredSavedLocations, key = { it.id }) { location ->
                                        val selected = selectedSavedLocation?.id == location.id
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = !savedLocationSending) {
                                                    selectedSavedLocation = location
                                                },
                                            colors = CardDefaults.cardColors(
                                                containerColor = if (selected) Color(0xFFFFF3E0) else Color.White
                                            )
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                RadioButton(
                                                    selected = selected,
                                                    onClick = {
                                                        if (!savedLocationSending) selectedSavedLocation = location
                                                    }
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        location.name,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = TextPrimary
                                                    )
                                                    Text(
                                                        "${"%.6f".format(Locale.US, location.latitude)}, ${"%.6f".format(Locale.US, location.longitude)}",
                                                        fontSize = 11.sp,
                                                        color = Color.Gray
                                                    )
                                                }
                                                Icon(
                                                    Icons.Default.LocationOn,
                                                    contentDescription = null,
                                                    tint = Color(0xFF2E7D32)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = selectedSavedLocation != null && !savedLocationSending && !savedLocationLoading,
                        onClick = {
                            val selected = selectedSavedLocation ?: return@Button
                            savedLocationSending = true
                            savedLocationError = null

                            scope.launch {
                                runCatching {
                                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                                        action = "PRIVATE_CHAT_SEND_SAVED_LOCATION",
                                        payload = JSONObject()
                                            .put("orderId", orderId)
                                            .put("locationId", selected.id)
                                    )
                                }.onSuccess {
                                    showSavedLocationDialog = false
                                    selectedSavedLocation = null
                                    savedLocationSearch = ""
                                    Toast.makeText(context, "Saved Location ပို့ပြီးပါပြီ။", Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    savedLocationError = it.message ?: "Saved Location ပို့မရပါ။"
                                }
                                savedLocationSending = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                    ) {
                        Text(
                            if (savedLocationSending) "ပို့နေသည်..." else "ပို့မည်",
                            color = SecondaryColor
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !savedLocationSending,
                        onClick = {
                            showSavedLocationDialog = false
                            selectedSavedLocation = null
                        }
                    ) {
                        Text("ပိတ်မည်", color = Color.Gray)
                    }
                }
            )
        }

        if (showLocationDialog && !isChatClosed) {
            AlertDialog(
                onDismissRequest = { showLocationDialog = false },
                title = { Text("လက်ရှိတည်နေရာ ပေးပို့ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp) },
                text = {
                    Column {
                        Text("နေရာအမည် (Optional) ဥပမာ - 7-11 တာမွေ", fontSize = 13.sp, color = Color.Gray)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = locationOptionalName,
                            onValueChange = { locationOptionalName = it },
                            placeholder = { Text("ရိုက်ထည့်ရန်...") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            isSendingLocation = true
                            showLocationDialog = false

                            val mapLink = "https://maps.google.com/?q=$pendingSendLat,$pendingSendLng"
                            val finalMsg = if (locationOptionalName.isNotBlank()) "${locationOptionalName.trim()}\n$mapLink" else mapLink

                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        AppwriteClient.databases.createDocument(
                                            AppwriteClient.DATABASE_ID, AppwriteClient.COL_CHATS, ID.unique(),
                                            mapOf(
                                                "customId" to UUID.randomUUID().toString(),
                                                "chatCategory" to "private_messages",
                                                "channelId" to orderId,
                                                "senderId" to currentUserId,
                                                "senderName" to privateChatSenderName(currentRole, currentUserId, order),
                                                "senderPhone" to currentPhone,
                                                "senderRole" to currentRole,
                                                "text" to finalMsg,
                                                "message" to finalMsg,
                                                "imageBase64" to "",
                                                "audioBase64" to "",
                                                "timestamp" to System.currentTimeMillis(),
                                                "isRead" to false,
                                                "type" to "text"
                                            )
                                        )
                                    }
                                    locationOptionalName = ""
                                } catch (e: Exception) {
                                    com.taxi.core.core.logging.AppLog.w("PrivateChatScreenSectio", "Handled exception: " + e.javaClass.simpleName, e)
                                    Toast.makeText(context, "Location ပို့မရပါ။ အင်တာနက်စစ်ပြီး ထပ်ကြိုးစားပါ။", Toast.LENGTH_SHORT).show()
                                } finally {
                                    isSendingLocation = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                    ) { Text("ပို့မည်", color = SecondaryColor) }
                },
                dismissButton = {
                    TextButton(onClick = { showLocationDialog = false }) { Text("ပိတ်မည်", color = Color.Gray) }
                }
            )
        }

        if (showRequestAdminDialog && !isChatClosed && !isCurrentUserStaff) {
            AlertDialog(
                onDismissRequest = { if (!requestingAdmin) showRequestAdminDialog = false },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SupportAgent,
                            contentDescription = null,
                            tint = Color(0xFFE65100)
                        )
                        Text(
                            text = "Admin နှင့်ချိတ်ဆက်ရန်",
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 17.sp
                        )
                    }
                },
                text = {
                    Text(
                        text = "ဤ Private Chat ထဲသို့ Admin များ ဝင်ရောက်ဖြေရှင်းပေးရန် အကြောင်းကြားမည်။ ဆက်လက်လုပ်ဆောင်မည်လား?",
                        fontSize = 14.sp,
                        color = TextPrimary
                    )
                },
                confirmButton = {
                    Button(
                        enabled = !requestingAdmin,
                        onClick = {
                            requestingAdmin = true
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    runCatching {
                                        V39BusinessApi.call(
                                            action = "PRIVATE_CHAT_REQUEST_ADMIN",
                                            payload = JSONObject()
                                                .put("orderId", orderId)
                                                .put("operationKey", "pce:$orderId:${System.currentTimeMillis()}")
                                        )
                                    }
                                }
                                outcome.onSuccess { res ->
                                    showRequestAdminDialog = false
                                    val toastText = if (res.optBoolean("alreadyRequested", false)) {
                                        "Admin နှင့်ချိတ်ဆက်ရန် တောင်းဆိုထားပြီးပါပြီ။"
                                    } else {
                                        "Admin များထံ အကြောင်းကြားပြီးပါပြီ။ မကြာမီ ဝင်ရောက်ဖြေရှင်းပေးပါမည်။"
                                    }
                                    Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        err.message?.takeIf { it.isNotBlank() }
                                            ?: "Admin နှင့်ချိတ်ဆက်မှု မအောင်မြင်ပါ။",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                requestingAdmin = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                    ) {
                        Text(
                            text = if (requestingAdmin) "ပို့နေသည်..." else "ချိတ်ဆက်မည်",
                            color = SecondaryColor
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !requestingAdmin,
                        onClick = { showRequestAdminDialog = false }
                    ) {
                        Text("မလုပ်ပါ", color = Color.Gray)
                    }
                }
            )
        }

        if (expandedImageUrl != null) {
            Dialog(
                onDismissRequest = { expandedImageUrl = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Black.copy(alpha = 0.9f)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        UniversalFullScreenImage(source = expandedImageUrl!!)
                        Spacer(modifier = Modifier.height(16.dp))
                        TextButton(onClick = { expandedImageUrl = null }) { Text("ပိတ်မည် (Close)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}
