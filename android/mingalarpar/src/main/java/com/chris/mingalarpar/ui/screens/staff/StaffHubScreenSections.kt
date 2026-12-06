package com.chris.mingalarpar.ui.screens.staff

import kotlinx.coroutines.flow.collect

import com.chris.mingalarpar.repository.DashboardMetricsRepository
import com.chris.mingalarpar.repository.ActiveDriverPresenceRepository
import com.taxi.core.repository.ActiveUserPresenceRepository


import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.ActiveDriverLocation
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.navigation.BannerOverlay
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.GlobalChatListener
import com.chris.mingalarpar.utils.createCarBitmap
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun StaffFleetMetricCard(
    activeCount: Int,
    activeUsersCount: Int,
    trackingOn: Int,
    waiting: Int,
    offline: Int,
    isEnglishMode: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.height(if (compact) 174.dp else 182.dp),
        colors = CardDefaults.cardColors(containerColor = MPBrand.White),
        elevation = CardDefaults.cardElevation(3.dp),
        shape = MPBrand.CardShape,
        border = BorderStroke(1.dp, MPBrand.Divider)
    ) {
        Column(modifier = Modifier.padding(if (compact) 12.dp else 15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(if (compact) 34.dp else 38.dp).background(MPBrand.SoftBlue, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = MPBrand.Blue, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    if (isEnglishMode) "ACTIVE FLEET" else "ACTIVE ကားများ",
                    color = MPBrand.Muted,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(9.dp))
            Text("$activeCount", color = MPBrand.Navy, fontWeight = FontWeight.Black, fontSize = if (compact) 28.sp else 31.sp)
            Text("$activeUsersCount active users", color = MPBrand.Blue, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            StaffCompactStatusLine(MPBrand.Success, "Driving", trackingOn)
            StaffCompactStatusLine(MPBrand.Gold, "Waiting", waiting)
            StaffCompactStatusLine(MPBrand.Idle, "Offline", offline)
        }
    }
}

@Composable
internal fun StaffTripsMetricCard(
    todayTrips: Int,
    completedTrips: Int,
    cancelledTrips: Int,
    frozenTrips: Int,
    isEnglishMode: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.height(if (compact) 174.dp else 182.dp),
        colors = CardDefaults.cardColors(containerColor = MPBrand.White),
        elevation = CardDefaults.cardElevation(3.dp),
        shape = MPBrand.CardShape,
        border = BorderStroke(1.dp, MPBrand.Divider)
    ) {
        Column(modifier = Modifier.padding(if (compact) 12.dp else 15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(if (compact) 34.dp else 38.dp).background(MPBrand.SoftRed, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.History, contentDescription = null, tint = MPBrand.Red, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    if (isEnglishMode) "TODAY'S TRIPS" else "ယနေ့ ခရီးစဉ်",
                    color = MPBrand.Muted,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(9.dp))
            Text("$todayTrips", color = MPBrand.Navy, fontWeight = FontWeight.Black, fontSize = if (compact) 28.sp else 31.sp)
            Text(if (isEnglishMode) "orders today" else "ယနေ့ Order စုစုပေါင်း", color = MPBrand.Red, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            StaffCompactStatusLine(MPBrand.Success, "Completed", completedTrips)
            StaffCompactStatusLine(MPBrand.Danger, "Cancelled", cancelledTrips)
            StaffCompactStatusLine(MPBrand.Blue, "Frozen", frozenTrips)
        }
    }
}

@Composable
private fun StaffCompactStatusLine(color: Color, label: String, value: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).background(color, CircleShape))
            Spacer(Modifier.width(5.dp))
            Text(label, color = MPBrand.Muted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        }
        Text("$value", color = color, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
internal fun StaffRevenueCard(
    revenue: Int,
    taxiFare: Int,
    commission: Int,
    domeFee: Int,
    isEnglishMode: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val format = java.text.NumberFormat.getNumberInstance(java.util.Locale.US)
    Card(
        modifier = modifier.height(if (compact) 160.dp else 166.dp),
        colors = CardDefaults.cardColors(containerColor = MPBrand.Navy),
        elevation = CardDefaults.cardElevation(4.dp),
        shape = MPBrand.CardShape,
        border = BorderStroke(1.dp, MPBrand.Blue.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(if (compact) 12.dp else 15.dp)) {
            Text(
                if (isEnglishMode) "TODAY'S REVENUE" else "ယနေ့ ဝင်ငွေ",
                color = MPBrand.Gold,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "${format.format(revenue)} Ks",
                color = MPBrand.White,
                fontWeight = FontWeight.Black,
                fontSize = if (compact) 18.sp else 21.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            StaffRevenueLine("Taxi Fare", taxiFare, format)
            StaffRevenueLine("Commission", commission, format)
            StaffRevenueLine("Dome Fee", domeFee, format)
        }
    }
}

@Composable
private fun StaffRevenueLine(label: String, value: Int, format: java.text.NumberFormat) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = MPBrand.White.copy(alpha = 0.63f), fontSize = 9.sp)
        Text(format.format(value), color = MPBrand.White.copy(alpha = 0.9f), fontSize = 9.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun StaffPremiumPendingCard(
    clickable: Boolean,
    isEnglishMode: Boolean,
    pendingOrders: Int,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .height(if (compact) 160.dp else 166.dp)
            .clickable(enabled = clickable) { /* Existing pending-card capability remains presentation-only. */ },
        colors = CardDefaults.cardColors(containerColor = MPBrand.SoftGold),
        elevation = CardDefaults.cardElevation(3.dp),
        shape = MPBrand.CardShape,
        border = BorderStroke(1.dp, MPBrand.Gold.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(if (compact) 12.dp else 15.dp)) {
            Box(
                modifier = Modifier.size(if (compact) 36.dp else 40.dp).background(MPBrand.Gold, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, tint = MPBrand.Navy, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (isEnglishMode) "PENDING ORDERS" else "စောင့်ဆိုင်းဆဲ Order",
                color = MPBrand.Muted,
                fontSize = if (compact) 9.sp else 10.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
            Text("$pendingOrders", color = MPBrand.Navy, fontSize = if (compact) 31.sp else 35.sp, fontWeight = FontWeight.Black)
            Text(
                if (clickable) (if (isEnglishMode) "Tap to review" else "စစ်ဆေးရန် နှိပ်ပါ") else (if (isEnglishMode) "Live queue" else "လက်ရှိ စာရင်း"),
                color = MPBrand.Red,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
internal fun StaffOnlineRateCard(
    onlineRate: Int,
    totalDrivers: Int,
    onlineDrivers: Int,
    isEnglishMode: Boolean
) {
    val progress = (onlineRate.coerceIn(0, 100) / 100f)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MPBrand.White),
        elevation = CardDefaults.cardElevation(3.dp),
        shape = MPBrand.CardShape,
        border = BorderStroke(1.dp, MPBrand.Divider)
    ) {
        Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        if (isEnglishMode) "DRIVER ONLINE RATE" else "ယာဉ်မောင်း Online ရာခိုင်နှုန်း",
                        color = MPBrand.Muted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        "$onlineDrivers online  •  $totalDrivers total",
                        color = MPBrand.Navy,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text("$onlineRate%", color = MPBrand.Success, fontSize = 24.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier.fillMaxWidth().height(8.dp).background(MPBrand.SurfaceSoft, CircleShape)
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(progress).height(8.dp).background(
                        Brush.horizontalGradient(listOf(MPBrand.Blue, MPBrand.Success)),
                        CircleShape
                    )
                )
            }
        }
    }
}

@Composable
internal fun StaffDashboardSectionTitle(title: String, subtitle: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Column {
            Text(title, color = MPBrand.Navy, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp)
            Text(subtitle, color = MPBrand.Muted, fontSize = 11.sp)
        }
        Box(Modifier.width(40.dp).height(3.dp).background(MPBrand.Red, CircleShape))
    }
}
