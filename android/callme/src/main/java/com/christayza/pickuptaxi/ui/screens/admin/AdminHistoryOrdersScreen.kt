package com.christayza.pickuptaxi.ui.screens.admin

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.feature.orders.domain.OrderCancellationPolicy

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.automirrored.filled.Chat

import androidx.compose.material.icons.automirrored.filled.Sort

import android.content.Context
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.christayza.pickuptaxi.ui.components.dialog.TripReceiptDialog
import com.christayza.pickuptaxi.ui.components.orders.StaffOrderCancellationFlow
import com.christayza.pickuptaxi.ui.screens.sharedscreen.HistoryChatViewerScreen
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.cleanAddressDisplay
import com.christayza.pickuptaxi.utils.formatKs
import com.christayza.pickuptaxi.ui.screens.sharedscreen.filterHistoryRecords
import com.christayza.pickuptaxi.ui.screens.sharedscreen.mergeHistoryRecordsWithoutCompletedOrderDuplicates
import com.christayza.pickuptaxi.repository.HistoryPagingRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminHistoryOrdersScreen(
    orders: List<RideOrder>,
    trips: List<TripRecord>,
    currentRole: String = "",
    onBack: () -> Unit,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE) }
    val isEnglishMode by remember { mutableStateOf(prefs.getBoolean("IS_ENGLISH_MODE", false)) }
    val sdfDate = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }

    BackHandler { onBack() }
    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var orderToCancel by remember { mutableStateOf<RideOrder?>(null) }
    var viewChatOrderId by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf("TimeDesc") }
    var sortExpanded by remember { mutableStateOf(false) }

    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var olderOrders by remember { mutableStateOf(emptyList<RideOrder>()) }
    var olderTrips by remember { mutableStateOf(emptyList<TripRecord>()) }
    var orderCursor by remember { mutableStateOf<String?>(null) }
    var tripCursor by remember { mutableStateOf<String?>(null) }
    var ordersHaveMore by remember { mutableStateOf(true) }
    var tripsHaveMore by remember { mutableStateOf(true) }
    var loadingOlder by remember { mutableStateOf(false) }
    var pagingError by remember { mutableStateOf<String?>(null) }

    val mergedOrders = remember(orders, olderOrders) {
        (orders + olderOrders).distinctBy { it.id }.sortedByDescending { it.timestamp }
    }
    var arrivedOrderIds by remember { mutableStateOf(setOf<String>()) }
    val activeAcceptedOrderIds = remember(mergedOrders) {
        mergedOrders.filter {
            !it.isManualTrip &&
                (it.acceptedById.isNotBlank() || it.acceptedBy.isNotBlank()) &&
                OrderCancellationPolicy.canCancelOrder(it)
        }.map { it.id }.sorted()
    }
    LaunchedEffect(activeAcceptedOrderIds) {
        val pending = activeAcceptedOrderIds.filter { it !in arrivedOrderIds }
        if (pending.isEmpty()) return@LaunchedEffect
        val newlyArrived = mutableSetOf<String>()
        pending.chunked(50).forEach { chunk ->
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.christayza.pickuptaxi.utils.AppwriteClient.databases.listDocuments(
                        databaseId = com.christayza.pickuptaxi.utils.AppwriteClient.DATABASE_ID,
                        collectionId = com.christayza.pickuptaxi.utils.AppwriteClient.COL_CHATS,
                        queries = listOf(
                            io.appwrite.Query.equal("channelId", chunk),
                            io.appwrite.Query.equal("type", listOf("driver_arrived", "trip_departed")),
                            io.appwrite.Query.limit(100)
                        )
                    ).documents
                }
            }.getOrDefault(emptyList()).forEach { doc ->
                val channelId = (doc.data["channelId"] as? String).orEmpty()
                if (channelId.isNotBlank()) newlyArrived.add(channelId)
            }
        }
        if (newlyArrived.isNotEmpty()) {
            arrivedOrderIds = arrivedOrderIds + newlyArrived
        }
    }
    val mergedTrips = remember(trips, olderTrips) {
        (trips + olderTrips).distinctBy { it.id }.sortedByDescending { it.timestamp }
    }
    val mergedHistory = remember(mergedOrders, mergedTrips) {
        mergeHistoryRecordsWithoutCompletedOrderDuplicates(mergedOrders, mergedTrips)
    }

    suspend fun loadOlderHistoryPage() {
        if (loadingOlder || (!ordersHaveMore && !tripsHaveMore)) return
        loadingOlder = true
        pagingError = null
        try {
            var anyError = false
            if (ordersHaveMore) {
                val oldestOrder = mergedOrders.minByOrNull { it.timestamp }
                runCatching {
                    HistoryPagingRepository.loadOrdersPage(
                        afterDocumentId = orderCursor ?: oldestOrder?.id,
                        beforeTimestamp = oldestOrder?.timestamp
                    )
                }.onSuccess { page ->
                    olderOrders = (olderOrders + page.items).distinctBy { it.id }
                    orderCursor = page.nextCursorDocumentId
                    ordersHaveMore = page.hasMore && page.nextCursorDocumentId != null
                }.onFailure {
                    anyError = true
                }
            }

            if (tripsHaveMore) {
                val oldestTrip = mergedTrips.minByOrNull { it.timestamp }
                runCatching {
                    HistoryPagingRepository.loadTripsPage(
                        afterDocumentId = tripCursor ?: oldestTrip?.id,
                        beforeTimestamp = oldestTrip?.timestamp
                    )
                }.onSuccess { page ->
                    olderTrips = (olderTrips + page.items).distinctBy { it.id }
                    tripCursor = page.nextCursorDocumentId
                    tripsHaveMore = page.hasMore && page.nextCursorDocumentId != null
                }.onFailure {
                    anyError = true
                }
            }
            if (anyError) {
                pagingError = if (isEnglishMode) "Failed to load more records." else "မှတ်တမ်းအဟောင်းများ ထပ်ယူမရပါ။"
            }
        } finally {
            loadingOlder = false
        }
    }

    fun requestOlderHistory() {
        if (loadingOlder || (!ordersHaveMore && !tripsHaveMore)) return
        historyScope.launch { loadOlderHistoryPage() }
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) return@LaunchedEffect
        delay(350)
        repeat(4) {
            if (filterHistoryRecords(mergedHistory, searchQuery).isNotEmpty()) return@LaunchedEffect
            if (!ordersHaveMore && !tripsHaveMore) return@LaunchedEffect
            loadOlderHistoryPage()
            if (pagingError != null) return@LaunchedEffect
        }
    }

    if (viewChatOrderId != null) {
        BackHandler { viewChatOrderId = null }

        val extendedOrders = remember(mergedOrders, mergedTrips) {
            val existingIds = mergedOrders.map { it.id }.toSet()
            val tripsAsOrders = mergedTrips.filter { it.id !in existingIds }.map { trip ->
                RideOrder(
                    id = trip.id, customerName = "", customerPhone = "N/A (Archived)",
                    pickupAddress = trip.startPoint, dropoffAddress = trip.endPoint, mapLink = "", audioBase64 = "",
                    pickupLat = trip.startLat, pickupLng = trip.startLng, status = "completed",
                    acceptedBy = trip.driverPhone, acceptedByName = trip.driverName, createdBy = "N/A",
                    creatorId = "", creatorName = "", acceptedById = trip.driverId, iceOrder = false,
                    cost = trip.cost, timestamp = trip.timestamp, isManualTrip = trip.isManualTrip,
                    visibleOrderId = trip.visibleOrderId.ifEmpty { trip.id.takeLast(4).uppercase(Locale.ROOT) },
                    isDongOrder = trip.isDongOrder, dongPrice = trip.dongPrice, distanceOver100m = true,
                    excludedDriverIds = emptyList(), serviceFee = trip.serviceFee, isAdminOrder = trip.isAdminOrder,
                    carNo = trip.carNo, appCommission = trip.appCommission, adminOrderCommission = trip.adminOrderCommission,
                    domeFee = trip.domeFee, customServiceFee = trip.customServiceFee,
                    orderDisplayIdV2 = trip.orderDisplayIdV2,
                    orderIdSchemeVersion = trip.orderIdSchemeVersion
                )
            }
            mergedOrders + tripsAsOrders
        }

        HistoryChatViewerScreen(
            orderId = viewChatOrderId!!,
            allOrders = extendedOrders,
            currentRole = currentRole,
            onBack = { viewChatOrderId = null }
        )
        return
    }

    val combinedList = remember(mergedHistory, sortOption, searchQuery) {
        val matchedItems = filterHistoryRecords(mergedHistory, searchQuery)

        matchedItems.sortedWith(Comparator { a, b ->
            when (sortOption) {
                "TimeDesc" -> {
                    val tA = if (a is RideOrder) a.timestamp else (a as TripRecord).timestamp
                    val tB = if (b is RideOrder) b.timestamp else (b as TripRecord).timestamp
                    tB.compareTo(tA)
                }
                "TimeAsc" -> {
                    val tA = if (a is RideOrder) a.timestamp else (a as TripRecord).timestamp
                    val tB = if (b is RideOrder) b.timestamp else (b as TripRecord).timestamp
                    tA.compareTo(tB)
                }
                "FareDesc" -> {
                    val costA = if (a is RideOrder) { if(a.isDongOrder) a.dongPrice else a.cost } else { val t = a as TripRecord; if(t.isDongOrder) t.dongPrice else t.cost }
                    val costB = if (b is RideOrder) { if(b.isDongOrder) b.dongPrice else b.cost } else { val t = b as TripRecord; if(t.isDongOrder) t.dongPrice else t.cost }
                    costB.compareTo(costA)
                }
                "Status" -> {
                    val stA = if (a is RideOrder) a.status else "completed"
                    val stB = if (b is RideOrder) b.status else "completed"
                    stA.compareTo(stB)
                }
                "OrderType" -> {
                    val typeA = if (a is RideOrder) {
                        if (a.isManualTrip || OrderDisplayId.forOrder(a).startsWith("Man-", ignoreCase = true)) "3_Manual"
                        else if(a.isDongOrder) "1_Dong" else "2_App"
                    } else { val t = a as TripRecord
                    if(t.isManualTrip || OrderDisplayId.forTrip(t).startsWith("Man-", ignoreCase = true)) "3_Manual"
                    else if(t.isDongOrder) "1_Dong" else "2_App" }
                    val typeB = if (b is RideOrder) {
                        if (b.isManualTrip || OrderDisplayId.forOrder(b).startsWith("Man-", ignoreCase = true)) "3_Manual"
                        else if(b.isDongOrder) "1_Dong" else "2_App"
                    } else { val t = b as TripRecord
                    if(t.isManualTrip || OrderDisplayId.forTrip(t).startsWith("Man-", ignoreCase = true)) "3_Manual"
                    else if(t.isDongOrder) "1_Dong" else "2_App" }
                    typeA.compareTo(typeB)
                }
                else -> {
                    val tA = if (a is RideOrder) a.timestamp else (a as TripRecord).timestamp
                    val tB = if (b is RideOrder) b.timestamp else (b as TripRecord).timestamp
                    tB.compareTo(tA)
                }
            }
        })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if(isEnglishMode) "History Orders" else "History Orders", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                actions = {
                    IconButton(onClick = {
                        olderOrders = emptyList()
                        olderTrips = emptyList()
                        orderCursor = null
                        tripCursor = null
                        ordersHaveMore = true
                        tripsHaveMore = true
                        pagingError = null
                        onRefresh()
                    }) { Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding).padding(horizontal = 16.dp)) {
            item {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        placeholder = { Text(if(isEnglishMode) "Search ID, Name, Phone..." else "ID, အမည်, ဖုန်း ဖြင့်ရှာရန်...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear")
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PrimaryColor,
                            unfocusedBorderColor = Color.LightGray,
                            focusedContainerColor = SurfaceColor,
                            unfocusedContainerColor = SurfaceColor
                        )
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Box {
                            OutlinedButton(onClick = { sortExpanded = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(when(sortOption) {
                                    "TimeDesc" -> if(isEnglishMode) "Time (Newest)" else "အချိန် (အသစ်ဆုံး)"
                                    "TimeAsc" -> if(isEnglishMode) "Time (Oldest)" else "အချိန် (အဟောင်းဆုံး)"
                                    "FareDesc" -> if(isEnglishMode) "Highest Fare" else "ဈေးအများဆုံး"
                                    "OrderType" -> if(isEnglishMode) "Order Type" else "အော်ဒါ အမျိုးအစား"
                                    "Status" -> if(isEnglishMode) "Status" else "အခြေအနေ (Status)"
                                    else -> "Sort"
                                })
                            }
                            DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                                DropdownMenuItem(text = { Text(if(isEnglishMode) "Time (Newest)" else "အချိန် (အသစ်ဆုံး)") }, onClick = { sortOption = "TimeDesc"; sortExpanded = false })
                                DropdownMenuItem(text = { Text(if(isEnglishMode) "Time (Oldest)" else "အချိန် (အဟောင်းဆုံး)") }, onClick = { sortOption = "TimeAsc"; sortExpanded = false })
                                DropdownMenuItem(text = { Text(if(isEnglishMode) "Highest Fare" else "ဈေးအများဆုံး") }, onClick = { sortOption = "FareDesc"; sortExpanded = false })
                                DropdownMenuItem(text = { Text(if(isEnglishMode) "Order Type" else "အော်ဒါ အမျိုးအစား (Type)") }, onClick = { sortOption = "OrderType"; sortExpanded = false })
                                DropdownMenuItem(text = { Text(if(isEnglishMode) "Status" else "အခြေအနေ (Status)") }, onClick = { sortOption = "Status"; sortExpanded = false })
                            }
                        }
                    }
                }
            }

            if (combinedList.isEmpty()) {
                item { Text(if(isEnglishMode) "No records found" else "ရှာဖွေမှုရလဒ် မရှိပါ", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray) }
            } else {
                itemsIndexed(
                    items = combinedList,
                    key = { _, item ->
                        when (item) {
                            is RideOrder -> "order:${item.id}"
                            is TripRecord -> "trip:${item.id}"
                            else -> item.hashCode()
                        }
                    }
                ) { index, item ->
                    if (index >= combinedList.lastIndex - 3 && (ordersHaveMore || tripsHaveMore) && !loadingOlder && pagingError == null) {
                        LaunchedEffect(combinedList.size, orderCursor, tripCursor) { requestOlderHistory() }
                    }
                    if (item is RideOrder) {
                        val order = item
                        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                    Text(text = sdfDate.format(Date(order.timestamp)), color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                                    val badgeText =
                                        if (order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))
                                            "လက်တား Order"
                                        else if (order.isDongOrder) "ဒုံး Order"
                                        else "App Order"
                                    val badgeColor =
                                        if (order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))
                                            Color.Red
                                        else if (order.isDongOrder) Color(0xFF9C27B0)
                                        else Color(0xFF0A0A0A)
                                    Text(text = badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                }
                                Spacer(Modifier.height(12.dp))
                                val driverName = if (order.status == "pending") "ရှာဖွေနေဆဲ..." else "${order.acceptedByName.ifEmpty { order.acceptedBy }} (${order.acceptedById})"
                                Text("${if(isEnglishMode) "Driver" else "ယာဉ်မောင်း"}: $driverName", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Order ID" else "ခရီးစဉ် ID"}: ${OrderDisplayId.forOrder(order)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Pickup" else "စမှတ်"}: ${cleanAddressDisplay(order.pickupAddress)}", color = TextPrimary, fontSize = 14.sp)
                                val endPointText = if (order.dropoffAddress.isNotEmpty() && order.dropoffAddress != "အမည်မသိနေရာ") order.dropoffAddress else "အမည်မသိနေရာ"
                                Text("${if(isEnglishMode) "Dropoff" else "ဆုံးမှတ်"}: ${cleanAddressDisplay(endPointText)}", color = Color.Gray, fontSize = 13.sp)
                                Spacer(Modifier.height(12.dp))

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                    Column {
                                        Text("${if(isEnglishMode) "Car No" else "ကားနံပါတ်"}: ${order.carNo.ifBlank { "N/A" }}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                        Text("${if(isEnglishMode) "Distance" else "အကွာအဝေး"}: —", color = TextPrimary, fontSize = 14.sp)

                                        if (order.status == "cancelled") {
                                            Spacer(Modifier.height(6.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(if(isEnglishMode) "Cancelled" else "ဖျက်သိမ်းပြီး", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(Color.Red, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                                Spacer(Modifier.width(8.dp))
                                            }
                                        }
                                    }
                                    val fareText = if (order.isDongOrder) order.dongPrice else order.cost
                                    val fareStr = if (fareText > 0) formatKs(fareText) else "- Ks"
                                    val fareColor = if (order.isDongOrder) Color(0xFF9C27B0) else Color(0xFF2E7D32)
                                    Text(fareStr, fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                                HistoryRepeatButton(
                                    order = order,
                                    onRepeated = onRefresh,
                                    modifier = Modifier.fillMaxWidth().height(42.dp)
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!(order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))) {
                                    OutlinedButton(onClick = { viewChatOrderId = order.id }, modifier = Modifier.weight(1f).height(42.dp), shape = RoundedCornerShape(8.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chat", modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if(isEnglishMode) "View Chat" else "Chat ကြည့်မည်", fontSize = 12.sp)
                                    }
                                    }

                                    val canCancel = OrderCancellationPolicy.canStaffSwipeCancel(
                                        role = currentRole,
                                        order = order,
                                        hasArrivalOrDepartureChat = order.id in arrivedOrderIds
                                    )
                                    if (canCancel) {
                                        Button(onClick = { orderToCancel = order }, modifier = Modifier.weight(1f).height(42.dp), colors = ButtonDefaults.buttonColors(containerColor = Color.Red), shape = RoundedCornerShape(8.dp)) {
                                            Text(if(isEnglishMode) "Cancel Order" else "ဖျက်သိမ်းမည်", color = Color.White, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (item is TripRecord) {
                        val trip = item
                        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { selectedTrip = trip }, shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                    Text(trip.date, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                                    val badgeText =
                                        if (trip.isManualTrip || OrderDisplayId.forTrip(trip).startsWith("Man-", ignoreCase = true))
                                            "လက်တား Order"
                                        else if (trip.isDongOrder) "ဒုံး Order"
                                        else "App Order"
                                    val badgeColor =
                                        if (trip.isManualTrip || OrderDisplayId.forTrip(trip).startsWith("Man-", ignoreCase = true))
                                            Color.Red
                                        else if (trip.isDongOrder) Color(0xFF9C27B0)
                                        else Color(0xFF0A0A0A)
                                    Text(badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                }
                                Spacer(Modifier.height(12.dp))
                                Text("${if(isEnglishMode) "Driver" else "ယာဉ်မောင်း"}: ${trip.driverName} (${trip.driverId.ifEmpty { trip.driverPhone }})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Trip ID" else "ခရီးစဉ် ID"}: ${OrderDisplayId.forTrip(trip)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Pickup" else "စမှတ်"}: ${cleanAddressDisplay(trip.startPoint)}", color = TextPrimary, fontSize = 14.sp)
                                Text("${if(isEnglishMode) "Dropoff" else "ဆုံးမှတ်"}: ${cleanAddressDisplay(trip.endPoint)}", color = Color.Gray, fontSize = 13.sp)
                                Spacer(Modifier.height(12.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                    Column {
                                        Text("${if(isEnglishMode) "Car No" else "ကားနံပါတ်"}: ${trip.carNo}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                        Text("${if(isEnglishMode) "Distance" else "အကွာအဝေး"}: ${String.format("%.2f", trip.distance)} km", color = TextPrimary, fontSize = 14.sp)
                                        if (!trip.isDongOrder && (trip.demandFare > 0 || trip.minusDemandFare > 0)) {
                                            val minusStr = if (trip.minusDemandFare > 0) " | -${trip.minusDemandFare} Ks" else ""
                                            Text("Demand: +${trip.demandFare} Ks$minusStr", color = if(trip.minusDemandFare > 0) Color.Red else Color.DarkGray, fontSize = 13.sp)
                                        }
                                    }
                                    val fareText = if (trip.isDongOrder) trip.dongPrice else trip.cost
                                    val fareColor = if (trip.isDongOrder) Color(0xFF9C27B0) else Color(0xFF2E7D32)
                                    Text(formatKs(fareText), fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                                }
                                if (!(trip.isManualTrip || OrderDisplayId.forTrip(trip).startsWith("Man-", ignoreCase = true))) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                                    OutlinedButton(onClick = { viewChatOrderId = trip.id }, modifier = Modifier.fillMaxWidth().height(42.dp), shape = RoundedCornerShape(8.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chat", modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(if(isEnglishMode) "View Chat History" else "Private Chat မှတ်တမ်းကြည့်မည်")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (loadingOlder) {
                item(key = "loading_older") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            } else if (pagingError != null && (ordersHaveMore || tripsHaveMore)) {
                item(key = "paging_error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(pagingError.orEmpty(), color = Color.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { requestOlderHistory() }) {
                            Text(if (isEnglishMode) "Retry" else "ထပ်ကြိုးစားမည် / Retry")
                        }
                    }
                }
            }
        }
        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
        StaffOrderCancellationFlow(
            order = orderToCancel,
            staffRole = currentRole,
            isEnglishMode = isEnglishMode,
            onDismiss = { orderToCancel = null },
            onCompleted = onRefresh
        )
    }
}

@androidx.compose.runtime.Composable
private fun HistoryRepeatButton(
    order: com.taxi.core.models.RideOrder,
    onRepeated: () -> Unit,
    modifier: androidx.compose.ui.Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var busy by androidx.compose.runtime.remember(order.id, order.alertExpiresAt) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    var nowMs by androidx.compose.runtime.remember(order.id, order.alertExpiresAt) {
        androidx.compose.runtime.mutableStateOf(System.currentTimeMillis())
    }
    val initialReadyAt = if (order.timestamp > 0L) order.timestamp + 120_000L else 0L
    val repeatReadyAt = maxOf(initialReadyAt, order.alertExpiresAt.coerceAtLeast(0L))

    androidx.compose.runtime.LaunchedEffect(order.id, repeatReadyAt) {
        while (System.currentTimeMillis() < repeatReadyAt) {
            val remaining = repeatReadyAt - System.currentTimeMillis()
            kotlinx.coroutines.delay(remaining.coerceIn(250L, 60_000L))
            nowMs = System.currentTimeMillis()
        }
        nowMs = System.currentTimeMillis()
    }

    val repeatEligible =
        order.status.equals("pending", ignoreCase = true) &&
            !order.isManualTrip &&
            !order.iceOrder &&
            !order.isLocked &&
            nowMs >= repeatReadyAt

    if (!repeatEligible) return

    androidx.compose.material3.OutlinedButton(
        modifier = modifier,
        enabled = !busy,
        onClick = {
            if (busy) return@OutlinedButton
            busy = true
            scope.launch {
                runCatching {
                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        "RE_ALERT_ORDER",
                        org.json.JSONObject().put("orderId", order.id)
                    )
                }.onSuccess {
                    android.widget.Toast.makeText(
                        context,
                        "Order ကို Repeat ပြန်လုပ်ပြီးပါပြီ။",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onRepeated()
                }.onFailure { error ->
                    android.widget.Toast.makeText(
                        context,
                        error.message ?: "Repeat မအောင်မြင်ပါ။",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
                busy = false
                nowMs = System.currentTimeMillis()
            }
        }
    ) {
        androidx.compose.material3.Text(
            if (busy) "လုပ်ဆောင်နေသည်…" else "🔁 Repeat",
            fontSize = 12.sp
        )
    }
}

