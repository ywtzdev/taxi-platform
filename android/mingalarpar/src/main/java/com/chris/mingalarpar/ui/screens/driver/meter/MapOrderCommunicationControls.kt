package com.chris.mingalarpar.ui.screens.driver.meter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppText

enum class MapCommunicationCounterpart {
    CUSTOMER,
    DRIVER
}

data class MapOrderCommunicationTarget(
    val order: RideOrder,
    val counterpart: MapCommunicationCounterpart,
    val counterpartName: String,
    val phone: String,
    val unreadCount: Int
)

/**
 * Accepted operator -> Customer.
 * Order creator -> accepted Driver.
 * Unrelated/global staff orders never enter the chooser.
 * Manual trips have no App Order private-chat counterpart.
 */
fun buildMapOrderCommunicationTargets(
    orders: List<RideOrder>,
    currentProfile: DriverProfile?,
    currentAccount: UserAccount?,
    unreadPrivateCounts: Map<String, Int>
): List<MapOrderCommunicationTarget> {
    val ownPhones = setOf(
        currentProfile?.phone.orEmpty().trim(),
        currentAccount?.phone.orEmpty().trim()
    ).filterTo(mutableSetOf()) { it.isNotBlank() }
    val ownIds = setOf(currentAccount?.userId.orEmpty().trim())
        .filterTo(mutableSetOf()) { it.isNotBlank() }

    return orders.asSequence()
        .filter { order ->
            com.taxi.core.ui.components.orders.TransferOrderUiPolicy.communicationActive(order)
        }
        .mapNotNull { order ->
            val acceptedByMe =
                order.acceptedBy.trim() in ownPhones || order.acceptedById.trim() in ownIds
            val createdByMe =
                order.createdBy.trim() in ownPhones || order.creatorId.trim() in ownIds

            when {
                acceptedByMe -> MapOrderCommunicationTarget(
                    order = order,
                    counterpart = MapCommunicationCounterpart.CUSTOMER,
                    counterpartName = order.customerName.trim().ifBlank { "Customer" },
                    phone = order.customerPhone.trim(),
                    unreadCount = (unreadPrivateCounts[order.id] ?: 0).coerceAtLeast(0)
                )
                createdByMe && (order.acceptedBy.isNotBlank() || order.acceptedById.isNotBlank()) ->
                    MapOrderCommunicationTarget(
                        order = order,
                        counterpart = MapCommunicationCounterpart.DRIVER,
                        counterpartName = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.participantLabel(order, creator = false),
                        phone = com.taxi.core.ui.components.orders.TransferOrderUiPolicy.driverPhone(order),
                        unreadCount = (unreadPrivateCounts[order.id] ?: 0).coerceAtLeast(0)
                    )
                else -> null
            }
        }
        .distinctBy { it.order.id }
        .sortedWith(
            compareByDescending<MapOrderCommunicationTarget> { it.unreadCount > 0 }
                .thenByDescending { it.unreadCount }
                .thenByDescending { it.order.timestamp }
        )
        .toList()
}

private enum class MapCommunicationAction { CALL, CHAT }

@Composable
fun MapOrderCommunicationControls(
    targets: List<MapOrderCommunicationTarget>,
    isEnglishMode: Boolean,
    onCallCustomer: (RideOrder) -> Unit,
    onDialPhone: (String) -> Unit,
    onOpenPrivateChat: (String) -> Unit,
    sosButton: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var chooserAction by remember { mutableStateOf<MapCommunicationAction?>(null) }
    val callTargets = remember(targets) { targets.filter { it.phone.isNotBlank() } }
    val totalUnread = targets.sumOf { it.unreadCount }.coerceAtLeast(0)

    fun call(target: MapOrderCommunicationTarget) {
        if (target.counterpart == MapCommunicationCounterpart.CUSTOMER) {
            onCallCustomer(target.order)
        } else {
            onDialPhone(target.phone)
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        MapCommunicationFab(
            enabled = callTargets.isNotEmpty(),
            icon = {
                Icon(
                    Icons.Default.Phone,
                    contentDescription = AppText.t("Call an order", "အော်ဒါဖုန်းခေါ်ရန်"),
                    modifier = Modifier.size(28.dp)
                )
            },
            badge = 0,
            containerColor = MPBrand.Success,
            onClick = {
                when (callTargets.size) {
                    1 -> call(callTargets.first())
                    in 2..Int.MAX_VALUE -> chooserAction = MapCommunicationAction.CALL
                }
            }
        )

        // Exact direct-child order: Call | SOS | Chat
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            sosButton()
        }

        MapCommunicationFab(
            enabled = targets.isNotEmpty(),
            icon = {
                Icon(
                    Icons.Default.ChatBubbleOutline,
                    contentDescription = AppText.t("Order messages", "အော်ဒါစာတိုများ"),
                    modifier = Modifier.size(28.dp)
                )
            },
            badge = totalUnread,
            containerColor = MPBrand.Red,
            onClick = {
                when (targets.size) {
                    1 -> onOpenPrivateChat(targets.first().order.id)
                    in 2..Int.MAX_VALUE -> chooserAction = MapCommunicationAction.CHAT
                }
            }
        )
    }

    chooserAction?.let { action ->
        val choices = if (action == MapCommunicationAction.CALL) callTargets else targets
        OrderCommunicationChooserDialog(
            action = action,
            targets = choices,
            isEnglishMode = isEnglishMode,
            onDismiss = { chooserAction = null },
            onChoose = { target ->
                chooserAction = null
                if (action == MapCommunicationAction.CALL) call(target)
                else onOpenPrivateChat(target.order.id)
            }
        )
    }
}

