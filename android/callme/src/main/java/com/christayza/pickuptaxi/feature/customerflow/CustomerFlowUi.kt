package com.christayza.pickuptaxi.feature.customerflow

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.screens.customer.CustomerShowcaseMapPicker
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

@Composable
fun CustomerDestinationChangeControl(order: RideOrder) {
    if (!order.customerPortalOrder || order.acceptedById.isBlank() ||
        order.status.lowercase() !in setOf("accepted", "assigned", "active", "arrived", "waiting", "in_progress")) return
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val pollingVisible = com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var showPicker by remember(order.id) { mutableStateOf(false) }
    var proposal by remember(order.id) { mutableStateOf<Triple<Double, Double, String>?>(null) }
    var operation by remember(order.id) { mutableStateOf(UUID.randomUUID().toString()) }
    var busy by remember(order.id) { mutableStateOf(false) }
    var message by remember(order.id) { mutableStateOf("") }
    var pendingId by remember(order.id) { mutableStateOf("") }
    LaunchedEffect(order.id, epoch, pollingVisible) {
        if (epoch.isBlank() || !pollingVisible) return@LaunchedEffect
        try {
            val rows = V39BusinessApi.call("CUSTOMER_FLOW_LIST", expectedSessionEpoch = epoch).getJSONArray("requests")
            (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull {
                it.optString("kind") == "DESTINATION" && it.optString("orderId") == order.id
            }?.let { pendingId = it.getString("requestId"); message = "Driver အတည်ပြုရန် စောင့်နေပါသည်" }
        } catch (e: CancellationException) { throw e } catch (failure: Exception) {
            message = "တောင်းဆိုချက်အခြေအနေ ပြန်စစ်မရသေးပါ"
        }
    }
    LaunchedEffect(pendingId, epoch, pollingVisible) {
        if (pendingId.isBlank() || epoch.isBlank() || !pollingVisible) return@LaunchedEffect
        while (true) {
            try {
                val request = V39BusinessApi.call("CUSTOMER_FLOW_GET", JSONObject().put("requestId", pendingId), expectedSessionEpoch = epoch).getJSONObject("request")
                when (request.getString("state")) {
                    "ACCEPTED" -> { message = "Driver လက်ခံပြီးပါပြီ။ ဆုံးမှတ်အသစ်အတိုင်း ဆက်သွားမည်။"; pendingId = ""; break }
                    "REJECTED" -> { message = "Driver ငြင်းပယ်ထားပါသည်။ မူလခရီးအတိုင်း ဆက်သွားမည်။"; pendingId = ""; break }
                    "CANCELLED" -> { message = "ခရီးအခြေအနေ ပြောင်းသွားသောကြောင့် တောင်းဆိုချက် ရပ်ထားပါသည်။"; pendingId = ""; break }
                }
            } catch (e: CancellationException) { throw e } catch (failure: Exception) {
                message = "တောင်းဆိုချက်အခြေအနေ ပြန်စစ်နေသည်။ လက်ရှိခရီး မပြောင်းသေးပါ။"
            }
            delay(3_000L)
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        OutlinedButton(onClick = { showPicker = true }, enabled = !busy && pendingId.isBlank(), modifier = Modifier.fillMaxWidth()) {
            Text("ဆုံးမှတ်ပြောင်းရန်")
        }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
    if (showPicker) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showPicker = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            CustomerShowcaseMapPicker("ဆုံးမှတ်အသစ်", null, { showPicker = false }) { point, name ->
                proposal = Triple(point.latitude, point.longitude, name)
                operation = UUID.randomUUID().toString(); showPicker = false
            }
        }
    }
    proposal?.let { selected ->
        AlertDialog(onDismissRequest = { if (!busy) proposal = null }, title = { Text("ဆုံးမှတ်ပြောင်းရန် တောင်းဆိုမည်") },
            text = { Text(selected.third + if (order.isDongOrder)
                "\nDriver လက်ခံမှ ပြောင်းမည်။ မူလခရီးစထွက်ချိန်မှစ၍ Meter ဖြင့် တစ်ခရီးလုံးတွက်မည်။"
                else "\nDriver လက်ခံမှ ဆုံးမှတ်အသစ် ပြောင်းမည်။") },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    busy = true; val expected = epoch
                    scope.launch {
                        try {
                            val response = V39BusinessApi.call("CUSTOMER_DESTINATION_CHANGE_REQUEST", JSONObject()
                                .put("orderId", order.id).put("operationKey", operation)
                                .put("lat", selected.first).put("lng", selected.second).put("destinationName", selected.third), expectedSessionEpoch = expected)
                            SessionEventGate.runIfCurrent(expected) { proposal = null; pendingId = response.getString("requestId"); message = "Driver အတည်ပြုရန် စောင့်နေပါသည်" }
                        } catch (e: CancellationException) { throw e } catch (failure: Exception) { SessionEventGate.runIfCurrent(expected) { message = "တောင်းဆိုချက် မပို့နိုင်သေးပါ။ လက်ရှိခရီးကို ပြန်စစ်ပါ။" } } finally { SessionEventGate.runIfCurrent(expected) { busy = false } }
                    }
                }) { Text(if (busy) "ပို့နေသည်…" else "တောင်းဆိုမည်") }
            }, dismissButton = { TextButton(enabled = !busy, onClick = { proposal = null }) { Text("မလုပ်တော့ပါ") } })
    }
}

