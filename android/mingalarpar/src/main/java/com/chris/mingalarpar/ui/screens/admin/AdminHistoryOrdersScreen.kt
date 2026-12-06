package com.chris.mingalarpar.ui.screens.admin

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.automirrored.filled.Chat

import androidx.compose.material.icons.automirrored.filled.Sort

import android.content.Context
import android.widget.Toast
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import com.chris.mingalarpar.ui.components.dialog.TripReceiptDialog
import com.chris.mingalarpar.ui.screens.sharedscreen.HistoryChatViewerScreen
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import com.chris.mingalarpar.utils.cleanAddressDisplay
import com.chris.mingalarpar.ui.screens.sharedscreen.filterHistoryRecords
import com.chris.mingalarpar.repository.OrderRepository
import com.chris.mingalarpar.utils.AppwriteClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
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
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value
    val dateTimeFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }

    BackHandler { onBack() }
    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var orderToCancel by remember { mutableStateOf<RideOrder?>(null) }
    var viewChatOrderId by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf("TimeDesc") }
    var sortExpanded by remember { mutableStateOf(false) }

    val historyScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val history = com.chris.mingalarpar.repository.rememberStaffTripHistory()
    val mergedOrders = orders
    val mergedTrips = remember(trips, history.items) {
        (trips + history.items).distinctBy { it.id }.sortedByDescending { it.timestamp }
    }
    val loadingOlder = history.loading
    val ordersHaveMore = false
    val tripsHaveMore = history.hasMore
    val orderCursor: String? = null
    val tripCursor = history.cursor
    fun requestOlderHistory() { historyScope.launch { history.loadNext() } }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) return@LaunchedEffect
        delay(350)
        repeat(4) {
            if (filterHistoryRecords(mergedTrips, searchQuery).isNotEmpty()) return@LaunchedEffect
            if (!history.hasMore || history.error != null) return@LaunchedEffect
            history.loadNext()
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

    val combinedList = remember(mergedTrips, sortOption, searchQuery) {
        // Cancelled/frozen RideOrder rows remain in Appwrite for audit/finance history,
        // but History Orders does not present them as trip history.
        // History is finalized settlement history.
        // RideOrder lifecycle rows stay in Appwrite but are not rendered here.
        val allItems: List<Any> = mergedTrips

        val matchedItems = filterHistoryRecords(allItems, searchQuery)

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
                title = { Text(if(isEnglishMode) com.chris.mingalarpar.utils.AppText.t("History Orders", "History Orders") else "History Orders", fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) } },
                actions = {
                    IconButton(onClick = {
                        historyScope.launch { history.refresh() }
                        onRefresh()
                    }) { Icon(Icons.Default.Refresh, "Refresh", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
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
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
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
                            OutlinedButton(onClick = { sortExpanded = true },
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) {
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

            item(key = "history_status_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (history.loading) {
                        androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.padding(16.dp))
                    }
                    if (history.error != null) {
                        Text(
                            history.error.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                        TextButton(onClick = { historyScope.launch { history.loadNext() } }) {
                            Text(if (isEnglishMode) "Retry history" else "ထပ်မံဖတ်မည်")
                        }
                    } else if (history.hasMore && !history.loading) {
                        TextButton(onClick = { historyScope.launch { history.loadNext() } }) {
                            Text(if (isEnglishMode) "Load older trips" else "ယခင်ခရီးစဉ်များ ထပ်ဖတ်မည်")
                        }
                    }
                }
            }
            if (combinedList.isEmpty() && !history.loading && history.error == null) {
                item(key = "history_empty") { Text(if(isEnglishMode) "No records found" else "ရှာဖွေမှုရလဒ် မရှိပါ", modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = Color.Gray) }
            } else {
                itemsIndexed(
                    items = combinedList,
                    key = { index, item ->
                        when (item) {
                            is RideOrder -> "order_${item.id}"
                            is TripRecord -> "trip_${item.id}"
                            else -> "item_$index"
                        }
                    }
                ) { index, item ->
                    if (index >= combinedList.lastIndex - 3 && (ordersHaveMore || tripsHaveMore) && !loadingOlder && history.error == null) {
                        LaunchedEffect(combinedList.size, orderCursor, tripCursor) { requestOlderHistory() }
                    }
                    if (item is RideOrder) {
                        val order = item
                        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape, colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp),
    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                    Text(text = dateTimeFormat.format(Date(order.timestamp)), color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                                    val badgeText =
                                        if (order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))
                                            "လက်တား Order"
                                        else if (order.isDongOrder) "ဒုံး Order"
                                        else "App Order"
                                    val badgeColor =
                                        if (order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))
                                            com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                        else if (order.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong
                                        else Color(0xFF0A0A0A)
                                    Text(text = badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                }
                                Spacer(Modifier.height(12.dp))
                                val driverName = if (order.status == "pending") "ရှာဖွေနေဆဲ..." else "${order.acceptedByName.ifEmpty { order.acceptedBy }} (${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.acceptedById)})"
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
                                        Text("${if(isEnglishMode) "Car No" else "ကားနံပါတ်"}: N/A", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                        Text("${if(isEnglishMode) "Distance" else "အကွာအဝေး"}: 0.00 km", color = TextPrimary, fontSize = 14.sp)

                                        if (order.status == "cancelled") {
                                            Spacer(Modifier.height(6.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(if(isEnglishMode) "Cancelled" else "ဖျက်သိမ်းပြီး", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(com.chris.mingalarpar.ui.theme.MPBrand.Danger, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                                Spacer(Modifier.width(8.dp))
                                            }
                                        }
                                    }
                                    val fareText = if (order.isDongOrder) order.dongPrice else order.cost
                                    val fareStr = if (fareText > 0) "${numberFormat.format(fareText)} Ks" else "- Ks"
                                    val fareColor = if (order.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else com.chris.mingalarpar.ui.theme.MPBrand.Success
                                    Text(fareStr, fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!(order.isManualTrip || OrderDisplayId.forOrder(order).startsWith("Man-", ignoreCase = true))) {
                                    OutlinedButton(onClick = { viewChatOrderId = order.id }, modifier = Modifier.weight(1f).height(42.dp), shape = RoundedCornerShape(12.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chat", modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if(isEnglishMode) "View Chat" else "Chat ကြည့်မည်", fontSize = 12.sp)
                                    }
                                    }

                                    val canCancel = com.chris.mingalarpar.feature.orders.domain.OrderCancellationPolicy.canCancelOrder(
                                        order = order,
                                        hasArrivalOrDepartureChat = false
                                    )
                                    if (canCancel) {
                                        Button(onClick = { orderToCancel = order }, modifier = Modifier.weight(1f).height(42.dp), colors = ButtonDefaults.buttonColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.Danger), shape = RoundedCornerShape(12.dp)) {
                                            Text(if(isEnglishMode) "Cancel Order" else "ဖျက်သိမ်းမည်", color = Color.White, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (item is TripRecord) {
                        val trip = item
                        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { selectedTrip = trip }, shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape, colors = CardDefaults.cardColors(containerColor = SurfaceColor), elevation = CardDefaults.cardElevation(2.dp),
    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)) {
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
                                            com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                        else if (trip.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong
                                        else Color(0xFF0A0A0A)
                                    Text(badgeText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(badgeColor, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                                }
                                Spacer(Modifier.height(12.dp))
                                Text("${if(isEnglishMode) "Driver" else "ယာဉ်မောင်း"}: ${trip.driverName} (${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(trip.driverId.ifEmpty { trip.driverPhone })})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Trip ID" else "ခရီးစဉ် ID"}: ${OrderDisplayId.forTrip(trip)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryColor)
                                Spacer(Modifier.height(4.dp))
                                Text("${if(isEnglishMode) "Pickup" else "စမှတ်"}: ${cleanAddressDisplay(trip.startPoint)}", color = TextPrimary, fontSize = 14.sp)
                                Text("${if(isEnglishMode) "Dropoff" else "ဆုံးမှတ်"}: ${cleanAddressDisplay(trip.endPoint)}", color = Color.Gray, fontSize = 13.sp)
                                Spacer(Modifier.height(12.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                    Column {
                                        Text("${if(isEnglishMode) "Car No" else "ကားနံပါတ်"}: ${trip.carNo}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                                        Text("${if(isEnglishMode) "Distance" else "အကွာအဝေး"}: ${String.format(Locale.US, "%.2f", trip.distance)} km", color = TextPrimary, fontSize = 14.sp)
                                        if (!trip.isDongOrder && (trip.demandFare > 0 || trip.minusDemandFare > 0)) {
                                            val minusStr = if (trip.minusDemandFare > 0) " | -${numberFormat.format(trip.minusDemandFare)} Ks" else ""
                                            Text("Demand: +${numberFormat.format(trip.demandFare)} Ks$minusStr", color = if(trip.minusDemandFare > 0) com.chris.mingalarpar.ui.theme.MPBrand.Danger else Color.DarkGray, fontSize = 13.sp)
                                        }
                                    }
                                    val fareText = if (trip.isDongOrder) trip.dongPrice else trip.cost
                                    val fareColor = if (trip.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else com.chris.mingalarpar.ui.theme.MPBrand.Success
                                    Text("${numberFormat.format(fareText)} Ks", fontSize = 18.sp, color = fareColor, fontWeight = FontWeight.ExtraBold)
                                }
                                if (!(trip.isManualTrip || OrderDisplayId.forTrip(trip).startsWith("Man-", ignoreCase = true))) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                                    OutlinedButton(onClick = { viewChatOrderId = trip.id }, modifier = Modifier.fillMaxWidth().height(42.dp), shape = RoundedCornerShape(12.dp)) {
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
                item {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryColor)
                    }
                }
            }
        }
        if (selectedTrip != null) TripReceiptDialog(trip = selectedTrip!!, onDismiss = { selectedTrip = null })
        com.chris.mingalarpar.ui.components.orders.StaffOrderCancellationFlow(
            order = orderToCancel,
            staffRole = currentRole,
            isEnglishMode = isEnglishMode,
            onDismiss = { orderToCancel = null },
            onCompleted = onRefresh
        )
    }
}
