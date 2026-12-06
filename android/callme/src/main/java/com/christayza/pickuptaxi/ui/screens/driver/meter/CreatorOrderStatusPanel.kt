package com.christayza.pickuptaxi.ui.screens.driver.meter
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material.icons.filled.DirectionsCar

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import com.taxi.core.utils.OrderAudioBoost
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.christayza.pickuptaxi.ui.components.orders.ScheduledOrderBadge
import com.christayza.pickuptaxi.ui.components.orders.StaffOrderCancellationFlow
import com.christayza.pickuptaxi.feature.orders.domain.OrderCancellationPolicy
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.saveable.rememberSaveable
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import org.json.JSONObject

/** Receipt-sized staff view for all currently active orders. */
@Composable
fun StaffActiveOrdersDialog(
    orders: List<RideOrder>,
    onOpenPrivateChat: (String) -> Unit,
    onDismiss: () -> Unit,
    staffRole: String = "",
    isEnglishMode: Boolean = false
) {
    val cancelCandidate = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<RideOrder?>(null)
    }
    val repeatCandidate = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<RideOrder?>(null)
    }
    val editCandidate = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<RideOrder?>(null)
    }
    var repeatNowMs by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(System.currentTimeMillis())
    }
    var staffArrivedOrderIds by androidx.compose.runtime.remember { mutableStateOf(setOf<String>()) }
    val staffAcceptedOrderIds = remember(orders) {
        orders.filter {
            !it.isManualTrip &&
                (it.acceptedById.isNotBlank() || it.acceptedBy.isNotBlank()) &&
                !OrderCancellationPolicy.isArrivalOrDepartureLocked(it)
        }.map { it.id }.sorted()
    }
    androidx.compose.runtime.LaunchedEffect(staffAcceptedOrderIds) {
        while (true) {
            val pending = staffAcceptedOrderIds.filter { it !in staffArrivedOrderIds }
            if (pending.isEmpty()) break
            val newlyArrived = mutableSetOf<String>()
            pending.chunked(50).forEach { chunk ->
                runCatching {
                    withContext(Dispatchers.IO) {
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
                staffArrivedOrderIds = staffArrivedOrderIds + newlyArrived
            }
            kotlinx.coroutines.delay(8000)
        }
    }

    androidx.compose.runtime.LaunchedEffect(orders) {
        while (true) {
            kotlinx.coroutines.delay(1_000L)
            repeatNowMs = System.currentTimeMillis()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(8.dp),
            shape = RoundedCornerShape(16.dp),
            color = Color.White,
            tonalElevation = 4.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "လက်ရှိ Active Order များ (${orders.size})",
                        color = PrimaryColor,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp
                    )
                    TextButton(onClick = onDismiss) {
                        Text("ပိတ်မည်", color = PrimaryColor, fontWeight = FontWeight.Bold)
                    }
                }

                HorizontalDivider()
                Spacer(Modifier.size(8.dp))

                if (orders.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("လက်ရှိ Active Order မရှိပါ။", color = Color.Gray)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(orders, key = { it.id }) { order ->
                            if (order.isManualTrip) {
                                ManualActiveOrderRow(order)
                            } else {
                                StaffSwipeCancelRow(
                                    order = order,
                                    onOpenPrivateChat = onOpenPrivateChat,
                                    canSwipeCancel =
                                        OrderCancellationPolicy.canStaffSwipeCancel(
                                            role = staffRole,
                                            order = order,
                                            hasArrivalOrDepartureChat = order.id in staffArrivedOrderIds
                                        ),
                                    canSwipeRepeat =
                                        staffActiveOrderRepeatEligible(
                                            staffRole = staffRole,
                                            order = order,
                                            nowMs = repeatNowMs
                                        ),
                                    onSwipeCancel = { cancelCandidate.value = it },
                                    onSwipeRepeat = { repeatCandidate.value = it },
                                    onEditOrder = { editCandidate.value = it }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    StaffOrderCancellationFlow(
        order = cancelCandidate.value,
        staffRole = staffRole,
        isEnglishMode = isEnglishMode,
        onDismiss = { cancelCandidate.value = null }
    )

    repeatCandidate.value?.let { target ->
        StaffActiveOrderRepeatConfirmDialog(
            order = target,
            isEnglishMode = isEnglishMode,
            onDismiss = { repeatCandidate.value = null }
        )
    }

    editCandidate.value?.let { target ->
        StaffActiveOrderRouteEditDialog(
            order = target,
            isEnglishMode = isEnglishMode,
            onDismiss = { editCandidate.value = null }
        )
    }
}

@Composable
private fun ManualActiveOrderRow(order: RideOrder) {
    val displayId = order.orderDisplayIdV2.ifBlank {
        order.visibleOrderId.ifBlank { "Manual" }
    }
    val driverMeta = listOf(
        order.acceptedById.ifBlank { "-" },
        order.acceptedByName.ifBlank { "-" },
        order.acceptedBy.ifBlank { "-" }
    ).joinToString("  •  ")

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFFF7F5F0),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            Text(
                text = displayId,
                color = Color(0xFF0A0A0A),
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
            Text(
                text = driverMeta,
                color = Color(0xFF4A4A4A),
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/** Compact creator-only active-order session panel. */

private fun staffActiveOrderRoleAllowed(role: String): Boolean =
    role.trim()
        .lowercase()
        .replace(" ", "")
        .replace("_", "")
        .replace("-", "")
        .removeSuffix("role") in setOf("superadmin", "admin", "monitor")

private fun staffActiveOrderRepeatReadyAt(order: RideOrder): Long {
    val initialReadyAt = if (order.timestamp > 0L) order.timestamp + 120_000L else 0L
    return maxOf(initialReadyAt, order.alertExpiresAt.coerceAtLeast(0L))
}

private fun staffActiveOrderRepeatEligible(
    staffRole: String,
    order: RideOrder,
    nowMs: Long
): Boolean =
    staffActiveOrderRoleAllowed(staffRole) &&
        order.status.equals("pending", ignoreCase = true) &&
        !order.isManualTrip &&
        !order.iceOrder &&
        !order.isLocked &&
        nowMs >= staffActiveOrderRepeatReadyAt(order)

@Composable
private fun StaffActiveOrderRepeatConfirmDialog(
    order: RideOrder,
    isEnglishMode: Boolean,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var busy by remember(order.id, order.alertRevision) { mutableStateOf(false) }
    var errorMessage by remember(order.id, order.alertRevision) { mutableStateOf<String?>(null) }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                if (isEnglishMode) "Repeat Order" else "Order ကို Repeat ပြန်လုပ်ရန်",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isEnglishMode) {
                        "${OrderDisplayId.forOrder(order)} will be re-alerted with its latest saved pickup and destination. Continue?"
                    } else {
                        "${OrderDisplayId.forOrder(order)} ကို နောက်ဆုံး Save ထားသော စမှတ်/ဆုံးမှတ်အတိုင်း Repeat ပြန်လုပ်မည်။ သေချာပါသလား?"
                    }
                )
                errorMessage?.let { Text(it, color = Color.Red) }
            }
        },
        confirmButton = {
            androidx.compose.material3.Button(
                enabled = !busy,
                onClick = {
                    if (busy) return@Button
                    busy = true
                    errorMessage = null
                    scope.launch {
                        runCatching {
                            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                                "RE_ALERT_ORDER",
                                org.json.JSONObject().put("orderId", order.id)
                            )
                        }.onSuccess {
                            Toast.makeText(
                                context,
                                if (isEnglishMode) "Order repeated." else "Order ကို Repeat ပြန်လုပ်ပြီးပါပြီ။",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDismiss()
                        }.onFailure { error ->
                            errorMessage = error.message
                                ?: if (isEnglishMode) "Repeat failed." else "Repeat မအောင်မြင်ပါ။"
                        }
                        busy = false
                    }
                }
            ) {
                Text(if (busy) "လုပ်ဆောင်နေသည်…" else if (isEnglishMode) "Repeat" else "Repeat လုပ်မည်")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(if (isEnglishMode) "Cancel" else "မလုပ်ပါ")
            }
        }
    )
}

@Composable
fun CreatorOrderStatusPanel(
    orders: List<RideOrder>,
    onOpenPrivateChat: (String) -> Unit,
    modifier: Modifier = Modifier,
    title: String = "သင်တင်ထားသော Order များ"
) {
    val creatorCancelContext = LocalContext.current
    var cancelCandidate by remember { mutableStateOf<RideOrder?>(null) }
    val creatorRole = remember {
        creatorCancelContext.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
            .getString("USER_ROLE", "").orEmpty()
    }
    // Cancel is allowed for BOTH in-app and transferred orders until the driver has arrived & waiting
    // ("driver_arrived" / in_progress / transferRideStage=arrived) or departed ("trip_departed" / distanceOver100m).
    // Once arrived or departed, cancel is locked for everyone.
    var arrivedOrderIds by remember { mutableStateOf(setOf<String>()) }
    val acceptedOrderIds = remember(orders) {
        orders.filter {
            !it.isManualTrip &&
                (it.acceptedById.isNotBlank() || it.acceptedBy.isNotBlank()) &&
                !OrderCancellationPolicy.isArrivalOrDepartureLocked(it)
        }.map { it.id }.sorted()
    }
    androidx.compose.runtime.LaunchedEffect(acceptedOrderIds) {
        while (true) {
            val pending = acceptedOrderIds.filter { it !in arrivedOrderIds }
            if (pending.isEmpty()) break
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
            kotlinx.coroutines.delay(8000)
        }
    }

    // Every poster sees this tray. It can be minimized to a small chip on the right
    // (under the order counter); tapping an order opens its shortcuts (Lock, Repeat, Ice).
    var minimized by rememberSaveable { mutableStateOf(false) }
    var shortcutOrderId by remember { mutableStateOf<String?>(null) }

    if (orders.isEmpty()) return
    val configuration = LocalConfiguration.current
    val compact = configuration.screenWidthDp < 380 || configuration.screenHeightDp < 700
    val visibleRows = when {
        configuration.screenHeightDp < 610 -> 1
        configuration.screenHeightDp < 720 -> 2
        configuration.screenHeightDp < 860 -> 3
        else -> 4
    }
    val rowSlotDp = if (compact) 132 else 144
    val listMaxHeight = (rowSlotDp * minOf(orders.size, visibleRows)).dp

    if (minimized) {
        Row(modifier = modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Surface(
                modifier = Modifier
                    .shadow(6.dp, RoundedCornerShape(18.dp))
                    .clickable { minimized = false },
                shape = RoundedCornerShape(18.dp),
                color = Color.White.copy(alpha = 0.97f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val anyAccepted = orders.any { it.acceptedBy.isNotBlank() || it.acceptedById.isNotBlank() }
                    Icon(Icons.Default.DirectionsCar, "Your orders", tint = if (anyAccepted) Color(0xFF1565C0) else Color.Gray, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(5.dp))
                    Box(
                        modifier = Modifier.size(20.dp).background(Color(0xFFFFB300), CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Text(orders.size.toString(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                }
            }
        }
    } else Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(6.dp, RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.97f),
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (compact) 8.dp else 10.dp,
                    vertical = if (compact) 4.dp else 6.dp
                )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = PrimaryColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 10.sp else 11.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { minimized = true }, modifier = Modifier.size(if (compact) 22.dp else 26.dp)) {
                    Icon(Icons.Default.KeyboardArrowUp, "Minimize", tint = Color.Gray, modifier = Modifier.size(if (compact) 18.dp else 20.dp))
                }
            }
            Spacer(Modifier.size(if (compact) 2.dp else 3.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = listMaxHeight),
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp)
            ) {
                items(orders, key = { it.id }) { order ->
                    Column {
                        // The tray shows the normal order
                        // row only. "Order လွှဲမည်" now lives inside the order detail so the
                        // panel reads like a normal order card.
                        CreatorOrderStatusRow(order, onOpenPrivateChat, compact, onOpenShortcuts = { shortcutOrderId = order.id })
                        val creatorCanCancel = OrderCancellationPolicy.canCancelOrder(
                            order = order,
                            hasArrivalOrDepartureChat = order.id in arrivedOrderIds
                        )
                        if (creatorCanCancel) {
                            TextButton(
                                onClick = { cancelCandidate = order },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "Order ဖျက်သိမ်းရန်",
                                    color = Color.Red,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (compact) 9.sp else 10.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    shortcutOrderId?.let { id ->
        val target = orders.firstOrNull { it.id == id }
        if (target == null) shortcutOrderId = null
        else CreatorOrderShortcutsDialog(target, onDismiss = { shortcutOrderId = null })
    }

    // Unified cancellation prompt for BOTH Order Creator (Driver) and Staff (Admin/Monitor/SuperAdmin),
    // covering both in-app and transferred orders before arrival/departure.
    com.christayza.pickuptaxi.ui.components.orders.StaffOrderCancellationFlow(
        order = cancelCandidate,
        staffRole = creatorRole,
        isEnglishMode = false,
        onDismiss = { cancelCandidate = null }
    )
}