@Composable
fun CustomerFlowQueue(staffPhoneQueue: Boolean = false, onAcceptedOrder: (String) -> Unit = {}) {
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val pollingVisible = com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var requests by remember(epoch, staffPhoneQueue) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var cursor by remember(epoch, staffPhoneQueue) { mutableStateOf("") }
    var hasMore by remember(epoch, staffPhoneQueue) { mutableStateOf(false) }
    var error by remember(epoch, staffPhoneQueue) { mutableStateOf("") }
    var busy by remember(epoch, staffPhoneQueue) { mutableStateOf(false) }
    var deciding by remember(epoch, staffPhoneQueue) { mutableStateOf<JSONObject?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val currentAccepted by rememberUpdatedState(onAcceptedOrder)
    LaunchedEffect(epoch, staffPhoneQueue, revision, pollingVisible) {
        if (epoch.isBlank() || !pollingVisible) return@LaunchedEffect
        while (true) {
            try {
                val result = V39BusinessApi.call("CUSTOMER_FLOW_LIST", JSONObject().put("staffPhoneQueue", staffPhoneQueue), expectedSessionEpoch = epoch)
                val rows = result.getJSONArray("requests")
                requests = (0 until rows.length()).map { rows.getJSONObject(it) }
                cursor = result.optString("nextCursor"); hasMore = result.optBoolean("hasMore"); error = ""
            } catch (e: CancellationException) { throw e } catch (failure: Exception) { error = "တောင်းဆိုချက်များကို ပြန်စစ်မရသေးပါ" }
            delay(if (staffPhoneQueue) 15_000L else 5_000L)
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        requests.forEach { request ->
            val proposal = request.getJSONObject("proposal")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (staffPhoneQueue) "ဖုန်းနံပါတ်ပြောင်းရန် • ${request.optString("ownerUserId")}" else "ဆုံးမှတ်ပြောင်းရန် တောင်းဆိုချက်", style = MaterialTheme.typography.titleSmall)
                    Text(if (staffPhoneQueue) "${request.optString("oldPhone")} → ${proposal.optString("phone")}" else proposal.optString("destinationName"))
                    Button(onClick = { deciding = request }, enabled = !busy) { Text("စစ်ဆေးမည်") }
                }
            }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (staffPhoneQueue && requests.isEmpty() && error.isBlank()) Text("စောင့်ဆိုင်းနေသော တောင်းဆိုချက်မရှိပါ")
        if (hasMore) TextButton(enabled = !busy, onClick = {
            val expected = epoch; busy = true
            scope.launch {
                try {
                    val result = V39BusinessApi.call("CUSTOMER_FLOW_LIST", JSONObject().put("staffPhoneQueue", staffPhoneQueue).put("cursor", cursor), expectedSessionEpoch = expected)
                    val rows = result.getJSONArray("requests")
                    if (SessionEventGate.isCurrent(expected)) {
                        requests = (requests + (0 until rows.length()).map { rows.getJSONObject(it) }).distinctBy { it.getString("requestId") }
                        cursor = result.optString("nextCursor"); hasMore = result.optBoolean("hasMore")
                    }
                } catch (e: CancellationException) { throw e } catch (failure: Exception) { error = "နောက်ထပ်စာရင်း မရသေးပါ" } finally { if (SessionEventGate.isCurrent(expected)) busy = false }
            }
        }) { Text("နောက်ထပ်တောင်းဆိုချက်များ") }
    }
    deciding?.let { request ->
        fun decide(accept: Boolean) {
            val expected = epoch; busy = true; error = ""
            scope.launch {
                try {
                    V39BusinessApi.call("CUSTOMER_FLOW_DECIDE", JSONObject().put("requestId", request.getString("requestId"))
                        .put("decision", if (accept) "ACCEPT" else "REJECT"), expectedSessionEpoch = expected)
                    SessionEventGate.runIfCurrent(expected) {
                        if (accept && !staffPhoneQueue) currentAccepted(request.getString("orderId"))
                        deciding = null; revision++
                    }
                } catch (e: CancellationException) { throw e } catch (failure: Exception) { SessionEventGate.runIfCurrent(expected) { error = "အတည်ပြုမရသေးပါ။ ခရီး/အကောင့်အခြေအနေ ပြောင်းသွားနိုင်ပါသည်။" } } finally { SessionEventGate.runIfCurrent(expected) { busy = false } }
            }
        }
        AlertDialog(onDismissRequest = { if (!busy) deciding = null }, title = { Text(if (staffPhoneQueue) "ဖုန်းနံပါတ်ပြောင်းရန် အတည်ပြုမလား" else "ဆုံးမှတ်ပြောင်းရန် လက်ခံမလား") },
            text = { Column {
                Text(if (staffPhoneQueue) "${request.optString("oldPhone")} → ${request.getJSONObject("proposal").optString("phone")}" else request.getJSONObject("proposal").optString("destinationName"))
                Text(if (staffPhoneQueue) "အတည်ပြုပြီးလျှင် Customer သည် ဖုန်းနံပါတ်အသစ်ဖြင့် ပြန်ဝင်ရမည်။"
                    else "Dong ခရီးဖြစ်လျှင် မူလစထွက်ချိန်မှ စုထားသော GPS အကွာအဝေးအပါအဝင် တစ်ခရီးလုံး Meter ဖြင့်တွက်မည်။")
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            } }, confirmButton = { Button(enabled = !busy, onClick = { decide(true) }) { Text("လက်ခံမည်") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { decide(false) }) { Text("ငြင်းပယ်မည်") } })
    }
}

