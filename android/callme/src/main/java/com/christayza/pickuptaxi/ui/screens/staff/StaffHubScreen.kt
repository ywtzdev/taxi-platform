package com.christayza.pickuptaxi.ui.screens.staff

import kotlinx.coroutines.flow.collect

import com.christayza.pickuptaxi.repository.DashboardMetricsRepository
import com.christayza.pickuptaxi.repository.ActiveDriverPresenceRepository
import com.taxi.core.repository.ActiveUserPresenceRepository


import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Group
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.ActiveDriverLocation
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.createCarBitmap
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberCameraPositionState
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import com.taxi.core.ui.screens.staff.DriverAuditStats

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StaffHubScreen(
    config: StaffHubRoleConfig,
    context: Context,
    currentProfile: DriverProfile?,
    currentUserAccount: UserAccount?,
    unreadChatCount: Int,
    unreadAdminChatCount: Int,
    trips: List<TripRecord>,
    onNavigate: (String) -> Unit,
    onNavigateToDispatch: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    initialShowLiveMap: Boolean = false,
    onExitLiveMap: (() -> Unit)? = null
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val liveDrivers by ActiveDriverPresenceRepository.activeDrivers.collectAsState()
    val activeUsersCount by ActiveUserPresenceRepository.activeUsersCount.collectAsState()

    var driverProfiles by remember { mutableStateOf(mapOf<String, DriverProfile>()) }
    var lastMenuClick by remember { mutableLongStateOf(0L) }

    val prefs = remember(context) { context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE) }
    var isEnglishMode by remember { mutableStateOf(prefs.getBoolean("IS_ENGLISH_MODE", false)) }

    var showLiveMap by remember(initialShowLiveMap) { mutableStateOf(initialShowLiveMap) }
    var showDriverList by remember { mutableStateOf(false) }

    var selectedDriverForMap by remember { mutableStateOf<ActiveDriverLocation?>(null) }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(16.8053, 96.1561), 12f)
    }

    LaunchedEffect(showLiveMap, selectedDriverForMap) {
        if (showLiveMap && selectedDriverForMap != null) {
            val target = selectedDriverForMap!!
            cameraPositionState.animate(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.fromLatLngZoom(LatLng(target.lat, target.lng), 16f)
                )
            )
            selectedDriverForMap = null
        }
    }

    // Dashboard Metrics
    var dbTotalDrivers by remember { mutableIntStateOf(0) }
    var dbOnlineDrivers by remember { mutableIntStateOf(0) }
    var dbTodayTrips by remember { mutableIntStateOf(0) }
    var dbCompletedTrips by remember { mutableIntStateOf(0) }
    var dbCancelledTrips by remember { mutableIntStateOf(0) }
    var dbFrozenTrips by remember { mutableIntStateOf(0) }
    var dbRevenue by remember { mutableIntStateOf(0) }
    var dbTaxiFare by remember { mutableIntStateOf(0) }
    var dbCommission by remember { mutableIntStateOf(0) }
    var dbDomeFee by remember { mutableIntStateOf(0) }
    var dbPendingOrders by remember { mutableIntStateOf(0) }

    var dbHourlyTrips by remember { mutableStateOf(emptyList<Pair<String, Int>>()) }
    var dbHourlyRevenue by remember { mutableStateOf(emptyList<Pair<String, Int>>()) }
    var dbTopDrivers by remember { mutableStateOf(emptyList<Triple<String, Int, Int>>()) }
    var dbTopCustomers by remember { mutableStateOf(emptyList<Triple<String, Int, Int>>()) }
    var lastUpdatedTime by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        DashboardMetricsRepository().observe().collect { metrics ->
            dbTotalDrivers = metrics.totalDrivers
            dbOnlineDrivers = metrics.onlineDrivers
            dbTodayTrips = metrics.todayTrips
            dbCompletedTrips = metrics.completedTrips
            // Legacy frozen count is presented as cancelled.
            dbCancelledTrips = metrics.cancelledTrips + metrics.frozenTrips
            dbFrozenTrips = 0 // legacy count already merged into cancelled
            dbRevenue = metrics.revenue
            dbTaxiFare = metrics.taxiFare
            dbCommission = metrics.commission
            dbDomeFee = metrics.domeFee
            dbPendingOrders = metrics.pendingOrders
            dbHourlyTrips = metrics.hourlyTrips
            dbHourlyRevenue = metrics.hourlyRevenue
            dbTopDrivers = metrics.topDrivers
            dbTopCustomers = metrics.topCustomers
            lastUpdatedTime = metrics.lastUpdatedTime
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    // Pending count comes from dashboard realtime

    // Shared initial snapshot + realtime deltas.

    // Only profile rows for newly appearing drivers on the live map are fetched,
    // avoiding full re-scans whenever a single driver enters or leaves.
    LaunchedEffect(liveDrivers.keys) {
        val phoneSet = liveDrivers.keys
            .map { it.trim() }
            .filter { it.isNotBlank() && it != "0999999999" }
            .toSet()
        if (phoneSet.isEmpty()) {
            if (driverProfiles.isNotEmpty()) driverProfiles = emptyMap()
            return@LaunchedEffect
        }
        val kept = driverProfiles.filterKeys { it in phoneSet }
        val missingPhones = phoneSet.filter { it !in kept }
        if (missingPhones.isEmpty()) {
            if (kept.size != driverProfiles.size) driverProfiles = kept
            return@LaunchedEffect
        }
        val fetched = withContext(Dispatchers.IO) {
            val result = mutableMapOf<String, DriverProfile>()
            missingPhones.chunked(100).forEach { phoneChunk ->
                runCatching {
                    AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(
                            Query.equal("phone", phoneChunk),
                            Query.limit(phoneChunk.size.coerceAtLeast(1)),
                            Query.select(listOf("phone", "name", "carNo"))
                        )
                    )
                }.onSuccess { rows ->
                    rows.documents.forEach { obj ->
                        val phone = (obj.data["phone"] as? String).orEmpty()
                        if (phone.isNotBlank()) {
                            result[phone] = DriverProfile(
                                phone = phone,
                                name = obj.data["name"] as? String ?: "",
                                licenseNo = "",
                                carType = "",
                                carNo = obj.data["carNo"] as? String ?: "",
                                township = "",
                                hasCng = false,
                                profilePicBase64 = ""
                            )
                        }
                    }
                }
            }
            result
        }
        driverProfiles = kept + fetched
    }

    val driverAudit by remember(liveDrivers, driverProfiles, currentUserAccount?.phone) {
        derivedStateOf {
            val validDrivers = mutableListOf<ActiveDriverLocation>()
            var tOn = 0
            var waiting = 0
            var offline = 0

            liveDrivers.values.forEach { driver ->
                val phone = driver.phone.trim()
                val viewerPhone = currentUserAccount?.phone.orEmpty().trim()
                val role = driver.role.replace(" ", "").replace("_", "").lowercase()
                val validCoordinate = driver.lat in -90.0..90.0 && driver.lng in -180.0..180.0 &&
                    !(driver.lat == 0.0 && driver.lng == 0.0)

                if (
                    phone != "0999999999" &&
                    phone != viewerPhone &&
                    role != "superadmin" &&
                    validCoordinate
                ) {
                    validDrivers.add(driver)
                    if (driver.role == "Offline") {
                        offline++
                    } else if (driver.isTracking) {
                        tOn++
                    } else {
                        waiting++
                    }
                }
            }

            DriverAuditStats(
                validDrivers = validDrivers.toList(),
                activeCount = validDrivers.size,
                trackingOn = tOn,
                waiting = waiting,
                offline = offline
            )
        }
    }

    val filteredLiveDrivers = driverAudit.validDrivers
    val activeCount = driverAudit.activeCount

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            StaffHubDrawerContent(
                config = config,
                drawerState = drawerState,
                currentProfile = currentProfile,
                currentUserAccount = currentUserAccount,
                unreadChatCount = unreadChatCount,
                unreadAdminChatCount = unreadAdminChatCount,
                isEnglishMode = isEnglishMode,
                onLanguageModeChange = { enabled ->
                    isEnglishMode = enabled
                    prefs.edit().putBoolean("IS_ENGLISH_MODE", enabled).apply()
                },
                onNavigate = onNavigate,
                onLogout = onLogout
            )
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(config.portalTitle, fontWeight = FontWeight.Bold, color = PrimaryColor) },
                    navigationIcon = {
                        IconButton(onClick = {
                            val now = System.currentTimeMillis()
                            if (now - lastMenuClick > 1000) {
                                lastMenuClick = now
                                scope.launch { drawerState.open() }
                            }
                        }) {
                            Icon(Icons.Default.Menu, "", tint = PrimaryColor)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (showLiveMap && onExitLiveMap != null) {
                                    onExitLiveMap()
                                } else {
                                    showLiveMap = !showLiveMap
                                }
                            }
                        ) {
                            Icon(if (showLiveMap) Icons.Default.Analytics else Icons.Default.Map, contentDescription = "Toggle View", tint = PrimaryColor)
                        }
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Default.Refresh, "Refresh", tint = PrimaryColor)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
                )
            }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding).background(BackgroundColor)) {

                if (showLiveMap) {
                    StaffLiveMapContent(
                        filteredLiveDrivers = filteredLiveDrivers,
                        driverProfiles = driverProfiles,
                        cameraPositionState = cameraPositionState
                    )

                    Card(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(16.dp)
                            .clickable { showDriverList = true },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.9f)),
                        elevation = CardDefaults.cardElevation(4.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(10.dp).background(Color(0xFF4CAF50), CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Active Taxis: $activeCount",
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                            }
                            Text(
                                "Active Users: $activeUsersCount",
                                modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextPrimary.copy(alpha = 0.65f)
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (isEnglishMode) "Analytics Dashboard" else "အချက်အလက် စာရင်းများ",
                                fontSize = 20.sp, fontWeight = FontWeight.Bold, color = PrimaryColor
                            )
                            if (lastUpdatedTime.isNotEmpty()) {
                                Text("Updated: $lastUpdatedTime", fontSize = 12.sp, color = Color.Gray)
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Card(
                                modifier = Modifier.weight(1f).clickable { showDriverList = true },
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                elevation = CardDefaults.cardElevation(2.dp)
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(if(isEnglishMode) "Active Drivers" else "Active ကားများ", color = Color.Gray, fontSize = 13.sp)
                                    Text("$activeCount", fontWeight = FontWeight.Bold, fontSize = 22.sp, color = PrimaryColor)
                                    Text(
                                        "Active Users: $activeUsersCount",
                                        fontSize = 11.sp,
                                        color = Color.DarkGray
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text("Tracking ON: ${driverAudit.trackingOn}", fontSize = 11.sp, color = Color(0xFF2E7D32))
                                    Text("Waiting: ${driverAudit.waiting}", fontSize = 11.sp, color = Color(0xFFF57C00))
                                    Text("Offline: ${driverAudit.offline}", fontSize = 11.sp, color = Color.Gray)
                                }
                            }
                            Card(modifier = Modifier.weight(1f), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(2.dp)) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(if(isEnglishMode) "Today's Trips" else "ယနေ့ ခရီးစဉ်", color = Color.Gray, fontSize = 13.sp)
                                    Text("$dbTodayTrips", fontWeight = FontWeight.Bold, fontSize = 22.sp, color = PrimaryColor)
                                    Spacer(Modifier.height(8.dp))
                                    Text("Completed: $dbCompletedTrips", fontSize = 11.sp, color = Color(0xFF2E7D32))
                                    Text("Cancelled: $dbCancelledTrips", fontSize = 11.sp, color = Color(0xFFD32F2F))
}
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Card(modifier = Modifier.weight(1f), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(2.dp)) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(if(isEnglishMode) "Today's Revenue" else "ယနေ့ ဝင်ငွေ", color = Color.Gray, fontSize = 13.sp)
                                    val format = remember { java.text.NumberFormat.getNumberInstance(Locale.US) }
                                    Text("${format.format(dbRevenue)} Ks", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color(0xFF2E7D32))
                                    Spacer(Modifier.height(8.dp))
                                    Text("Taxi Fare: ${format.format(dbTaxiFare)}", fontSize = 11.sp, color = Color.DarkGray)
                                    Text("Commission: ${format.format(dbCommission)}", fontSize = 11.sp, color = Color.DarkGray)
                                    Text("Dome Fee: ${format.format(dbDomeFee)}", fontSize = 11.sp, color = Color.DarkGray)
                                }
                            }
                            StaffPendingOrdersCard(
                                clickable = config.pendingOrdersCardClickable,
                                isEnglishMode = isEnglishMode,
                                pendingOrders = dbPendingOrders,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))

                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(2.dp)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(if(isEnglishMode) "Driver Online Rate" else "Online ရာခိုင်နှုန်း", color = Color.Gray, fontSize = 13.sp)
                                val onlineRate = if(dbTotalDrivers > 0) ((dbOnlineDrivers.toFloat() / dbTotalDrivers) * 100).toInt() else 0
                                Text("$onlineRate%", fontWeight = FontWeight.Bold, fontSize = 22.sp, color = PrimaryColor)
                                Spacer(Modifier.height(8.dp))
                                Text("Total Drivers: $dbTotalDrivers  |  Active: $dbOnlineDrivers", fontSize = 12.sp, color = Color.DarkGray)
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))

                        var isGraphRevenueMode by remember { mutableStateOf(false) }
                        StaffDailyOrderTypeChart(
                            trips = trips,
                            isEnglishMode = isEnglishMode
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        TopRankingCard(title = if(isEnglishMode) "Top 5 Drivers Today" else "ယနေ့ ခရီးစဉ်အများဆုံးမောင်းသူ ၅ ဦး", data = dbTopDrivers, isCustomer = false)
                        Spacer(modifier = Modifier.height(16.dp))

                        TopRankingCard(title = if(isEnglishMode) "Top 5 Customers Today" else "ယနေ့ Order အများဆုံးခေါ်သူ ၅ ဦး", data = dbTopCustomers, isCustomer = true)
                        Spacer(modifier = Modifier.height(40.dp))
                    }
                }

                if (showDriverList) {
                    AlertDialog(
                        onDismissRequest = { showDriverList = false },
                        shape = RoundedCornerShape(16.dp),
                        title = { Text(if(isEnglishMode) "Active Drivers List" else "Active ကားများစာရင်း", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                        text = {
                            val displayDrivers = filteredLiveDrivers
                            if (displayDrivers.isEmpty()) {
                                Text(if(isEnglishMode) "No active drivers at the moment." else "လက်ရှိ Active ဖြစ်နေသော ယာဉ်မောင်း မရှိပါ။", color = Color.Gray)
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxHeight(0.6f),
                                    contentPadding = PaddingValues(vertical = 8.dp)
                                ) {
                                    items(displayDrivers, key = { it.phone }) { driver ->
                                        val profile = driverProfiles[driver.phone]
                                        val isAgingOut = !driver.role.equals("Offline", ignoreCase = true) &&
                                            System.currentTimeMillis() - driver.lastUpdated >= 900_000L
                                        val statusLabel = when {
                                            driver.role.equals("Offline", ignoreCase = true) -> "Offline"
                                            isAgingOut -> "Idle 15m+ · removing at 30m"
                                            driver.isTracking -> "Tracking ON"
                                            else -> "Waiting"
                                        }
                                        val statusColor = when {
                                            driver.role.equals("Offline", ignoreCase = true) || isAgingOut -> Color.Gray
                                            driver.isTracking -> Color(0xFF2E7D32)
                                            else -> Color(0xFFF57C00)
                                        }
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp)
                                                .clickable {
                                                    selectedDriverForMap = driver
                                                    showDriverList = false
                                                    showLiveMap = true
                                                },
                                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF3F4F6)),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Column(modifier = Modifier.padding(16.dp)) {
                                                Text(profile?.name ?: "Unknown Driver", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.Black)
                                                Spacer(Modifier.height(4.dp))
                                                Text("Phone: ${driver.phone}", fontSize = 14.sp, color = Color.DarkGray)
                                                Text("Car No: ${profile?.carNo ?: "-"}", fontSize = 14.sp, color = Color.DarkGray)
                                                Text("Status: $statusLabel", fontSize = 14.sp, color = statusColor, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showDriverList = false }) {
                                Text(if(isEnglishMode) "Close" else "ပိတ်မည်", fontWeight = FontWeight.Bold, color = PrimaryColor)
                            }
                        }
                    )
                }

                if (unreadChatCount > 0) {
                    FloatingActionButton(
                        onClick = { scope.launch { onNavigate("ADMIN_SUPPORT_SESSIONS") } },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).padding(bottom = 60.dp),
                        containerColor = PrimaryColor,
                        contentColor = Color.White
                    ) {
                        Box {
                            Icon(Icons.Default.Group, contentDescription = "Support Chats")
                            Box(
                                modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-8).dp).background(Color.Red, CircleShape).size(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("$unreadChatCount", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StaffLiveMapContent(
    filteredLiveDrivers: List<ActiveDriverLocation>,
    driverProfiles: Map<String, DriverProfile>,
    cameraPositionState: com.google.maps.android.compose.CameraPositionState
) {
    // Isolated visual-age clock so the 30s tick never recomposes the outer StaffHubScreen.
    var activeTaxiUiNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(filteredLiveDrivers.isNotEmpty()) {
        if (filteredLiveDrivers.isEmpty()) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            activeTaxiUiNow = System.currentTimeMillis()
        }
    }

    var taxiIconYellow by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconActive by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconOffline by remember { mutableStateOf<BitmapDescriptor?>(null) }
    var taxiIconIdleGray by remember { mutableStateOf<BitmapDescriptor?>(null) }
    LaunchedEffect(Unit) {
        taxiIconYellow = createCarBitmap(0)
        taxiIconActive = createCarBitmap(1)
        taxiIconOffline = createCarBitmap(2)
        taxiIconIdleGray = createCarBitmap(3)
    }

    val mapUiSettings = remember { MapUiSettings(zoomControlsEnabled = true) }

    GoogleMap(
        modifier = Modifier.fillMaxSize(),
        cameraPositionState = cameraPositionState,
        uiSettings = mapUiSettings
    ) {
        filteredLiveDrivers.forEach { driver ->
            androidx.compose.runtime.key(driver.phone) {
                val profile = driverProfiles[driver.phone]
                val isOffline = driver.role == "Offline"
                val isAgingOut = !isOffline && !driver.isTracking &&
                    activeTaxiUiNow - driver.lastUpdated >= 900_000L
                val markerIcon = when {
                    isOffline -> taxiIconOffline
                    driver.isTracking -> taxiIconActive
                    isAgingOut -> taxiIconIdleGray
                    else -> taxiIconYellow
                }

                // Smooth 30 FPS glide between confirmed GPS fixes (zero extra server/driver resources).
                val motion = com.christayza.pickuptaxi.ui.components.maps.rememberVerifiedTaxiMotion(
                    key = "staff-${driver.phone}",
                    target = LatLng(driver.lat, driver.lng),
                    reportedBearing = driver.bearing,
                    fixAt = driver.lastUpdated,
                    maxDurationMs = if (driver.isTracking) {
                        com.christayza.pickuptaxi.utils.TaxiMotionGeometry.STAFF_TRACKING_MAX_GLIDE_MS
                    } else {
                        com.christayza.pickuptaxi.utils.TaxiMotionGeometry.DEFAULT_MAX_GLIDE_MS
                    }
                )

                Marker(
                    state = motion.marker,
                    title = (profile?.name?.takeIf { it.isNotBlank() } ?: driver.phone) + when {
                        isOffline -> " (Offline)"
                        isAgingOut -> " (Idle 15m+)"
                        else -> ""
                    },
                    snippet = "(${profile?.carNo?.takeIf { it.isNotBlank() } ?: driver.role})",
                    icon = markerIcon,
                    rotation = motion.bearing,
                    flat = true,
                    anchor = Offset(0.5f, 0.5f)
                )
            }
        }
    }
}


