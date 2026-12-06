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
import java.io.FileInputStream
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

@Composable
internal fun StaffActiveOrderRouteEditDialog(
    order: RideOrder,
    isEnglishMode: Boolean,
    onDismiss: () -> Unit
) {
    if (order.customerPortalOrder) {
        StaffCustomerReviewEditor(order = order, onDismiss = onDismiss)
        return
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var pickupAddress by remember(order.id, order.pickupAddress) {
        mutableStateOf(order.pickupAddress)
    }
    var dropoffAddress by remember(order.id, order.dropoffAddress) {
        mutableStateOf(order.dropoffAddress)
    }
    var busy by remember(order.id) { mutableStateOf(false) }
    var errorMessage by remember(order.id) { mutableStateOf<String?>(null) }
    var locationTarget by remember(order.id) { mutableStateOf<String?>(null) }
    var selectedPickupLink by remember(order.id) { mutableStateOf<String?>(null) }
    var selectedDropoffLink by remember(order.id) { mutableStateOf<String?>(null) }
    locationTarget?.let { target ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { locationTarget = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            com.christayza.pickuptaxi.ui.screens.customer.CustomerShowcaseMapPicker(
                if (target == "pickup") "စမှတ်ရွေးရန်" else "ဆုံးမှတ်ရွေးရန်", null,
                { locationTarget = null }) { point, name ->
                val link = "https://maps.google.com/?q=${point.latitude},${point.longitude}"
                if (target == "pickup") { pickupAddress = name; selectedPickupLink = link }
                else { dropoffAddress = name; selectedDropoffLink = link }
                locationTarget = null
            }
        }
    }

    val pickup = pickupAddress.trim()
    val dropoff = dropoffAddress.trim()
    val canSave = !busy &&
        pickup.isNotBlank() &&
        dropoff.isNotBlank() &&
        pickup.length <= 512 &&
        dropoff.length <= 512

    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                if (isEnglishMode) "Edit Order Route" else "Order စမှတ် / ဆုံးမှတ် ပြင်ရန်",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(OrderDisplayId.forOrder(order), color = PrimaryColor, fontWeight = FontWeight.Bold)
                Row {
                    TextButton(onClick = { locationTarget = "pickup" }, enabled = !busy) { Text("စမှတ် နေရာရွေးရန်") }
                    TextButton(onClick = { locationTarget = "dropoff" }, enabled = !busy) { Text("ဆုံးမှတ် နေရာရွေးရန်") }
                }

                androidx.compose.material3.OutlinedTextField(
                    value = pickupAddress,
                    onValueChange = { if (it.length <= 512) pickupAddress = it },
                    label = { Text(if (isEnglishMode) "Pickup" else "စမှတ်") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy
                )

                androidx.compose.material3.OutlinedTextField(
                    value = dropoffAddress,
                    onValueChange = { if (it.length <= 512) dropoffAddress = it },
                    label = { Text(if (isEnglishMode) "Destination" else "ဆုံးမှတ်") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy
                )

                Text(
                    if (isEnglishMode) {
                        "Save changes the same pending order only. It does not repeat or notify drivers."
                    } else {
                        "Save သည် လက်ရှိ pending Order တစ်ခု၏ စမှတ်/ဆုံးမှတ်ကိုသာ ပြင်မည်။ Repeat/Driver alert ကို အလိုအလျောက် မလုပ်ပါ။"
                    },
                    color = Color.Gray
                )
                errorMessage?.let { Text(it, color = Color.Red) }
            }
        },
        confirmButton = {
            androidx.compose.material3.Button(
                enabled = canSave,
                onClick = {
                    if (!canSave) return@Button
                    busy = true
                    errorMessage = null
                    scope.launch {
                        runCatching {
                            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                                "STAFF_UPDATE_ORDER_ROUTE",
                                org.json.JSONObject()
                                    .put("orderId", order.id)
                                    .put("pickupAddress", pickup)
                                    .put("dropoffAddress", dropoff).apply {
                                        selectedPickupLink?.let { put("pickupMapLink", it) }
                                        selectedDropoffLink?.let { put("dropoffMapLink", it) }
                                    }
                            )
                        }.onSuccess {
                            Toast.makeText(
                                context,
                                if (isEnglishMode) "Order route saved." else "Order စမှတ်/ဆုံးမှတ် ပြင်ပြီးပါပြီ။",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDismiss()
                        }.onFailure { error ->
                            errorMessage = error.message
                                ?: if (isEnglishMode) "Save failed. Nothing changed." else "Save မအောင်မြင်ပါ။ ဘာမှမပြောင်းပါ။"
                        }
                        busy = false
                    }
                }
            ) {
                Text(if (busy) "သိမ်းနေသည်…" else "Save")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(if (isEnglishMode) "Close" else "မလုပ်ပါ")
            }
        }
    )
}