@Composable
fun DriverOrderNavigation(order: RideOrder?, started: Boolean) {
    if (order == null || order.acceptedBy.isBlank() || order.status.lowercase() !in
        setOf("accepted", "assigned", "active", "arrived", "waiting", "in_progress")) return
    val context = LocalContext.current
    val departed = started || order.status == "in_progress" || order.distanceOver100m
    val target = if (departed) order.dropoffMapLink else order.pickupMapLink.ifBlank { order.mapLink }
    var error by remember(order.id, target) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Button(onClick = {
            try {
                val uri = Uri.parse(target)
                val host = uri.host.orEmpty().lowercase()
                require(uri.scheme == "https" && (host in setOf("maps.google.com", "www.google.com", "google.com", "maps.app.goo.gl", "goo.gl")) && uri.userInfo == null)
                try { context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")) } catch (missing: ActivityNotFoundException) { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                error = ""
            } catch (failure: Exception) { error = "Google Maps နေရာကို ဖွင့်မရပါ" }
        }, enabled = target.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (departed) "ပို့ဆောင်ပေးရမည့်နေရာ" else "သွားကြိုရမည့်နေရာ")
        }
        if (target.isBlank()) Text(if (departed) "ဆုံးမှတ် မသတ်မှတ်ရသေးပါ" else "စမှတ် link မရှိသေးပါ", style = MaterialTheme.typography.bodySmall)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}
