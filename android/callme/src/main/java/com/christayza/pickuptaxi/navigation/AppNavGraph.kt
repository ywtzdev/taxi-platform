package com.christayza.pickuptaxi.navigation

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import com.christayza.pickuptaxi.models.*
import com.christayza.pickuptaxi.viewmodels.*
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.FusedLocationProviderClient
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount

@Composable
fun AppNavGraph(
    navController: NavHostController,
    context: Context,
    prefs: SharedPreferences,
    fusedLocationClient: FusedLocationProviderClient,
    authViewModel: AuthViewModel,
    orderViewModel: OrderViewModel,
    meterViewModel: MeterViewModel,
    currentRoute: String,
    safeNavigate: (String) -> Unit,
    currentPhone: String,
    displayUserAccount: UserAccount?,
    currentProfile: DriverProfile?,
    allOrders: List<RideOrder>,
    allTrips: List<TripRecord>,
    activeOrders: List<RideOrder>,
    iceOrders: List<RideOrder>,
    adminHistoryOrders: List<RideOrder>,
    allPrivateMessages: Map<String, List<ChatMessage>>,
    unreadChatCount: Int,
    driverSupportUnreadCount: Int,
    unreadAdminChatCount: Int,
    myOrdersUnreadCount: Int,
    privateUnreadCounts: Map<String, Int>,
    isOfflineMode: Boolean,
    onToggleOffline: () -> Unit,
    handleRefresh: () -> Unit,
    setOrderDialogData: (RideOrder?) -> Unit,
    privateChatOrderId: String,
    setPrivateChatOrderId: (String) -> Unit,
    globalBannerMsg: String?,
    activeTrackedOrderId: String,
    currentLat: Double,
    currentLng: Double,
    currentBearing: Float,
    startDestination: String
) {
    NavHost(navController = navController, startDestination = startDestination) {
        authRoutes(navController, authViewModel, context, prefs, currentPhone, currentProfile, displayUserAccount)

        adminRoutes(navController, context, prefs, authViewModel, displayUserAccount, currentProfile, allTrips, allOrders, adminHistoryOrders, unreadChatCount, unreadAdminChatCount, safeNavigate, handleRefresh)

        driverRoutes(navController, context, prefs, authViewModel, orderViewModel, meterViewModel, fusedLocationClient, currentPhone, displayUserAccount, currentProfile, allOrders, allTrips, activeOrders, iceOrders, allPrivateMessages, privateUnreadCounts, myOrdersUnreadCount, driverSupportUnreadCount, isOfflineMode, onToggleOffline, handleRefresh, setOrderDialogData, setPrivateChatOrderId, globalBannerMsg, activeTrackedOrderId, currentLat, currentLng, currentBearing, safeNavigate)

        chatRoutes(navController, currentPhone, displayUserAccount, currentProfile, allOrders, privateChatOrderId, setPrivateChatOrderId, meterViewModel)
    }
}