@Composable
private fun MapCommunicationFab(
    enabled: Boolean,
    icon: @Composable () -> Unit,
    badge: Int,
    containerColor: Color,
    onClick: () -> Unit
) {
    Box {
        FloatingActionButton(
            onClick = { if (enabled) onClick() },
            modifier = Modifier.size(58.dp),
            containerColor = if (enabled) containerColor else MPBrand.Idle,
            contentColor = MPBrand.White
        ) {
            icon()
        }
        if (badge > 0) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(23.dp),
                shape = CircleShape,
                color = MPBrand.Gold,
                border = androidx.compose.foundation.BorderStroke(2.dp, MPBrand.White)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (badge > 99) "99+" else badge.toString(),
                        color = MPBrand.Navy,
                        fontSize = if (badge > 99) 8.sp else 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }
    }
}

@Composable
private fun OrderCommunicationChooserDialog(
    action: MapCommunicationAction,
    targets: List<MapOrderCommunicationTarget>,
    isEnglishMode: Boolean,
    onDismiss: () -> Unit,
    onChoose: (MapOrderCommunicationTarget) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .heightIn(max = 560.dp),
            shape = MPBrand.HeroShape,
            color = MPBrand.Background,
            border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (action == MapCommunicationAction.CALL) {
                                if (isEnglishMode) "Choose an order to call" else "ဖုန်းခေါ်မည့် အော်ဒါရွေးပါ"
                            } else {
                                if (isEnglishMode) "Choose an order chat" else "စာပို့မည့် အော်ဒါရွေးပါ"
                            },
                            color = MPBrand.Navy,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                        Text(
                            text = if (isEnglishMode) "${targets.size} active order(s)" else "Active အော်ဒါ ${targets.size} ခု",
                            color = MPBrand.Muted,
                            fontSize = 12.sp
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text(AppText.t("Close", "ပိတ်မည်"), color = MPBrand.Red, fontWeight = FontWeight.Bold)
                    }
                }
                HorizontalDivider(color = MPBrand.Divider)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(targets, key = { it.order.id }) { target ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onChoose(target) },
                            shape = MPBrand.CardShape,
                            color = if (target.unreadCount > 0) MPBrand.SoftGold else MPBrand.White,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (target.unreadCount > 0) MPBrand.Gold else MPBrand.Divider
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    modifier = Modifier.size(42.dp),
                                    shape = CircleShape,
                                    color = if (action == MapCommunicationAction.CALL) MPBrand.Success else MPBrand.Red
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            if (action == MapCommunicationAction.CALL) {
                                                Icons.Default.Phone
                                            } else {
                                                Icons.Default.ChatBubbleOutline
                                            },
                                            contentDescription = null,
                                            tint = MPBrand.White,
                                            modifier = Modifier.size(23.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = OrderDisplayId.forOrder(target.order),
                                        color = MPBrand.Navy,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = target.counterpartName,
                                        color = MPBrand.RedDeep,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = target.order.pickupAddress.ifBlank { target.phone },
                                        color = MPBrand.Muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (target.unreadCount > 0) {
                                    Surface(shape = CircleShape, color = MPBrand.Danger) {
                                        Text(
                                            text = target.unreadCount.toString(),
                                            color = MPBrand.White,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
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
