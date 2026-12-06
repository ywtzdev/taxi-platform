package com.christayza.pickuptaxi.ui.screens.monitor

import android.content.Context
import androidx.compose.runtime.Composable
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.screens.staff.StaffHubRoleConfig
import com.christayza.pickuptaxi.ui.screens.staff.StaffHubScreen

@Composable
fun MonitorHubScreen(
    context: Context,
    currentProfile: DriverProfile?,
    currentUserAccount: UserAccount?,
    unreadChatCount: Int,
    unreadAdminChatCount: Int,
    trips: List<TripRecord>,
    onNavigate: (String) -> Unit,
    onNavigateToDispatch: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit
) {
    StaffHubScreen(
        config = StaffHubRoleConfig.Monitor,
        context = context,
        currentProfile = currentProfile,
        currentUserAccount = currentUserAccount,
        unreadChatCount = unreadChatCount,
        unreadAdminChatCount = unreadAdminChatCount,
        trips = trips,
        onNavigate = onNavigate,
        onNavigateToDispatch = onNavigateToDispatch,
        onRefresh = onRefresh,
        onLogout = onLogout
    )
}
