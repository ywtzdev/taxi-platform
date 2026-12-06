package com.christayza.pickuptaxi.navigation

import androidx.compose.runtime.collectAsState

import com.christayza.pickuptaxi.utils.BannerStackItem
import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.feature.orders.domain.OrderWalletPolicy
import com.christayza.pickuptaxi.core.orders.OrderAcceptGate

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.services.IncomingOrderOverlayService
import com.christayza.pickuptaxi.ui.components.audio.AudioPlayerRow
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.cleanAddressDisplay
import com.christayza.pickuptaxi.utils.formatKs
import com.christayza.pickuptaxi.viewmodels.OrderViewModel
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID
import com.christayza.pickuptaxi.ui.components.orders.ScheduledOrderBadge

private data class ResolvedBannerEntry(
    val id: Long,
    val rawMessage: String,
    val displayText: String,
    val targetRoute: String
)

private fun resolveBannerEntry(
    item: BannerStackItem,
    role: String,
    currentPhone: String
): ResolvedBannerEntry? {
    val raw = item.message
    if (raw.isEmpty()) return null
    var shouldShowBanner = false
    var targetRoute = ""
    var bannerTextToDisplay = raw

    if (raw.startsWith("[Registration]")) {
        if (role.equals("SuperAdmin", ignoreCase = true)) {
            shouldShowBanner = true
            targetRoute = "SUPER_ADMIN_MANAGE_USERS"
            bannerTextToDisplay = "Register အသစ် - " + raw.substringAfter("] ")
        }
    } else if (raw.startsWith("[Admin]") || raw.startsWith("[SuperAdmin]")) {
        if (com.taxi.core.feature.chat.ChatReadPolicy.isStaff(role)) {
            shouldShowBanner = true
            targetRoute = "ADMIN_GROUP_CHAT"
            bannerTextToDisplay = "စာအသစ် - " + raw.substringAfter("] ")
        }
    } else if (raw.startsWith("[Private-")) {
        val orderId = raw.substringAfter("[Private-").substringBefore("]")
        shouldShowBanner = true
        targetRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(orderId)}"
        bannerTextToDisplay = "စာအသစ် - " + raw.substringAfter("] ")
    } else if (raw.startsWith("[Support-")) {
        val supportPhone = raw.substringAfter("[Support-").substringBefore("]")
        if (com.taxi.core.feature.chat.ChatReadPolicy.isStaff(role)) {
            shouldShowBanner = true
            targetRoute = "ADMIN_SUPPORT_CHAT_SCREEN/$supportPhone"
        } else if (currentPhone == supportPhone) {
            shouldShowBanner = true
            targetRoute = "CHAT_SCREEN"
        }
        bannerTextToDisplay = "စာအသစ် - " + raw.substringAfter("] ")
    } else if (raw.startsWith("[Group]")) {
        shouldShowBanner = true
        targetRoute = "CHAT_SCREEN"
        bannerTextToDisplay = "စာအသစ် - " + raw.substringAfter("] ")
    } else if (raw.contains("ဖျက်သိမ်းလိုက်ပါပြီ")) {
        shouldShowBanner = true
        targetRoute = ""
    } else {
        shouldShowBanner = true
    }

    return if (shouldShowBanner) {
        ResolvedBannerEntry(
            id = item.id,
            rawMessage = raw,
            displayText = bannerTextToDisplay,
            targetRoute = targetRoute
        )
    } else null
}

