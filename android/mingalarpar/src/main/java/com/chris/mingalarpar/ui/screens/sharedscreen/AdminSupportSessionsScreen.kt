package com.chris.mingalarpar.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.feature.chat.SupportCachedChats
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.feature.chat.*
import com.chris.mingalarpar.ui.theme.*
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatTimeOrder
import com.taxi.core.feature.chat.SupportIdentity
import com.taxi.core.feature.chat.SupportListPolicy
import com.taxi.core.feature.chat.SupportReadFilter
import com.taxi.core.feature.chat.SupportThread
import com.taxi.core.feature.chat.ChatReadState
import com.taxi.core.feature.chat.ChatStatusBar

internal data class ActivePrivateChatEscalation(
    val orderId: String,
    val displayId: String,
    val requesterId: String,
    val requesterName: String,
    val requesterPhone: String,
    val requesterRole: String,
    val requestedAt: Long,
    val updatedAt: Long,
    val orderStatus: String,
    val creatorId: String,
    val creatorPhone: String,
    val driverId: String,
    val driverPhone: String,
    val driverName: String,
    val latestMessageAt: Long,
    val latestMessageText: String
)

private fun parsePrivateChatEscalations(response: JSONObject): List<ActivePrivateChatEscalation> {
    val array = response.optJSONArray("escalations") ?: JSONArray()
    val result = ArrayList<ActivePrivateChatEscalation>(array.length())
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val orderId = obj.optString("orderId").trim()
        if (orderId.isBlank()) continue
        result += ActivePrivateChatEscalation(
            orderId = orderId,
            displayId = obj.optString("displayId").trim().ifBlank { orderId.takeLast(8) },
            requesterId = obj.optString("requesterId").trim(),
            requesterName = obj.optString("requesterName").trim(),
            requesterPhone = obj.optString("requesterPhone").trim(),
            requesterRole = obj.optString("requesterRole").trim(),
            requestedAt = obj.optLong("requestedAt", 0L),
            updatedAt = obj.optLong("updatedAt", 0L),
            orderStatus = obj.optString("orderStatus").trim(),
            creatorId = obj.optString("creatorId").trim(),
            creatorPhone = obj.optString("creatorPhone").trim(),
            driverId = obj.optString("driverId").trim(),
            driverPhone = obj.optString("driverPhone").trim(),
            driverName = obj.optString("driverName").trim(),
            latestMessageAt = obj.optLong("latestMessageAt", 0L),
            latestMessageText = obj.optString("latestMessageText").trim()
        )
    }
    return result
}

private fun escalationStatusLabel(status: String): String = when (status.trim().lowercase()) {
    "pending" -> "Pending"
    "accepted", "assigned", "active" -> "Accepted"
    "arrived", "driver_arrived" -> "Arrived"
    "in_progress", "started", "departed", "driving" -> "In Progress"
    "transferred", "transferring" -> "Transferred"
    else -> status.ifBlank { "Active" }
}