@Composable
internal fun CreatorOrderStatusRow(
    order: RideOrder,
    onOpenPrivateChat: (String) -> Unit,
    compact: Boolean,
    emphasizeDriverInfo: Boolean = false,
    onOpenShortcuts: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val accepted = order.acceptedBy.isNotBlank() || order.acceptedById.isNotBlank()
    val driverName = if (com.taxi.core.ui.components.orders.TransferOrderUiPolicy.hasDriver(order)) com.taxi.core.ui.components.orders.TransferOrderUiPolicy.participantLabel(order, creator = false) else "ရှာဖွေနေဆဲ"
    val driverPhone = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.driverPhone(order)

    Column(modifier = Modifier.fillMaxWidth()) {
        ScheduledOrderBadge(order)
        Surface(
            modifier = Modifier.fillMaxWidth().then(if (onOpenShortcuts != null) Modifier.clickable { onOpenShortcuts() } else Modifier),
            shape = RoundedCornerShape(9.dp),
            color = Color.White,
            tonalElevation = 1.dp
        ) {
            Row(
                modifier = Modifier.padding(
                    start = if (compact) 7.dp else 9.dp,
                    end = 3.dp,
                    top = if (compact) 2.dp else 4.dp,
                    bottom = if (compact) 2.dp else 4.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.DirectionsCar,
                    contentDescription = "Driver car",
                    tint = if (accepted) Color(0xFF1565C0) else Color.Gray,
                    modifier = Modifier.size(if (compact) 18.dp else 21.dp)
                )
                Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
                Box(
                    modifier = Modifier
                        .size(if (compact) 6.dp else 7.dp)
                        .background(if (accepted) Color(0xFF4CAF50) else Color(0xFFFFB300), CircleShape)
                )
                Spacer(Modifier.width(if (compact) 5.dp else 7.dp))
                Column(modifier = Modifier.weight(1f).then(if (onOpenShortcuts != null) Modifier.clickable { onOpenShortcuts() } else Modifier)) {
                    com.christayza.pickuptaxi.ui.components.orders.OrderTransferOriginBadge(order)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = OrderDisplayId.forOrder(order),
                            color = PrimaryColor,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = if (compact) 10.sp else 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "  •  $driverName",
                            color = if (accepted) Color(0xFF2E7D32) else Color.Gray,
                            fontWeight = FontWeight.Bold,
                            fontSize = if (emphasizeDriverInfo) 16.sp else if (compact) 9.sp else 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order) + if (driverPhone.isNotBlank()) " • $driverPhone" else "",
                        color = if (driverPhone.isNotBlank()) Color(0xFF455A64) else Color.Gray,
                        fontSize = if (emphasizeDriverInfo) 15.sp else if (compact) 8.sp else 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (driverPhone.isNotBlank()) {
                            Modifier.clickable { openDialer(context, driverPhone) }
                        } else Modifier
                    )
                }

                CompactOrderAudioButton(order.audioBase64, compact)
                if (driverPhone.isNotBlank()) {
                    IconButton(
                        onClick = { openDialer(context, driverPhone) },
                        modifier = Modifier.size(if (compact) 27.dp else 30.dp)
                    ) {
                        Icon(Icons.Default.Phone, "Call driver", tint = Color(0xFF388E3C), modifier = Modifier.size(if (compact) 15.dp else 17.dp))
                    }
                }
                IconButton(
                    onClick = { if (accepted) onOpenPrivateChat(order.id) },
                    enabled = accepted,
                    modifier = Modifier.size(if (compact) 27.dp else 30.dp)
                ) {
                    Icon(
                        Icons.Default.ChatBubbleOutline,
                        "Private chat",
                        tint = if (accepted) PrimaryColor else Color.LightGray,
                        modifier = Modifier.size(if (compact) 16.dp else 18.dp)
                    )
                }
            }
        }
    }
}

