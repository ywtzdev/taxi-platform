package com.chris.mingalarpar.ui.screens.chat
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.feature.chat.*
import com.chris.mingalarpar.ui.theme.MPBrand

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId


import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.chris.mingalarpar.utils.LocationTracker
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
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.SupportAgent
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
import com.chris.mingalarpar.feature.locations.SavedLocation
import com.chris.mingalarpar.feature.locations.SavedLocationRepository
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.repository.OrderDetailsRepository
import com.chris.mingalarpar.ui.components.orders.OrderInformationCard
import com.chris.mingalarpar.ui.components.audio.AudioPlayerRow
import com.chris.mingalarpar.ui.components.chat.ChatInputArea
import com.taxi.core.ui.components.chat.LinkifiedText
import com.chris.mingalarpar.ui.theme.CustomerAwareBackground as BackgroundColor
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary as PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.openDialerApp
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
import com.chris.mingalarpar.core.backend.V39BusinessApi
import org.json.JSONObject
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatTimelinePolicy
import com.taxi.core.feature.chat.ChatStatusBar
import com.taxi.core.feature.chat.ObserveChatViewport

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
fun PrivateChatScreen(
    orderId: String,
    currentPhone: String,
    currentUserId: String,
    allOrders: List<RideOrder>,
    currentRole: String = "",
    currentLat: Double = 0.0,
    currentLng: Double = 0.0,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    // Administrative unlock is intentionally NOT exposed in the participant chat.

    // Private Chat stays available for every order; contacting a customer no
    // longer grants one order exclusive access to chat or meter start.
    val accessEpoch by SessionEventGate.sessionEpoch.collectAsState()
    var connectedOrderChatAccess by remember(orderId, currentUserId, currentPhone, currentRole, accessEpoch) {
        mutableStateOf<Boolean?>(if (currentRole.equals("Customer", true)) null else true)
    }
    var customerChatReadOnly by remember(orderId, currentRole, accessEpoch) { mutableStateOf(false) }
    var chatAccessError by remember(orderId, accessEpoch) { mutableStateOf<String?>(null) }
    var chatAccessAttempt by remember(orderId, accessEpoch) { mutableStateOf(0) }
    LaunchedEffect(orderId, currentUserId, currentPhone, currentRole, accessEpoch, chatAccessAttempt) {
        if (!currentRole.equals("Customer", ignoreCase = true)) return@LaunchedEffect
        connectedOrderChatAccess = null
        chatAccessError = null
        customerChatReadOnly = true
        val expectedEpoch = accessEpoch
        try {
            val state = V39BusinessApi.call(
                action = "CUSTOMER_PRIVATE_CHAT_ACCESS",
                payload = JSONObject().put("orderId", orderId),
                expectedSessionEpoch = expectedEpoch
            )
            SessionEventGate.runIfCurrent(expectedEpoch) {
                val allowed = state.optBoolean("allowed") && state.optString("orderId") == orderId
                customerChatReadOnly = state.optBoolean("readOnly", true)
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (connectedOrderChatAccess == null) {
                CircularProgressIndicator()
                Text("Private Chat စစ်ဆေးနေပါသည်")
            } else {
                Text(chatAccessError.orEmpty())
                Button(onClick = { chatAccessAttempt++ }) { Text("ပြန်စမ်းမယ်") }
            }
            TextButton(onClick = onBack) { Text("နောက်သို့") }
        }
        return
    }
    val clipboardManager = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    val timeFormat = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val listState = rememberLazyListState()
    var archivedOrder by remember(orderId) { mutableStateOf<RideOrder?>(null) }
    val streamOrder = remember(allOrders, orderId) { allOrders.find { it.id == orderId } }
    val order = streamOrder ?: archivedOrder
    val isOrderCreator = remember(order, currentUserId, currentPhone) {
        order?.let { currentOrder ->
            val callerIdentities = setOf(
                currentUserId.trim().lowercase(Locale.ROOT),
                currentPhone.trim().lowercase(Locale.ROOT)
            ).filter { it.isNotBlank() }.toSet()
            listOf(currentOrder.creatorId, currentOrder.createdBy)
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotBlank() }
                .any { it in callerIdentities }
        } == true
    }
    val titleText = order?.let(OrderDisplayId::forOrder) ?: "Private Chat"
    LaunchedEffect(orderId, streamOrder) {
        if (streamOrder != null) {
            OrderDetailsRepository.remember(streamOrder)
            archivedOrder = null
        } else {
            archivedOrder = OrderDetailsRepository.getOrder(orderId)
        }
    }
    val chatEpoch by SessionEventGate.sessionEpoch.collectAsState()
    // Do not invent missing system messages.
    var privateRetry by remember(orderId, chatEpoch) { mutableStateOf(0) }
    val receivedChatState by remember(orderId, chatEpoch, privateRetry) {
        ChatStreams.watch("private_messages", orderId, details = true)
    }.collectAsState(initial = ChatStreamState())
    val chatState = receivedChatState.takeIf { it.sessionEpoch == chatEpoch && SessionEventGate.isCurrent(chatEpoch) }
        ?: ChatStreamState(loading = SessionEventGate.isCurrent(chatEpoch),
            error = if (SessionEventGate.isCurrent(chatEpoch)) null else "Session မရသေးပါ။", sessionEpoch = chatEpoch)
    val messages = remember(chatState.rows, orderId) {
        chatState.rows
            .filter { it.channel == orderId }
            .map { it.message }
            .filterNot { it.type.equals("chat_bell", ignoreCase = true) }
    }
    LaunchedEffect(orderId, chatEpoch, chatState.loading, chatState.error, messages.size) {
        ChatProbe.record("private_ui", orderId, if (chatState.error != null) "ERROR" else if (chatState.loading) "LOADING" else "COMPLETE", messages.size)
    }
    LaunchedEffect(orderId, chatEpoch, chatState.rows.size) {
        if (orderId.isNotBlank() && SessionEventGate.isCurrent(chatEpoch)) {
            com.chris.mingalarpar.utils.AppNotificationCenter.markChatChannelOpened("private_messages", orderId)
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
    var expandedImageUrl by remember { mutableStateOf<String?>(null) }

    var showLocationDialog by remember { mutableStateOf(false) }
    var locationOptionalName by remember { mutableStateOf("") }
    var isSendingLocation by remember { mutableStateOf(false) }
    var showSavedLocationDialog by remember { mutableStateOf(false) }
    var savedLocations by remember { mutableStateOf<List<SavedLocation>>(emptyList()) }
    var savedLocationSearch by remember { mutableStateOf("") }
    var selectedSavedLocation by remember { mutableStateOf<SavedLocation?>(null) }
    var savedLocationLoading by remember { mutableStateOf(false) }
    var savedLocationSending by remember { mutableStateOf(false) }
    var savedLocationError by remember { mutableStateOf<String?>(null) }
    var showRequestAdminDialog by remember(orderId) { mutableStateOf(false) }
    var requestingAdmin by remember(orderId) { mutableStateOf(false) }

    val terminalOrderStatus = order?.let { com.taxi.core.ui.components.orders.TransferOrderUiPolicy.chatClosed(it) } == true
    val completionMessageSeen = remember(messages) { messages.any { it.type == "trip_completed" } }
    val isChatClosed = customerChatReadOnly || terminalOrderStatus || completionMessageSeen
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
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(end = 16.dp, top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isOrderCreator || currentRole.equals("Customer", true)) {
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
                                            contentDescription = com.chris.mingalarpar.utils.AppText.t("Send Saved Location", "သိမ်းထားသောနေရာ ပို့မည်"),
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
                                        val latestLoc = LocationTracker.currentLocation.value
                                        val lat = latestLoc?.latitude ?: currentLat
                                        val lng = latestLoc?.longitude ?: currentLng
                                        if (lat == 0.0 || lng == 0.0) {
                                            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("location is not available yet. Make sure GPS is enabled.", "တည်နေရာ မရသေးပါ။ GPS ဖွင့်ထားရန် သေချာစေပါ။"), Toast.LENGTH_SHORT).show()
                                        } else {
                                            showLocationDialog = true
                                        }
                                    },
                                    modifier = Modifier.background(Color(0xFFE8F5E9), CircleShape).size(40.dp)
                                ) {
                                    Icon(Icons.Default.LocationOn, "Send Location", tint = com.chris.mingalarpar.ui.theme.MPBrand.Success)
                                }
                            }
                        }

                        ChatInputArea(context = context) { text, imageBase64, audioBase64 ->
                            if (text.isEmpty() && imageBase64.isEmpty() && audioBase64.isEmpty()) return@ChatInputArea false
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
                                true
                            } catch (e: Exception) {
                                com.taxi.core.core.logging.AppLog.w("PrivateChat", "Send failed", e)
                                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Failed to send message. Please try again.", "စာပို့၍မရပါ။ ကွန်ရက်စစ်ဆေးပြီး ထပ်ကြိုးစားပါ။"), Toast.LENGTH_SHORT).show()
                                false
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
                    Text(com.chris.mingalarpar.utils.AppText.t("This trip has ended or been cancelled, so messages can no longer be sent.", "ဤခရီးစဉ်မှာ ပြီးဆုံး/ပယ်ဖျက် သွားပါသဖြင့် စာပို့၍ မရတော့ပါ။"), color = Color.Gray, textAlign = TextAlign.Center, fontSize = 13.sp)
                }
            }
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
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
                            val phoneMatches = currentPhone.trim().isNotBlank() &&
                                currentPhone.trim() == order.acceptedBy.trim()
                            val idMatches = currentUserId.trim().isNotBlank() &&
                                currentUserId.trim() == order.acceptedById.trim()
                            if (phoneMatches || idMatches) {
                                android.util.Log.i("MPPhoneProof", "customer_tap=private route=server_connect")
                                com.chris.mingalarpar.utils.ConnectedOrderCustomerCoordinator.connectAndDial(
                                    context = context,
                                    orderId = order.id,
                                    customerPhone = customerPhone,
                                    driverUserId = currentUserId,
                                    driverPhone = currentPhone.trim().ifBlank { order.acceptedBy.trim() },
                                    driverName = order.acceptedByName.ifBlank { "Driver" }
                                )
                            } else {
                                openDialerApp(context, customerPhone)
                            }
                        }
                    }
                )

                // Admin Unlock Order moved to Admin Portal -> History Orders -> Private Chat.

            }

            ChatStatusBar(chatState.loading, chatState.error, onRetry = { privateRetry++ })
            chatState.error?.let { problem ->
                Text(problem, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color.Red, fontSize = 12.sp)
            }
            if (!chatState.loading && chatState.error == null && messages.isEmpty()) {
                Text("ဒီ account ဖြင့် ဖတ်ရရှိသော message မရှိပါ။", Modifier.padding(horizontal = 16.dp), fontSize = 12.sp)
                TextButton(onClick = { privateRetry++ }) { Text("ပြန်စစ်မည်") }
            }
            LazyColumn(state = listState, modifier = Modifier.weight(1f).padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(messages, key = { ChatTimelinePolicy.key(it) }) { msg ->
                    val isAdminConnectRequest = msg.type.trim().equals("admin_connect_request", ignoreCase = true)
                    val isSystem = isAdminConnectRequest || msg.senderId == "system" || msg.senderRole == "System" ||
                        msg.type.trim().lowercase() in setOf(
                            "order_accepted",
                            "customer_contacting",
                            "driver_arrived",
                            "trip_departed",
                            "trip_completed"
                        )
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
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                            border = cardBorder,
                            colors = CardDefaults.cardColors(containerColor = cardColor)
                        ) {
                            Column(
                                modifier = Modifier
                                    .then(if (isSystem) Modifier.fillMaxWidth() else Modifier.widthIn(max = 280.dp))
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
                                            clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("MingalarParTaxi", displayMsg))
                                            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Copied", "ကူးယူပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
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
                            "Order Creator သာ Saved Location ပို့နိုင်ပါသည်။",
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                        OutlinedTextField(
                            value = savedLocationSearch,
                            onValueChange = { savedLocationSearch = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = com.chris.mingalarpar.utils.AppText.t("Search Saved Location", "သိမ်းထားသောနေရာ ရှာရန်"))
                            },
                            placeholder = { Text(com.chris.mingalarpar.utils.AppText.t("Search saved locations", "သိမ်းထားသောနေရာ ရှာရန်")) },
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                        )

                        savedLocationError?.let {
                            Text(it, color = com.chris.mingalarpar.ui.theme.MPBrand.Red, fontSize = 12.sp)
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
                                    Text(com.chris.mingalarpar.utils.AppText.t("No saved locations.", "သိမ်းထားသောနေရာ မရှိပါ။"), color = Color.Gray)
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
                                            ),
                                            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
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
                                                    tint = com.chris.mingalarpar.ui.theme.MPBrand.Success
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
                                    com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                                        action = "PRIVATE_CHAT_SEND_SAVED_LOCATION",
                                        payload = JSONObject()
                                            .put("orderId", orderId)
                                            .put("locationId", selected.id)
                                    )
                                }.onSuccess {
                                    showSavedLocationDialog = false
                                    selectedSavedLocation = null
                                    savedLocationSearch = ""
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("saved location sent.", "သိမ်းထားသောနေရာ ပို့ပြီးပါပြီ။"), Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    savedLocationError = it.message ?: "Saved Location ပို့မရပါ။"
                                }
                                savedLocationSending = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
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
                        Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), color = Color.Gray)
                    }
                },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
            )
        }

        if (showLocationDialog && !isChatClosed) {
            AlertDialog(
                onDismissRequest = { showLocationDialog = false },
                title = { Text("လက်ရှိတည်နေရာ ပေးပို့ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 18.sp) },
                text = {
                    Column {
                        Text(com.chris.mingalarpar.utils.AppText.t("location name (optional), e.g. 7-11 Tamwe", "နေရာအမည် (ရွေးချယ်နိုင်) ဥပမာ - 7-11 တာမွေ"), fontSize = 13.sp, color = Color.Gray)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = locationOptionalName,
                            onValueChange = { locationOptionalName = it },
                            placeholder = { Text(com.chris.mingalarpar.utils.AppText.t("Type here...", "ရိုက်ထည့်ရန်...")) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = !isSendingLocation,
                        onClick = {
                            val latestLoc = LocationTracker.currentLocation.value
                            val lat = latestLoc?.latitude ?: currentLat
                            val lng = latestLoc?.longitude ?: currentLng
                            if (lat == 0.0 || lng == 0.0) {
                                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("location is not available yet. Make sure GPS is enabled.", "တည်နေရာ မရသေးပါ။ GPS ဖွင့်ထားရန် သေချာစေပါ။"), Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            isSendingLocation = true
                            showLocationDialog = false

                            val draftName = locationOptionalName.trim()
                            val mapLink = "https://maps.google.com/?q=$lat,$lng"
                            val finalMsg = if (draftName.isNotBlank()) "$draftName\n$mapLink" else mapLink

                            scope.launch {
                                val sent = try {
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
                                    true
                                } catch (e: Exception) {
                                    com.taxi.core.core.logging.AppLog.w("PrivateChat", "Send location failed", e)
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Failed to send location. Please try again.", "တည်နေရာ ပို့၍မရပါ။ ထပ်ကြိုးစားပါ။"), Toast.LENGTH_SHORT).show()
                                    false
                                } finally {
                                    isSendingLocation = false
                                }
                                if (sent) {
                                    locationOptionalName = ""
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                    ) { Text("ပို့မည်", color = SecondaryColor) }
                },
                dismissButton = {
                    TextButton(onClick = { showLocationDialog = false }) { Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), color = Color.Gray) }
                },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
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
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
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
                },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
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
                        TextButton(onClick = { expandedImageUrl = null }) { Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}
