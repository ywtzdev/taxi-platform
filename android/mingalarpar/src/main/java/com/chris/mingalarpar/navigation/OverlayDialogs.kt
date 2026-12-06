package com.chris.mingalarpar.navigation

import com.taxi.core.core.domain.AccountRole
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.chris.mingalarpar.core.orders.OrderAcceptGate
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.services.IncomingOrderOverlayService
import com.chris.mingalarpar.ui.components.audio.AudioPlayerRow
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.utils.cleanAddressDisplay
import com.chris.mingalarpar.viewmodels.OrderViewModel
import io.appwrite.ID
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONObject
import com.chris.mingalarpar.ui.components.orders.ScheduledOrderBadge

@Composable
fun BannerOverlay(
    globalBannerMsg: String?,
    displayUserAccount: UserAccount?,
    currentPhone: String,
    onNavigate: (String) -> Unit
) {
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    if (sessionEpoch.isBlank() || SessionEventGate.snapshot()?.phone != currentPhone) return
    var shouldShowBanner = false
    var targetRoute = ""
    var bannerTextToDisplay = globalBannerMsg ?: ""

    if (globalBannerMsg != null && globalBannerMsg.isNotEmpty()) {
        val parsedRole = AccountRole.fromWire(displayUserAccount?.role)
        val isAdminRole = parsedRole == AccountRole.SUPER_ADMIN || parsedRole == AccountRole.ADMIN
        val isStaffChatRole = isAdminRole || parsedRole == AccountRole.MODERATOR || parsedRole == AccountRole.MONITOR

        if (globalBannerMsg.startsWith("[Registration]")) {
            if (isAdminRole) {
                shouldShowBanner = true
                targetRoute = "SUPER_ADMIN_MANAGE_USERS"
                bannerTextToDisplay = "Register အသစ် - " +
                    globalBannerMsg.substringAfter("] ")
            }
        } else if (globalBannerMsg.startsWith("[Admin Group]") || globalBannerMsg.startsWith("[Admin]") || globalBannerMsg.startsWith("[SuperAdmin]")) {
            if (isStaffChatRole) {
                shouldShowBanner = true; targetRoute = "ADMIN_GROUP_CHAT"; bannerTextToDisplay = "စာအသစ် - " + globalBannerMsg.substringAfter("] ")
            }
        } else if (globalBannerMsg.startsWith("[Private-")) {
            val orderId = globalBannerMsg.substringAfter("[Private-").substringBefore("]")
            shouldShowBanner = true; targetRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(orderId)}"; bannerTextToDisplay = "စာအသစ် - " + globalBannerMsg.substringAfter("] ")
        } else if (globalBannerMsg.startsWith("[Support-")) {
            val supportPhone = globalBannerMsg.substringAfter("[Support-").substringBefore("]")
            if (isStaffChatRole) {
                shouldShowBanner = true; targetRoute = "ADMIN_SUPPORT_CHAT_SCREEN/${android.net.Uri.encode(supportPhone)}"
            } else if (currentPhone == supportPhone) {
                shouldShowBanner = true; targetRoute = "CHAT_SCREEN"
            }
            bannerTextToDisplay = "စာအသစ် - " + globalBannerMsg.substringAfter("] ")
        } else if (globalBannerMsg.startsWith("[Group]")) {
            shouldShowBanner = true; targetRoute = "CHAT_SCREEN"; bannerTextToDisplay = "စာအသစ် - " + globalBannerMsg.substringAfter("] ")
        } else if (globalBannerMsg.contains("ရေခဲသွားပါပြီ")) {
            shouldShowBanner = true
            targetRoute = ""
        } else {
            shouldShowBanner = true
        }
    }

    AnimatedVisibility(
        visible = shouldShowBanner,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
    ) {
        val isMoneyMsg = bannerTextToDisplay.contains("ငွေသွင်းလွှာ")
        val isIceMsg = bannerTextToDisplay.contains("ရေခဲသွားပါပြီ")
        val isScheduledReminderMsg = bannerTextToDisplay.contains("ကြိုတင် Order သတိပေးချက်")
        val isRegistrationMsg = globalBannerMsg
            ?.startsWith("[Registration]") == true

        Card(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).clickable { if (targetRoute.isNotEmpty()) onNavigate(targetRoute) },
            colors = CardDefaults.cardColors(
                containerColor = when {
                    isScheduledReminderMsg -> MPBrand.Danger
                    isMoneyMsg -> MPBrand.Gold
                    isIceMsg -> MPBrand.SoftBlue
                    // Notification surfaces
                    // stay at least 70% opaque so text remains readable on maps.
                    isRegistrationMsg -> MPBrand.Warning.copy(alpha = .86f)
                    else -> MPBrand.Success.copy(alpha = .82f)
                }
            ),
            shape = MPBrand.CardShape,
            border = androidx.compose.foundation.BorderStroke(1.dp, if (isScheduledReminderMsg) MPBrand.Danger else MPBrand.Divider),
            elevation = CardDefaults.cardElevation(6.dp)
        ) {
            Row(modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.NotificationsActive,
                    "Info",
                    tint = when {
                        isScheduledReminderMsg -> MPBrand.White
                        isMoneyMsg -> MPBrand.Navy
                        isIceMsg -> MPBrand.Blue
                        isRegistrationMsg -> MPBrand.Navy
                        else -> MPBrand.Navy
                    }
                )
                Spacer(Modifier.width(12.dp))
                Text(bannerTextToDisplay, fontWeight = FontWeight.ExtraBold, color = if (isScheduledReminderMsg) MPBrand.White else MPBrand.Navy, fontSize = 14.sp, lineHeight = 19.sp)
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
    var isAccepting by remember(currentOrderDialog.id) { mutableStateOf(false) }
    var isDeclining by remember(currentOrderDialog.id) { mutableStateOf(false) }
    var acceptErrorMessage by remember(currentOrderDialog.id) { mutableStateOf("") }
    val dialogBusy = isAccepting || isDeclining
    BackHandler { if (!dialogBusy) setOrderDialogData(null) }
    AlertDialog(
        onDismissRequest = { if (!dialogBusy) setOrderDialogData(null) }, shape = MPBrand.CardShape,
        title = { Text(if (currentOrderDialog.iceOrder || currentOrderDialog.status == "frozen") com.chris.mingalarpar.utils.AppText.t("Frozen order details", "ရေခဲ အော်ဒါ မှတ်တမ်း") else com.chris.mingalarpar.utils.AppText.t("Trip Details", "ခရီးစဉ် အသေးစိတ်"), fontWeight = FontWeight.ExtraBold, color = MPBrand.Navy) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                ScheduledOrderBadge(currentOrderDialog)
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), colors = CardDefaults.cardColors(containerColor = MPBrand.White), border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider), shape = MPBrand.FieldShape) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Order-ID: ${OrderDisplayId.forOrder(currentOrderDialog)}", "အော်ဒါ-ID: ${OrderDisplayId.forOrder(currentOrderDialog)}"), fontWeight = FontWeight.ExtraBold, color = MPBrand.Blue)
                        Spacer(modifier = Modifier.height(4.dp))

                        if (!currentOrderDialog.customerPortalOrder) {
                            val creatorNameDisplay = currentOrderDialog.creatorName.ifEmpty { com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(currentOrderDialog.creatorId).ifEmpty { "N/A" } }
                            Text(com.chris.mingalarpar.utils.AppText.t("order creator: $creatorNameDisplay", "အော်ဒါ တင်သူ : $creatorNameDisplay"), fontWeight = FontWeight.Bold, color = MPBrand.Navy)
                        }

                        if (currentOrderDialog.customerName.isNotEmpty()) Text(com.chris.mingalarpar.utils.AppText.t("Name: ${currentOrderDialog.customerName}", "အမည်: ${currentOrderDialog.customerName}"), fontSize = 12.sp, color = MPBrand.Muted)
                        if (currentOrderDialog.customerPortalOrder && currentOrderDialog.customerNote.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            com.chris.mingalarpar.ui.components.orders.CustomerBookingNoteText(
                                currentOrderDialog.customerNote,
                                prefix = com.chris.mingalarpar.utils.AppText.t("Customer note: ", "Customer မှတ်ချက်: ")
                            )
                        }
                        if (currentOrderDialog.isDongOrder) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(com.chris.mingalarpar.utils.AppText.t("Fixed fare: ${currentOrderDialog.dongPrice} Ks", "ဒုံးဈေး: ${currentOrderDialog.dongPrice} ကျပ်"), fontWeight = FontWeight.Bold, color = MPBrand.Dong)
                        }
                        com.taxi.core.ui.components.orders.OrderCommissionDisplay.text(currentOrderDialog)?.let { line ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(line, fontWeight = FontWeight.Bold, color = MPBrand.Success)
                        }
                    }
                }

                if (currentOrderDialog.iceOrder || currentOrderDialog.status == "frozen") {
                    val iceMsg = if (currentOrderDialog.createdBy == currentPhone) "သင့် Order ရေခဲသွားပါပြီ။" else "${OrderDisplayId.forOrder(currentOrderDialog)} သည် ရေခဲသွားပါပြီ။"
                    Text(com.chris.mingalarpar.utils.AppText.t("Note - $iceMsg", "မှတ်ချက် - $iceMsg"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                } else if (currentOrderDialog.status == "accepted") {
                    Text(com.chris.mingalarpar.utils.AppText.t("Note - This order was accepted by ${currentOrderDialog.acceptedByName}.", "မှတ်ချက် - ဤအော်ဒါကို ${currentOrderDialog.acceptedByName} မှ လက်ခံသွားပါပြီ။"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                }

                if (currentOrderDialog.audioBase64.isNotEmpty()) { AudioPlayerRow(currentOrderDialog.audioBase64, context); Spacer(Modifier.height(16.dp)) }
                Spacer(Modifier.height(8.dp))
                Text(com.chris.mingalarpar.utils.AppText.t("Starting point:", "စတင်မည့်နေရာ (စမှတ်):"), color = MPBrand.Muted, fontSize = 13.sp)
                Text(cleanAddressDisplay(currentOrderDialog.pickupAddress), fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = MPBrand.Navy)
                if (currentOrderDialog.dropoffAddress.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Text(com.chris.mingalarpar.utils.AppText.t("Drop-off point:", "ဆင်းမည့်နေရာ (ဆုံးမှတ်):"), color = MPBrand.Muted, fontSize = 13.sp); Text(cleanAddressDisplay(currentOrderDialog.dropoffAddress), fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = MPBrand.Navy) }
                if (acceptErrorMessage.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFFFFEBEE)),
                        shape = MPBrand.FieldShape
                    ) {
                        Text(
                            text = acceptErrorMessage,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            color = androidx.compose.ui.graphics.Color(0xFFC62828),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (currentOrderDialog.createdBy == currentPhone && currentOrderDialog.status == "pending") {
                Button(onClick = {
                    orderViewModel.freezeAndRemoveOrder(currentOrderDialog.id, OrderDisplayId.forOrder(currentOrderDialog), currentOrderDialog.createdBy)
                    setOrderDialogData(null)
                }, colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Blue, contentColor = MPBrand.White),
                    shape = MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("freeze order (❄️)", "ရေခဲသို့ ပို့မည် (❄️ ရေခဲထား)")) }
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
                    OrderAcceptGate.register(
                        context,
                        currentOrderDialog.id,
                        currentOrderDialog.audioBase64.isNotBlank()
                    )
                    while (true) {
                        gateStatus = OrderAcceptGate.currentStatus(context, currentOrderDialog.id)
                        if (gateStatus.expired || (gateStatus.ready && com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore.wave(context, currentOrderDialog.id) != "D1S")) break
                        delay(250L)
                    }
                }

                Button(
                    enabled = !dialogBusy && gateStatus.ready,
                    onClick = {
                        gateStatus = OrderAcceptGate.currentStatus(context, currentOrderDialog.id)
                        if (isAccepting || !gateStatus.ready) return@Button
                        val currentBalance = displayUserAccount?.balance ?: 0
                        if (currentBalance < 1500) {
                            com.chris.mingalarpar.utils.LowWalletAlerts.attempt(context, displayUserAccount?.userId.orEmpty(), displayUserAccount?.balance, "accept_blocked")
                            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Your balance is low. Please top up your Wallet.", "ငွေလက်ကျန်နည်းနေပါသဖြင့် ငွေထပ်မံဖြည့်ပေးပါ"), Toast.LENGTH_LONG).show()
                            // Keep wallet warnings local; only the server can emit
                            // trusted system messages or change the acceptance gate.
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
                                ignoredOrderIds.add(currentOrderDialog.id)
                                setOrderDialogData(null)
                            } else {
                                if (isOrderUnavailableMessage(msg)) {
                                    if (currentOrderDialog.id !in ignoredOrderIds) {
                                        ignoredOrderIds.add(currentOrderDialog.id)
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
                    colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Success, contentColor = MPBrand.White),
                    shape = MPBrand.ButtonShape
                ) {
                    Text(if (isAccepting) "လက်ခံနေပါသည်..." else gateStatus.buttonText())
                }
            }
        },
        dismissButton = {
            val actorRole = displayUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase().removeSuffix("role")
            val staffFirstWave =
                currentOrderDialog.dispatchRevision == 1 &&
                    currentOrderDialog.dispatchType.equals("GLOBAL", ignoreCase = true) &&
                    (currentOrderDialog.isAdminOrder || currentOrderDialog.customerPortalOrder) &&
                    SmartDispatchOfferStore.wave(context, currentOrderDialog.id) == "STAFF" &&
                    actorRole in setOf("superadmin", "admin", "monitor")

            if (
                currentOrderDialog.status == "pending" &&
                currentOrderDialog.createdBy != currentPhone &&
                staffFirstWave
            ) {
                val declineScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
                TextButton(
                    enabled = !dialogBusy,
                    onClick = {
                        if (dialogBusy) return@TextButton
                        isDeclining = true
                        declineScope.launch {
                            runCatching {
                                V39BusinessApi.call(
                                    "DECLINE_ORDER_OFFER",
                                    JSONObject().put("orderId", currentOrderDialog.id)
                                )
                            }.onSuccess { result ->
                                val remaining = result.optInt("remaining", 0)
                                val released = result.optBoolean("released", false)
                                if (currentOrderDialog.id !in ignoredOrderIds) {
                                    ignoredOrderIds.add(currentOrderDialog.id)
                                }
                                setOrderDialogData(null)
                                IncomingOrderOverlayService.dismiss(context, currentOrderDialog.id)
                                val toast = if (released) {
                                    com.chris.mingalarpar.utils.AppText.t(
                                        "Declined. Order released to Global immediately.",
                                        "ငြင်းလိုက်ပါပြီ။ Order ကို Global သို့ ချက်ချင်းလွှတ်လိုက်ပါပြီ။"
                                    )
                                } else {
                                    com.chris.mingalarpar.utils.AppText.t(
                                        "Declined. Waiting for $remaining staff.",
                                        "ငြင်းပြီးပါပြီ။ Staff $remaining ယောက် ကျန်ပါသေးသည်။"
                                    )
                                }
                                Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
                            }.onFailure { exception ->
                                isDeclining = false
                                Toast.makeText(
                                    context,
                                    exception.message ?: com.chris.mingalarpar.utils.AppText.t(
                                        "Could not decline this offer.",
                                        "Order ကို ငြင်းမရပါ။"
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) {
                    Text(
                        if (isDeclining) {
                            com.chris.mingalarpar.utils.AppText.t("Declining…", "ငြင်းနေသည်…")
                        } else {
                            com.chris.mingalarpar.utils.AppText.t("Decline", "ငြင်းမည်")
                        },
                        color = MPBrand.Red,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                TextButton(
                    enabled = !dialogBusy,
                    onClick = {
                        if (dialogBusy) return@TextButton
                        ignoredOrderIds.add(currentOrderDialog.id)
                        setOrderDialogData(null)
                    }
                ) {
                    Text(
                        if (
                            currentOrderDialog.status == "pending" &&
                            currentOrderDialog.createdBy != currentPhone
                        ) {
                            com.chris.mingalarpar.utils.AppText.t("Ignore", "ကျော်မည်")
                        } else {
                            com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်")
                        },
                        color = MPBrand.Muted
                    )
                }
            }
        },
        containerColor = MPBrand.SurfaceSoft
    )
}

private fun isOrderUnavailableMessage(message: String): Boolean {
    val value = message.lowercase()
    return value.contains("not available") ||
        value.contains("already accepted") ||
        value.contains("another driver") ||
        value.contains("frozen") ||
        value.contains("ယူသွား") ||
        value.contains("ရေခဲ") ||
        value.contains("ရပ်ဆိုင်း")
}