/**
 * The poster's shortcuts for one order - the same server actions as "Your Orders"
 * (Lock / Unlock, Repeat) and "Active Orders" (Ice). Lock, Repeat and Ice exist only while nobody took it.
 */
@Composable
internal fun CreatorOrderShortcutsDialog(order: RideOrder, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var busy by remember(order.id) { mutableStateOf(false) }
    var confirmIce by remember(order.id) { mutableStateOf(false) }
    val pending = order.status.equals("pending", ignoreCase = true) && !order.iceOrder
    fun run(action: String, payload: JSONObject, ok: String, fail: String, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            runCatching { V39BusinessApi.call(action = action, payload = payload) }
                .onSuccess {
                    Toast.makeText(context, ok, Toast.LENGTH_SHORT).show()
                    AppSyncCoordinator.requestOrderRefresh(order.id, "CREATOR_TRAY_$action")
                    after()
                }
                .onFailure { Toast.makeText(context, it.message ?: fail, Toast.LENGTH_LONG).show() }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(OrderDisplayId.forOrder(order), fontWeight = FontWeight.Bold, color = PrimaryColor) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // The poster opens the order detail and
                // sees the normal order information together with the transfer action.
                com.christayza.pickuptaxi.ui.components.orders.OrderInformationCard(order = order, compact = true)
                com.christayza.pickuptaxi.ui.components.orders.OrderTransferSection(order, canTransfer = true)
                if (!pending) {
                    Text("ယာဉ်မောင်း ကောက်ယူပြီးသား Order ဖြစ်၍ Lock / Repeat / ရေခဲ မလုပ်နိုင်တော့ပါ။", fontSize = 13.sp, color = Color.DarkGray)
                } else {
                    if (order.isLocked) Text("🔒 Lock ထားပါသည် — Unlock မလုပ်မချင်း လက်ခံ၍မရပါ။", color = Color(0xFFC62828), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Button(
                        onClick = {
                            run("SET_ORDER_LOCK", JSONObject().put("orderId", order.id).put("locked", !order.isLocked),
                                if (order.isLocked) "Order Unlock လုပ်ပြီးပါပြီ။" else "Order Lock လုပ်ပြီးပါပြီ။", "Lock/Unlock မအောင်မြင်ပါ။")
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(if (order.isLocked) Icons.Default.LockOpen else Icons.Default.Lock, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (order.isLocked) "Unlock" else "Lock")
                    }
                    OutlinedButton(
                        onClick = {
                            run("RE_ALERT_ORDER", JSONObject().put("orderId", order.id),
                                "ဒီ Order ကို ၂ မိနစ် ပြန်သတိပေးနေပါပြီ။", "ပြန်သတိပေးမှု မအောင်မြင်ပါ။")
                        },
                        enabled = !busy && !order.isLocked,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Repeat, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Repeat")
                    }
                    Button(
                        onClick = { confirmIce = true },
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00BCD4)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.AcUnit, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("ရေခဲ (ဖျက်သိမ်းသို့ ပို့မည်)", color = Color.White)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("ပိတ်မည်") } }
    )
    if (confirmIce) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmIce = false },
            title = { Text("ရေခဲ", fontWeight = FontWeight.Bold, color = Color(0xFF00838F)) },
            text = { Text("${OrderDisplayId.forOrder(order)} ကို ဖျက်သိမ်းသို့ ပို့မှာ သေချာပါသလား?") },
            confirmButton = {
                Button(
                    onClick = {
                        run("SET_ORDER_FREEZE", JSONObject().put("orderId", order.id),
                            "Order ကို ဖျက်သိမ်းသို့ ပို့လိုက်ပါပြီ။", "ရေခဲ မအောင်မြင်ပါ။") { confirmIce = false; onDismiss() }
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00BCD4))
                ) { Text("ပို့မည်", color = Color.White) }
            },
            dismissButton = { TextButton(onClick = { confirmIce = false }, enabled = !busy) { Text("မလုပ်ပါ") } }
        )
    }
}

