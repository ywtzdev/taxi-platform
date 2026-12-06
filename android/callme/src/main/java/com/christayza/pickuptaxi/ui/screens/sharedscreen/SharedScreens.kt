package com.christayza.pickuptaxi.ui.screens.sharedscreen

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.models.*
import com.christayza.pickuptaxi.ui.theme.*
import com.christayza.pickuptaxi.utils.*
import com.christayza.pickuptaxi.ui.components.audio.AudioPlayerRow
import com.christayza.pickuptaxi.ui.components.dialog.TripReceiptDialog
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import com.christayza.pickuptaxi.ui.components.orders.CreatorOrderLifecyclePanel
import com.christayza.pickuptaxi.repository.HistoryPagingRepository
import com.christayza.pickuptaxi.feature.orders.domain.OrderCancellationPolicy
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderListScreen(title: String, orders: List<RideOrder>, currentPhone: String, onBack: () -> Unit, onOrderSelected: (RideOrder) -> Unit, onRefresh: () -> Unit) {
    val sortedOrders = remember(orders) { orders.sortedByDescending { it.timestamp } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = PrimaryColor) } },
                actions = { IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            if (sortedOrders.isEmpty()) Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Order မရှိသေးပါ") }
            else LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(sortedOrders, key = { it.id }) { order -> ActiveOrderCard(order, currentPhone, onOrderSelected) }
            }
        }
    }
}

