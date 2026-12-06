package com.chris.mingalarpar.ui.screens.sharedscreen

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.content.Context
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
import androidx.compose.material.icons.filled.LocationOn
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
import com.chris.mingalarpar.models.*
import com.chris.mingalarpar.ui.theme.*
import com.chris.mingalarpar.utils.*
import com.chris.mingalarpar.ui.components.audio.AudioPlayerRow
import com.chris.mingalarpar.ui.components.dialog.TripReceiptDialog
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*
import com.chris.mingalarpar.ui.components.orders.CreatorOrderLifecyclePanel
import com.chris.mingalarpar.repository.HistoryPagingRepository
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderListScreen(title: String, orders: List<RideOrder>, currentPhone: String, onBack: () -> Unit, onOrderSelected: (RideOrder) -> Unit, onRefresh: () -> Unit) {
    val sortedOrders = remember(orders) { orders.sortedByDescending { it.timestamp } }
    val isFrozenList = title.contains("ice", ignoreCase = true) ||
        title.contains("ရေခဲ") ||
        (sortedOrders.isNotEmpty() && sortedOrders.all { it.iceOrder || it.status == "frozen" })
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = MPBrand.White)
                        Text(
                            text = "${sortedOrders.size} ${if (isFrozenList) "FROZEN" else "ACTIVE"}  •  NEWEST FIRST",
                            color = MPBrand.Gold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MPBrand.White) } },
                actions = { IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh", tint = MPBrand.White) } },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(MPBrand.Background).padding(padding)) {
            if (sortedOrders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = MPBrand.HeroShape,
                        color = MPBrand.White,
                        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider),
                        tonalElevation = 1.dp
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier.size(54.dp).background(MPBrand.SoftBlue, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.LocationOn, null, tint = MPBrand.Blue, modifier = Modifier.size(28.dp))
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(com.chris.mingalarpar.utils.AppText.t("No orders yet.", "အော်ဒါ မရှိသေးပါ"), color = MPBrand.Navy, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                            Spacer(Modifier.height(4.dp))
                            Text(com.chris.mingalarpar.utils.AppText.t("New orders will appear here.", "အော်ဒါ အသစ်ရောက်လာလျှင် ဤနေရာတွင် ပြပါမည်"), color = MPBrand.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(sortedOrders, key = { it.id }) { order -> ActiveOrderCard(order, currentPhone, onOrderSelected) }
            }
        }
    }
}

