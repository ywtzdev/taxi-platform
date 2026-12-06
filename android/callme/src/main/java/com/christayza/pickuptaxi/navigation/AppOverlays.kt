package com.christayza.pickuptaxi.navigation

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.ui.components.notifications.TestOrderFloatingStore
import com.christayza.pickuptaxi.utils.BannerStackItem
import com.christayza.pickuptaxi.utils.SessionEventGate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.components.dialog.TripReceiptDialog
import com.christayza.pickuptaxi.ui.components.notifications.OrderAutoPlayer
import com.christayza.pickuptaxi.viewmodels.OrderViewModel

@Composable
fun AppOverlays(
    context: Context,
    currentPhone: String,
    displayUserAccount: UserAccount?,
    currentProfile: DriverProfile?,
    activeOrders: List<RideOrder>,
    ignoredOrderIds: MutableList<String>,
    appStartTime: Long,
    globalBanners: List<BannerStackItem>,
    orderDialogData: RideOrder?,
    setOrderDialogData: (RideOrder?) -> Unit,
    acceptedOrderData: RideOrder?,
    setAcceptedOrderData: (RideOrder?) -> Unit,
    tripReceiptData: TripRecord?,
    clearTripReceipt: () -> Unit,
    orderViewModel: OrderViewModel,
    currentLat: Double,
    currentLng: Double,
    onNavigate: (String) -> Unit = {},
    showReconnectingBanner: Boolean = false,
    onRetryReconnect: () -> Unit = {}
) {
    val validActiveOrders = activeOrders.filter { it.status == "pending" }
    val effectivePhone = currentPhone.ifBlank { displayUserAccount?.phone.orEmpty() }
        .ifBlank { displayUserAccount?.userId.orEmpty() }

    val fakeSnapshot by TestOrderFloatingStore.snapshot.collectAsState()
    val sessionEpoch by SessionEventGate.sessionEpoch.collectAsState()
    val hasFakeOrders = fakeSnapshot.visibleFor(sessionEpoch, effectivePhone, System.currentTimeMillis()).isNotEmpty()
    if (
        (displayUserAccount?.role?.equals("Customer", ignoreCase = true) != true) &&displayUserAccount != null && effectivePhone.isNotEmpty() &&
        (validActiveOrders.isNotEmpty() || hasFakeOrders)) {
        OrderAutoPlayer(
            allOrders = validActiveOrders,
            currentPhone = effectivePhone,
            currentUserId = displayUserAccount.userId,
            ignoredOrderIds = ignoredOrderIds.toList(),
            appStartTime = appStartTime,
            onTriggerNoti = { order -> setOrderDialogData(order) },
            onRemoveNoti = { order ->
                val ignoreKey = com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy.ignoreKey(order)
                if (ignoreKey !in ignoredOrderIds) ignoredOrderIds.add(ignoreKey)
                if (orderDialogData?.id == order.id && orderDialogData?.createdBy != effectivePhone) {
                    setOrderDialogData(null)
                }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize().padding(top = 90.dp), contentAlignment = Alignment.TopCenter) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (showReconnectingBanner) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF2D2412),
                    shadowElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFFFFC107)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "အင်တာနက် / ဆာဗာ ပြန်ချိတ်ဆက်နေပါသည်...",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRetryReconnect) {
                            Text(
                                text = "ပြန်စမ်းမည်",
                                color = Color(0xFFFFC107),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
            if (displayUserAccount != null && !displayUserAccount.role.equals("Customer", ignoreCase = true)) {
                com.christayza.pickuptaxi.feature.announcement.ui.AnnouncementBannerHost()
            }
            BannerOverlay(
                banners = globalBanners,
                displayUserAccount = displayUserAccount,
                currentPhone = currentPhone,
                onNavigate = onNavigate
            )
        }
    }

    if (orderDialogData != null) {
        IncomingOrderDialog(
            context = context, currentOrderDialog = orderDialogData, currentPhone = currentPhone,
            currentProfile = currentProfile, displayUserAccount = displayUserAccount, currentLat = currentLat,
            currentLng = currentLng, orderViewModel = orderViewModel, ignoredOrderIds = ignoredOrderIds,
            setOrderDialogData = setOrderDialogData, setAcceptedOrderData = setAcceptedOrderData
        )
    }

    // The legacy accepted-customer modal is intentionally disabled. Driver contact
    // actions remain available from the accepted trip banner and private chat.

    if (tripReceiptData != null) {
        TripReceiptDialog(trip = tripReceiptData, onDismiss = { clearTripReceipt() })
    }
}