@Composable
fun ActiveOrderCard(order: RideOrder, currentPhone: String, onClick: (RideOrder) -> Unit) {
    val context = LocalContext.current
    val timeFormat = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    Card(modifier = Modifier.fillMaxWidth().clickable { onClick(order) }, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor)) {
        Column(modifier = Modifier.padding(16.dp)) {
            com.christayza.pickuptaxi.ui.components.orders.OrderTransferSection(order)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(10.dp).background(Color(0xFFFF9800), CircleShape)); Spacer(Modifier.width(8.dp)); Text(com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order), color = Color(0xFFFF9800), fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                Text(timeFormat.format(Date(order.timestamp)), color = Color.Gray, fontSize = 12.sp)
            }
            Spacer(Modifier.height(12.dp)); Text(cleanAddressDisplay(order.pickupAddress), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextPrimary)
            if (order.dropoffAddress.isNotEmpty()) Text("ဆုံးမှတ်: ${cleanAddressDisplay(order.dropoffAddress)}", color = Color.DarkGray, fontSize = 13.sp)
            Text("Order-ID: ${OrderDisplayId.forOrder(order)}", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
            Text(if (order.customerPortalOrder) order.customerName.ifBlank { "Customer" }
                else "User ID: ${order.creatorId}", fontWeight = FontWeight.SemiBold)
            if (order.audioBase64.isNotEmpty()) { Spacer(Modifier.height(12.dp)); AudioPlayerRow(order.audioBase64, context) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerOrdersScreen(myPhone: String, allOrders: List<RideOrder>, privateMessages: Map<String, List<ChatMessage>>, unreadPrivateCounts: Map<String, Int>, currentUserId: String, onBack: () -> Unit, onOrderSelected: (RideOrder) -> Unit, onOpenChat: (String) -> Unit, allTrips: List<TripRecord>, onCancelOrder: (RideOrder) -> Unit,
    onCancelOrderWithPreStartCompensation: (RideOrder) -> Unit = { order -> onCancelOrder(order) }
) {
    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var olderMyOrders by remember(myPhone, currentUserId) { mutableStateOf(emptyList<RideOrder>()) }
    var orderHistoryCursor by remember(myPhone, currentUserId) { mutableStateOf<String?>(null) }
    var orderHistoryHasMore by remember(myPhone, currentUserId) { mutableStateOf(true) }
    var orderHistoryLoading by remember(myPhone, currentUserId) { mutableStateOf(false) }
    var orderHistoryError by remember(myPhone, currentUserId) { mutableStateOf<String?>(null) }
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }

    val baseMyOrders = remember(allOrders, currentUserId, myPhone) {
        allOrders
            .filter { com.christayza.pickuptaxi.utils.CustomerOrderSafetyPolicy.ownsCreator(currentUserId, myPhone, it.creatorId, it.createdBy, (it.isManualTrip || it.visibleOrderId.startsWith("Man-", true) || it.orderDisplayIdV2.startsWith("Man-", true))) && !it.iceOrder && it.status != "frozen" }
            .sortedByDescending { it.timestamp }
    }
    val tripsById = remember(allTrips) { allTrips.associateBy { it.id } }
    val myOrders = remember(baseMyOrders, olderMyOrders) {
        (baseMyOrders + olderMyOrders)
            .filter { !it.iceOrder && it.status != "frozen" }
            .distinctBy { it.id }
            .sortedByDescending { it.timestamp }
    }

    fun loadOlderMyOrders() {
        if (myPhone.isBlank() || currentUserId.isBlank() || orderHistoryLoading || !orderHistoryHasMore) return
        historyScope.launch {
            orderHistoryLoading = true
            orderHistoryError = null
            runCatching {
                val oldest = myOrders.minByOrNull { it.timestamp }
                HistoryPagingRepository.loadOrdersPage(
                    afterDocumentId = orderHistoryCursor ?: oldest?.id,
                    beforeTimestamp = oldest?.timestamp,
                    creatorPhone = myPhone
                )
            }.onSuccess { page ->
                olderMyOrders = (olderMyOrders + page.items).distinctBy { it.id }
                orderHistoryCursor = page.nextCursorDocumentId
                orderHistoryHasMore = page.hasMore && page.nextCursorDocumentId != null
            }.onFailure {
                orderHistoryError = "မှတ်တမ်းအဟောင်းများ ရယူမရပါ။"
            }
            orderHistoryLoading = false
        }
    }

    LaunchedEffect(myPhone, currentUserId) {
        if (baseMyOrders.isEmpty()) loadOlderMyOrders()
    }

    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var cancelOrderCandidate by remember { mutableStateOf<RideOrder?>(null) }
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
    }
    val currentRole = remember(prefs) {
        prefs.getString("USER_ROLE", "").orEmpty()
    }
    val snackbarHostState = remember { SnackbarHostState() }
    var previousOrders by remember { mutableStateOf(allOrders) }
    var driverProfiles by remember { mutableStateOf(mapOf<String, DriverProfile>()) }

    LaunchedEffect(myOrders) {
        val acceptedPhones = myOrders.mapNotNull { it.acceptedBy.takeIf { phone -> phone.isNotEmpty() } }.distinct()
        val missingPhones = acceptedPhones.filter { !driverProfiles.containsKey(it) }

        if (missingPhones.isNotEmpty()) {
            val loadedProfiles = withContext(Dispatchers.IO) {
                val acc = mutableMapOf<String, DriverProfile>()
                missingPhones.chunked(50).forEach { chunk ->
                    runCatching {
                        val results = AppwriteClient.databases.listDocuments(
                            AppwriteClient.DATABASE_ID,
                            AppwriteClient.COL_DRIVERS,
                            listOf(
                                Query.equal("phone", chunk),
                                Query.limit(50),
                                Query.select(listOf("phone", "name", "carNo"))
                            )
                        )
                        results.documents.forEach { doc ->
                            val phone = doc.data["phone"] as? String ?: ""
                            if (phone.isNotBlank()) {
                                acc[phone] = DriverProfile(
                                    phone = phone,
                                    name = doc.data["name"] as? String ?: "",
                                    licenseNo = "",
                                    carType = "",
                                    carNo = doc.data["carNo"] as? String ?: "",
                                    township = "",
                                    hasCng = false,
                                    profilePicBase64 = ""
                                )
                            }
                        }
                    }
                }
                acc
            }
            if (loadedProfiles.isNotEmpty()) {
                driverProfiles = driverProfiles + loadedProfiles
            }
        }
    }

    LaunchedEffect(allOrders) {
        if (previousOrders.isNotEmpty()) {
            allOrders.forEach { newOrder ->
                val oldOrder = previousOrders.find { it.id == newOrder.id }
                if (oldOrder != null) {
                    if (oldOrder.status == "pending" && newOrder.status == "accepted") launch { snackbarHostState.showSnackbar("🎉 သင့် Order ကို ${newOrder.acceptedByName} (ID: ${newOrder.acceptedById}) မှ ကောက်ယူသွားပါပြီ။", duration = SnackbarDuration.Short) }
                    else if (oldOrder.status != "cancelled" && newOrder.status == "cancelled") launch { snackbarHostState.showSnackbar("⚠️ သင့် Order ပယ်ဖျက်ခံလိုက်ရပါသည်။", duration = SnackbarDuration.Short) }
                    else if (oldOrder.status != "frozen" && newOrder.status == "frozen") launch { snackbarHostState.showSnackbar("❌ သင့် Order ဖျက်သိမ်း (Cancelled) သွားပါပြီ။", duration = SnackbarDuration.Short) }
                }
            }
        }
        previousOrders = allOrders
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("သင့် Order များ", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                actions = {
                    IconButton(onClick = {
                        olderMyOrders = emptyList()
                        orderHistoryCursor = null
                        orderHistoryHasMore = true
                        orderHistoryError = null
                        AppSyncCoordinator.requestOrderRefresh("customer_orders_refresh", "USER_REFRESH")
                        if (baseMyOrders.isEmpty()) loadOlderMyOrders()
                    }) {
                        Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).background(BackgroundColor)) {
            if (myOrders.isEmpty()) {
                item { Text("သင် တင်ထားသော Order မရှိသေးပါ။", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray, fontSize = 16.sp) }
            } else {
                item { Spacer(modifier = Modifier.height(8.dp)) }
                itemsIndexed(myOrders, key = { _, order -> order.id }) { index, order ->
                    if (index >= myOrders.lastIndex - 2 && orderHistoryHasMore && !orderHistoryLoading && orderHistoryError == null) {
                        LaunchedEffect(myOrders.size, orderHistoryCursor) { loadOlderMyOrders() }
                    }
                    val trip = tripsById[order.id]
                    // Exact-message receipt authority from AppNavigatorEffects.
                    val unread = unreadPrivateCounts[order.id] ?: 0
                    val isCompletedOrCancelled = order.status == "completed" || order.status == "cancelled"

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            CreatorOrderLifecyclePanel(order)
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = if (isCompletedOrCancelled) Color(0xFFF5F5F5) else SurfaceColor),
                            elevation = CardDefaults.cardElevation(if (isCompletedOrCancelled) 0.dp else 2.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                    Text(dateFormat.format(Date(order.timestamp)), color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                                val badgeText = if (order.isDongOrder) "ဒုံး Order" else "App Order"
                                val badgeColor = if (order.isDongOrder) Color(0xFF9C27B0) else Color(0xFF0A0A0A)
                                Text(badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                            Spacer(Modifier.height(12.dp))

                            // A transferred order keeps the
                            // normal status rows. "transferred"/"transferring" used to fall
                            // through to the raw wire value, which hid the real progress.
                            val transferWireStatus = order.transferStatus.ifBlank { order.status }.trim().lowercase()
                            val isTransferOrder = order.transferId.isNotBlank() || order.transferStatus.isNotBlank() ||
                                transferWireStatus in setOf("transferred", "transferring", "pending_transfer")
                            val statusText = if (com.taxi.core.ui.components.orders.TransferOrderUiPolicy.isTransfer(order)) "Order Transferred • " + com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order) else when {
                                order.status == "pending" -> "စောင့်ဆိုင်းဆဲ"
                                order.status == "accepted" -> "လက်ခံပြီး"
                                order.status == "transferred" || order.status == "transferring" || isTransferOrder ->
                                    com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation.status(transferWireStatus)
                                order.status == "in_progress" && !order.distanceOver100m -> "ရောက်ရှိစောင့်ဆိုင်း"
                                order.status == "in_progress" && order.distanceOver100m -> "ထွက်ခွာနေပြီ"
                                order.status == "completed" -> "ပြီးဆုံးပြီ"
                                order.status == "cancelled" -> "ဖျက်သိမ်းပြီး"
                                else -> order.status
                            }
                            val statusColor = when {
                                order.status == "pending" -> Color(0xFFFF9800)
                                order.status == "accepted" -> Color(0xFF1976D2)
                                order.status == "transferred" || order.status == "transferring" || isTransferOrder -> Color(0xFF6A1B9A)
                                order.status == "in_progress" && !order.distanceOver100m -> Color(0xFF00BCD4)
                                order.status == "in_progress" && order.distanceOver100m -> Color(0xFF8E24AA)
                                order.status == "completed" -> Color(0xFF388E3C)
                                order.status == "cancelled" -> Color.Red
                                else -> Color.Gray
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(8.dp).background(statusColor, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text("အခြေအနေ: $statusText", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = statusColor)
                            }
                            // Keep the transfer line that was
                            // already correct, then the normal status rows follow below.
                            if (isTransferOrder) {
                                val transferDestination = com.christayza.pickuptaxi.ui.components.orders
                                    .OrderTransferPresentation.tenant(order.transferDestination)
                                Text(
                                    "Order Transfer → ${transferDestination.ifBlank { "လွှဲပို့ထားသည်" }}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = Color(0xFF6A1B9A)
                                )
                            }
                            Spacer(Modifier.height(8.dp))

                            val driverProf = driverProfiles[order.acceptedBy]
                            val driverNameText = trip?.driverName ?: driverProf?.name ?: order.acceptedByName.ifEmpty { order.acceptedBy }
                            val displayCarNo = trip?.carNo ?: driverProf?.carNo ?: "မသိရသေးပါ"
                            // The federated driver id is
                            // "<tenant>:<id>", so render it through the transfer presenter
                            // instead of printing the raw prefix.
                            val driverIdText = com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation.identity(order.acceptedById)
                            val driverName = when {
                                order.status == "pending" || order.status == "cancelled" -> "ရှာဖွေနေဆဲ..."
                                driverNameText.isBlank() -> driverIdText.ifBlank { "ရှာဖွေနေဆဲ..." }
                                driverIdText.isBlank() -> driverNameText
                                else -> "$driverNameText ($driverIdText)"
                            }

                            Text("ယာဉ်မောင်း: $driverName", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text("ခရီးစဉ် ID: ${OrderDisplayId.forOrder(order)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                            Spacer(Modifier.height(4.dp))
                            val dongText = if (order.isDongOrder) " [ဒုံး Order: ${order.dongPrice.toLong()}Ks]" else ""
                            Text("စမှတ်: ${cleanAddressDisplay(order.pickupAddress)}$dongText", color = TextPrimary, fontSize = 14.sp)
                            val endPointText = if (trip != null && trip.endPoint.isNotEmpty() && trip.endPoint != "ရှာဖွေနေဆဲ...") trip.endPoint else order.dropoffAddress
                            Text("ဆုံးမှတ်: ${cleanAddressDisplay(endPointText.ifEmpty { "အမည်မသိနေရာ" })}", color = Color.Gray, fontSize = 13.sp)
                            Spacer(Modifier.height(12.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                Column {
                                    Text("ကားနံပါတ်: $displayCarNo", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                    Text("အကွာအဝေး: ${String.format("%.2f", trip?.distance ?: 0.0)} km", color = TextPrimary, fontSize = 14.sp)
                                }
                                val fareText = if (order.status == "completed" && trip != null) formatKs(trip.cost) else if (order.isDongOrder) formatKs(order.dongPrice.toLong()) else "- Ks"
                                val fareColor = if (order.isDongOrder) Color(0xFF9C27B0) else Color(0xFF2E7D32)
                                Text(fareText, fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                // A transferred order also
                                // needs chat access (both parties are different companies), so
                                // the button follows the order, not just the local status name.
                                val chatAllowed = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.canOpenChat(order)
                                if (chatAllowed) {
                                    OutlinedButton(onClick = { onOpenChat(order.id) }, modifier = Modifier.weight(1f).height(42.dp), shape = RoundedCornerShape(8.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chat", modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (order.status == "completed") "Chat မှတ်တမ်း" else "Chat", fontSize = 12.sp)
                                        if (unread > 0) {
                                            Spacer(Modifier.width(4.dp))
                                            Box(modifier = Modifier.background(Color.Red, CircleShape).size(18.dp), contentAlignment = Alignment.Center) {
                                                Text(unread.toString(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }

                                if (order.status == "completed") {
                                    Button(onClick = { if (trip != null) selectedTrip = trip else Toast.makeText(context, "ပြေစာ ရယူနေဆဲဖြစ်ပါသည်", Toast.LENGTH_SHORT).show() }, modifier = Modifier.weight(1f).height(42.dp), colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor), shape = RoundedCornerShape(8.dp)) {
                                        Text("ပြေစာ ကြည့်မည်", color = SecondaryColor, fontSize = 12.sp)
                                    }
                                } else if (order.status == "cancelled") {
                                    Text("ဤခရီးစဉ်ကို ပယ်ဖျက်ထားပါသည်", color = Color.Red, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().weight(1f), textAlign = TextAlign.Center)
                                } else {
                                    val hasArrivalOrDepartureChat =
                                        privateMessages[order.id].orEmpty().any { message ->
                                            message.type.trim().lowercase() in setOf("driver_arrived", "trip_departed")
                                        }
                                    val canCancel = OrderCancellationPolicy.canCancelOrder(
                                        order = order,
                                        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
                                    )
                                    val arrivalLocked = OrderCancellationPolicy.isArrivalOrDepartureLocked(
                                        order = order,
                                        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
                                    )
                                    if (canCancel) {
                                        Button(
                                            onClick = { cancelOrderCandidate = order },
                                            modifier = Modifier.weight(1f).height(42.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text("ဖျက်သိမ်းမည်", color = Color.White, fontSize = 12.sp)
                                        }
                                    } else if (arrivalLocked) {
                                        Text("ရောက်ရှိစောင့်ဆိုင်း / စတင်ထွက်ခွာပြီးဖြစ်၍ ဖျက်မရတော့ပါ", color = Color.Red, fontSize = 10.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
            if (orderHistoryLoading) {
                item(key = "order_history_loading") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            } else if (orderHistoryError != null && orderHistoryHasMore) {
                item(key = "order_history_error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(orderHistoryError.orEmpty(), color = Color.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { loadOlderMyOrders() }) {
                            Text("ထပ်ကြိုးစားမည် / Retry")
                        }
                    }
                }
            }
        }
        
        com.christayza.pickuptaxi.ui.components.orders.StaffOrderCancellationFlow(
            order = cancelOrderCandidate,
            staffRole = currentRole,
            isEnglishMode = false,
            onDismiss = { cancelOrderCandidate = null }
        )

        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripHistoryScreen(phone: String, allTrips: List<TripRecord>, allOrders: List<RideOrder>, unreadPrivateCounts: Map<String, Int>, onBack: () -> Unit, onRefresh: () -> Unit, onViewChat: (String) -> Unit) {
    BackHandler { onBack() }
    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var olderTrips by remember(phone) { mutableStateOf(emptyList<TripRecord>()) }
    var tripHistoryCursor by remember(phone) { mutableStateOf<String?>(null) }
    var tripHistoryHasMore by remember(phone) { mutableStateOf(true) }
    var tripHistoryLoading by remember(phone) { mutableStateOf(false) }
    var tripHistoryError by remember(phone) { mutableStateOf<String?>(null) }

    val baseTrips = remember(allTrips, phone) {
        allTrips.filter { it.driverPhone == phone }.sortedByDescending { it.timestamp }
    }
    val myTrips = remember(baseTrips, olderTrips) {
        (baseTrips + olderTrips).distinctBy { it.id }.sortedByDescending { it.timestamp }
    }

    fun loadOlderTrips() {
        if (tripHistoryLoading || !tripHistoryHasMore) return
        historyScope.launch {
            tripHistoryLoading = true
            tripHistoryError = null
            runCatching {
                val oldest = myTrips.minByOrNull { it.timestamp }
                HistoryPagingRepository.loadTripsPage(
                    afterDocumentId = tripHistoryCursor ?: oldest?.id,
                    beforeTimestamp = oldest?.timestamp,
                    driverPhone = phone
                )
            }.onSuccess { page ->
                olderTrips = (olderTrips + page.items).distinctBy { it.id }
                tripHistoryCursor = page.nextCursorDocumentId
                tripHistoryHasMore = page.hasMore && page.nextCursorDocumentId != null
            }.onFailure {
                tripHistoryError = "ခရီးစဉ်မှတ်တမ်းအဟောင်းများ ရယူမရပါ။"
            }
            tripHistoryLoading = false
        }
    }

    LaunchedEffect(phone) {
        if (baseTrips.isEmpty()) loadOlderTrips()
    }

    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trip History", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = PrimaryColor) } },
                actions = {
                    IconButton(onClick = {
                        olderTrips = emptyList()
                        tripHistoryCursor = null
                        tripHistoryHasMore = true
                        tripHistoryError = null
                        onRefresh()
                    }) { Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding).padding(horizontal = 16.dp)) {
            item { Spacer(Modifier.height(16.dp)) }
            if (myTrips.isEmpty()) {
                item { Text("မှတ်တမ်း မရှိသေးပါ", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray) }
            }
            itemsIndexed(myTrips, key = { _, trip -> trip.id }) { index, trip ->
                if (index >= myTrips.lastIndex - 2 && tripHistoryHasMore && !tripHistoryLoading && tripHistoryError == null) {
                    LaunchedEffect(myTrips.size, tripHistoryCursor) { loadOlderTrips() }
                }
                val unread = unreadPrivateCounts[trip.id] ?: 0
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { selectedTrip = trip }, shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                            Text(trip.date, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            val badgeText = if (trip.isDongOrder) "ဒုံး Order" else if (trip.isManualTrip) "လက်တား Order" else "App Order"
                            val badgeColor = if (trip.isDongOrder) Color(0xFF9C27B0) else if (trip.isManualTrip) Color.Red else Color(0xFF0A0A0A)
                            Text(badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("ယာဉ်မောင်း: ${trip.driverName} (${trip.driverId.ifEmpty { trip.driverPhone }})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                        Spacer(Modifier.height(4.dp))

                        Text("ခရီးစဉ် ID: ${OrderDisplayId.forTrip(trip)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                        Spacer(Modifier.height(4.dp))

                        Text("စမှတ်: ${cleanAddressDisplay(trip.startPoint)}", color = TextPrimary, fontSize = 14.sp)
                        Text("ဆုံးမှတ်: ${cleanAddressDisplay(trip.endPoint)}", color = Color.Gray, fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                            Column {
                                Text("ကားနံပါတ်: ${trip.carNo}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                Text("အကွာအဝေး: ${String.format("%.2f", trip.distance)} km", color = TextPrimary, fontSize = 14.sp)
                                if (!trip.isDongOrder && (trip.demandFare > 0 || trip.minusDemandFare > 0)) {
                                    val minusStr = if (trip.minusDemandFare > 0) " | -${trip.minusDemandFare} Ks" else ""
                                    Text("Demand: +${trip.demandFare} Ks$minusStr", color = if(trip.minusDemandFare > 0) Color.Red else Color.DarkGray, fontSize = 13.sp)
                                }
                            }
                            val fareText = if (trip.isDongOrder && !runCatching { org.json.JSONObject(trip.fareAuditJson).optBoolean("customerPortalOrder") }.getOrDefault(false)) trip.dongPrice else trip.cost
                            val fareColor = if (trip.isDongOrder) Color(0xFF9C27B0) else Color(0xFF2E7D32)
                            Text(formatKs(fareText), fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                        }
                        if (!trip.isManualTrip) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                            OutlinedButton(onClick = { onViewChat(trip.id) }, modifier = Modifier.fillMaxWidth().height(42.dp), shape = RoundedCornerShape(8.dp)) {
                                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chat", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Private Chat မှတ်တမ်းကြည့်မည်")
                                if (unread > 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier.background(Color.Red, CircleShape).size(18.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(unread.toString(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (tripHistoryLoading) {
                item(key = "trip_history_loading") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            } else if (tripHistoryError != null && tripHistoryHasMore) {
                item(key = "trip_history_error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(tripHistoryError.orEmpty(), color = Color.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { loadOlderTrips() }) {
                            Text("ထပ်ကြိုးစားမည် / Retry")
                        }
                    }
                }
            }
        }
        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
    }
}