@Composable
fun ActiveOrderCard(order: RideOrder, currentPhone: String, onClick: (RideOrder) -> Unit) {
    val context = LocalContext.current
    val timeFormat = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val isFrozen = order.iceOrder || order.status == "frozen"
    val accent = if (order.isDongOrder) MPBrand.Dong else MPBrand.Blue
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick(order) },
        shape = MPBrand.CardShape,
        colors = CardDefaults.cardColors(containerColor = MPBrand.White),
        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(accent))
        Column(modifier = Modifier.padding(16.dp)) {
            com.chris.mingalarpar.ui.components.orders.OrderTransferOriginBadge(order)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = (if (isFrozen) MPBrand.Blue else MPBrand.Warning).copy(alpha = .13f),
                    contentColor = if (isFrozen) MPBrand.Blue else MPBrand.Warning,
                    shape = CircleShape
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(if (isFrozen) MPBrand.Blue else MPBrand.Warning, CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Text(if (isFrozen) "FROZEN" else com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order), fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                    }
                }
                Text(timeFormat.format(Date(order.timestamp)), color = MPBrand.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 5.dp).size(10.dp).background(MPBrand.Blue, CircleShape))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("PICKUP", color = MPBrand.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .7.sp)
                    Text(cleanAddressDisplay(order.pickupAddress), fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, lineHeight = 20.sp, color = MPBrand.Navy)
                    if (order.dropoffAddress.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 5.dp).size(8.dp).background(MPBrand.Red, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(com.chris.mingalarpar.utils.AppText.t("DROP-OFF", "ဆုံးမှတ်"), color = MPBrand.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .7.sp)
                                Text(cleanAddressDisplay(order.dropoffAddress), color = MPBrand.Navy, fontSize = 13.sp, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(color = MPBrand.SoftBlue, shape = MPBrand.ChipShape) {
                Text(
                    "Order ID  •  ${OrderDisplayId.forOrder(order)}",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MPBrand.Blue
                )
            }
            if (order.audioBase64.isNotEmpty()) { Spacer(Modifier.height(12.dp)); AudioPlayerRow(order.audioBase64, context) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerOrdersScreen(myPhone: String, allOrders: List<RideOrder>, privateMessages: Map<String, List<ChatMessage>>, currentUserId: String, onBack: () -> Unit, onOrderSelected: (RideOrder) -> Unit, onOpenChat: (String) -> Unit, allTrips: List<TripRecord>, onCancelOrder: (RideOrder) -> Unit) {
    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var olderMyOrders by remember(myPhone) { mutableStateOf(emptyList<RideOrder>()) }
    var orderHistoryCursor by remember(myPhone) { mutableStateOf<String?>(null) }
    var orderHistoryHasMore by remember(myPhone) { mutableStateOf(true) }
    var orderHistoryLoading by remember(myPhone) { mutableStateOf(false) }
    var orderHistoryError by remember(myPhone) { mutableStateOf<String?>(null) }

    val baseMyOrders = remember(allOrders, myPhone) {
        allOrders
            .filter { it.createdBy == myPhone && !it.iceOrder && it.status != "frozen" }
            .sortedByDescending { it.timestamp }
    }
    val myOrders = remember(baseMyOrders, olderMyOrders) {
        (baseMyOrders + olderMyOrders)
            .filter { !it.iceOrder && it.status != "frozen" }
            .distinctBy { it.id }
            .sortedByDescending { it.timestamp }
    }
    val tripsById = remember(allTrips) { allTrips.associateBy { it.id } }

    fun loadOlderMyOrders() {
        if (orderHistoryLoading || !orderHistoryHasMore) return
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
            }.onFailure { error ->
                orderHistoryError = error.message?.takeIf { it.isNotBlank() }
                    ?: AppText.t("Unable to load older orders.", "ယခင်အော်ဒါများ ထပ်ဖတ်၍မရပါ။")
            }
            orderHistoryLoading = false
        }
    }

    LaunchedEffect(myPhone) {
        if (baseMyOrders.isEmpty()) loadOlderMyOrders()
    }

    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var cancelOrderCandidate by remember { mutableStateOf<RideOrder?>(null) }
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE) }
    val dateTimeFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
    val currentRole = remember(prefs) { prefs.getString("USER_ROLE", "").orEmpty() }
    val snackbarHostState = remember { SnackbarHostState() }
    var previousOrders by remember(myPhone) { mutableStateOf(allOrders.filter { it.createdBy == myPhone }) }
    var driverProfiles by remember { mutableStateOf(mapOf<String, DriverProfile>()) }

    LaunchedEffect(myOrders) {
        val acceptedPhones = myOrders.mapNotNull { it.acceptedBy.takeIf { phone -> phone.isNotEmpty() } }.distinct()
        val missingPhones = acceptedPhones.filter { !driverProfiles.containsKey(it) }

        if (missingPhones.isNotEmpty()) {
            val fetched = runCatching {
                withContext(Dispatchers.IO) {
                    val found = mutableMapOf<String, DriverProfile>()
                    missingPhones.chunked(50).forEach { chunk ->
                        val results = AppwriteClient.databases.listDocuments(
                            AppwriteClient.DATABASE_ID,
                            AppwriteClient.COL_DRIVERS,
                            listOf(
                                Query.equal("phone", chunk),
                                Query.limit(chunk.size.coerceAtLeast(1)),
                                Query.select(listOf("phone", "name", "carNo"))
                            )
                        )
                        results.documents.forEach { doc ->
                            val driverPhone = doc.data["phone"] as? String ?: ""
                            if (driverPhone.isNotBlank()) {
                                found[driverPhone] = DriverProfile(
                                    phone = driverPhone,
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
                    found
                }
            }.getOrNull()
            if (!fetched.isNullOrEmpty()) {
                driverProfiles = driverProfiles + fetched
            }
        }
    }

    LaunchedEffect(allOrders, myPhone) {
        val mineNow = allOrders.filter { it.createdBy == myPhone }
        if (previousOrders.isNotEmpty()) {
            val previousById = previousOrders.associateBy { it.id }
            mineNow.forEach { newOrder ->
                val oldOrder = previousById[newOrder.id]
                if (oldOrder != null) {
                    if (oldOrder.status == "pending" && newOrder.status == "accepted") launch { snackbarHostState.showSnackbar(com.chris.mingalarpar.utils.AppText.t("🎉 Your order was accepted by ${newOrder.acceptedByName} (ID: ${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(newOrder.acceptedById)}).", "🎉 သင့်အော်ဒါကို ${newOrder.acceptedByName} (ID: ${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(newOrder.acceptedById)}) မှ လက်ခံသွားပါပြီ။"), duration = SnackbarDuration.Short) }
                    else if (oldOrder.status != "cancelled" && newOrder.status == "cancelled") launch { snackbarHostState.showSnackbar(com.chris.mingalarpar.utils.AppText.t("⚠️ Your order was cancelled.", "⚠️ သင့်အော်ဒါ ပယ်ဖျက်ခံလိုက်ရပါသည်။"), duration = SnackbarDuration.Short) }
                    else if (oldOrder.status != "frozen" && newOrder.status == "frozen") launch { snackbarHostState.showSnackbar(com.chris.mingalarpar.utils.AppText.t("❄️ Your order was frozen.", "❄️ သင့်အော်ဒါ ရေခဲသို့ ရွှေ့လိုက်ပါပြီ။"), duration = SnackbarDuration.Short) }
                }
            }
        }
        previousOrders = mineNow
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(com.chris.mingalarpar.utils.AppText.t("Your Orders", "သင့် Order များ"), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = MPBrand.White)
                        Text("${myOrders.size} TRIPS  •  ORDER HISTORY", color = MPBrand.Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) } },
                actions = {
                    IconButton(onClick = {
                        olderMyOrders = emptyList()
                        orderHistoryCursor = null
                        orderHistoryHasMore = true
                        orderHistoryError = null
                        AppSyncCoordinator.requestFullRefresh("CUSTOMER_ORDERS_REFRESH", reconnectRealtime = false)
                        loadOlderMyOrders()
                    }) {
                        Icon(Icons.Default.Refresh, AppText.t("Refresh", "ပြန်လည်စစ်ဆေးမည်"), tint = MPBrand.White)
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).background(MPBrand.Background)) {
            if (myOrders.isEmpty() && !orderHistoryLoading && orderHistoryError == null) {
                item { Text("သင် တင်ထားသော Order မရှိသေးပါ။", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray, fontSize = 16.sp) }
            } else {
                item { Spacer(modifier = Modifier.height(8.dp)) }
                itemsIndexed(myOrders, key = { _, order -> order.id }) { index, order ->
                    if (index >= myOrders.lastIndex - 2 && orderHistoryHasMore && !orderHistoryLoading && orderHistoryError == null) {
                        LaunchedEffect(myOrders.size, orderHistoryCursor) { loadOlderMyOrders() }
                    }
                    val trip = tripsById[order.id]
                    val unread = (privateMessages[order.id] ?: emptyList()).count {
                        !it.type.trim().equals("chat_bell", ignoreCase = true) &&
                            it.senderId != currentUserId &&
                            it.timestamp > prefs.getLong("LAST_SEEN_PRIVATE_${order.id}", 0)
                    }
                    val isCompletedOrCancelled = order.status == "completed" || order.status == "cancelled"

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            CreatorOrderLifecyclePanel(order)
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            shape = MPBrand.CardShape,
                            colors = CardDefaults.cardColors(containerColor = if (isCompletedOrCancelled) MPBrand.SurfaceSoft else MPBrand.White),
                            border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider),
                            elevation = CardDefaults.cardElevation(if (isCompletedOrCancelled) 0.dp else 3.dp)
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .background(if (order.isDongOrder) MPBrand.Dong else MPBrand.Blue)
                            )
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                    Text(dateTimeFormat.format(Date(order.timestamp)), color = MPBrand.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                                val badgeText = if (order.isDongOrder) "ဒုံး Order" else "App Order"
                                val badgeColor = if (order.isDongOrder) MPBrand.Dong else MPBrand.Navy
                                val badgeTextColor = if (order.isDongOrder) MPBrand.Navy else MPBrand.White
                                Text(badgeText, color = badgeTextColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, CircleShape).padding(horizontal = 10.dp, vertical = 5.dp))
                            }
                            Spacer(Modifier.height(12.dp))

                            // Transferred orders keep the
                            // normal status rows instead of falling through to the wire value.
                            val transferWireStatus = order.transferStatus.ifBlank { order.status }.trim().lowercase()
                            val isTransferOrder = order.transferId.isNotBlank() || order.transferStatus.isNotBlank() ||
                                transferWireStatus in setOf("transferred", "transferring", "pending_transfer")
                            val statusText = if (com.taxi.core.ui.components.orders.TransferOrderUiPolicy.isTransfer(order)) "Order Transferred • " + com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order) else when {
                                order.status == "pending" -> "စောင့်ဆိုင်းဆဲ"
                                order.status == "accepted" -> "လက်ခံပြီး"
                                order.status == "transferred" || order.status == "transferring" || isTransferOrder ->
                                    com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.status(transferWireStatus)
                                order.status == "in_progress" && !order.distanceOver100m -> "ရောက်ရှိစောင့်ဆိုင်း"
                                order.status == "in_progress" && order.distanceOver100m -> "ထွက်ခွာနေပြီ"
                                order.status == "completed" -> "ပြီးဆုံးပြီ"
                                order.status == "cancelled" -> "ဖျက်သိမ်းပြီး"
                                else -> order.status
                            }
                            val statusColor = when {
                                order.status == "pending" -> MPBrand.Warning
                                order.status == "accepted" -> MPBrand.Blue
                                order.status == "transferred" || order.status == "transferring" || isTransferOrder -> MPBrand.Blue
                                order.status == "in_progress" && !order.distanceOver100m -> MPBrand.Gold
                                order.status == "in_progress" && order.distanceOver100m -> MPBrand.Blue
                                order.status == "completed" -> MPBrand.Success
                                order.status == "cancelled" -> MPBrand.Danger
                                else -> MPBrand.Muted
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(8.dp).background(statusColor, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text(com.chris.mingalarpar.utils.AppText.t("Status: $statusText", "အခြေအနေ: $statusText"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = statusColor)
                            }
                            // Keep the transfer line that
                            // was already correct, then the normal status rows follow below.
                            if (isTransferOrder) {
                                val transferDestination = com.chris.mingalarpar.ui.components.orders
                                    .OrderTransferPresentation.tenant(order.transferDestination)
                                Text(
                                    "Order Transfer → ${transferDestination.ifBlank { "လွှဲပို့ထားသည်" }}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = MPBrand.Blue
                                )
                            }
                            Spacer(Modifier.height(8.dp))

                            val driverProf = driverProfiles[order.acceptedBy]
                            val driverNameText = trip?.driverName ?: driverProf?.name ?: order.acceptedByName.ifEmpty { order.acceptedBy }
                            val displayCarNo = trip?.carNo ?: driverProf?.carNo ?: "မသိရသေးပါ"
                            val driverName = if (order.status == "pending" || order.status == "cancelled") "ရှာဖွေနေဆဲ..." else listOfNotNull(
                                driverNameText.takeIf { it.isNotBlank() },
                                com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.acceptedById).takeIf { it.isNotBlank() }?.let { "($it)" }
                            ).joinToString(" ").ifBlank { "ရှာဖွေနေဆဲ..." }

                            Text(com.chris.mingalarpar.utils.AppText.t("Driver: $driverName", "ယာဉ်မောင်း: $driverName"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text(com.chris.mingalarpar.utils.AppText.t("Trip ID: ${OrderDisplayId.forOrder(order)}", "ခရီးစဉ် ID: ${OrderDisplayId.forOrder(order)}"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                            Spacer(Modifier.height(4.dp))
                            val dongText = if (order.isDongOrder) " [ဒုံး Order: ${numberFormat.format(order.dongPrice)}Ks]" else ""
                            Text(com.chris.mingalarpar.utils.AppText.t("Pickup: ${cleanAddressDisplay(order.pickupAddress)}$dongText", "စမှတ်: ${cleanAddressDisplay(order.pickupAddress)}$dongText"), color = TextPrimary, fontSize = 14.sp)
                            val endPointText = if (trip != null && trip.endPoint.isNotEmpty() && trip.endPoint != "ရှာဖွေနေဆဲ...") trip.endPoint else order.dropoffAddress
                            Text(com.chris.mingalarpar.utils.AppText.t("Drop-off: ${cleanAddressDisplay(endPointText.ifEmpty { "Unknown location" })}", "ဆုံးမှတ်: ${cleanAddressDisplay(endPointText.ifEmpty { "အမည်မသိနေရာ" })}"), color = MPBrand.Muted, fontSize = 13.sp)
                            Spacer(Modifier.height(12.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                Column {
                                    Text(com.chris.mingalarpar.utils.AppText.t("Car number: $displayCarNo", "ကားနံပါတ်: $displayCarNo"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                    Text("အကွာအဝေး: ${String.format(Locale.US, "%.2f", trip?.distance ?: 0.0)} km", color = TextPrimary, fontSize = 14.sp)
                                }
                                val fareText = if (order.status == "completed" && trip != null) "${numberFormat.format(trip.cost)} Ks" else if (order.isDongOrder) "${numberFormat.format(order.dongPrice)} Ks" else "- Ks"
                                val fareColor = if (order.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else com.chris.mingalarpar.ui.theme.MPBrand.Success
                                Text(fareText, fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                // A transferred order also
                                // needs chat access (both parties are different companies), so the
                                // button follows the order, not just the local status name.
                                val chatAllowed = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.canOpenChat(order)
                                if (chatAllowed) {
                                    OutlinedButton(onClick = { onOpenChat(order.id) }, modifier = Modifier.weight(1f).height(48.dp), shape = MPBrand.ButtonShape, border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Blue), colors = ButtonDefaults.outlinedButtonColors(contentColor = MPBrand.Blue)) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = com.chris.mingalarpar.utils.AppText.t("Chat", "စကားပြော"), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (order.status == "completed") "Chat မှတ်တမ်း" else com.chris.mingalarpar.utils.AppText.t("Chat", "စကားပြော"), fontSize = 12.sp)
                                        if (unread > 0) {
                                            Spacer(Modifier.width(4.dp))
                                            Box(modifier = Modifier.background(com.chris.mingalarpar.ui.theme.MPBrand.Danger, CircleShape).size(18.dp), contentAlignment = Alignment.Center) {
                                                Text(unread.toString(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }

                                if (order.status == "completed") {
                                    Button(onClick = { if (trip != null) selectedTrip = trip else Toast.makeText(context, "ပြေစာ ရယူနေဆဲဖြစ်ပါသည်", Toast.LENGTH_SHORT).show() }, modifier = Modifier.weight(1f).height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Navy, contentColor = MPBrand.White), shape = MPBrand.ButtonShape) {
                                        Text("ပြေစာ ကြည့်မည်", fontSize = 12.sp)
                                    }
                                } else if (order.status == "cancelled") {
                                    Text("ဤခရီးစဉ်ကို ပယ်ဖျက်ထားပါသည်", color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().weight(1f), textAlign = TextAlign.Center)
                                } else {
                                    val hasArrivalOrDepartureChat =
                                        privateMessages[order.id].orEmpty().any { message ->
                                            message.type.trim().lowercase() in setOf("driver_arrived", "trip_departed")
                                        }
                                    val canCancel = com.chris.mingalarpar.feature.orders.domain.OrderCancellationPolicy.canCancelOrder(
                                        order = order,
                                        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
                                    )
                                    val arrivalLocked = com.chris.mingalarpar.feature.orders.domain.OrderCancellationPolicy.isArrivalOrDepartureLocked(
                                        order = order,
                                        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
                                    )
                                    if (canCancel) {
                                        Button(onClick = { cancelOrderCandidate = order }, modifier = Modifier.weight(1f).height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Danger, contentColor = MPBrand.White), shape = MPBrand.ButtonShape) {
                                            Text(
                                                com.chris.mingalarpar.utils.AppText.t("Cancel Order", "ဖျက်သိမ်းမည်"),
                                                fontSize = 12.sp
                                            )
                                        }
                                    } else if (arrivalLocked) {
                                        Text("ရောက်ရှိစောင့်ဆိုင်း / စတင်ထွက်ခွာပြီးဖြစ်၍ ဖျက်မရတော့ပါ", color = MPBrand.Danger, fontSize = 12.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
            if (orderHistoryLoading) {
                item(key = "orders_loading") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            } else if (orderHistoryError != null) {
                item(key = "orders_error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(orderHistoryError.orEmpty(), color = MPBrand.Danger, fontSize = 13.sp, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { loadOlderMyOrders() }, shape = MPBrand.ButtonShape) {
                            Text("ထပ်ကြိုးစားမည် / Retry")
                        }
                    }
                }
            }
        }
        com.chris.mingalarpar.ui.components.orders.StaffOrderCancellationFlow(
            order = cancelOrderCandidate,
            staffRole = currentRole,
            isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value,
            onDismiss = { cancelOrderCandidate = null }
        )
        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripHistoryScreen(phone: String, allTrips: List<TripRecord>, allOrders: List<RideOrder>, onBack: () -> Unit, onRefresh: () -> Unit, onViewChat: (String) -> Unit) {
    // Trip History is settlement history: TripRecord is authoritative.
    // RideOrder lifecycle rows are intentionally excluded to prevent
    // stale RideOrder + settled TripRecord double cards.
    val historyOrders: List<RideOrder> = emptyList()

    BackHandler { onBack() }
    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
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
            }.onFailure { error ->
                tripHistoryError = error.message?.takeIf { it.isNotBlank() }
                    ?: AppText.t("Unable to load older trips.", "ယခင်ခရီးစဉ်များ ထပ်ဖတ်၍မရပါ။")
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
                title = { Text(com.chris.mingalarpar.utils.AppText.t("Trip History", "ခရီးစဉ် မှတ်တမ်းများ"), fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) } },
                actions = {
                    IconButton(onClick = {
                        olderTrips = emptyList()
                        tripHistoryCursor = null
                        tripHistoryHasMore = true
                        tripHistoryError = null
                        onRefresh()
                    }) { Icon(Icons.Default.Refresh, "Refresh", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding).padding(horizontal = 16.dp)) {
            item { Spacer(Modifier.height(16.dp)) }
            if (myTrips.isEmpty() && !tripHistoryLoading && tripHistoryError == null) {
                item { Text(com.chris.mingalarpar.utils.AppText.t("No records yet.", "မှတ်တမ်း မရှိသေးပါ"), modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray) }
            }
            itemsIndexed(myTrips, key = { _, trip -> trip.id }) { index, trip ->
                if (index >= myTrips.lastIndex - 2 && tripHistoryHasMore && !tripHistoryLoading && tripHistoryError == null) {
                    LaunchedEffect(myTrips.size, tripHistoryCursor) { loadOlderTrips() }
                }
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { selectedTrip = trip }, shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape, colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp),
    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                            Text(trip.date, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            val badgeText = if (trip.isDongOrder) "ဒုံး Order" else if (trip.isManualTrip) "လက်တား Order" else "App Order"
                            val badgeColor = if (trip.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else if (trip.isManualTrip) com.chris.mingalarpar.ui.theme.MPBrand.Danger else Color(0xFF0A0A0A)
                            Text(badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(com.chris.mingalarpar.utils.AppText.t("Driver: ${trip.driverName} (${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(trip.driverId.ifEmpty { trip.driverPhone })})", "ယာဉ်မောင်း: ${trip.driverName} (${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(trip.driverId.ifEmpty { trip.driverPhone })})"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                        Spacer(Modifier.height(4.dp))

                        Text(com.chris.mingalarpar.utils.AppText.t("Trip ID: ${OrderDisplayId.forTrip(trip)}", "ခရီးစဉ် ID: ${OrderDisplayId.forTrip(trip)}"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                        Spacer(Modifier.height(4.dp))

                        Text(com.chris.mingalarpar.utils.AppText.t("Pickup: ${cleanAddressDisplay(trip.startPoint)}", "စမှတ်: ${cleanAddressDisplay(trip.startPoint)}"), color = TextPrimary, fontSize = 14.sp)
                        Text(com.chris.mingalarpar.utils.AppText.t("Drop-off: ${cleanAddressDisplay(trip.endPoint)}", "ဆုံးမှတ်: ${cleanAddressDisplay(trip.endPoint)}"), color = Color.Gray, fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                            Column {
                                Text(com.chris.mingalarpar.utils.AppText.t("Car number: ${trip.carNo}", "ကားနံပါတ်: ${trip.carNo}"), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                Text(com.chris.mingalarpar.utils.AppText.t("Distance: ${String.format(Locale.US, "%.2f", trip.distance)} km", "အကွာအဝေး: ${String.format(Locale.US, "%.2f", trip.distance)} ကီလိုမီတာ"), color = TextPrimary, fontSize = 14.sp)
                                if (!trip.isDongOrder && (trip.demandFare > 0 || trip.minusDemandFare > 0)) {
                                    val minusStr = if (trip.minusDemandFare > 0) " | -${numberFormat.format(trip.minusDemandFare)} Ks" else ""
                                    Text("Demand: +${numberFormat.format(trip.demandFare)} Ks$minusStr", color = if(trip.minusDemandFare > 0) com.chris.mingalarpar.ui.theme.MPBrand.Danger else Color.DarkGray, fontSize = 13.sp)
                                }
                            }
                            val fareText = if (trip.isDongOrder) trip.dongPrice else trip.cost
                            val fareColor = if (trip.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else com.chris.mingalarpar.ui.theme.MPBrand.Success
                            Text("${numberFormat.format(fareText)} Ks", fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                        }
                        if (!trip.isManualTrip) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                            OutlinedButton(onClick = { onViewChat(trip.id) }, modifier = Modifier.fillMaxWidth().height(42.dp), shape = RoundedCornerShape(12.dp)) {
                                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = com.chris.mingalarpar.utils.AppText.t("Chat", "စကားပြော"), modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(com.chris.mingalarpar.utils.AppText.t("View Chat History", "Private Chat မှတ်တမ်းကြည့်မည်"))
                            }
                        }
                    }
                }
            }
            if (tripHistoryLoading) {
                item(key = "trips_loading") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            } else if (tripHistoryError != null) {
                item(key = "trips_error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(tripHistoryError.orEmpty(), color = MPBrand.Danger, fontSize = 13.sp, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { loadOlderTrips() }, shape = MPBrand.ButtonShape) {
                            Text("ထပ်ကြိုးစားမည် / Retry")
                        }
                    }
                }
            }
        }
        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
    }
}

