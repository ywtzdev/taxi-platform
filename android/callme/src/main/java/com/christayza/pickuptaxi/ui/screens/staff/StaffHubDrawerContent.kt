package com.christayza.pickuptaxi.ui.screens.staff

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.models.APP_VERSION
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.components.NotificationBellButton
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.screens.driver.DriverSidebarItem
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.ImageScale
import com.christayza.pickuptaxi.utils.formatKs
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.LocationOn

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
    val callmeConsolidatedSettings = true
    ModalDrawerSheet(modifier = Modifier.fillMaxWidth(0.8f)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SurfaceColor)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().background(PrimaryColor).padding(24.dp).padding(top = 24.dp)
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

                var showAvatarDialog by remember { mutableStateOf(false) }
                val ctx = LocalContext.current
                val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                    uri?.let {
                        scope.launch {
                            val previousPic = localProfilePic
                            try {
                                val bitmap = ImageScale.decodeScaled(ctx, it, maxEdge = 400)
                                if (bitmap == null) {
                                    Toast.makeText(ctx, if (isEnglishMode) "Unable to read image." else "ပုံဖတ်၍မရပါ", Toast.LENGTH_SHORT).show()
                                    return@launch
                                }
                                val compressedBase64 = withContext(Dispatchers.Default) {
                                    com.christayza.pickuptaxi.utils.compressImageForProfile(bitmap)
                                }
                                localProfilePic = compressedBase64
                                withContext(Dispatchers.IO) {
                                    val q = AppwriteClient.databases.listDocuments(
                                        AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS,
                                        listOf(Query.equal("phone", currentUserAccount?.phone ?: ""), Query.limit(1))
                                    )
                                    if (q.documents.isNotEmpty()) {
                                        AppwriteClient.databases.updateDocument(
                                            AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, q.documents.first().id,
                                            mapOf("profilePicBase64" to compressedBase64)
                                        )
                                    }
                                }
                            } catch (e: Exception) {
                                localProfilePic = previousPic
                                Toast.makeText(
                                    ctx,
                                    if (isEnglishMode) "Failed to update profile picture." else "Profile ပုံ ပြောင်းမရပါ။ ထပ်ကြိုးစားပါ။",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                val profileBitmap = rememberBase64ImageBitmap(localProfilePic, maxEdge = 256)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier.size(72.dp).background(Color.White.copy(alpha = 0.2f), CircleShape).clip(CircleShape).clickable { showAvatarDialog = true },
                        contentAlignment = Alignment.Center
                    ) {
                        if (profileBitmap != null) {
                            Image(bitmap = profileBitmap, contentDescription = "Profile", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Default.Person, "Profile", modifier = Modifier.size(40.dp), tint = Color.White)
                        }
                        Icon(Icons.Default.Edit, "", tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).size(20.dp).background(PrimaryColor, CircleShape).padding(2.dp))
                    }

                    if (showAvatarDialog) {
                        AlertDialog(
                            onDismissRequest = { showAvatarDialog = false },
                            title = { Text(if (isEnglishMode) "Select Profile Picture" else "Profile ပုံ ရွေးချယ်ရန်") },
                            text = { Text(if (isEnglishMode) "Choose from Gallery." else "Gallery မှ ပုံရွေးချယ်တင်ပါ။") },
                            confirmButton = { Button(onClick = { imagePicker.launch("image/*"); showAvatarDialog = false }) { Text(if (isEnglishMode) "Choose" else "ရွေးမည်") } },
                            dismissButton = { TextButton(onClick = { showAvatarDialog = false }) { Text(if (isEnglishMode) "Cancel" else "ပိတ်မည်") } }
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
                            modifier = Modifier.background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp)).height(36.dp)
                        ) {
                            Text(text = if (isEnglishMode) "🇺🇸 EN" else "🇲🇲 MM", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = SecondaryColor)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(localProfileName, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("ID: ${currentUserAccount?.userId ?: "N/A"}", fontSize = 14.sp, color = Color.White.copy(alpha = 0.8f))

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f).background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp)).padding(8.dp)) {
                        Text("Driver Wallet", fontSize = 11.sp, color = Color.White.copy(alpha = 0.8f))
                        Text(formatKs(currentUserAccount?.balance ?: 0), fontSize = 16.sp, color = SecondaryColor, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.1f)).clickable { scope.launch { drawerState.close(); onNavigate("CASH_WALLET_SCREEN") } }.padding(8.dp)) {
                        Text("Cash Wallet", fontSize = 11.sp, color = Color.White.copy(alpha = 0.8f))
                        Text(formatKs(currentUserAccount?.cashWallet ?: 0), fontSize = 16.sp, color = SecondaryColor, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            Spacer(modifier = Modifier.height(8.dp))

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

            DriverSidebarItem(Icons.Default.History, if (isEnglishMode) "History Orders" else "ခရီးစဉ် မှတ်တမ်းများ") { scope.launch { drawerState.close(); onNavigate("ADMIN_HISTORY_ORDERS") } }
            if (com.christayza.pickuptaxi.ui.screens.fakeorder.FakeOrderAccess
                    .canCreate(currentUserAccount?.userId)) {
                DriverSidebarItem(
                    Icons.Default.Settings,
                    "App Order တင်ရန်"
                ) {
                    scope.launch {
                        drawerState.close()
                        onNavigate("FAKE_ORDER_SCREEN")
                    }
                }
            }

            DriverSidebarItem(Icons.Default.Analytics, if (isEnglishMode) "Reports" else "အစီရင်ခံစာများ") { scope.launch { drawerState.close(); onNavigate("ADMIN_REPORTS") } }
            if (currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").replace("-", "").lowercase() in setOf("admin", "superadmin", "adminrole", "superadminrole")) {
                DriverSidebarItem(Icons.Default.SwapHoriz, if (isEnglishMode) "Transferred Records" else "လွှဲပြောင်းစာရင်း") {
                    scope.launch { drawerState.close(); onNavigate("TRANSFER_RECORDS") }
                }
            }
            DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Settings" else "ဆက်တင်များ") {
                scope.launch { drawerState.close(); onNavigate("STAFF_SETTINGS") }
            }

                        if (!callmeConsolidatedSettings) {
                            DriverSidebarItem(Icons.Default.ManageAccounts, if (isEnglishMode) "Manage Accounts" else "အကောင့်များ စီမံရန်") { scope.launch { drawerState.close(); onNavigate(config.manageUsersRoute) } }
                        }
                        if (currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase() in setOf("admin", "superadmin")) {
                if (!callmeConsolidatedSettings) {
                    DriverSidebarItem(
                        Icons.Default.LocationOn,
                        if (isEnglishMode) "Saved Locations" else "သိမ်းထားသော နေရာများ"
                    ) {
                        scope.launch {
                            drawerState.close()
                            onNavigate("SAVED_LOCATIONS_SCREEN")
                        }
                    }
                }
            }

config.pricingSettingsRoute?.let { route ->
                if (!callmeConsolidatedSettings) {
                    DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Pricing Settings" else "စျေးနှုန်း သတ်မှတ်ရန်") { scope.launch { drawerState.close(); onNavigate(route) } }
                }
            }

            if (!callmeConsolidatedSettings) {
                DriverSidebarItem(
                    Icons.Default.Settings,
                    if (isEnglishMode) "Guide & Terms" else "အသုံးပြုပုံ နှင့် စည်းကမ်းချက်များ"
                ) {
                    scope.launch {
                        drawerState.close()
                        onNavigate("GUIDE_TERMS")
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            if (config.showSwitchToSuperAdmin && currentUserAccount?.role == "SuperAdmin") {
                DriverSidebarItem(Icons.Default.Security, if (isEnglishMode) "Switch to SuperAdmin Mode" else "SuperAdmin ပုံစံသို့ ပြောင်းရန်") {
                    scope.launch { drawerState.close(); onNavigate("SUPER_ADMIN_HUB") }
                }
            }

            DriverSidebarItem(Icons.Default.DirectionsCar, if (isEnglishMode) "Switch to Driver Mode" else "ယာဉ်မောင်းပုံစံသို့ ပြောင်းရန်") {
                scope.launch {
                    drawerState.close()
                    if (currentProfile != null && currentProfile.name.isNotBlank()) {
                        onNavigate("DRIVER_DASHBOARD")
                    } else {
                        try {
                            val phone = currentUserAccount?.phone ?: ""
                            if (phone.isEmpty()) {
                                onNavigate("DRIVER_DASHBOARD")
                                return@launch
                            }
                            withContext(Dispatchers.IO) {
                                val query = AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, listOf(Query.equal("phone", phone), Query.limit(1)))
                                if (query.documents.isEmpty()) {
                                    val data = mapOf(
                                        "phone" to phone,
                                        "name" to (currentUserAccount?.userId ?: "").ifEmpty { "Admin" },
                                        "licenseNo" to "ADMIN",
                                        "carType" to "Admin Vehicle",
                                        "carNo" to "ADMIN",
                                        "township" to "",
                                        "hasCng" to false,
                                        "profilePicBase64" to ""
                                    )
                                    AppwriteClient.databases.createDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, ID.unique(), data)
                                }
                            }
                            onNavigate("DRIVER_DASHBOARD")
                        } catch (e: Exception) {
                            onNavigate("DRIVER_DASHBOARD")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            DriverSidebarItem(Icons.Default.AccountBalanceWallet, if (isEnglishMode) "Cash Credit (Finance)" else "Cash Credit (ငွေစာရင်းလုပ်ငန်းစဉ်များ)") {
                scope.launch { drawerState.close(); onNavigate(config.cashCreditRoute) }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Column(modifier = Modifier.padding(16.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (isEnglishMode) "App Version ${APP_VERSION}" else "App ဗားရှင်း ${APP_VERSION}", fontSize = 12.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
            }
            DriverSidebarItem(Icons.AutoMirrored.Filled.ExitToApp, if (isEnglishMode) "Logout" else "အကောင့်ထွက်မည်", isDestructive = true) {
                scope.launch { drawerState.close(); onLogout() }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }

}
