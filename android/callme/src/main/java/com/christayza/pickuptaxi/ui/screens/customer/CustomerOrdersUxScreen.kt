package com.christayza.pickuptaxi.ui.screens.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.repository.OrderDocumentMapper
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.utils.formatKs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import org.json.JSONObject

/** Customer pages use immutable CID ownership and never open the Driver Lock/Repeat dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerOrdersUxScreen(history: Boolean, account: UserAccount?, allOrders: List<RideOrder>,
    onBack: () -> Unit, onTracking: () -> Unit, onChat: (String) -> Unit) {
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val pollingVisible = com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    var pages by remember(account?.userId, epoch, history) { mutableStateOf<List<RideOrder>>(emptyList()) }
    var offset by remember(account?.userId, epoch, history) { mutableStateOf(0) }
    var scanAll by remember(account?.userId, epoch, history) { mutableStateOf(false) }
    var more by remember(account?.userId, epoch, history) { mutableStateOf(true) }
    var request by remember(account?.userId, epoch, history) { mutableStateOf(0) }
    var loading by remember(account?.userId, epoch, history) { mutableStateOf(false) }
    var error by remember(account?.userId, epoch, history) { mutableStateOf<String?>(null) }
    var selected by remember(account?.userId, epoch, history) { mutableStateOf<RideOrder?>(null) }
    var receipt by remember(selected?.id, epoch) { mutableStateOf<JSONObject?>(null) }
    var receiptError by remember(selected?.id, epoch) { mutableStateOf(false) }
    var receiptRetry by remember(selected?.id, epoch) { mutableStateOf(0) }
    LaunchedEffect(account?.userId, epoch, history, request, pollingVisible) {
        if (!pollingVisible || epoch.isBlank() || account?.role?.equals("Customer", true) != true) return@LaunchedEffect
        val expected = epoch
        loading = true; error = null
        try {
            val result = V39BusinessApi.call("CUSTOMER_ORDERS_PAGE", JSONObject()
                .put("view", if (history) "HISTORY" else "CURRENT").put("offset", offset).put("scanAll", scanAll),
                expectedSessionEpoch = expected)
            val data = result.getJSONArray("items")
            val loaded = (0 until data.length()).map { i ->
                val item = data.getJSONObject(i)
                val map = mutableMapOf<String, Any>()
                item.keys().forEach { key -> if (!item.isNull(key)) map[key] = item.get(key) }
                OrderDocumentMapper.fromWire(map, item.getString("id"))
            }
            SessionEventGate.runIfCurrent(expected) {
                pages = (pages + loaded).distinctBy { it.id }
                offset = result.getInt("nextOffset"); scanAll = result.optBoolean("scanAll")
                more = result.optBoolean("hasMore")
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { SessionEventGate.runIfCurrent(expected) { error = "Order စာရင်း မရသေးပါ • ထပ်ကြိုးစားပါ" } }
        finally { SessionEventGate.runIfCurrent(expected) { loading = false } }
    }
    val visible = remember(pages, allOrders, account?.userId, account?.role, history) {
        if (account?.role?.trim()?.equals("Customer", true) != true || account.userId.isBlank())
            return@remember emptyList<RideOrder>()
        val byId = pages.associateBy { it.id }.toMutableMap()
        // Live primary rows replace stale page statuses, including completion/cancellation.
        allOrders.filter { it.customerPortalOrder && it.creatorId == account?.userId }.forEach { byId[it.id] = it }
        byId.values.filter { CustomerBookingPresentation.owns(it, account.userId) }
            .filter { if (history) it.status.trim().lowercase() in setOf("completed", "transferred", "transferring")
                else it.status.trim().lowercase() !in setOf("completed", "cancelled", "canceled", "rejected", "frozen", "ice", "deleted", "archived", "expired", "complete") && !it.iceOrder }
            .sortedByDescending { it.timestamp }
    }
    LaunchedEffect(selected?.id, epoch, receiptRetry, pollingVisible) {
        val id = selected?.id ?: return@LaunchedEffect
        if (epoch.isBlank() || !pollingVisible) return@LaunchedEffect
        val expected = epoch
        var pollAttempt = 0
        while (true) {
            try {
                val response = V39BusinessApi.call("CUSTOMER_RIDE_RECEIPT", JSONObject().put("orderId", id), expectedSessionEpoch = expected)
                require(response.optString("orderId") == id)
                SessionEventGate.runIfCurrent(expected) { receipt = response.optJSONObject("receipt"); receiptError = false }
                if (response.optBoolean("ready") && receipt != null) break
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { SessionEventGate.runIfCurrent(expected) { receiptError = true } }
            pollAttempt = (pollAttempt + 1).coerceAtMost(4)
            delay(when (pollAttempt) {
                1 -> 5_000L
                2 -> 10_000L
                3 -> 20_000L
                else -> 30_000L
            })
        }
    }
    selected?.let { order -> CustomerRideReceiptDialog(order, receipt, receiptError,
        onRetry = { receiptRetry++ }, onDismiss = { selected = null }) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (history) "History" else "My Orders", fontWeight = FontWeight.Bold, color = PrimaryColor) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = PrimaryColor)
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
        )
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(visible, key = { it.id }) { order ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(order.visibleOrderId.ifBlank { order.id }, style = MaterialTheme.typography.titleMedium)
                        // Transferred orders show the same
                        // information as a normal order plus the transfer state, instead of
                        // the bare wire status.
                        val transferState = order.transferStatus.trim().lowercase()
                        val isTransfer = order.transferId.isNotBlank() || order.transferStatus.isNotBlank() ||
                            order.status.trim().lowercase() in setOf("transferred", "transferring")
                        val statusLabel = if (isTransfer) {
                            com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation
                                .status(transferState.ifBlank { order.status })
                        } else {
                            when (order.status.trim().lowercase()) {
                                "pending" -> "စောင့်ဆိုင်းဆဲ"
                                "accepted" -> "လက်ခံပြီး"
                                "in_progress", "inprogress" -> if (order.distanceOver100m) "ထွက်ခွာနေပြီ" else "ရောက်ရှိစောင့်ဆိုင်း"
                                "completed", "complete" -> "ပြီးဆုံးပြီ"
                                "cancelled", "canceled", "frozen", "ice" -> "ဖျက်သိမ်းပြီး"
                                else -> order.status
                            }
                        }
                        val routeLine = if (order.dropoffAddress.isNotBlank()) {
                            "${order.pickupAddress} → ${order.dropoffAddress}"
                        } else {
                            order.pickupAddress
                        }
                        Text(routeLine)
                        Text(statusLabel + if (history) " • ${formatKs(order.cost)}" else "")
                        if (isTransfer) {
                            val destination = com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation
                                .tenant(order.transferDestination)
                            Text("Order Transfer → ${destination.ifBlank { "လွှဲပို့ထားသည်" }}")
                            val driver = com.christayza.pickuptaxi.ui.components.orders.OrderTransferPresentation
                                .identity(order.acceptedById)
                            Text("ယာဉ်မောင်း: ${driver.ifBlank { "ရှာဖွေနေဆဲ" }}")
                        }
                        if (history) {
                            OutlinedButton(onClick = { selected = order }) { Text("ပြေစာ ကြည့်မည်") }
                            CustomerTripReportForm(order.id, epoch)
                        }
                        else Button(onClick = onTracking) { Text("လက်ရှိ ခရီးစဉ် ကြည့်မည်") }
                        // A transferred order keeps chat
                        // access so the customer can reach the other company's driver.
                        val chatAllowed = isTransfer ||
                            (order.acceptedBy.isNotBlank() && !order.distanceOver100m && !history)
                        if (chatAllowed) TextButton(onClick = { onChat(order.id) }) {
                            Text(if (isTransfer || history) "Chat မှတ်တမ်း" else "Message")
                        }
                    }
                }
            }
            item {
                if (loading) CircularProgressIndicator()
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!loading && visible.isEmpty() && !more && error == null) Text("Order မရှိသေးပါ")
                if (!loading && (more || error != null)) OutlinedButton(onClick = { request++ }) { Text(if (error != null) "Retry" else "Load more") }
                if (!loading) TextButton(onClick = { pages = emptyList(); offset = 0; scanAll = false; more = true; request++ }) { Text("Refresh") }
            }
        }
    }
}

@Composable
private fun CustomerTripReportForm(orderId: String, epoch: String) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var expanded by remember(orderId, epoch) { mutableStateOf(false) }
    var draft by remember(orderId, epoch) { mutableStateOf("") }
    var operationKey by remember(orderId, epoch) { mutableStateOf(UUID.randomUUID().toString()) }
    var sending by remember(orderId, epoch) { mutableStateOf(false) }
    var error by remember(orderId, epoch) { mutableStateOf<String?>(null) }
    var sent by remember(orderId, epoch) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, enabled = !sending) { Text("တိုင်ကြားရန်") }
    if (expanded) {
        OutlinedTextField(value = draft, onValueChange = {
            if (!sending && it.length <= 1000) { draft = it; operationKey = UUID.randomUUID().toString(); error = null; sent = false }
        }, enabled = !sending, label = { Text("တိုင်ကြားလိုသောအကြောင်းအရာ") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Button(enabled = draft.isNotBlank() && !sending && epoch.isNotBlank(), onClick = {
            val expected = epoch
            val content = draft.trim()
            val key = operationKey
            sending = true; error = null
            scope.launch {
                try {
                    val response = V39BusinessApi.call("CUSTOMER_TRIP_COMPLAINT", JSONObject()
                        .put("orderId", orderId).put("text", content).put("operationKey", key), expectedSessionEpoch = expected)
                    require(response.optBoolean("sent") && response.optString("orderId") == orderId)
                    SessionEventGate.runIfCurrent(expected) { draft = ""; expanded = false; sent = true }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { SessionEventGate.runIfCurrent(expected) { error = "ပို့မရသေးပါ။ ထပ်ကြိုးစားပါ။" } }
                finally { SessionEventGate.runIfCurrent(expected) { sending = false } }
            }
        }) { Text(if (sending) "ပို့နေသည်…" else "ပို့မည်") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (sent) Text("Support Chat သို့ ပို့ပြီးပါပြီ။", color = MaterialTheme.colorScheme.primary)
}