@Composable
fun BannerOverlay(
    banners: List<BannerStackItem>,
    displayUserAccount: UserAccount?,
    currentPhone: String,
    onNavigate: (String) -> Unit
) {
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    if (sessionEpoch.isBlank() || SessionEventGate.snapshot()?.phone != currentPhone) return
    val role = displayUserAccount?.role ?: ""
    val visibleEntries = banners.mapNotNull { resolveBannerEntry(it, role, currentPhone) }

    AnimatedVisibility(
        visible = visibleEntries.isNotEmpty(),
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            visibleEntries.forEach { entry ->
                key(entry.id) {
                    val bannerTextToDisplay = entry.displayText
                    val isMoneyMsg = bannerTextToDisplay.contains("ငွေသွင်းလွှာ")
                    val isIceMsg = bannerTextToDisplay.contains("ဖျက်သိမ်းလိုက်ပါပြီ")
                    val isScheduledReminderMsg = bannerTextToDisplay.contains("ကြိုတင် Order သတိပေးချက်")
                    val isRegistrationMsg = entry.rawMessage.startsWith("[Registration]")

                    Card(
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .clickable(enabled = entry.targetRoute.isNotEmpty()) {
                                onNavigate(entry.targetRoute)
                            },
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                isScheduledReminderMsg -> Color(0xFFD32F2F)
                                isMoneyMsg -> Color(0xFFFFD54F)
                                isIceMsg -> Color(0xFFB3E5FC)
                                isRegistrationMsg -> Color(0xFFFFF3CD)
                                else -> Color(0xFFE8F5E9)
                            }
                        ),
                        shape = RoundedCornerShape(24.dp),
                        elevation = CardDefaults.cardElevation(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                "Info",
                                tint = when {
                                    isScheduledReminderMsg -> Color.White
                                    isMoneyMsg -> Color(0xFFE65100)
                                    isIceMsg -> Color(0xFF0288D1)
                                    isRegistrationMsg -> Color(0xFFE65100)
                                    else -> Color(0xFF4CAF50)
                                }
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                bannerTextToDisplay,
                                fontWeight = FontWeight.Bold,
                                color = if (isScheduledReminderMsg) Color.White else PrimaryColor,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun IncomingOrderDialog(
    context: Context,
    currentOrderDialog: RideOrder,
    currentPhone: String,
    currentProfile: DriverProfile?,
    displayUserAccount: UserAccount?,
    currentLat: Double,
    currentLng: Double,
    orderViewModel: OrderViewModel,
    ignoredOrderIds: MutableList<String>,
    setOrderDialogData: (RideOrder?) -> Unit,
    setAcceptedOrderData: (RideOrder?) -> Unit
) {
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    if (sessionEpoch.isBlank() || SessionEventGate.snapshot()?.phone != currentPhone) return

    val scope = rememberGuardedCoroutineScope()
    var isAccepting by remember(currentOrderDialog.id) { mutableStateOf(false) }
    var acceptErrorMessage by remember(currentOrderDialog.id) { mutableStateOf("") }

    BackHandler { if (!isAccepting) setOrderDialogData(null) }

    val normalizedDialogStatus = currentOrderDialog.status.trim().lowercase()

    val isCancelledPresentation = normalizedDialogStatus in setOf("cancelled", "canceled", "deleted")
    AlertDialog(
        onDismissRequest = { if (!isAccepting) setOrderDialogData(null) },
        properties = DialogProperties(dismissOnBackPress = !isAccepting, dismissOnClickOutside = !isAccepting),
        shape = RoundedCornerShape(20.dp),
        title = { Text(if ((!isCancelledPresentation && currentOrderDialog.iceOrder) || currentOrderDialog.status == "frozen") "ဖျက်သိမ်း Order မှတ်တမ်း" else "ခရီးစဉ် အသေးစိတ်", fontWeight = FontWeight.Bold, color = PrimaryColor) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                ScheduledOrderBadge(currentOrderDialog)
                if (currentOrderDialog.isLocked) {
                    Text("🔒 Creator Lock — Unlock မလုပ်မချင်း လက်ခံ၍မရပါ။", color = Color.Red, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                }

                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF3F4F6)), shape = RoundedCornerShape(8.dp)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Order-ID: ${OrderDisplayId.forOrder(currentOrderDialog)}", fontWeight = FontWeight.Bold, color = Color(0xFFE65100))
                        Spacer(modifier = Modifier.height(4.dp))

                        if (!currentOrderDialog.customerPortalOrder) {
                            val creatorNameDisplay = currentOrderDialog.creatorName.ifEmpty { currentOrderDialog.creatorId.ifEmpty { "N/A" } }
                            Text("Order တင်သူ : $creatorNameDisplay", fontWeight = FontWeight.Bold, color = PrimaryColor)
                            if (currentOrderDialog.customerName.isNotEmpty()) Text("Name: ${currentOrderDialog.customerName}", fontSize = 12.sp, color = Color.Gray)
                        }
                        if (currentOrderDialog.isDongOrder) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("ဒုံးဈေး: ${formatKs(currentOrderDialog.dongPrice.toLong())}", fontWeight = FontWeight.Bold, color = Color(0xFF9C27B0))
                        }
                        com.taxi.core.ui.components.orders.OrderCommissionDisplay.text(currentOrderDialog)?.let { line ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(line, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                        }
                    }
                }

                if ((!isCancelledPresentation && currentOrderDialog.iceOrder) || currentOrderDialog.status == "frozen") {
                    val iceMsg = if (currentOrderDialog.createdBy == currentPhone) "သင့် Order ဖျက်သိမ်းလိုက်ပါပြီ။" else "${OrderDisplayId.forOrder(currentOrderDialog)} သည် ဖျက်သိမ်းလိုက်ပါပြီ။"
                    Text("မှတ်ချက် - $iceMsg", color = Color.Red, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                } else if (isCancelledPresentation) {
                    Text("မှတ်ချက် - Order ဖျက်သိမ်းလိုက်ပါပြီ။", color = Color.Red, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                } else if (currentOrderDialog.status == "accepted") {
                    Text("မှတ်ချက် - ဤ Order ကို ${currentOrderDialog.acceptedByName} မှ ယူဆောင်သွားပါပြီ။", color = Color.Red, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                }

                if (currentOrderDialog.audioBase64.isNotEmpty()) { AudioPlayerRow(currentOrderDialog.audioBase64, context); Spacer(Modifier.height(16.dp)) }
                Spacer(Modifier.height(8.dp))
                Text("စတင်မည့်နေရာ (Starting Point):", color = Color.Gray, fontSize = 13.sp)
                Text(cleanAddressDisplay(currentOrderDialog.pickupAddress), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary)
                if (currentOrderDialog.dropoffAddress.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Text("ဆင်းမည့်နေရာ (Drop-off Point):", color = Color.Gray, fontSize = 13.sp); Text(cleanAddressDisplay(currentOrderDialog.dropoffAddress), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary) }
                if (currentOrderDialog.customerNote.isNotBlank()) { Spacer(Modifier.height(10.dp)); Text("Note: ${currentOrderDialog.customerNote}", fontSize = 13.sp, color = Color.Gray) }
                if (acceptErrorMessage.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = acceptErrorMessage,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            color = Color(0xFFC62828),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            
            Spacer(Modifier.height(10.dp))
            StaffCurrentOrderRepeatButton(
                order = currentOrderDialog,
                account = displayUserAccount
            )
}
        },
        confirmButton = {
            if (currentOrderDialog.createdBy == currentPhone && currentOrderDialog.status == "pending") {
                Button(onClick = {
                    orderViewModel.freezeAndRemoveOrder(currentOrderDialog.id, OrderDisplayId.forOrder(currentOrderDialog), currentOrderDialog.createdBy)
                    setOrderDialogData(null)
                }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00BCD4))) { Text("ဖျက်သိမ်းသို့ ပို့မည် (❌ Cancel)", color = Color.White) }
            } else if (currentOrderDialog.createdBy != currentPhone && currentOrderDialog.status == "pending") {
                val isBanned = (displayUserAccount?.bannedUntil ?: 0L) > System.currentTimeMillis()
                var gateStatus by remember(currentOrderDialog.id) {
                    mutableStateOf(
                        OrderAcceptGate.register(
                            context,
                            currentOrderDialog.id,
                            currentOrderDialog.audioBase64.isNotBlank()
                        )
                    )
                }
                LaunchedEffect(currentOrderDialog.id, currentOrderDialog.audioBase64) {
                    gateStatus = OrderAcceptGate.register(
                        context,
                        currentOrderDialog.id,
                        currentOrderDialog.audioBase64.isNotBlank()
                    )
                    while (!gateStatus.ready) {
                        delay(250L)
                        gateStatus = OrderAcceptGate.currentStatus(context, currentOrderDialog.id)
                    }
                }

                Button(
                    enabled = !isAccepting && gateStatus.ready && !currentOrderDialog.isLocked,
                    onClick = {
                        if (isAccepting || !gateStatus.ready) return@Button
                        val currentBalance = displayUserAccount?.balance ?: 0
                        if (!OrderWalletPolicy.canCreateOrAccept(currentBalance)) {
                            Toast.makeText(context, "ငွေလက်ကျန်နည်းနေပါသဖြင့် ငွေထပ်မံဖြည့်ပေးပါ", Toast.LENGTH_LONG).show()
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        AppwriteClient.databases.createDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_CHATS, ID.unique(), mapOf(
                                            "customId" to UUID.randomUUID().toString(), "chatCategory" to "support_chats", "channelId" to currentPhone,
                                            "senderId" to "system", "senderPhone" to "Admin", "senderName" to "System Message",
                                            "text" to "⚠️ ယာဉ်မောင်း ID: ${displayUserAccount?.userId} သည် ငွေလက်ကျန် ၂၀၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် Order လက်ခံခွင့် ပိတ်ပင်ခံရပါသည်။ (လက်ရှိငွေ: $currentBalance Ks)",
                                            "timestamp" to System.currentTimeMillis()
                                        ))
                                    }
                                }
                            }
                            return@Button
                        }
                        acceptErrorMessage = ""
                        isAccepting = true
                        orderViewModel.acceptOrder(order = currentOrderDialog, phone = currentPhone, userId = displayUserAccount?.userId ?: "", driverName = currentProfile?.name ?: "Driver", carNo = currentProfile?.carNo ?: "", isBanned = isBanned) { success, msg ->
                            if (success) {
                                // The repository writes one idempotent System private-chat
                                // event for every accept path. UI must not launch a duplicate
                                // chat write after the primary database operation succeeds.
                                // Contact controls remain in the accepted-order banner/private chat;
                                // do not open the old Customer Phone + Google Maps dialog.
                                setAcceptedOrderData(null)
                                val acceptedIgnoreKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(currentOrderDialog)
                                if (acceptedIgnoreKey !in ignoredOrderIds) ignoredOrderIds.add(acceptedIgnoreKey)
                                setOrderDialogData(null)
                            } else {
                                if (isOrderUnavailableMessage(msg)) {
                                    val unavailableKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(currentOrderDialog)
                                    if (unavailableKey !in ignoredOrderIds) {
                                        ignoredOrderIds.add(unavailableKey)
                                    }
                                    setOrderDialogData(null)
                                    IncomingOrderOverlayService.dismiss(context, currentOrderDialog.id)
                                } else {
                                    isAccepting = false
                                    acceptErrorMessage = msg
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
                ) {
                    Text(if (isAccepting) "လက်ခံနေပါသည်..." else gateStatus.buttonText())
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isAccepting,
                onClick = {
                    if (!isAccepting) {
                        val declinedIgnoreKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(currentOrderDialog)
                        if (declinedIgnoreKey !in ignoredOrderIds) ignoredOrderIds.add(declinedIgnoreKey)
                        setOrderDialogData(null)
                    }
                }
            ) {
                Text(if (currentOrderDialog.status == "pending" && currentOrderDialog.createdBy != currentPhone) "ငြင်းပယ်မည် (Ignore)" else "ပိတ်မည်", color = Color.Gray)
            }
        }
    )
}

private fun isOrderUnavailableMessage(message: String): Boolean {
    val value = message.lowercase()
    return value.contains("not available") ||
        value.contains("already accepted") ||
        value.contains("another driver") ||
        value.contains("frozen") ||
        value.contains("ယူသွား") ||
        value.contains("ဖျက်သိမ်း") ||
        value.contains("ရပ်ဆိုင်း")
}

@Composable
private fun StaffCurrentOrderRepeatButton(
    order: RideOrder,
    account: UserAccount?
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val normalizedRole = account?.role.orEmpty()
        .trim()
        .lowercase()
        .replace(" ", "")
        .replace("_", "")
        .replace("-", "")
        .removeSuffix("role")
    val isRepeatStaff = normalizedRole in setOf("superadmin", "admin", "monitor")
    if (!isRepeatStaff) return

    var busy by remember(order.id, order.alertExpiresAt) { mutableStateOf(false) }
    var nowMs by remember(order.id, order.alertExpiresAt) {
        mutableStateOf(System.currentTimeMillis())
    }
    val initialReadyAt = if (order.timestamp > 0L) order.timestamp + 120_000L else 0L
    val repeatReadyAt = maxOf(initialReadyAt, order.alertExpiresAt.coerceAtLeast(0L))

    LaunchedEffect(order.id, repeatReadyAt) {
        while (System.currentTimeMillis() < repeatReadyAt) {
            val remaining = repeatReadyAt - System.currentTimeMillis()
            kotlinx.coroutines.delay(remaining.coerceIn(250L, 60_000L))
            nowMs = System.currentTimeMillis()
        }
        nowMs = System.currentTimeMillis()
    }

    val repeatEligible =
        order.status.equals("pending", ignoreCase = true) &&
            !order.isManualTrip &&
            !order.iceOrder &&
            !order.isLocked &&
            nowMs >= repeatReadyAt
    if (!repeatEligible) return

    OutlinedButton(
        modifier = Modifier.fillMaxWidth().height(42.dp),
        enabled = !busy,
        onClick = {
            if (busy) return@OutlinedButton
            busy = true
            scope.launch {
                runCatching {
                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        "RE_ALERT_ORDER",
                        org.json.JSONObject().put("orderId", order.id)
                    )
                }.onSuccess {
                    Toast.makeText(
                        context,
                        "Order ကို Repeat ပြန်လုပ်ပြီးပါပြီ။",
                        Toast.LENGTH_SHORT
                    ).show()
                }.onFailure { error ->
                    Toast.makeText(
                        context,
                        error.message ?: "Repeat မအောင်မြင်ပါ။",
                        Toast.LENGTH_LONG
                    ).show()
                }
                busy = false
                nowMs = System.currentTimeMillis()
            }
        }
    ) {
        Text(if (busy) "လုပ်ဆောင်နေသည်…" else "🔁 Repeat")
    }
}

