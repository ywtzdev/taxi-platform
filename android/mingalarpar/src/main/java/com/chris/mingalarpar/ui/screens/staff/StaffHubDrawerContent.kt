package com.chris.mingalarpar.ui.screens.staff

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.MarkChatUnread
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.taxi.core.core.domain.AccountRole
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.models.APP_VERSION
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.components.NotificationBellButton
import com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap
import com.chris.mingalarpar.ui.screens.driver.DriverSidebarItem
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MenuBook
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun StaffHubDrawerContent(
    config: StaffHubRoleConfig,
    drawerState: DrawerState,
    currentProfile: DriverProfile?,
    currentUserAccount: UserAccount?,
    unreadChatCount: Int,
    unreadAdminChatCount: Int,
    isEnglishMode: Boolean,
    onLanguageModeChange: (Boolean) -> Unit,
    onNavigate: (String) -> Unit,
    onLogout: () -> Unit
) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
    val portalRoleLabel = when (config) {
        StaffHubRoleConfig.Monitor -> "MONITOR"
        else -> "ADMIN"
    }
    ModalDrawerSheet(
        modifier = Modifier.fillMaxWidth(0.84f),
        drawerShape = RoundedCornerShape(topEnd = 30.dp, bottomEnd = 30.dp),
        drawerContainerColor = MPBrand.Background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MPBrand.Background)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.linearGradient(
                            listOf(MPBrand.Navy, Color(0xFF0B315B), MPBrand.Blue)
                        )
                    )
                    .padding(horizontal = 20.dp, vertical = 22.dp)
                    .padding(top = 20.dp)
            ) {
                var localProfilePic by remember(currentProfile?.profilePicBase64) {
                    mutableStateOf(currentProfile?.profilePicBase64 ?: "")
                }

                var localProfileName by remember {
                    mutableStateOf(currentProfile?.name?.takeIf { it.isNotBlank() } ?: config.defaultProfileName)
                }

                LaunchedEffect(currentProfile, currentUserAccount) {
                    val profileName = currentProfile?.name
                    val accountPhone = currentUserAccount?.phone
                    if (!profileName.isNullOrBlank()) {
                        localProfileName = profileName
                    } else if (!accountPhone.isNullOrBlank()) {
                        try {
                            val q = AppwriteClient.databases.listDocuments(
                                AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS,
                                listOf(Query.equal("phone", accountPhone), Query.limit(1))
                            )
                            if (q.documents.isNotEmpty()) {
                                val fetchedName = q.documents.first().data["name"] as? String
                                if (!fetchedName.isNullOrBlank()) {
                                    localProfileName = fetchedName
                                }
                            }
                        } catch (e: Exception) {}
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .background(Color.White.copy(alpha = 0.14f), CircleShape)
                            .border(2.dp, MPBrand.Gold, CircleShape)
                            .clip(CircleShape)
                            .clickable { scope.launch { drawerState.close(); onNavigate("PROFILE_SETUP") } },
                        contentAlignment = Alignment.Center
                    ) {
                        val bitmap = rememberBase64ImageBitmap(localProfilePic, maxEdge = 512)
                        if (bitmap != null) {
                            Image(bitmap = bitmap, contentDescription = com.chris.mingalarpar.utils.AppText.t("Profile", "Profile"), modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Default.Person, "Profile", modifier = Modifier.size(40.dp), tint = MPBrand.White)
                        }
                        Icon(
                            Icons.Default.Edit,
                            "Edit profile",
                            tint = MPBrand.White,
                            modifier = Modifier.align(Alignment.BottomEnd).size(22.dp).background(MPBrand.Red, CircleShape).padding(3.dp)
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NotificationBellButton(onClick = {
                            scope.launch {
                                drawerState.close()
                                onNavigate("NOTIFICATION_CENTER")
                            }
                        })
                        Spacer(Modifier.width(4.dp))
                        TextButton(
                            onClick = { onLanguageModeChange(!isEnglishMode) },
                            modifier = Modifier
                                .background(Color.White.copy(alpha = 0.11f), MPBrand.ChipShape)
                                .border(1.dp, MPBrand.Gold.copy(alpha = 0.62f), MPBrand.ChipShape)
                                .height(36.dp)
                        ) {
                            Text(text = if (isEnglishMode) "🇺🇸 EN" else "🇲🇲 MM", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = MPBrand.Gold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text("$portalRoleLabel  •  OPERATIONS", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = MPBrand.Gold, letterSpacing = 0.8.sp)
                Spacer(Modifier.height(3.dp))
                Text(localProfileName, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = MPBrand.White)
                Text(com.chris.mingalarpar.utils.AppText.t("ID: ${currentUserAccount?.userId ?: "N/A"}", "ID: ${currentUserAccount?.userId ?: "မရှိ"}"), fontSize = 13.sp, color = MPBrand.White.copy(alpha = 0.72f), fontWeight = FontWeight.SemiBold)

                Spacer(modifier = Modifier.height(16.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MPBrand.CardShape)
                        .background(Color.White.copy(alpha = 0.11f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), MPBrand.CardShape)
                        .clickable { scope.launch { drawerState.close(); onNavigate("WALLET_SCREEN") } }
                        .padding(horizontal = 13.dp, vertical = 11.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Wallet", fontSize = 11.sp, color = MPBrand.White.copy(alpha = 0.72f), fontWeight = FontWeight.ExtraBold)
                        Text("${numberFormat.format(currentUserAccount?.balance ?: 0)} Ks", fontSize = 17.sp, color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold)
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            HorizontalDivider(thickness = 3.dp, color = MPBrand.Gold)
            Text(
                if (isEnglishMode) "OPERATIONS" else "လုပ်ငန်းဆောင်ရွက်မှု",
                modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp),
                color = MPBrand.Muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp
            )

            val supportBadge = if (unreadChatCount > 0) "$unreadChatCount" else ""
            val adminGroupBadge = if (unreadAdminChatCount > 0) "$unreadAdminChatCount" else ""

            DriverSidebarItem(
                icon = if (unreadChatCount > 0) Icons.Default.MarkChatUnread else Icons.Default.Group,
                title = if (isEnglishMode) "Support Chats" else "ယာဉ်မောင်းများနှင့် စကားပြောရန်",
                badge = supportBadge
            ) { scope.launch { drawerState.close(); onNavigate("ADMIN_SUPPORT_SESSIONS") } }

            DriverSidebarItem(
                icon = if (unreadAdminChatCount > 0) Icons.Default.MarkChatUnread else Icons.Default.Forum,
                title = if (isEnglishMode) "Admin Group Chat" else "Admin Group (အဖွဲ့လိုက်)",
                badge = adminGroupBadge
            ) { scope.launch { drawerState.close(); onNavigate("ADMIN_GROUP_CHAT") } }

            DriverSidebarItem(Icons.Default.Campaign, if (isEnglishMode) "Announcements" else "ကြေညာချက်များ") {
                scope.launch { drawerState.close(); onNavigate("ANNOUNCEMENT_ADMIN") }
            }
            DriverSidebarItem(Icons.Default.History, if (isEnglishMode) "History Orders" else "ခရီးစဉ် မှတ်တမ်းများ") { scope.launch { drawerState.close(); onNavigate("ADMIN_HISTORY_ORDERS") } }
            if (StaffReportAccessPolicy.canAccess(currentUserAccount?.userId)) {
                DriverSidebarItem(Icons.Default.Analytics, if (isEnglishMode) "Reports" else "အစီရင်ခံစာများ") {
                    scope.launch { drawerState.close(); onNavigate("ADMIN_REPORTS") }
                }
            }
            if (AccountRole.fromWire(currentUserAccount?.role) in setOf(AccountRole.ADMIN, AccountRole.SUPER_ADMIN)) {
                DriverSidebarItem(Icons.Default.SwapHoriz, if (isEnglishMode) "Transferred Records" else "လွှဲပြောင်းစာရင်း") {
                    scope.launch { drawerState.close(); onNavigate("TRANSFER_RECORDS") }
                }
            }

            DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Settings" else "ဆက်တင်များ") {
                scope.launch { drawerState.close(); onNavigate("APP_SETTINGS") }
            }

            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MPBrand.Divider)

            Text(
                if (isEnglishMode) "WORKSPACE" else "အသုံးပြုမည့် ပုံစံ",
                modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 4.dp),
                color = MPBrand.Muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp
            )

            DriverSidebarItem(Icons.Default.DirectionsCar, if (isEnglishMode) "Switch to Driver Mode" else "ယာဉ်မောင်းပုံစံသို့ ပြောင်းရန်") {
                scope.launch {
                    drawerState.close()
                    // Staff accounts complete their own real profile through the audited save.
                    // Never fabricate an ADMIN licence/car or write DriverProfile directly.
                    if (currentProfile != null && currentProfile.name.isNotBlank()) {
                        onNavigate("DRIVER_DASHBOARD")
                    } else {
                        onNavigate("PROFILE_SETUP")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                if (isEnglishMode) "FINANCE" else "ငွေကြေးဆိုင်ရာ",
                modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp),
                color = MPBrand.Muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp
            )
            DriverSidebarItem(Icons.Default.AccountBalanceWallet, if (isEnglishMode) "Wallet Management" else "Wallet စီမံခန့်ခွဲရန်") {
                scope.launch { drawerState.close(); onNavigate(config.cashCreditRoute) }
            }

            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MPBrand.Divider)
            Column(modifier = Modifier.padding(16.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("MINGALAR PAR TAXI GROUP", fontSize = 11.sp, color = MPBrand.Navy, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.6.sp)
                Text(if (isEnglishMode) "App Version ${APP_VERSION}" else "App ဗားရှင်း ${APP_VERSION}", fontSize = 11.sp, color = MPBrand.Muted, fontWeight = FontWeight.Bold)
            }
            DriverSidebarItem(Icons.AutoMirrored.Filled.ExitToApp, if (isEnglishMode) "Logout" else "အကောင့်ထွက်မည်", isDestructive = true) {
                scope.launch { drawerState.close(); onLogout() }
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffSettingsScreen(
    currentUserAccount: UserAccount?,
    isEnglishMode: Boolean,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val role = AccountRole.fromWire(currentUserAccount?.role)
    val staff = role in setOf(AccountRole.ADMIN, AccountRole.SUPER_ADMIN, AccountRole.MONITOR)
    Scaffold(
        containerColor = MPBrand.Background,
        topBar = {
            TopAppBar(
                title = { Text(if (isEnglishMode) "Settings" else "ဆက်တင်များ", fontWeight = FontWeight.Bold, color = MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MPBrand.White) } },
                colors = mpPremiumTopAppBarColors()
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (staff) {
                Card(colors = CardDefaults.cardColors(containerColor = MPBrand.SurfaceSoft), shape = MPBrand.CardShape) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        DriverSidebarItem(Icons.Default.ManageAccounts, if (isEnglishMode) "Manage Accounts" else "အကောင့်များ စီမံရန်") { onNavigate("ADMIN_MANAGE_USERS") }
                        DriverSidebarItem(Icons.Default.ManageAccounts, if (isEnglishMode) "Manage Customers" else "Customer အကောင့်များ စီမံရန်") { onNavigate("CUSTOMER_MANAGEMENT_SCREEN") }
                        if (role == AccountRole.ADMIN || role == AccountRole.SUPER_ADMIN) {
                            DriverSidebarItem(Icons.Default.Settings, "Order Settings") { onNavigate("ORDER_SETTINGS") }
                            DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Order Auto Freeze / Cancel" else "Order Auto ရေခဲ / ဖျက်သိမ်း") { onNavigate("AUTO_FREEZE_SETTINGS") }
                        }
                        if (com.taxi.core.feature.ticker.TickerBannerPolicy.canEditTicker(currentUserAccount?.role)) {
                            DriverSidebarItem(Icons.Default.Campaign, "Ticker စာတန်း") { onNavigate("TICKER_BANNER_SETTINGS") }
                        }
                        DriverSidebarItem(Icons.Default.LocationOn, if (isEnglishMode) "Saved Locations" else "သိမ်းထားသော နေရာများ") { onNavigate("SAVED_LOCATIONS_SCREEN") }
                        if (role == AccountRole.ADMIN || role == AccountRole.SUPER_ADMIN) {
                            DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Pricing Settings" else "စျေးနှုန်း သတ်မှတ်ရန်") { onNavigate("SUPER_ADMIN_SETTINGS") }
                        }
                        DriverSidebarItem(Icons.Default.MenuBook, if (isEnglishMode) "Usage & Terms" else "အသုံးပြုပုံ နှင့် စည်းကမ်းချက်များ") { onNavigate("GUIDE_TERMS") }
                    }
                }
            } else {
                DriverSidebarItem(Icons.Default.MenuBook, if (isEnglishMode) "Usage & Terms" else "အသုံးပြုပုံ နှင့် စည်းကမ်းချက်များ") { onNavigate("GUIDE_TERMS") }
            }
        }
    }
}
