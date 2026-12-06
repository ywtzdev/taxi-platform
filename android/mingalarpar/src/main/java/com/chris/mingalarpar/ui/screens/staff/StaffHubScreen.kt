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
import androidx.compose.runtime.key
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
import com.chris.mingalarpar.ui.theme.MPBrand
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    val compactPhone = LocalConfiguration.current.screenWidthDp < 390
    val portalRoleLabel = when (config) {
        StaffHubRoleConfig.Monitor -> "MONITOR"
        else -> "ADMIN"
    }
    val activeUsersCount by ActiveUserPresenceRepository.activeUsersCount.collectAsState()

    var driverProfiles by remember { mutableStateOf(mapOf<String, DriverProfile>()) }
    var lastMenuClick by remember { mutableLongStateOf(0L) }

    val prefs = remember(context) { context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE) }
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value

    var showLiveMap by remember(initialShowLiveMap) { mutableStateOf(initialShowLiveMap) }
    var showDriverList by remember { mutableStateOf(false) }

    var selectedDriverForMap by remember { mutableStateOf<ActiveDriverLocation?>(null) }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(16.8053, 96.1561), 12f)
    }

    LaunchedEffect(showLiveMap, selectedDriverForMap) {
        if (showLiveMap && selectedDriverForMap != null) {
            val target = selectedDriverForMap!!
            try {
                cameraPositionState.animate(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.fromLatLngZoom(LatLng(target.lat, target.lng), 16f)
                    )
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {}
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
            dbCancelledTrips = metrics.cancelledTrips
            dbFrozenTrips = metrics.frozenTrips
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

    // Only profile rows for drivers that are actually present on the shared live map
    // or active driver list are needed; Dashboard-only mode does not collect GPS ticks here.
    val viewerPhone = currentUserAccount?.phone.orEmpty().trim()
    val liveFleetVisible = showLiveMap || showDriverList
    if (liveFleetVisible) {
        StaffDriverProfilesSyncEffect(
            currentProfiles = driverProfiles,
            onUpdateProfiles = { driverProfiles = it }
        )
    }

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
                    com.chris.mingalarpar.utils.AppLanguageState.setEnglish(context, enabled)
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
                    title = {
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(
                                text = "MINGALAR PAR TAXI",
                                color = MPBrand.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = if (compactPhone) 15.sp else 17.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(MPBrand.Success, CircleShape)
                                )
                                Spacer(Modifier.width(6.dp))
                                val walletFormatted = remember(currentUserAccount?.balance) {
                                    java.text.NumberFormat.getNumberInstance(java.util.Locale.US).format(currentUserAccount?.balance ?: 0)
                                }
                                Text(
                                    text = "$portalRoleLabel • Wallet $walletFormatted Ks • $activeUsersCount ACTIVE",
                                    color = MPBrand.Gold,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = if (compactPhone) 9.sp else 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            val now = System.currentTimeMillis()
                            if (now - lastMenuClick > 1000) {
                                lastMenuClick = now
                                scope.launch { drawerState.open() }
                            }
                        }) {
                            Icon(Icons.Default.Menu, "Menu", tint = MPBrand.White)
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
                            Icon(
                                if (showLiveMap) Icons.Default.Analytics else Icons.Default.Map,
                                contentDescription = com.chris.mingalarpar.utils.AppText.t("Toggle View", "မြင်ကွင်း ပြောင်းမည်"),
                                tint = MPBrand.Gold
                            )
                        }
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Default.Refresh, "Refresh", tint = MPBrand.White)
                        }
                    },
                    colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
                )
            },
            containerColor = MPBrand.Background
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding).background(MPBrand.Background)) {

                if (showLiveMap) {
                    StaffLiveMapContent(
                        viewerPhone = viewerPhone,
                        driverProfiles = driverProfiles,
                        cameraPositionState = cameraPositionState
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = if (compactPhone) 10.dp else 16.dp, vertical = 12.dp)
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MPBrand.HeroShape,
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            elevation = CardDefaults.cardElevation(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(MPBrand.Navy, Color(0xFF0B315B), MPBrand.Blue)
                                        )
                                    )
                                    .padding(horizontal = if (compactPhone) 15.dp else 20.dp, vertical = 18.dp)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "OPERATIONS OVERVIEW",
                                                color = MPBrand.Gold,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 10.sp,
                                                letterSpacing = 1.1.sp
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                if (isEnglishMode) "Welcome back, $portalRoleLabel" else "$portalRoleLabel စီမံခန့်ခွဲမှု မျက်နှာပြင်",
                                                color = MPBrand.White,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = if (compactPhone) 17.sp else 20.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(if (compactPhone) 44.dp else 50.dp)
                                                .background(MPBrand.Gold, RoundedCornerShape(15.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.Analytics,
                                                contentDescription = null,
                                                tint = MPBrand.Navy,
                                                modifier = Modifier.size(if (compactPhone) 25.dp else 29.dp)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(Modifier.size(8.dp).background(MPBrand.Success, CircleShape))
                                            Spacer(Modifier.width(7.dp))
                                            Text(
                                                "$activeUsersCount active users",
                                                color = MPBrand.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        if (lastUpdatedTime.isNotEmpty()) {
                                            Text(
                                                "Updated $lastUpdatedTime",
                                                color = MPBrand.White.copy(alpha = 0.66f),
                                                fontSize = 10.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compactPhone) 9.dp else 12.dp)) {
                            StaffLiveFleetMetricCard(
                                viewerPhone = viewerPhone,
                                activeUsersCount = activeUsersCount,
                                isEnglishMode = isEnglishMode,
                                compact = compactPhone,
                                modifier = Modifier.weight(1f).clickable { showDriverList = true }
                            )
                            StaffTripsMetricCard(
                                todayTrips = dbTodayTrips,
                                completedTrips = dbCompletedTrips,
                                cancelledTrips = dbCancelledTrips,
                                frozenTrips = dbFrozenTrips,
                                isEnglishMode = isEnglishMode,
                                compact = compactPhone,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compactPhone) 9.dp else 12.dp)) {
                            StaffRevenueCard(
                                revenue = dbRevenue,
                                taxiFare = dbTaxiFare,
                                commission = dbCommission,
                                domeFee = dbDomeFee,
                                isEnglishMode = isEnglishMode,
                                compact = compactPhone,
                                modifier = Modifier.weight(1f)
                            )
                            StaffPremiumPendingCard(
                                clickable = config.pendingOrdersCardClickable,
                                isEnglishMode = isEnglishMode,
                                pendingOrders = dbPendingOrders,
                                compact = compactPhone,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))

                        val onlineRate = if (dbTotalDrivers > 0) {
                            ((dbOnlineDrivers.toFloat() / dbTotalDrivers) * 100).toInt()
                        } else 0
                        StaffOnlineRateCard(
                            onlineRate = onlineRate,
                            totalDrivers = dbTotalDrivers,
                            onlineDrivers = dbOnlineDrivers,
                            isEnglishMode = isEnglishMode
                        )
                        Spacer(modifier = Modifier.height(18.dp))

                        StaffDashboardSectionTitle(
                            title = if (isEnglishMode) "TODAY'S LEADERS" else "ယနေ့ ထိပ်တန်းစာရင်း",
                            subtitle = if (isEnglishMode) "Drivers and customers" else "ယာဉ်မောင်းနှင့် Order ခေါ်သူများ"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        TopRankingCard(title = if(isEnglishMode) "Top 5 Drivers Today" else "ယနေ့ ခရီးစဉ်အများဆုံးမောင်းသူ ၅ ဦး", data = dbTopDrivers, isCustomer = false)
                        Spacer(modifier = Modifier.height(12.dp))

                        TopRankingCard(title = if(isEnglishMode) "Top 5 Customers Today" else "ယနေ့ Order အများဆုံးခေါ်သူ ၅ ဦး", data = dbTopCustomers, isCustomer = true)
                        Spacer(modifier = Modifier.height(32.dp))
                    }
                }

                if (showDriverList) {
                    StaffActiveDriverListDialog(
                        viewerPhone = viewerPhone,
                        driverProfiles = driverProfiles,
                        activeUsersCount = activeUsersCount,
                        isEnglishMode = isEnglishMode,
                        onSelectDriver = { driver ->
                            selectedDriverForMap = driver
                            showDriverList = false
                            showLiveMap = true
                        },
                        onDismiss = { showDriverList = false }
                    )
                }

                if (unreadChatCount > 0) {
                    FloatingActionButton(
                        onClick = { scope.launch { onNavigate("ADMIN_SUPPORT_SESSIONS") } },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).padding(bottom = 60.dp),
                        containerColor = MPBrand.Navy,
                        contentColor = MPBrand.White
                    ) {
                        Box {
                            Icon(Icons.Default.Group, contentDescription = com.chris.mingalarpar.utils.AppText.t("Support Chats", "အကူအညီ စကားဝိုင်းများ"))
                            Box(
                                modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-8).dp).background(MPBrand.Danger, CircleShape).size(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("$unreadChatCount", color = MPBrand.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class StaffFleetCounts(
    val activeCount: Int = 0,
    val trackingOn: Int = 0,
    val waiting: Int = 0,
    val offline: Int = 0
)

private fun filterStaffVisibleDrivers(
    liveDrivers: Map<String, ActiveDriverLocation>,
    viewerPhone: String
): DriverAuditStats {
    val validDrivers = mutableListOf<ActiveDriverLocation>()
    var tOn = 0
    var waiting = 0
    var offline = 0

    liveDrivers.values.forEach { driver ->
        val phone = driver.phone.trim()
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

    return DriverAuditStats(
        validDrivers = validDrivers.toList(),
        activeCount = validDrivers.size,
        trackingOn = tOn,
        waiting = waiting,
        offline = offline
    )
}

@Composable
private fun StaffLiveFleetMetricCard(
    viewerPhone: String,
    activeUsersCount: Int,
    isEnglishMode: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val countsFlow = remember(viewerPhone) {
        ActiveDriverPresenceRepository.activeDrivers
            .map { map ->
                val audit = filterStaffVisibleDrivers(map, viewerPhone)
                StaffFleetCounts(audit.activeCount, audit.trackingOn, audit.waiting, audit.offline)
            }
            .distinctUntilChanged()
    }
    val counts by countsFlow.collectAsState(initial = StaffFleetCounts())
    StaffFleetMetricCard(
        activeCount = counts.activeCount,
        activeUsersCount = activeUsersCount,
        trackingOn = counts.trackingOn,
        waiting = counts.waiting,
        offline = counts.offline,
        isEnglishMode = isEnglishMode,
        compact = compact,
        modifier = modifier
    )
}

@Composable
private fun StaffDriverProfilesSyncEffect(
    currentProfiles: Map<String, DriverProfile>,
    onUpdateProfiles: (Map<String, DriverProfile>) -> Unit
) {
    val driverPhoneKeysFlow = remember {
        ActiveDriverPresenceRepository.activeDrivers
            .map { it.keys.map(String::trim).filter { phone -> phone.isNotBlank() && phone != "0999999999" }.toSet() }
            .distinctUntilChanged()
    }
    val phoneSet by driverPhoneKeysFlow.collectAsState(initial = emptySet())
    LaunchedEffect(phoneSet) {
        if (phoneSet.isEmpty()) {
            if (currentProfiles.isNotEmpty()) onUpdateProfiles(emptyMap())
            return@LaunchedEffect
        }
        val kept = currentProfiles.filterKeys { it in phoneSet }
        val missingPhones = phoneSet.filter { it !in kept }
        if (missingPhones.isEmpty()) {
            if (kept.size != currentProfiles.size) onUpdateProfiles(kept)
            return@LaunchedEffect
        }
        val fetched = runCatching {
            withContext(Dispatchers.IO) {
                val result = mutableMapOf<String, DriverProfile>()
                missingPhones.chunked(100).forEach { phoneChunk ->
                    val rows = AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(
                            Query.equal("phone", phoneChunk),
                            Query.limit(phoneChunk.size.coerceAtLeast(1)),
                            Query.select(listOf("phone", "name", "carNo"))
                        )
                    )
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
                result
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
            com.taxi.core.core.logging.AppLog.w("StaffHubScreen", "Driver profile lookup failed", error)
        }.getOrNull()
        if (fetched != null) {
            onUpdateProfiles(kept + fetched)
        }
    }
}

@Composable
private fun StaffLiveMapContent(
    viewerPhone: String,
    driverProfiles: Map<String, DriverProfile>,
    cameraPositionState: com.google.maps.android.compose.CameraPositionState
) {
    val liveDrivers by ActiveDriverPresenceRepository.activeDrivers.collectAsState()
    var activeTaxiUiNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(liveDrivers.isNotEmpty()) {
        if (liveDrivers.isEmpty()) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            activeTaxiUiNow = System.currentTimeMillis()
        }
    }
    val filteredLiveDrivers = remember(liveDrivers, viewerPhone) {
        filterStaffVisibleDrivers(liveDrivers, viewerPhone).validDrivers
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
            key(driver.phone) {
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
                val motion = com.chris.mingalarpar.ui.components.maps.rememberVerifiedTaxiMotion(
                    key = "staff-${driver.phone}",
                    target = LatLng(driver.lat, driver.lng),
                    reportedBearing = driver.bearing,
                    fixAt = driver.lastUpdated,
                    maxDurationMs = if (driver.isTracking) {
                        com.chris.mingalarpar.utils.TaxiMotionGeometry.STAFF_TRACKING_MAX_GLIDE_MS
                    } else {
                        com.chris.mingalarpar.utils.TaxiMotionGeometry.DEFAULT_MAX_GLIDE_MS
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

@Composable
private fun StaffActiveDriverListDialog(
    viewerPhone: String,
    driverProfiles: Map<String, DriverProfile>,
    activeUsersCount: Int,
    isEnglishMode: Boolean,
    onSelectDriver: (ActiveDriverLocation) -> Unit,
    onDismiss: () -> Unit
) {
    val liveDrivers by ActiveDriverPresenceRepository.activeDrivers.collectAsState()
    var activeTaxiUiNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(liveDrivers.isNotEmpty()) {
        if (liveDrivers.isEmpty()) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            activeTaxiUiNow = System.currentTimeMillis()
        }
    }
    val audit = remember(liveDrivers, viewerPhone) {
        filterStaffVisibleDrivers(liveDrivers, viewerPhone)
    }
    val displayDrivers = audit.validDrivers
    val activeCount = audit.activeCount

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MPBrand.HeroShape,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(MPBrand.SoftBlue, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = MPBrand.Blue)
                }
                Spacer(Modifier.width(11.dp))
                Column {
                    Text(
                        if(isEnglishMode) "Active Fleet" else "Active ကားများစာရင်း",
                        fontWeight = FontWeight.ExtraBold,
                        color = MPBrand.Navy,
                        fontSize = 19.sp
                    )
                    Text(
                        "$activeCount TAXIS  •  $activeUsersCount USERS",
                        color = MPBrand.Muted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        text = {
            if (displayDrivers.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = MPBrand.Muted,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if(isEnglishMode) "No active drivers at the moment." else "လက်ရှိ Active ဖြစ်နေသော ယာဉ်မောင်း မရှိပါ။",
                        color = MPBrand.Muted
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(0.6f),
                    contentPadding = PaddingValues(vertical = 5.dp)
                ) {
                    items(displayDrivers, key = { it.phone }) { driver ->
                        val profile = driverProfiles[driver.phone]
                        val isAgingOut = !driver.role.equals("Offline", ignoreCase = true) &&
                            activeTaxiUiNow - driver.lastUpdated >= 900_000L
                        val statusLabel = when {
                            driver.role.equals("Offline", ignoreCase = true) -> "Offline"
                            isAgingOut -> "Idle 15m+ · removing at 30m"
                            driver.isTracking -> "Tracking ON"
                            else -> "Waiting"
                        }
                        val statusColor = when {
                            driver.role.equals("Offline", ignoreCase = true) || isAgingOut -> Color.Gray
                            driver.isTracking -> com.chris.mingalarpar.ui.theme.MPBrand.Success
                            else -> com.chris.mingalarpar.ui.theme.MPBrand.Warning
                        }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp)
                                .clickable { onSelectDriver(driver) },
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    driver.isTracking -> Color(0xFFF0FBF6)
                                    isAgingOut || driver.role.equals("Offline", ignoreCase = true) -> MPBrand.SurfaceSoft
                                    else -> MPBrand.SoftGold
                                }
                            ),
                            shape = MPBrand.CardShape,
                            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.22f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .background(statusColor, RoundedCornerShape(13.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = MPBrand.White)
                                }
                                Spacer(Modifier.width(11.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        profile?.name ?: "Unknown Driver",
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 15.sp,
                                        color = MPBrand.Navy,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${driver.phone}  •  ${profile?.carNo ?: "-"}",
                                        fontSize = 12.sp,
                                        color = MPBrand.Muted,
                                        maxLines = 1
                                    )
                                    Text(
                                        statusLabel,
                                        fontSize = 12.sp,
                                        color = statusColor,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                                Text("›", color = MPBrand.Blue, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(if(isEnglishMode) "Close" else "ပိတ်မည်", fontWeight = FontWeight.ExtraBold, color = MPBrand.Blue)
            }
        },
        containerColor = MPBrand.White
    )
}