@Composable
private fun CompactOrderAudioButton(source: String, compact: Boolean) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var player by remember(source) { mutableStateOf<MediaPlayer?>(null) }
    var loading by remember(source) { mutableStateOf(false) }
    var playing by remember(source) { mutableStateOf(false) }

    DisposableEffect(source) {
        onDispose {
            runCatching { player?.stop() }
            runCatching { OrderAudioBoost.release(player); player?.release() }
            player = null
        }
    }

    IconButton(
        onClick = {
            if (source.isBlank() || loading) return@IconButton
            val existing = player
            if (existing != null) {
                if (existing.isPlaying) {
                    existing.pause()
                    playing = false
                } else {
                    OrderAutoAudioPolicy.startIfCurrent(context, existing)
                    playing = true
                }
            } else {
                val epoch = SessionEventGate.snapshot()?.epoch ?: return@IconButton
                loading = true
                scope.launch {
                    runCatching {
                        val prepared = preparePlayer(context, source)
                        if (!SessionEventGate.isCurrent(epoch)) {
                            runCatching { prepared.release() }
                            return@runCatching
                        }
                        prepared.setOnCompletionListener {
                            playing = false
                            runCatching { it.seekTo(0) }
                        }
                        player = prepared
                        OrderAutoAudioPolicy.startIfCurrent(context, prepared)
                        playing = true
                    }.onFailure {
                        Toast.makeText(context, "အသံဖိုင် ဖွင့်၍မရပါ", Toast.LENGTH_SHORT).show()
                    }
                    loading = false
                }
            }
        },
        enabled = source.isNotBlank(),
        modifier = Modifier.size(if (compact) 27.dp else 30.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(if (compact) 13.dp else 15.dp), strokeWidth = 2.dp, color = PrimaryColor)
        } else {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                "Order audio",
                tint = if (source.isNotBlank()) PrimaryColor else Color.LightGray,
                modifier = Modifier.size(if (compact) 17.dp else 19.dp)
            )
        }
    }
}

private suspend fun preparePlayer(context: Context, rawSource: String): MediaPlayer = withContext(Dispatchers.IO) {
    val source = rawSource.trim().replace("http://", "https://")
    val player = MediaPlayer()
    try {
        OrderAutoAudioPolicy.bindRecordedPlayer(context, player)
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
        )
        OrderAudioBoost.attach(player)
        if (source.startsWith("https://")) {
            if (com.christayza.pickuptaxi.core.backend.BackendMedia.isFederated(source))
                com.christayza.pickuptaxi.core.backend.BackendMedia.setDataSource(player, context, source)
            else player.setDataSource(source)
            player.prepare()
        } else {
            val temp = File.createTempFile("creator_order_audio", ".m4a", context.cacheDir)
            try {
                temp.writeBytes(Base64.decode(source, Base64.DEFAULT))
                FileInputStream(temp).use { fis ->
                    player.setDataSource(fis.fd)
                }
                player.prepare()
            } finally {
                temp.delete()
            }
        }
        player
    } catch (e: Exception) {
        runCatching { OrderAudioBoost.release(player) }
        runCatching { player.release() }
        throw e
    }
}

private fun openDialer(context: Context, phone: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
    }
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun StaffSwipeCancelRow(
    order: RideOrder,
    onOpenPrivateChat: (String) -> Unit,
    canSwipeCancel: Boolean,
    canSwipeRepeat: Boolean,
    onSwipeCancel: (RideOrder) -> Unit,
    onSwipeRepeat: (RideOrder) -> Unit,
    onEditOrder: (RideOrder) -> Unit
) {
    val swipeState = rememberSwipeToDismissBoxState(
        positionalThreshold = { totalDistance -> totalDistance * 0.28f },
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    if (canSwipeRepeat) onSwipeRepeat(order)
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    if (canSwipeCancel) onSwipeCancel(order)
                    false
                }
                SwipeToDismissBoxValue.Settled -> true
            }
        }
    )

    SwipeToDismissBox(
        state = swipeState,
        enableDismissFromStartToEnd = canSwipeRepeat,
        enableDismissFromEndToStart = canSwipeCancel,
        backgroundContent = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (canSwipeRepeat) "🔁 Repeat" else "",
                    color = Color(0xFF1565C0),
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    if (canSwipeCancel) "Cancel" else "",
                    color = Color.Red,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onEditOrder(order) }
        ) {
            CreatorOrderStatusRow(
                order = order,
                onOpenPrivateChat = onOpenPrivateChat,
                compact = false,
                emphasizeDriverInfo = true
            )
        }
    }
}
