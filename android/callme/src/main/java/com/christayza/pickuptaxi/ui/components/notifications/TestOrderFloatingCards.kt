package com.christayza.pickuptaxi.ui.components.notifications

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate
import com.christayza.pickuptaxi.core.orders.FakeOrderAcceptWindow
import com.christayza.pickuptaxi.services.TestOrderOverlayService
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.christayza.pickuptaxi.ui.components.audio.AudioPlayerRow
import com.christayza.pickuptaxi.ui.theme.TextPrimary

/** CALLME_FAKE_FLOATING_NORMAL_PRESENTATION_V1. UI only; the service is the single audio owner. */
@Composable
fun TestOrderFloatingCards(currentPhone: String, sessionEpoch: String) {
    val context = LocalContext.current
    val snapshot by TestOrderFloatingStore.snapshot.collectAsState()
    var now by remember(sessionEpoch) { mutableStateOf(System.currentTimeMillis()) }
    var selectedId by remember(sessionEpoch) { mutableStateOf<String?>(null) }
    val items = snapshot.visibleFor(sessionEpoch, currentPhone, now)
    LaunchedEffect(sessionEpoch, snapshot.items.isNotEmpty()) {
        while (snapshot.items.isNotEmpty() && SessionEventGate.isCurrent(sessionEpoch)) {
            now = System.currentTimeMillis()
            delay(250L) // Local UI clock only. No database/network query.
        }
    }
    if (items.isNotEmpty()) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    items.forEach { item ->
        key(sessionEpoch, item.eventId) {
            val offset = remember { Animatable(0f) }
            val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
            val playing = item.playing && !item.accepted
            val pulseScale = if (playing) {
                val transition = rememberInfiniteTransition(label = "incoming-order")
                val pulse by transition.animateFloat(
                    initialValue = 1f, targetValue = 1.05f,
                    animationSpec = infiniteRepeatable(tween(400, easing = LinearEasing), RepeatMode.Reverse),
                    label = "scale"
                )
                pulse
            } else 1f
            val background = when {
                item.accepted -> Color(0xFF4CAF50)
                playing -> Color.Red
                else -> SecondaryColor
            }
            val foreground = if (playing || item.accepted) Color.White else PrimaryColor
            val icon = when {
                item.accepted -> Icons.Default.CheckCircle
                playing -> Icons.AutoMirrored.Filled.VolumeUp
                else -> Icons.Default.NotificationsActive
            }
            Card(
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = pulseScale
                        scaleY = pulseScale
                    }
                    .offset { IntOffset(offset.value.roundToInt(), 0) }
                    .pointerInput(item.eventId, sessionEpoch, item.accepted) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                scope.launch {
                                    if (kotlin.math.abs(offset.value) > 200f) {
                                        offset.animateTo(if (offset.value > 0) 1000f else -1000f, tween(200))
                                        if (item.accepted) TestOrderFloatingStore.dismiss(sessionEpoch, item.eventId)
                                        else TestOrderOverlayService.declinePresented(context, item.eventId, sessionEpoch)
                                    } else offset.animateTo(0f, tween(200))
                                }
                            },
                            onHorizontalDrag = { change, amount ->
                                change.consume()
                                scope.launch { offset.snapTo(offset.value + amount) }
                            }
                        )
                    }
                    .clickable(enabled = !item.accepted) { selectedId = item.eventId },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = background),
                elevation = CardDefaults.cardElevation(if (playing) 12.dp else 4.dp)
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.displayId, color = foreground, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                            if (item.accepted) {
                                Spacer(Modifier.width(8.dp))
                                Text("User ID: ${item.acceptedUserId} က ယူသွားပါပြီ ✔",
                                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                        // CALLMETAXI_FAKE_ORDER_REALISM_V2: same pickup line as a real card.
                        if (!item.accepted && item.pickupAddress.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(text = "📍 ${item.pickupAddress}", color = foreground.copy(alpha = 0.8f),
                                fontSize = 10.sp, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    }
    }
    val selected = items.firstOrNull { it.eventId == selectedId && !it.accepted }
    if (selected != null) {
        val remaining = FakeOrderAcceptWindow.remainingCountdownMs(
            selected.acceptUnlockElapsedMs, SystemClock.elapsedRealtime()
        )
        val gate = OrderAcceptGate.Status(remaining == 0L, selected.acceptUnlockElapsedMs == null, remaining)
        // CALLME_FAKE_EXACT_NORMAL_DETAIL_SAMPLE_V1
        // Mirrors the current real IncomingOrderDialog visual contract from OverlayDialogs.kt.
        // Only callbacks remain Fake-Order isolated; RideOrder/OrderViewModel are never used here.
        AlertDialog(
            onDismissRequest = { selectedId = null },
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    "ခရီးစဉ် အသေးစိတ်",
                    fontWeight = FontWeight.Bold,
                    color = PrimaryColor
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF3F4F6)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                "Order-ID: ${selected.displayId}",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFE65100)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Order တင်သူ : ${selected.creatorName.ifBlank { selected.creatorUserId.ifBlank { "N/A" } }}",
                                fontWeight = FontWeight.Bold,
                                color = PrimaryColor
                            )
                        }
                    }

                    if (selected.audioUrl.isNotBlank()) {
                        AudioPlayerRow(selected.audioUrl, context)
                        Spacer(Modifier.height(16.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("စတင်မည့်နေရာ (Starting Point):", color = Color.Gray, fontSize = 13.sp)
                    // CALLMETAXI_FAKE_ORDER_REALISM_V2: a typed place name like a real order, never the map URL.
                    Text(
                        com.christayza.pickuptaxi.utils.cleanAddressDisplay(selected.pickupAddress),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = TextPrimary
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = gate.ready && !selected.accepting,
                    // Looks like a real accept that lost the race; the service never accepts anything.
                    onClick = { TestOrderOverlayService.acceptPresented(context, selected.eventId, sessionEpoch) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
                ) {
                    Text(if (selected.accepting) "လက်ခံနေပါသည်..." else gate.buttonText())
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !selected.accepting,
                    onClick = {
                        TestOrderOverlayService.declinePresented(context, selected.eventId, sessionEpoch)
                        selectedId = null
                    }
                ) {
                    Text("ငြင်းပယ်မည် (Ignore)", color = Color.Gray)
                }
            }
        )
    }
}
