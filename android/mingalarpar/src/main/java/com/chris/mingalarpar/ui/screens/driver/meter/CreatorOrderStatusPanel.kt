package com.chris.mingalarpar.ui.screens.driver.meter

import com.taxi.core.utils.OrderAudioBoost
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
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
import com.chris.mingalarpar.ui.theme.MPBrand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.chris.mingalarpar.ui.components.orders.ScheduledOrderBadge

/** Receipt-sized staff view for all currently active orders. */
@Composable
fun StaffActiveOrdersDialog(
    orders: List<RideOrder>,
    onOpenPrivateChat: (String) -> Unit,
    onDismiss: () -> Unit
) {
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
            shape = MPBrand.HeroShape,
            color = MPBrand.Background,
            tonalElevation = 4.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MPBrand.CardShape,
                    color = MPBrand.Navy
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("OPERATIONS", color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            Text(
                                text = "လက်ရှိ Active Order များ  •  ${orders.size}",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 18.sp
                            )
                        }
                        TextButton(onClick = onDismiss) {
                            Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        }
                    }
                }

                Spacer(Modifier.size(10.dp))

                if (orders.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(shape = MPBrand.CardShape, color = MPBrand.White, border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider)) {
                            Text(
                                "လက်ရှိ Active Order မရှိပါ။",
                                color = MPBrand.Muted,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp)
                            )
                        }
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
                                CreatorOrderStatusRow(
                                    order = order,
                                    onOpenPrivateChat = onOpenPrivateChat,
                                    compact = false,
                                    emphasizeDriverInfo = true
                                )
                            }
                        }
                    }
                }
            }
        }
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
        shape = MPBrand.CardShape,
        color = MPBrand.SoftGold,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Gold.copy(alpha = 0.42f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "MANUAL TRIP",
                color = MPBrand.Dong,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
            Text(
                text = displayId,
                color = MPBrand.Navy,
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
            Text(
                text = driverMeta,
                color = MPBrand.Muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/** Compact creator-only active-order session panel. */
@Composable
fun CreatorOrderStatusPanel(
    orders: List<RideOrder>,
    onOpenPrivateChat: (String) -> Unit,
    minimized: Boolean = false,
    onToggleMinimized: () -> Unit = {},
    modifier: Modifier = Modifier,
    title: String = "သင်တင်ထားသော Order များ"
,
    onOpenOrderManagement: ((RideOrder) -> Unit)? = null) {
    if (orders.isEmpty()) return
    if (minimized) {
        Surface(
            modifier = modifier
                .shadow(8.dp, RoundedCornerShape(22.dp))
                .clickable(onClick = onToggleMinimized),
            shape = RoundedCornerShape(22.dp),
            color = MPBrand.Navy,
            border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Gold)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = CircleShape, color = MPBrand.Red) {
                    Text(
                        orders.size.toString(),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Text("လက်ရှိအော်ဒါ • ဖွင့်မည်", color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
            }
        }
        return
    }
    val configuration = LocalConfiguration.current
    val compact = configuration.screenWidthDp < 380 || configuration.screenHeightDp < 700
    val visibleRows = when {
        configuration.screenHeightDp < 610 -> 1
        configuration.screenHeightDp < 720 -> 2
        configuration.screenHeightDp < 860 -> 3
        else -> 4
    }
    val rowSlotDp = if (compact) 104 else 116
    val listMaxHeight = (rowSlotDp * minOf(orders.size, visibleRows)).dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(8.dp, MPBrand.CardShape),
        shape = MPBrand.CardShape,
        color = Color.White.copy(alpha = 0.98f),
        tonalElevation = 1.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (compact) 7.dp else 9.dp,
                    vertical = if (compact) 7.dp else 9.dp
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MPBrand.Navy, RoundedCornerShape(13.dp))
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(com.chris.mingalarpar.utils.AppText.t("MY ACTIVE ORDERS", "ကျွန်ုပ်၏ လက်ရှိအော်ဒါများ"), color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onToggleMinimized,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Text("—", color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                    }
                    Surface(shape = CircleShape, color = MPBrand.Red) {
                        Text(
                            orders.size.toString(),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.size(if (compact) 5.dp else 7.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = listMaxHeight),
                verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp)
            ) {
                items(orders, key = { it.id }) { order ->
                    CreatorOrderStatusRow(order, onOpenPrivateChat, compact,
            onOpenOrderManagement = onOpenOrderManagement)
                }
            }
        }
    }
}

@Composable
private fun CreatorOrderStatusRow(
    order: RideOrder,
    onOpenPrivateChat: (String) -> Unit,
    compact: Boolean,
    emphasizeDriverInfo: Boolean = false
,
    onOpenOrderManagement: ((RideOrder) -> Unit)? = null) {
    val context = LocalContext.current
    val accepted = order.acceptedBy.isNotBlank() || order.acceptedById.isNotBlank()
    val driverName = if (com.taxi.core.ui.components.orders.TransferOrderUiPolicy.hasDriver(order)) com.taxi.core.ui.components.orders.TransferOrderUiPolicy.participantLabel(order, creator = false) else "ရှာဖွေနေဆဲ"
    val driverPhone = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.driverPhone(order)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ScheduledOrderBadge(order)
        // The tray shows the normal order row only.
        // "Order လွှဲမည်" lives inside CreatorOrderManagementDialog so the panel reads like
        // a normal order card.
        Surface(
            modifier = Modifier.fillMaxWidth().clickable {
                    if (onOpenOrderManagement != null) onOpenOrderManagement(order)
                    else if (accepted) onOpenPrivateChat(order.id)
                },
            shape = RoundedCornerShape(13.dp),
            color = if (accepted) Color(0xFFF0FBF6) else MPBrand.SoftGold,
            tonalElevation = 0.dp,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (accepted) MPBrand.Success.copy(alpha = 0.28f) else MPBrand.Gold.copy(alpha = 0.42f)
            )
        ) {
            Row(
                modifier = Modifier.padding(
                    start = if (compact) 9.dp else 11.dp,
                    end = 5.dp,
                    top = if (compact) 6.dp else 7.dp,
                    bottom = if (compact) 6.dp else 7.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(if (compact) 8.dp else 9.dp)
                        .background(if (accepted) MPBrand.Success else MPBrand.Gold, CircleShape)
                )
                Spacer(Modifier.width(if (compact) 7.dp else 9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    com.chris.mingalarpar.ui.components.orders.OrderTransferOriginBadge(order)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = OrderDisplayId.forOrder(order),
                            color = MPBrand.Navy,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = if (emphasizeDriverInfo) 15.sp else 12.sp,
                            maxLines = 1
                        )
                        Text(
                            text = "  •  $driverName",
                            color = if (accepted) MPBrand.Success else MPBrand.Dong,
                            fontWeight = FontWeight.Bold,
                            fontSize = if (emphasizeDriverInfo) 16.sp else 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.progressLabel(order) + if (driverPhone.isNotBlank()) " • $driverPhone" else "",
                        color = if (driverPhone.isNotBlank()) MPBrand.Muted else MPBrand.Dong,
                        fontSize = if (emphasizeDriverInfo) 15.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (driverPhone.isNotBlank()) {
                            Modifier.clickable { openDialer(context, driverPhone) }
                        } else Modifier
                    )
                }

                // Call and Chat actions live in the two larger map-level controls.
                CompactOrderAudioButton(order.audioBase64, compact)
            }
        }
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
                val currentlyPlaying = runCatching { existing.isPlaying }.getOrDefault(false)
                if (currentlyPlaying) {
                    runCatching { existing.pause() }
                    playing = false
                } else {
                    val started = runCatching { existing.start(); true }.getOrDefault(false)
                    if (started) {
                        playing = true
                    } else {
                        runCatching { OrderAudioBoost.release(existing) }
                        runCatching { existing.release() }
                        player = null
                        playing = false
                    }
                }
            } else {
                loading = true
                scope.launch {
                    var prepared: MediaPlayer? = null
                    try {
                        val mp = preparePlayer(context, source)
                        prepared = mp
                        mp.setOnCompletionListener {
                            playing = false
                            runCatching { it.seekTo(0) }
                        }
                        mp.setOnErrorListener { failed, _, _ ->
                            playing = false
                            if (player === failed) player = null
                            runCatching { failed.setOnCompletionListener(null) }
                            runCatching { failed.setOnErrorListener(null) }
                            runCatching { OrderAudioBoost.release(failed) }
                            runCatching { failed.release() }
                            true
                        }
                        player = mp
                        mp.start()
                        playing = true
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        prepared?.let {
                            if (player === it) player = null
                            runCatching { OrderAudioBoost.release(it) }
                            runCatching { it.release() }
                        }
                        throw cancelled
                    } catch (_: Throwable) {
                        prepared?.let {
                            if (player === it) player = null
                            runCatching { OrderAudioBoost.release(it) }
                            runCatching { it.release() }
                        }
                        playing = false
                        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Unable to play the audio file.", "အသံဖိုင် ဖွင့်၍မရပါ"), Toast.LENGTH_SHORT).show()
                    } finally {
                        loading = false
                    }
                }
            }
        },
        enabled = source.isNotBlank(),
        modifier = Modifier.size(if (compact) 34.dp else 36.dp).background(if (source.isNotBlank()) MPBrand.SoftBlue else MPBrand.SurfaceSoft, CircleShape)
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(if (compact) 15.dp else 17.dp), strokeWidth = 2.dp, color = MPBrand.Blue)
        } else {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                "Order audio",
                tint = if (source.isNotBlank()) MPBrand.Blue else MPBrand.Idle,
                modifier = Modifier.size(if (compact) 18.dp else 20.dp)
            )
        }
    }
}

private suspend fun preparePlayer(context: Context, rawSource: String): MediaPlayer = withContext(Dispatchers.IO) {
    val source = rawSource.trim().replace("http://", "https://")
    val mp = MediaPlayer()
    try {
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
        )
        OrderAudioBoost.attach(mp)
        if (source.startsWith("https://")) {
            com.chris.mingalarpar.core.backend.BackendMedia.setDataSource(mp, context, source)
        } else {
            val temp = File.createTempFile("creator_order_audio", ".m4a", context.cacheDir)
            try {
                temp.writeBytes(Base64.decode(source, Base64.DEFAULT))
                java.io.FileInputStream(temp).use { mp.setDataSource(it.fd) }
            } finally {
                temp.delete()
            }
        }
        mp.prepare()
        mp
    } catch (error: Throwable) {
        runCatching { OrderAudioBoost.release(mp) }
        runCatching { mp.release() }
        throw error
    }
}

private fun openDialer(context: Context, phone: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
    }
}
