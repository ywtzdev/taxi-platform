package com.chris.mingalarpar.ui.components.notifications

import com.chris.mingalarpar.utils.OrderAutoAudioPolicy

import com.chris.mingalarpar.utils.IncomingOrderIntroPlayer
import com.taxi.core.utils.OrderAudioBoost
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.chris.mingalarpar.core.orders.OrderAcceptGate
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.utils.playNotificationSound
import com.chris.mingalarpar.utils.triggerSystemNotificationAndWakeLock
import com.taxi.core.utils.LiveQueryManager
import com.chris.mingalarpar.viewmodels.OrderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.LinkedHashSet
import kotlin.math.roundToInt
import com.chris.mingalarpar.ui.components.orders.OrderAlertPolicy
import com.chris.mingalarpar.utils.OrderPlaybackAudioFocus

@Composable
fun OrderAutoPlayer(
    allOrders: List<RideOrder>,
    currentPhone: String,
    currentUserId: String = "",
    ignoredOrderIds: List<String>,
    appStartTime: Long,
    orderViewModel: OrderViewModel? = null,
    onTriggerNoti: (RideOrder) -> Unit,
    onRemoveNoti: (String) -> Unit
) {
    val context = LocalContext.current
    // Observe offer arrival itself. Unchanged RideOrder rows must not leave a
    // newly authorized Mingalarpar offer hidden until a later timer/recompose.
    val offerRevision by SmartDispatchOfferStore.visibilityRevision.collectAsState()
    var playingOrderId by remember { mutableStateOf<String?>(null) }
    val finishedOrderIds = remember { mutableStateMapOf<String, Long>() }
    val frozenOrderIds = remember { mutableStateMapOf<String, Long>() }

    val currentOrders by rememberUpdatedState(allOrders)
    val currentIgnoredIds by rememberUpdatedState(ignoredOrderIds)
    // This is effect-internal bookkeeping, not UI state. The old SnapshotStateList
    // invalidated the full map overlay on every notification and grew forever.
    val notifiedOrderIds = remember { LinkedHashSet<String>() }

    var alertClock by remember { mutableStateOf(com.chris.mingalarpar.utils.ServerClock.now()) }

    // Do not wake/recompose the full map every five seconds when there is no
    // pending alert that can expire. The effect starts automatically when a
    // candidate order arrives and is cancelled again when the queue empties.
    val hasAlertCandidates = allOrders.any { order ->
        order.status == "pending" && !order.iceOrder &&
            com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(
                OrderAlertPolicy.isOpen(order, alertClock)
            ) &&
            !isOwnOrder(order, currentPhone, currentUserId) &&
            smartOfferVisible(context, order) && !currentIgnoredIds.contains(order.id)
    }
    LaunchedEffect(hasAlertCandidates) {
        if (!hasAlertCandidates) return@LaunchedEffect
        while (true) {
            alertClock = com.chris.mingalarpar.utils.ServerClock.now()
            delay(5_000L)
        }
    }

    LaunchedEffect(Unit) {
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

    LaunchedEffect(allOrders, offerRevision) {
        val now = com.chris.mingalarpar.utils.ServerClock.now()
        allOrders.forEach { order ->
            val alertOpen = OrderAlertPolicy.isOpen(order, now)
            if (order.status == "pending" && !order.iceOrder && !isOwnOrder(order, currentPhone, currentUserId) &&
                smartOfferVisible(context, order) &&
                com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(alertOpen)) {
                OrderAcceptGate.register(context, order.id, order.audioBase64.isNotBlank())
                val alertKey = OrderAlertPolicy.key(order)
                if (!currentIgnoredIds.contains(order.id) && notifiedOrderIds.add(alertKey)) {
                    while (notifiedOrderIds.size > 512) {
                        val iterator = notifiedOrderIds.iterator()
                        if (!iterator.hasNext()) break
                        iterator.next()
                        iterator.remove()
                    }
                    triggerSystemNotificationAndWakeLock(context, "Mingalar Par Taxi", "Order ID: ${OrderDisplayId.forOrder(order)} အသစ်ဝင်ရောက်နေပါသည်။")
                    playNotificationSound(context)
                }
            }
        }
    }

    LaunchedEffect(allOrders) {
        allOrders.forEach { order ->
            if (com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isTransientStatusFresh(order.timestamp, appStartTime)) {
                if (order.status == "accepted" && !finishedOrderIds.containsKey(order.id) && !isOwnOrder(order, currentPhone, currentUserId)) {
                    finishedOrderIds[order.id] = com.chris.mingalarpar.utils.ServerClock.now()
                }
                val isIce = order.iceOrder || order.status == "frozen"
                if (isIce && !frozenOrderIds.containsKey(order.id)) {
                    frozenOrderIds[order.id] = com.chris.mingalarpar.utils.ServerClock.now()
                    playNotificationSound(context)
                }
            }
        }
    }

    // The old timer woke every two seconds for the lifetime of Driver Home even
    // when both transient maps were empty. Only run cleanup while there is work.
    val hasTransientMarkers = finishedOrderIds.isNotEmpty() || frozenOrderIds.isNotEmpty()
    LaunchedEffect(hasTransientMarkers) {
        if (!hasTransientMarkers) return@LaunchedEffect
        while (true) {
            val now = com.chris.mingalarpar.utils.ServerClock.now()
            finishedOrderIds.entries.removeIf { now - it.value > 3000 }
            frozenOrderIds.entries.removeIf { now - it.value > 12000 }
            if (finishedOrderIds.isEmpty() && frozenOrderIds.isEmpty()) break
            delay(2000)
        }
    }

    // Preserve the existing seven-second repeat cadence while orders exist, but
    // eliminate the permanent three-second idle poll when the queue is empty.
    val hasPlayableCandidates = allOrders.any { order ->
        order.status == "pending" && !order.iceOrder &&
            com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(
                OrderAlertPolicy.isOpen(order, alertClock)
            ) &&
            smartOfferVisible(context, order) &&
            !isOwnOrder(order, currentPhone, currentUserId) && !currentIgnoredIds.contains(order.id)
    }
    LaunchedEffect(hasPlayableCandidates) {
        if (!hasPlayableCandidates) {
            playingOrderId = null
            return@LaunchedEffect
        }
        var loopIndex = 0
        while (true) {
            val playList = currentOrders.filter {
                it.status == "pending" && !it.iceOrder &&
                    com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(
                        OrderAlertPolicy.isOpen(it)
                    ) &&
                    smartOfferVisible(context, it) &&
                    !isOwnOrder(it, currentPhone, currentUserId) && !currentIgnoredIds.contains(it.id)
            }.sortedBy { it.timestamp }

            if (playList.isNotEmpty()) {
                if (loopIndex >= playList.size) loopIndex = 0
                val orderToPlay = playList[loopIndex]

                if (orderToPlay.audioBase64.isNotEmpty()) {
                    var focusAcquired = false
                    var activePlayer: MediaPlayer? = null
                    var playbackTempFile: File? = null
                    try {
                        OrderPlaybackAudioFocus.acquireForeground(context)
                        focusAcquired = true
                        val source = orderToPlay.audioBase64.trim()
                        val secureSource = source.replace("http://", "https://")

                        val mp = MediaPlayer().apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .build()
                            )

                            OrderAudioBoost.attach(this)
                            OrderAutoAudioPolicy.bindRecordedPlayer(context, this)
                        }
                        activePlayer = mp

                        var playedToCompletion = false
                        var playbackError = false
                        mp.setOnCompletionListener { playedToCompletion = true }
                        mp.setOnErrorListener { _, _, _ ->
                            playbackError = true
                            true
                        }
                        if (secureSource.startsWith("http://") || secureSource.startsWith("https://")) {
                            withContext(Dispatchers.IO) {
                                com.chris.mingalarpar.core.backend.BackendMedia.setDataSource(mp, context, secureSource)
                                mp.prepare()
                            }
                            // Wait first so mp is NOT released before the intro finishes.
                            IncomingOrderIntroPlayer.playAndWait(context)
                            OrderAutoAudioPolicy.applyRecordedPlayer(context, mp)
                            OrderAutoAudioPolicy.startRecordedPlayer(context, mp)
                            playingOrderId = orderToPlay.id
                        } else {
                            withContext(Dispatchers.IO) {
                                val bytes = android.util.Base64.decode(secureSource, android.util.Base64.DEFAULT)
                                val file = File.createTempFile("auto_play", ".m4a", context.cacheDir)
                                playbackTempFile = file
                                file.writeBytes(bytes)
                                mp.setDataSource(file.absolutePath)
                                mp.prepare()
                            }
                            // Wait first so mp is NOT released before the intro finishes.
                            IncomingOrderIntroPlayer.playAndWait(context)
                            OrderAutoAudioPolicy.applyRecordedPlayer(context, mp)
                            OrderAutoAudioPolicy.startRecordedPlayer(context, mp)
                            playingOrderId = orderToPlay.id
                        }

                        while (
                            !playbackError &&
                            (runCatching { mp.isPlaying }.getOrDefault(false) ||
                                com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.isHeldByAnnouncement(mp))
                        ) {
                            val isStillPending = currentOrders.any { it.id == orderToPlay.id && it.status == "pending" && !it.iceOrder && OrderAlertPolicy.isOpen(it) }
                            if (!isStillPending || currentIgnoredIds.contains(orderToPlay.id)) {
                                runCatching { mp.stop() }
                                break
                            }
                            delay(200)
                        }
                        if (playedToCompletion || playbackError) {
                            OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        com.taxi.core.core.logging.AppLog.w("OrderAutoPlayer", "Handled exception: " + e.javaClass.simpleName, e)
                        // Fail closed only for playback duration. A broken audio
                        // source still receives the mandatory final 3-second gate.
                        OrderAcceptGate.markAudioCompleted(context, orderToPlay.id)
                    } finally {
                        activePlayer?.let { player ->
                            runCatching { player.setOnCompletionListener(null) }
                            runCatching { player.setOnErrorListener(null) }
                            runCatching { OrderAutoAudioPolicy.unbindRecordedPlayer(player) }
                            runCatching { if (player.isPlaying) player.stop() }
                            runCatching { OrderAudioBoost.release(player) }
                            runCatching { player.release() }
                        }
                        if (focusAcquired) {
                            runCatching { OrderPlaybackAudioFocus.releaseForeground() }
                        }
                        playbackTempFile?.let { file ->
                            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                                runCatching { file.delete() }
                            }
                        }
                        playingOrderId = null
                    }
                }
                loopIndex++
                delay(7000)
            } else {
                // Queue changed while the effect was active. Exit instead of
                // polling forever; composition will restart us on the next order.
                playingOrderId = null
                break
            }
        }
    }

    // playingOrderId animates frequently while audio plays. Memoize the expensive
    // filter/sort so that animation recompositions do not rescan the whole order list.
    val frozenKeys = frozenOrderIds.keys.toSet()
    val finishedKeys = finishedOrderIds.keys.toSet()
    val validOrdersForUI = remember(
        allOrders, ignoredOrderIds, currentPhone, currentUserId,
        appStartTime, alertClock, frozenKeys, finishedKeys, offerRevision
    ) {
        allOrders.filter { order ->
            if (ignoredOrderIds.contains(order.id)) return@filter false

            val isIce = order.iceOrder || order.status == "frozen"
            if (isIce) {
                return@filter frozenKeys.contains(order.id)
            }

            if (isOwnOrder(order, currentPhone, currentUserId)) return@filter false

            if (order.status == "pending") {
                smartOfferVisible(context, order) &&
                    com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isPendingAlertFresh(
                        OrderAlertPolicy.isOpen(order, alertClock)
                    )
            } else {
                order.status == "accepted" &&
                    com.chris.mingalarpar.utils.IncomingOrderAlertFreshness.isTransientStatusFresh(
                        order.timestamp, appStartTime
                    ) &&
                    finishedKeys.contains(order.id)
            }
        }.sortedBy { it.timestamp }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 140.dp, start = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            validOrdersForUI.forEach { order ->
                key(order.id) {
                    val isPlaying = playingOrderId == order.id
                    val isIce = order.iceOrder || order.status == "frozen"
                    val isAccepted = order.status == "accepted"

                    // Do not keep an infinite animation clock for every visible
                    // order. Only the order whose audio is actively playing pulses.
                    val scale = if (isPlaying) {
                        val transition = rememberInfiniteTransition(label = "playing_order_scale")
                        val animatedScale by transition.animateFloat(
                            initialValue = 1f, targetValue = 1.05f,
                            animationSpec = infiniteRepeatable(animation = tween(400, easing = LinearEasing), repeatMode = RepeatMode.Reverse),
                            label = "scale"
                        )
                        animatedScale
                    } else {
                        1f
                    }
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
                            dongText = "ရေခဲသွားပါပြီ ❄️"
                        }
                        isAccepted -> {
                            bgColor = com.chris.mingalarpar.ui.theme.MPBrand.Success; textColor = Color.White; iconVector = Icons.Default.CheckCircle
                            mainText = OrderDisplayId.forOrder(order)
                            val taker = if(order.acceptedById.isNotEmpty()) order.acceptedById else "Driver"
                            dongText = "User ID: $taker က ယူသွားပါပြီ ✔"
                        }
                        else -> {
                            bgColor = if (isPlaying) com.chris.mingalarpar.ui.theme.MPBrand.Danger else SecondaryColor; textColor = if (isPlaying) Color.White else PrimaryColor
                            iconVector = if (isPlaying) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.NotificationsActive
                            mainText = OrderDisplayId.forOrder(order)
                            dongText = if (order.isDongOrder) "ဒုံးစျေး: ${order.dongPrice} Ks" else null
                        }
                    }

                    Card(
                        modifier = Modifier
                            .scale(scale)
                            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        scope.launch {
                                            if (offsetX.value > 200f || offsetX.value < -200f) {
                                                offsetX.animateTo(if (offsetX.value > 0) 1000f else -1000f, tween(200))
                                                onRemoveNoti(order.id)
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
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                        colors = CardDefaults.cardColors(containerColor = bgColor),
                        elevation = CardDefaults.cardElevation(if (isPlaying) 12.dp else 4.dp)
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = iconVector, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                com.chris.mingalarpar.ui.components.orders.OrderTransferOriginBadge(order)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = mainText, color = textColor, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                    if (dongText != null) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(text = dongText, fontWeight = FontWeight.Bold, color = if (isPlaying || isIce || isAccepted) Color.White else com.chris.mingalarpar.ui.theme.MPBrand.Dong, fontSize = 12.sp)
                                    }
                                }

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
    order.dispatchRevision != 1 || SmartDispatchOfferStore.isOffered(context, order.id)
