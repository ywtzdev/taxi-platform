package com.chris.mingalarpar.ui.screens.driver.meter

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.feature.orders.domain.OrderCancellationPolicy
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.components.orders.StaffOrderCancellationFlow
import com.chris.mingalarpar.utils.AppwriteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

private fun creatorOrderDisplayId(order: RideOrder): String {
    val raw = order.visibleOrderId.toString().trim()
    return raw.takeUnless { it.isBlank() || it == "null" || it == "0" } ?: order.id
}

@Composable
internal fun CreatorOrderManagementDialog(
    order: RideOrder,
    currentUserAccount: UserAccount?,
    onDismiss: () -> Unit,
    onOpenPrivateChat: (String) -> Unit,
    onOpenSupportChat: () -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val accepted = order.acceptedBy.isNotBlank() || order.acceptedById.isNotBlank()
    var arrivedOrDepartedChat by remember(order.id) { mutableStateOf(false) }
    LaunchedEffect(order.id, accepted) {
        if (!accepted || OrderCancellationPolicy.isArrivalOrDepartureLocked(order)) return@LaunchedEffect
        val hit = runCatching {
            withContext(Dispatchers.IO) {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    queries = listOf(
                        Query.equal("channelId", order.id),
                        Query.equal("type", listOf("driver_arrived", "trip_departed")),
                        Query.limit(1)
                    )
                ).documents.isNotEmpty()
            }
        }.getOrDefault(false)
        if (hit) arrivedOrDepartedChat = true
    }
    val arrivalOrDepartureLocked = OrderCancellationPolicy.isArrivalOrDepartureLocked(order, arrivedOrDepartedChat)
    val canCancel = OrderCancellationPolicy.canCancelOrder(order, arrivedOrDepartedChat)
    val orderDisplayId = creatorOrderDisplayId(order)
    var busy by remember(order.id) { mutableStateOf(false) }
    var showCancelFlow by remember(order.id) { mutableStateOf(false) }
    var supportComposer by remember(order.id) { mutableStateOf(false) }
    var supportText by remember(order.id) { mutableStateOf("") }
    var message by remember(order.id) { mutableStateOf("") }

    fun backendAction(action: String, success: String, close: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            runCatching { V39BusinessApi.call(action, JSONObject().put("orderId", order.id)) }
                .onSuccess {
                    Toast.makeText(context, success, Toast.LENGTH_SHORT).show()
                    if (close) onDismiss()
                }
                .onFailure { message = it.message ?: "Operation မအောင်မြင်ပါ" }
            busy = false
        }
    }

    fun openDriverLocation() {
        if (busy) return
        busy = true
        scope.launch {
            runCatching {
                val docs = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    queries = listOf(Query.equal("channelId", order.id), Query.limit(100))
                ).documents
                val row = docs
                    .filter { (it.data["type"]?.toString() ?: "").equals("order_accepted", true) }
                    .maxByOrNull { (it.data["timestamp"] as? Number)?.toLong() ?: 0L }
                    ?: error("လက်ခံစဉ် Driver Location မတွေ့ပါ")
                val body = (row.data["text"] ?: row.data["message"] ?: "").toString()
                Regex("""https?://[^\s]+""").findAll(body)
                    .map { it.value.trimEnd('.', ',', ')', ']', '}') }
                    .firstOrNull { it.contains("maps", ignoreCase = true) || it.contains("goo.gl", ignoreCase = true) }
                    ?: error("Driver Location link မတွေ့ပါ")
            }.onSuccess { link ->
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                    .onFailure { Toast.makeText(context, "Map ဖွင့်၍မရပါ", Toast.LENGTH_LONG).show() }
            }.onFailure { Toast.makeText(context, it.message ?: "Driver Location မတွေ့ပါ", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    fun sendSupport() {
        val account = currentUserAccount
        val typed = supportText.trim()
        if (account == null || account.phone.isBlank() || account.userId.isBlank()) { message = "User Account မရသေးပါ"; return }
        if (typed.isBlank()) { message = "Support message ရေးပါ"; return }
        if (busy) return
        busy = true
        scope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                val body = "Order ID: $orderDisplayId\n$typed"
                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    documentId = ID.unique(),
                    data = mapOf(
                        "customId" to "order-support:${order.id}:$now:${UUID.randomUUID()}",
                        "chatCategory" to "support_chats",
                        "channelId" to account.phone,
                        "senderId" to account.userId,
                        "senderName" to account.userId,
                        "senderPhone" to account.phone,
                        "senderRole" to account.role,
                        "text" to body,
                        "message" to body,
                        "imageBase64" to "",
                        "audioBase64" to "",
                        "timestamp" to now,
                        "type" to "text",
                        "isRead" to false
                    )
                )
            }.onSuccess {
                supportComposer = false; supportText = ""
                Toast.makeText(context, "Support Chat သို့ ပို့ပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                onOpenSupportChat()
            }.onFailure { message = it.message ?: "Support message ပို့၍မရပါ" }
            busy = false
        }
    }

    if (supportComposer) {
        AlertDialog(
            onDismissRequest = { if (!busy) supportComposer = false },
            title = { Text("Support Chat", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Order ID: $orderDisplayId", fontWeight = FontWeight.Bold)
                    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = supportText, onValueChange = { supportText = it }, enabled = !busy, modifier = Modifier.fillMaxWidth(), label = { Text("Message") }, minLines = 3)
                    if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { Button(enabled = !busy, onClick = { sendSupport() }) { Text(if (busy) "ပို့နေသည်..." else "ပို့မည်") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { supportComposer = false }) { Text("ပြန်မည်") } }
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Order Detail", fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("Order ID: $orderDisplayId", fontWeight = FontWeight.ExtraBold)
                        if (order.customerName.isNotBlank()) Text(order.customerName, fontWeight = FontWeight.Bold)
                        if (order.customerPhone.isNotBlank()) Text(order.customerPhone)
                        if (order.pickupAddress.isNotBlank()) Text("Pickup: ${order.pickupAddress}")
                        if (order.dropoffAddress.isNotBlank()) Text("Drop: ${order.dropoffAddress}")
                        Text("Status: ${com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order)}")
                        com.chris.mingalarpar.ui.components.orders.OrderTransferSection(order, canTransfer = true)
                        if (accepted) {
                            HorizontalDivider()
                            Text("Driver: ${order.acceptedByName.ifBlank { com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.acceptedById) }}", fontWeight = FontWeight.Bold)
                            if (order.acceptedBy.isNotBlank()) Text(com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(order.acceptedBy))
                        }
                    }
                }
                if (!accepted && order.transferId.isBlank()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = { backendAction("RE_ALERT_ORDER", "Order Repeat ပြန်လုပ်ပြီးပါပြီ", false) }) { Text("Repeat") }
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = { backendAction("SET_ORDER_FREEZE", "Order ရေခဲထားပြီးပါပြီ", true) }) { Text("Frozen") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canCancel) {
                            OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { showCancelFlow = true }) { Text("Cancel") }
                        }
                        OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { message = ""; supportComposer = true }) { Text("Support Chat") }
                    }
                } else if (accepted) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = { onOpenPrivateChat(order.id) }) { Text("Chat") }
                        Button(enabled = !busy && com.taxi.core.ui.components.orders.TransferOrderUiPolicy.driverPhone(order).isNotBlank(), modifier = Modifier.weight(1f), onClick = { com.chris.mingalarpar.utils.openDialerApp(context, com.taxi.core.ui.components.orders.TransferOrderUiPolicy.driverPhone(order)) }) { Text("Phone") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canCancel) {
                            OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { showCancelFlow = true }) { Text("Cancel") }
                        }
                        OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { openDriverLocation() }) { Text("Driver Location") }
                    }
                    if (arrivalOrDepartureLocked) {
                        Text("ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Cancel လုပ်၍မရတော့ပါ။", color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { message = ""; supportComposer = true }) { Text("Support Chat") }
                }
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("ပိတ်မည်") } }
    )

    if (showCancelFlow) {
        StaffOrderCancellationFlow(
            order = order,
            staffRole = currentUserAccount?.role.orEmpty(),
            isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value,
            onDismiss = { showCancelFlow = false },
            onCompleted = {
                showCancelFlow = false
                onDismiss()
            }
        )
    }
}
