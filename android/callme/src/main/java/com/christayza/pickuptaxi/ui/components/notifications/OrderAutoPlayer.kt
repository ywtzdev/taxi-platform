package com.christayza.pickuptaxi.ui.components.notifications

import kotlinx.coroutines.CancellationException

import androidx.compose.runtime.collectAsState

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.utils.IncomingOrderIntroPlayer
import com.christayza.pickuptaxi.utils.OrderPlaybackAudioFocus
import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy
import com.taxi.core.utils.OrderAudioBoost
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore
import android.content.Context

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.formatKs
import com.christayza.pickuptaxi.utils.triggerSystemNotificationAndWakeLock
import com.taxi.core.utils.LiveQueryManager
import com.christayza.pickuptaxi.viewmodels.OrderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import kotlin.math.roundToInt
import com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy

@Composable
fun OrderAutoPlayer(
    allOrders: List<RideOrder>,
    currentPhone: String,
    currentUserId: String = "",
    ignoredOrderIds: List<String>,
    appStartTime: Long,
    orderViewModel: OrderViewModel? = null,
    onTriggerNoti: (RideOrder) -> Unit,
    onRemoveNoti: (RideOrder) -> Unit
) {
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    val smartOfferRevision by SmartDispatchOfferStore.visibilityRevision.collectAsState()
    val playbackWake = remember { kotlinx.coroutines.flow.MutableStateFlow("") }
    if (sessionEpoch.isBlank() || SessionEventGate.snapshot()?.phone != currentPhone) return
    val context = LocalContext.current
    var playingOrderId by remember { mutableStateOf<String?>(null) }
    val finishedOrderIds = remember { mutableStateMapOf<String, Long>() }
    val frozenOrderIds = remember { mutableStateMapOf<String, Long>() }

    val currentOrders by rememberUpdatedState(allOrders)
    val currentIgnoredIds by rememberUpdatedState(ignoredOrderIds)
    val notifiedOrderIds = remember { mutableStateListOf<String>() }

    var alertClock by remember { mutableStateOf(com.christayza.pickuptaxi.utils.ServerClock.now()) }

    LaunchedEffect(sessionEpoch) {
        while (true) {
            alertClock = com.christayza.pickuptaxi.utils.ServerClock.now()
            delay(1_000L)
        }
    }

    LaunchedEffect(sessionEpoch) {
        LiveQueryManager.onReconnectSuccess.collect { timestamp ->
            if (timestamp > 0L) {
                try {
                    // Reconnect logic handling
                } catch (e: Exception) {
                    com.taxi.core.core.logging.AppLog.w("OrderAutoPlayer", "Handled exception: " + e.javaClass.simpleName, e)
                }
            }
        }
    }

    LaunchedEffect(sessionEpoch, allOrders, smartOfferRevision) {
        val now = com.christayza.pickuptaxi.utils.ServerClock.now()
        allOrders.forEach { order ->
            if (order.status == "pending" && !order.iceOrder && !isOwnOrder(order, currentPhone, currentUserId) &&
                smartOfferVisible(context, order) && incomingAlertFresh(context, order, appStartTime, now) && incomingAlertOpen(context, order, now)) {
                OrderAcceptGate.register(context, order.id, order.audioBase64.isNotBlank())
                if (!notifiedOrderIds.contains(OrderAlertPolicy.key(order)) && !OrderAlertPolicy.isIgnored(currentIgnoredIds, order)) {
                    notifiedOrderIds.add(OrderAlertPolicy.key(order))
                    triggerSystemNotificationAndWakeLock(context, "Call Me Taxi", "Order ID: ${OrderDisplayId.forOrder(order)} အသစ်ဝင်ရောက်နေပါသည်။")
                    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
                            com.christayza.pickuptaxi.utils.NotificationSoundManager.playOrder(context)
                        }) {
                        com.christayza.pickuptaxi.utils.NotificationSoundManager.playOrder(context)
                    }
                }
            }
        }
    }

    LaunchedEffect(sessionEpoch, allOrders) {
        allOrders.forEach { order ->
            if (com.christayza.pickuptaxi.utils.IncomingOrderAlertFreshness.isTransientStatusFresh(order.timestamp, appStartTime)) {
                if (order.status == "accepted" && !finishedOrderIds.containsKey(order.id) && !isOwnOrder(order, currentPhone, currentUserId)) {
                    finishedOrderIds[order.id] = com.christayza.pickuptaxi.utils.ServerClock.now()
                }
                val isIce = !order.status.equals("cancelled", ignoreCase = true) &&
                    !order.status.equals("canceled", ignoreCase = true) &&
                    !order.status.equals("deleted", ignoreCase = true) &&
                    (order.iceOrder || order.status.equals("frozen", ignoreCase = true))
                if (isIce && !frozenOrderIds.containsKey(order.id)) {
                    frozenOrderIds[order.id] = com.christayza.pickuptaxi.utils.ServerClock.now()
                    if (!com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
                            com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(context)
                        }) {
                        com.christayza.pickuptaxi.utils.NotificationSoundManager.playSystem(context)
                    }
                }
            }
        }
    }

    // Garbage Collection Timer
    LaunchedEffect(sessionEpoch) {
        while (true) {
            val now = com.christayza.pickuptaxi.utils.ServerClock.now()
            finishedOrderIds.entries.removeIf { now - it.value > 3000 }
            frozenOrderIds.entries.removeIf { now - it.value > 12000 }
            delay(2000)
        }
    }

    // Eligibility changes wake playback locally, without more backend polling.
    LaunchedEffect(sessionEpoch, allOrders, smartOfferRevision, ignoredOrderIds) {
        playbackWake.value = allOrders.filter { order ->
            order.status == "pending" && !order.iceOrder && !isOwnOrder(order, currentPhone, currentUserId) &&
                !OrderAlertPolicy.isIgnored(currentIgnoredIds, order) && smartOfferVisible(context, order) &&
                incomingAlertFresh(context, order, appStartTime) && incomingAlertOpen(context, order)
        }.map { OrderAlertPolicy.key(it) }.sorted().joinToString("|")
    }
    // Audio Player Loop
    LaunchedEffect(sessionEpoch) {
        var loopIndex = 0
        while (true) {
            val wakeVersion = playbackWake.value
            val playList = currentOrders.filter {
                it.status == "pending" && !it.iceOrder && incomingAlertFresh(context, it, appStartTime) && incomingAlertOpen(context, it) &&
                        smartOfferVisible(context, it) &&
                        !isOwnOrder(it, currentPhone, currentUserId) && !OrderAlertPolicy.isIgnored(currentIgnoredIds, it)
            }.sortedBy { it.timestamp }

            if (playList.isNotEmpty()) {
                if (loopIndex >= playList.size) loopIndex = 0
                val orderToPlay = playList[loopIndex]

                if (orderToPlay.audioBase64.isNotEmpty()) {
                    var ownedPlayer: MediaPlayer? = null
                    var ownedFile: File? = null
                    var ownedFocus: OrderPlaybackAudioFocus.Lease? = null
                    try {
                        SessionEventGate.requireCurrent(sessionEpoch)
                        val source = orderToPlay.audioBase64.trim()
                        val secureSource = source.replace("http://", "https://")

                        val mp = MediaPlayer()
                        ownedPlayer = mp
                        mp.apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .build()
                            )
                        
                            OrderAudioBoost.attach(this)
                            OrderAutoAudioPolicy.bindRecordedPlayer(context, this)
}

                        var playedToCompletion = false
                        mp.setOnCompletionListener { playedToCompletion = true }
                        if (secureSource.startsWith("http://") || secureSource.startsWith("https://")) {
                            withContext(Dispatchers.IO) {
                                if (com.christayza.pickuptaxi.core.backend.BackendMedia.isFederated(secureSource))
                                    com.christayza.pickuptaxi.core.backend.BackendMedia.setDataSource(mp, context, secureSource)
                                else mp.setDataSource(secureSource)
                                mp.prepare()
                            }
                            // Wait first so mp is NOT released before the intro finishes.
                            if (!smartOfferVisible(context, orderToPlay) ||
                                (SmartDispatchOfferStore.isSequential(context, orderToPlay.id) &&
                                    currentOrders.firstOrNull { it.id == orderToPlay.id }?.let { incomingAlertOpen(context, it) } != true)) continue
                            ownedFocus = OrderPlaybackAudioFocus.acquireForeground(context)
                            IncomingOrderIntroPlayer.playAndWait(context, customerOrder = com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(OrderDisplayId.forOrder(orderToPlay), orderToPlay.customerPortalOrder))
                            OrderAutoAudioPolicy.applyRecordedPlayer(context, mp)
                            SessionEventGate.requireCurrent(sessionEpoch)
                            if (!smartOfferVisible(context, orderToPlay) ||
                                (SmartDispatchOfferStore.isSequential(context, orderToPlay.id) &&
                                    currentOrders.firstOrNull { it.id == orderToPlay.id }?.let { incomingAlertOpen(context, it) } != true)) continue
                            check(OrderAutoAudioPolicy.startIfCurrent(context, mp)) { "SESSION_CLOSED" }
                            playingOrderId = orderToPlay.id
                        } else {
                            withContext(Dispatchers.IO) {
                                val bytes = android.util.Base64.decode(secureSource, android.util.Base64.DEFAULT)
                                val file = File.createTempFile("auto_play", ".m4a", context.cacheDir)
                                try {
                                    file.writeBytes(bytes)
                                    FileInputStream(file).use { fis ->
                                        mp.setDataSource(fis.fd)
                                    }
                                    mp.prepare()
                                } finally {
                                    file.delete()
                                }
                            }
                            // Wait first so mp is NOT released before the intro finishes.
                            if (!smartOfferVisible(context, orderToPlay) ||
                                (SmartDispatchOfferStore.isSequential(context, orderToPlay.id) &&
                                    currentOrders.firstOrNull { it.id == orderToPlay.id }?.let { incomingAlertOpen(context, it) } != true)) continue
                            ownedFocus = OrderPlaybackAudioFocus.acquireForeground(context)
                            IncomingOrderIntroPlayer.playAndWait(context, customerOrder = com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(OrderDisplayId.forOrder(orderToPlay), orderToPlay.customerPortalOrder))
                            OrderAutoAudioPolicy.applyRecordedPlayer(context, mp)
                            SessionEventGate.requireCurrent(sessionEpoch)
                            if (!smartOfferVisible(context, orderToPlay) ||
                                (SmartDispatchOfferStore.isSequential(context, orderToPlay.id) &&
                                    currentOrders.firstOrNull { it.id == orderToPlay.id }?.let { incomingAlertOpen(context, it) } != true)) continue
                            check(OrderAutoAudioPolicy.startIfCurrent(context, mp)) { "SESSION_CLOSED" }
                            playingOrderId = orderToPlay.id
                        }

                        // Once an incoming recording starts, accepted/taken state is UI truth only;
                        // it must not truncate the announcement for slower recipients. Explicit
                        // ignore/cancel/freeze still owns an audio stop when that state is visible.
                        while (SessionEventGate.isCurrent(sessionEpoch) && (mp.isPlaying || com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.isHeldByAnnouncement(mp))) {
                            val latest = currentOrders.firstOrNull { it.id == orderToPlay.id }
                            val cancelledOrFrozen = latest != null && (
                                latest.iceOrder ||
                                    latest.status.equals("frozen", ignoreCase = true) ||
                                    latest.status.equals("cancelled", ignoreCase = true) ||
                                    latest.status.equals("canceled", ignoreCase = true) ||
                                    latest.status.equals("deleted", ignoreCase = true)
                                )
                            // Exclusive Distance recipients lose both popup and recording at the same turn boundary.
                            val sequentialOfferEnded = SmartDispatchOfferStore.isSequential(context, orderToPlay.id) &&
                                (latest == null || !incomingAlertOpen(context, latest))
                            val ignoredNow = OrderAlertPolicy.isIgnored(currentIgnoredIds, latest ?: orderToPlay)
                            if (sequentialOfferEnded || cancelledOrFrozen || ignoredNow) {
                                mp.stop()
                                break
                            }
                            delay(200)
                        }
                        if (playedToCompletion && SessionEventGate.isCurrent(sessionEpoch)) {
                            OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.taxi.core.core.logging.AppLog.w("OrderAutoPlayer", "Handled exception: " + e.javaClass.simpleName, e)
                        if (SessionEventGate.isCurrent(sessionEpoch)) {
                            OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                        }
                    } finally {
                        try {
                            ownedPlayer?.let { player ->
                                OrderAutoAudioPolicy.unbindRecordedPlayer(player)
                                runCatching { OrderAudioBoost.release(player) }
                                runCatching { player.release() }
                            }
                            ownedFile?.delete()
                            playingOrderId = null
                        } finally {
                            ownedFocus?.close()
                        }
                    }
                } else if (com.christayza.pickuptaxi.utils.CustomerOrderIntroPolicy.isCustomer(OrderDisplayId.forOrder(orderToPlay), orderToPlay.customerPortalOrder)) {
                    // A Customer booking without a recording still announces cus.wav.
                    // The same session/offer eligibility and shared gate remain authoritative.
                    var lease: OrderPlaybackAudioFocus.Lease? = null
                    try {
                        SessionEventGate.requireCurrent(sessionEpoch)
                        if (smartOfferVisible(context, orderToPlay) && incomingAlertOpen(context, orderToPlay)) {
                            lease = OrderPlaybackAudioFocus.acquireForeground(context)
                            playingOrderId = orderToPlay.id
                            IncomingOrderIntroPlayer.playAndWait(context, customerOrder = true)
                            if (SessionEventGate.isCurrent(sessionEpoch)) {
                                OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.taxi.core.core.logging.AppLog.w("OrderAutoPlayer", "Handled exception: " + e.javaClass.simpleName, e)
                        if (SessionEventGate.isCurrent(sessionEpoch)) {
                            OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                        }
                    } finally {
                        playingOrderId = null
                        lease?.close()
                    }
                }
                loopIndex++
                kotlinx.coroutines.withTimeoutOrNull(7000L) {
                    playbackWake.first { it != wakeVersion }
                }
            } else {
                loopIndex = 0
                kotlinx.coroutines.withTimeoutOrNull(3000L) {
                    playbackWake.first { it != wakeVersion }
                }
            }
        }
    }

    val validOrdersForUI = allOrders.filter { order ->
        if (OrderAlertPolicy.isIgnored(currentIgnoredIds, order)) return@filter false

        val isIce = !order.status.equals("cancelled", ignoreCase = true) &&
                    !order.status.equals("canceled", ignoreCase = true) &&
                    !order.status.equals("deleted", ignoreCase = true) &&
                    (order.iceOrder || order.status.equals("frozen", ignoreCase = true))
        if (isIce) {
            return@filter frozenOrderIds.containsKey(order.id)
        }

        incomingAlertFresh(context, order, appStartTime, alertClock) && !isOwnOrder(order, currentPhone, currentUserId) &&
                (order.status != "pending" || smartOfferVisible(context, order)) &&
                ((order.status == "pending" && incomingAlertOpen(context, order, alertClock)) ||
                    (order.status == "accepted" && finishedOrderIds.containsKey(order.id)))
    }.sortedBy { it.timestamp }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(top = 152.dp, bottom = 168.dp, start = 8.dp, end = 8.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Fake cards share this stack, but never the real-order audio/accept pipeline.
            TestOrderFloatingCards(currentPhone = currentPhone, sessionEpoch = sessionEpoch)
            validOrdersForUI.forEach { order ->
                key(OrderAlertPolicy.key(order)) {
                    val isPlaying = playingOrderId == order.id
                    val isIce = !order.status.equals("cancelled", ignoreCase = true) &&
                    !order.status.equals("canceled", ignoreCase = true) &&
                    !order.status.equals("deleted", ignoreCase = true) &&
                    (order.iceOrder || order.status.equals("frozen", ignoreCase = true))
                    val isAccepted = order.status == "accepted"

                    val scale = if (isPlaying) {
                        val transition = rememberInfiniteTransition(label = "order-pulse")
                        val animatedScale by transition.animateFloat(
                            initialValue = 1f, targetValue = 1.05f,
                            animationSpec = infiniteRepeatable(animation = tween(400, easing = LinearEasing), repeatMode = RepeatMode.Reverse),
                            label = "scale"
                        )
                        animatedScale
                    } else 1f
                    val offsetX = remember { Animatable(0f) }
                    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()

                    val bgColor: Color
                    val textColor: Color
                    val iconVector: androidx.compose.ui.graphics.vector.ImageVector
                    val mainText: String
                    val dongText: String?

                    when {
                        isIce -> {
                            bgColor = Color(0xFF1E88E5); textColor = Color.White; iconVector = Icons.Default.AcUnit
                            mainText = OrderDisplayId.forOrder(order)
                            dongText = "ဖျက်သိမ်းလိုက်ပါပြီ ❌"
                        }
                        isAccepted -> {
                            bgColor = Color(0xFF4CAF50); textColor = Color.White; iconVector = Icons.Default.CheckCircle
                            mainText = OrderDisplayId.forOrder(order)
                            val taker = if(order.acceptedById.isNotEmpty()) order.acceptedById else "Driver"
                            dongText = "User ID: $taker က ယူသွားပါပြီ ✔"
                        }
                        else -> {
                            bgColor = if (isPlaying) Color.Red else SecondaryColor; textColor = if (isPlaying) Color.White else PrimaryColor
                            iconVector = if (isPlaying) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.NotificationsActive
                            mainText = OrderDisplayId.forOrder(order)
                            dongText = if (order.isDongOrder) "ဒုံးစျေး: ${formatKs(order.dongPrice.toLong())}" else null
                        }
                    }

                    Card(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        scope.launch {
                                            if (offsetX.value > 200f || offsetX.value < -200f) {
                                                offsetX.animateTo(if (offsetX.value > 0) 1000f else -1000f, tween(200))
                                                onRemoveNoti(order)
                                            } else { offsetX.animateTo(0f, tween(200)) }
                                        }
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        scope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                                    }
                                )
                            }
                            .clickable { if (!isIce && !isAccepted) onTriggerNoti(order) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = bgColor),
                        elevation = CardDefaults.cardElevation(if (isPlaying) 12.dp else 4.dp)
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = iconVector, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                com.christayza.pickuptaxi.ui.components.orders.OrderTransferOriginBadge(order)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = mainText, color = textColor, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                    if (dongText != null) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(text = dongText, fontWeight = FontWeight.Bold, color = if (isPlaying || isIce || isAccepted) Color.White else Color(0xFF9C27B0), fontSize = 12.sp)
                                    }
                                }

                                if (order.customerPortalOrder) Text(order.customerName.ifBlank { "Customer" },
                                    color = textColor, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!isIce && !isAccepted) {
                                    if (order.pickupAddress.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(text = "📍 ${order.pickupAddress}", color = textColor.copy(alpha = 0.8f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (order.dropoffAddress.isNotEmpty() && order.dropoffAddress != "အမည်မသိနေရာ") {
                                        Text(text = "🏠 ${order.dropoffAddress}", color = textColor.copy(alpha = 0.8f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun isOwnOrder(order: RideOrder, currentPhone: String, currentUserId: String): Boolean {
    val phoneMatch = currentPhone.isNotBlank() && order.createdBy.isNotBlank() && order.createdBy == currentPhone
    val userIdMatch = currentUserId.isNotBlank() && order.creatorId.isNotBlank() && order.creatorId == currentUserId
    return phoneMatch || userIdMatch
}

private fun smartOfferVisible(context: Context, order: RideOrder): Boolean =
    order.dispatchRevision != 1 || SmartDispatchOfferStore.isOfferedForOrder(context, order)

private fun incomingAlertOpen(context: Context, order: RideOrder, now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()): Boolean {
    if (order.dispatchRevision == 1 && (SmartDispatchOfferStore.isSequential(context, order.id) ||
        (order.dispatchType.equals("DISTANCE", ignoreCase = true) &&
            SmartDispatchOfferStore.wave(context, order.id) == "GLOBAL"))) {
        val deadline = SmartDispatchOfferStore.alertExpiresAt(context, order.id, OrderAlertPolicy.expiresAt(order))
        return SmartDispatchOfferStore.isOfferedForOrder(context, order, now) && deadline > now
    }
    return OrderAlertPolicy.isOpen(order, now)
}

private fun incomingAlertFresh(context: Context, order: RideOrder, appStartTime: Long, now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()): Boolean {
    if (order.status == "pending") {
        if (order.dispatchRevision == 1 && (SmartDispatchOfferStore.isSequential(context, order.id) ||
            (order.dispatchType.equals("DISTANCE", ignoreCase = true) &&
                SmartDispatchOfferStore.wave(context, order.id) == "GLOBAL"))) {
            val offeredAt = if (SmartDispatchOfferStore.isSequential(context, order.id))
                SmartDispatchOfferStore.acceptNotBefore(context, order.id)
            else SmartDispatchOfferStore.acceptNotBefore(context, order.id) - 3_000L
            // A valid private offer is fresh even if this app opened mid-sequence.
            return offeredAt > 0L && offeredAt <= now && incomingAlertOpen(context, order, now)
        }
        // Any pending order with an open server alert window (120s TTL / release / repeat)
        // is live for this session and must never be hidden behind appStartTime.
        return com.christayza.pickuptaxi.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(
            incomingAlertOpen(context, order, now)
        )
    }
    return com.christayza.pickuptaxi.utils.IncomingOrderAlertFreshness.isTransientStatusFresh(
        order.timestamp,
        appStartTime
    )
}