/** CALLME_SUPPORT_DIRECTORY_SHARED_READ_SORT_V1. The list itself never marks a conversation read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminSupportSessionsScreen(
    onBack: () -> Unit,
    onNavigateToChat: (String) -> Unit,
    onNavigateToPrivateChat: (String) -> Unit = {}
) {
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    LaunchedEffect(epoch) {
        SupportCachedChats.refresh()
    }
    val readRevision by ChatReadState.changes.collectAsState()
    val stamp = SessionEventGate.snapshot()
    val receivedStream by remember(epoch) { ChatStreams.watch("support_chats") }.collectAsState(initial = ChatStreamState(loading = false, sessionEpoch = epoch))
    val directoryState by remember(epoch) { SupportDirectory.watch() }.collectAsState(initial = SupportDirectoryState(loading = false, sessionEpoch = epoch))
    val stream = receivedStream.takeIf { it.sessionEpoch == epoch && SessionEventGate.isCurrent(epoch) }
        ?: ChatStreamState(loading = false, sessionEpoch = epoch)
    val safeDirectory = directoryState.takeIf { it.sessionEpoch == epoch && SessionEventGate.isCurrent(epoch) }
        ?: SupportDirectoryState(loading = false, sessionEpoch = epoch)
    val directory = safeDirectory.identities
    val directoryLoading = safeDirectory.loading
    val directoryError = safeDirectory.error != null
    var query by remember { mutableStateOf("") }
    var composerQuery by remember { mutableStateOf("") }
    var showComposer by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(SupportReadFilter.ALL) }
    var timeOrder by remember { mutableStateOf(ChatTimeOrder.LATEST) }
    var showSort by remember { mutableStateOf(false) }

    var escalations by remember(epoch) { mutableStateOf<List<ActivePrivateChatEscalation>>(emptyList()) }
    val escalationReloadSignal = remember(epoch) { MutableStateFlow(0L) }

    DisposableEffect(epoch) {
        val ordersChannel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_ORDERS}.documents"
        val chatsChannel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_CHATS}.documents"
        val ordersSub = runCatching {
            AppRealtimeHub.subscribe(ordersChannel) {
                escalationReloadSignal.value = escalationReloadSignal.value + 1L
            }
        }.getOrNull()
        val chatsSub = runCatching {
            AppRealtimeHub.subscribe(chatsChannel) {
                escalationReloadSignal.value = escalationReloadSignal.value + 1L
            }
        }.getOrNull()
        onDispose {
            runCatching { ordersSub?.close() }
            runCatching { chatsSub?.close() }
        }
    }

    LaunchedEffect(epoch) {
        if (epoch.isBlank()) return@LaunchedEffect
        var initialized = false
        combine(
            escalationReloadSignal,
            AppSyncCoordinator.refreshVersion
        ) { sig, ver -> sig to ver }
            .collectLatest {
                if (!SessionEventGate.isCurrent(epoch)) return@collectLatest
                if (initialized) delay(400L)
                initialized = true
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        val response = V39BusinessApi.call(
                            action = "LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS",
                            payload = JSONObject(),
                            expectedSessionEpoch = epoch
                        )
                        parsePrivateChatEscalations(response)
                    }.getOrNull()
                }
                if (loaded != null && SessionEventGate.isCurrent(epoch)) {
                    escalations = loaded
                }
            }
    }

    val visibleEscalations = remember(escalations, query) {
        val q = query.trim()
        if (q.isBlank()) escalations
        else escalations.filter { item ->
            item.displayId.contains(q, ignoreCase = true) ||
                item.requesterName.contains(q, ignoreCase = true) ||
                item.requesterPhone.contains(q, ignoreCase = true) ||
                item.requesterId.contains(q, ignoreCase = true) ||
                item.orderId.contains(q, ignoreCase = true) ||
                item.driverName.contains(q, ignoreCase = true) ||
                item.driverPhone.contains(q, ignoreCase = true) ||
                item.creatorPhone.contains(q, ignoreCase = true)
        }
    }

    // Grouping, receipt-set reads and sorting stay off the UI thread. Keep the last rows during sync.
    val projection by produceState(initialValue = "" to emptyList<SupportThread>(), epoch, stream.rows, directory, directoryLoading, directoryError, readRevision,
        stamp?.phone, query, filter, timeOrder) {
        val projected = withContext(Dispatchers.IO) {
            val rows = stream.rows.groupBy { it.channel }.filterKeys { it.isNotBlank() }.map { (phone, messages) ->
                val lastSender = messages.asReversed().firstOrNull { ChatReadPolicy.isCustomerSupport(it.message) }?.message?.senderName.orEmpty()
                val identity = directory[phone] ?: SupportListPolicy.identity(phone, emptyList(), emptyList(), lastSender)
                SupportThread(phone, messages.maxOfOrNull { it.message.timestamp } ?: 0L,
                    ChatReadState.countSupportUnread(stamp?.phone.orEmpty(), phone, messages.map { it.message }), identity)
            }
            // Preserve shadow identities while the initial directory is unavailable; cached directory reopens immediately.
            if (directory.isEmpty() && (directoryLoading || directoryError)) emptyList()
            else SupportListPolicy.sorted(rows, filter, timeOrder, query)
        }
        value = epoch to projected
    }
    val sessions = projection.second.takeIf { projection.first == epoch && SessionEventGate.isCurrent(epoch) }.orEmpty()
    val pending by produceState(initialValue = 0, readRevision, stamp?.phone) {
        value = withContext(Dispatchers.IO) { ChatReadState.pending(stamp?.phone.orEmpty()).values.sumOf { it.size } }
    }
    Scaffold(
        topBar = { TopAppBar(
            title = { Text("Support Chats", fontWeight = FontWeight.Bold, color = PrimaryColor) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                TextButton(onClick = {
                    SupportCachedChats.refresh()
                    escalationReloadSignal.value = escalationReloadSignal.value + 1L
                }) { Text("Refresh") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
        ) },
        floatingActionButton = { FloatingActionButton(onClick = { showComposer = true }, containerColor = PrimaryColor) { Icon(Icons.Default.Edit, "New chat", tint = Color.White) } }
    ) { padding ->
        Column(Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            OutlinedTextField(query, { query = it }, label = { Text("Search ID, Name or Phone") },
                leadingIcon = { Icon(Icons.Default.Search, "Search") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${sessions.size} chats", modifier = Modifier.weight(1f), fontSize = 12.sp)
                Box {
                    TextButton(onClick = { showSort = true }) { Text("Sort / Filter: ${filter.name.lowercase()} · ${timeOrder.name.lowercase()}") }
                    DropdownMenu(showSort, onDismissRequest = { showSort = false }) {
                        DropdownMenuItem(text = { Text("All") }, onClick = { filter = SupportReadFilter.ALL; showSort = false })
                        DropdownMenuItem(text = { Text("Unread") }, onClick = { filter = SupportReadFilter.UNREAD; showSort = false })
                        DropdownMenuItem(text = { Text("Read") }, onClick = { filter = SupportReadFilter.READ; showSort = false })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Latest") }, onClick = { timeOrder = ChatTimeOrder.LATEST; showSort = false })
                        DropdownMenuItem(text = { Text("Earliest") }, onClick = { timeOrder = ChatTimeOrder.EARLIEST; showSort = false })
                    }
                }
            }
            ChatStatusBar((stream.loading || directoryLoading) && sessions.isEmpty() && visibleEscalations.isEmpty(),
                stream.error ?: safeDirectory.error, onRetry = {
                    SupportCachedChats.refresh()
                    escalationReloadSignal.value = escalationReloadSignal.value + 1L
                })
            if (pending > 0) Text("Read status sync pending: $pending", Modifier.padding(horizontal = 16.dp), fontSize = 12.sp)
            if (!stream.loading && !directoryLoading && !directoryError && stream.error == null && sessions.isEmpty() && visibleEscalations.isEmpty()) {
                Text("Chat မှတ်တမ်း မရှိသေးပါ", Modifier.padding(20.dp), color = Color.Gray)
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                if (visibleEscalations.isNotEmpty()) {
                    item(key = "pce_section_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFFFF3E0))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SupportAgent,
                                contentDescription = null,
                                tint = Color(0xFFE65100),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Private Chat (Admin ချိတ်ဆက်မှု)",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFB25E00),
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFE65100)
                            ) {
                                Text(
                                    text = "${visibleEscalations.size}",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    items(visibleEscalations, key = { "pce:${it.orderId}" }) { item ->
                        val ts = item.latestMessageAt.takeIf { it > 0L } ?: item.updatedAt.takeIf { it > 0L } ?: item.requestedAt
                        val requesterLabel = buildString {
                            append(item.requesterName.ifBlank { item.requesterId.ifBlank { "User" } })
                            if (item.requesterRole.isNotBlank()) {
                                append(" (${item.requesterRole})")
                            }
                        }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                                .clickable { onNavigateToPrivateChat(item.orderId) },
                            shape = MPBrand.CardShape,
                            border = BorderStroke(1.dp, Color(0xFFFFB300)),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBF0))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Private Chat • ${item.displayId}",
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryColor,
                                        fontSize = 14.sp,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFFE8F5E9)
                                    ) {
                                        Text(
                                            text = escalationStatusLabel(item.orderStatus),
                                            color = Color(0xFF1B5E20),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (ts > 0L) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(ts)),
                                            fontSize = 10.sp,
                                            color = Color.Gray
                                        )
                                    }
                                }
                                Text(
                                    text = "တောင်းဆိုသူ: $requesterLabel",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF5D4037),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.latestMessageText.isNotBlank()) {
                                    Text(
                                        text = item.latestMessageText,
                                        fontSize = 12.sp,
                                        color = Color(0xFF424242),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (sessions.isNotEmpty()) {
                        item(key = "support_section_header") {
                            Text(
                                text = "Support Chats",
                                fontWeight = FontWeight.Bold,
                                color = Color.Gray,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                items(sessions, key = { it.phone }) { row ->
                    Row(Modifier.fillMaxWidth().clickable { onNavigateToChat(row.phone) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.identity.name, fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text("ID: ${row.identity.userId.ifBlank { "—" }} | ${row.phone}", fontSize = 12.sp, color = Color.Gray)
                            if (row.identity.ambiguous) Text("Account identity conflict — review required", fontSize = 11.sp, color = Color.Red)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(row.timestamp)), fontSize = 10.sp)
                            if (row.unread > 0) Text("Unread ${row.unread}", fontWeight = FontWeight.Bold, color = Color.Red, fontSize = 12.sp)
                            else Text("Read", color = Color.Gray, fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    if (showComposer) ModalBottomSheet(onDismissRequest = { showComposer = false }) {
        Column(Modifier.fillMaxWidth().heightIn(min = 300.dp, max = 580.dp).padding(16.dp)) {
            Text("New Message", fontWeight = FontWeight.Bold)
            OutlinedTextField(composerQuery, { composerQuery = it }, label = { Text("Search ID, Name or Phone") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            val candidates = directory.values.filter { !it.hidden &&
                (composerQuery.isBlank() || it.name.contains(composerQuery, true) || it.userId.contains(composerQuery, true) || it.phone.contains(composerQuery, true))
            }.sortedWith(compareBy<SupportIdentity> { it.userId }.thenBy { it.phone })
            LazyColumn {
                items(candidates, key = { it.phone }) { person ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = !person.ambiguous) {
                        showComposer = false; composerQuery = ""; onNavigateToChat(person.phone)
                    }.padding(vertical = 12.dp)) {
                        Text(person.name, fontWeight = FontWeight.Bold)
                        Text("ID: ${person.userId.ifBlank { "—" }} | ${person.phone}", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
